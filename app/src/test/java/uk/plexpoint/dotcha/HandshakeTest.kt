package uk.plexpoint.dotcha

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

private const val audio = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n"

private class Ledger(vararg initial: PendingCall) : CallJournal {
    var rows = initial.toList()
    val writes = mutableListOf<List<PendingCall>>()
    override fun read() = rows
    override fun write(calls: List<PendingCall>) {
        rows = calls
        writes.add(calls)
    }
}

private class Peer : VoiceMedia {
    override var connected = true
    override var failed = false
    var answer: String? = null
    var offerDelay = 0L
    override suspend fun offer(): String { delay(offerDelay); return audio }
    override suspend fun accept(answer: String) { this.answer = answer }
    override fun live(muted: Boolean) = error("Handshake must never activate the microphone")
    override fun mute(value: Boolean) = error("No mute action during signaling")
    override fun sample(complete: (VoiceLevels) -> Unit) = Unit
    override fun close() = Unit
}

private class Script : Signaling {
    val events = mutableListOf<String>()
    var allocate: suspend () -> Answer = { Answer("rtc_new", audio) }
    var stop: suspend (String) -> Unit = {}
    var onAttach: suspend () -> Unit = {}
    override suspend fun create(dot: Dot, sdp: String): Answer {
        assertEquals(audio, sdp)
        events += "create"
        return allocate()
    }
    override suspend fun attach(dot: Dot, id: String) {
        events += "attach $id"
        onAttach()
    }
    override suspend fun stop(dot: Dot, id: String) {
        events += "stop $id"
        stop.invoke(id)
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class HandshakeTest {
    private val dot = Dot("me", "dot", "thread", "Luna")
    private val current = PendingCall("me", "dot", "rtc_new")
    private val old = current.copy(id = "rtc_old")
    private val otherAccount = old.copy(workspace = "other")
    private val otherDot = old.copy(dotId = "other")
    private val api = Script()
    private val peer = Peer()
    private val phases = mutableListOf<CallPhase>()
    private val reports = mutableListOf<String>()
    private val journal = Ledger(otherAccount, old, otherDot)
    private val call = Handshake(dot, api, journal, { phases += it }, { reports += it })

    @Test fun bluetoothSetupPreflightAndMutedOfferOverlapButAllMustPass() = runTest {
        val previous = PreviousCalls(api, journal)
        api.stop = { delay(1000L) }
        peer.offerDelay = 900
        val events = mutableListOf<String>()
        call.prepare(this, { delay(1500L); events += "routed" }, {
            delay(200L)
            call.cleanup(previous)
            events += "checked"
        }, { events += "verified" }) { peer }
        assertEquals(listOf("checked", "routed", "verified"), events)
        assertEquals(listOf("stop rtc_old", "create", "attach rtc_new"), api.events)
        assertEquals(1500L, testScheduler.currentTime)
        assertTrue(call.finishLater(this, previous)!!.await().isSuccess)
    }

    @Test fun routeLostDuringParallelPreparationBlocksAllocation() = runTest {
        peer.offerDelay = 200
        val result = runCatching {
            call.prepare(this, { delay(250) }, { delay(300) }, { throw Failure("lost") }) { peer }
        }
        assertEquals("lost", result.exceptionOrNull()?.message)
        assertTrue(api.events.isEmpty())
        assertNull(call.finishLater(this, PreviousCalls(api, journal)))
    }

    @Test fun quickRedialWaitsForOneStopWithoutKeepingFirstCallOpen() = runTest {
        val previous = PreviousCalls(api, journal)
        journal.rows = emptyList()
        call.connect(peer, this)
        api.stop = { delay(3600L) }
        val ended = call.finishLater(this, previous)!!
        assertEquals(0L, testScheduler.currentTime)
        advanceTimeBy(420L)
        assertTrue(ended.isActive)
        previous.foreground(this, dot)
        val next = Handshake(dot, api, journal, {}, {})
        api.allocate = { Answer("rtc_second", audio) }
        next.prepare(this, { delay(1400L) }, { next.cleanup(previous) }, {}) { Peer() }
        assertEquals(3600L, testScheduler.currentTime)
        assertTrue(ended.await().getOrThrow().isEmpty())
        assertEquals(listOf("create", "attach rtc_new", "stop rtc_new", "create", "attach rtc_second"), api.events)
        assertEquals("rtc_second", journal.rows.single().id)
        assertTrue(next.finish())
    }

    @Test fun cancelledCreateReturnsControlImmediatelyAndLateAllocationCanOnlyBeStopped() = runTest {
        val previous = PreviousCalls(api, journal)
        journal.rows = emptyList()
        api.allocate = { delay(3900L); Answer(current.id, audio) }
        val attempt = launch { call.connect(peer, this@runTest) }
        runCurrent()
        attempt.cancelAndJoin()
        val cleanup = call.finishLater(this, previous)!!
        assertEquals(0L, testScheduler.currentTime)
        assertTrue(cleanup.isActive)
        assertTrue(journal.rows.isEmpty())
        api.allocate = { Answer("rtc_again", audio) }
        val next = Handshake(dot, api, journal, {}, {})
        next.cleanup(previous)
        next.connect(Peer(), this)
        assertTrue(cleanup.await().getOrThrow().isEmpty())
        assertNull(peer.answer)
        assertEquals(listOf("create", "stop rtc_new", "create", "attach rtc_again"), api.events)
        assertTrue(next.finish())
    }

    @Test fun cancelledRedialDoesNotCancelOrDuplicateTheFirstStop() = runTest {
        val previous = PreviousCalls(api, journal)
        journal.rows = emptyList()
        call.connect(peer, this)
        api.stop = { delay(2400) }
        val cleanup = call.finishLater(this, previous)!!
        val next = Handshake(dot, api, journal, {}, {})
        val redial = launch { next.cleanup(previous); next.connect(Peer(), this) }
        advanceTimeBy(1000L)
        redial.cancelAndJoin()
        assertNull(next.finishLater(this, previous))
        assertTrue(cleanup.await().getOrThrow().isEmpty())
        assertTrue(journal.rows.isEmpty())
        assertEquals(listOf("create", "attach rtc_new", "stop rtc_new"), api.events)
    }

    @Test fun hangingLateAllocationDoesNotDialAfterDeadlineOrRecreateDataAfterSignOut() = runTest {
        val previous = PreviousCalls(api, journal)
        journal.rows = emptyList()
        api.allocate = { delay(18000L); Answer(current.id, audio) }
        val attempt = launch { call.connect(peer, this@runTest) }
        runCurrent()
        attempt.cancelAndJoin()
        call.finishLater(this, previous)
        val next = Handshake(dot, api, journal, {}, {})
        val result = runCatching { next.cleanup(previous); next.connect(Peer(), this) }
        assertEquals("cleanup", (result.exceptionOrNull() as Failure).kind)
        assertEquals(8000L, testScheduler.currentTime)
        previous.cancel()
        advanceUntilIdle()
        assertTrue(journal.rows.isEmpty())
        assertTrue(journal.writes.isEmpty())
        assertEquals(listOf("create"), api.events)
    }

    @Test fun lateHangupReplyClearsOnlyItsOwnRowAfterRedialTimesOut() = runTest {
        val previous = PreviousCalls(api, journal)
        journal.rows = listOf(otherAccount, otherDot)
        call.connect(peer, this)
        api.stop = { delay(8700L) }
        val cleanup = call.finishLater(this, previous)!!
        val next = Handshake(dot, api, journal, {}, {})
        val attempt = runCatching { next.cleanup(previous); next.connect(Peer(), this) }
        assertEquals("cleanup", (attempt.exceptionOrNull() as Failure).kind)
        assertEquals(8000L, testScheduler.currentTime)
        assertTrue(previous.active)
        assertTrue(current in journal.rows)
        previous.foreground(this, dot)
        assertTrue(cleanup.await().getOrThrow().isEmpty())
        assertEquals(8700L, testScheduler.currentTime)
        assertEquals(listOf(otherAccount, otherDot), journal.rows)
        next.cleanup(previous)
        assertEquals(listOf("create", "attach rtc_new", "stop rtc_new"), api.events)
    }

    @Test fun stalledStopCannotStartDelayedRedial() = runTest {
        val previous = PreviousCalls(api, journal)
        journal.rows = emptyList()
        call.connect(peer, this)
        api.stop = { delay(50000L) }
        val cleanup = call.finishLater(this, previous)!!
        advanceTimeBy(500L)
        val next = Handshake(dot, api, journal, {}, {})
        val failure = runCatching { next.cleanup(previous); next.connect(Peer(), this) }
        assertTrue(failure.exceptionOrNull() is Failure)
        assertEquals(8500L, testScheduler.currentTime)
        assertTrue(cleanup.isActive)
        assertTrue(cleanup.await().isFailure)
        assertEquals(10000L, testScheduler.currentTime)
        assertEquals(current, journal.rows.single())
        assertEquals(listOf("create", "attach rtc_new", "stop rtc_new"), api.events)
    }

    @Test fun foregroundRestoreKeepsTheShorterSharedDeadline() = runTest {
        val previous = PreviousCalls(api, journal)
        api.stop = { delay(8700L) }
        previous.foreground(this, dot)
        advanceUntilIdle()
        assertEquals(8000L, testScheduler.currentTime)
        assertFalse(previous.active)
        assertTrue(old in journal.rows)
        assertEquals(listOf("stop rtc_old"), api.events)
    }

    @Test fun restoreClosesOnlyPendingCallBeforeRemoteDialWithoutStartingAudio() = runTest {
        val previous = PreviousCalls(api, journal)
        previous.foreground(this, dot)
        advanceUntilIdle()
        assertEquals(listOf("stop rtc_old"), api.events)
        assertEquals(listOf(otherAccount, otherDot), journal.rows)
        call.cleanup(previous)
        assertTrue(phases.isEmpty())
        call.connect(peer)
        assertTrue(call.finish())
        assertEquals(listOf("stop rtc_old", "create", "attach rtc_new", "stop rtc_new"), api.events)
    }

    @Test fun dialDuringRestoredHangupSharesItsDeadlineAndDoesNotDoublePost() = runTest {
        val previous = PreviousCalls(api, journal)
        api.stop = { if (it == old.id) delay(3700L) }
        previous.foreground(this, dot)
        advanceTimeBy(1000L)
        previous.foreground(this, dot)
        call.cleanup(previous)
        assertEquals(3700L, testScheduler.currentTime)
        assertEquals(listOf(CallPhase.Cleanup), phases)
        call.connect(peer)
        assertTrue(call.finish())
        assertEquals(1, api.events.count { it == "stop rtc_old" })
    }

    @Test fun foregroundConflictIsRetiredAfterAttachAndNeverBefore() = runTest {
        val previous = PreviousCalls(api, journal)
        api.stop = { if (it == old.id) throw StopConflict() }
        previous.foreground(this, dot)
        advanceUntilIdle()
        call.cleanup(previous)
        assertTrue(old in journal.rows)
        assertTrue(phases.isEmpty())
        assertEquals(listOf("stop rtc_old"), api.events)
        call.connect(peer)
        assertFalse(old in journal.rows)
        assertTrue(call.finish())
    }

    @Test fun signOutCancelsRestoredStopWithoutRepopulatingJournal() = runTest {
        val previous = PreviousCalls(api, journal)
        api.stop = { withContext(NonCancellable) { delay(1000L) } }
        previous.foreground(this, dot)
        runCurrent()
        previous.cancel()
        journal.write(emptyList())
        advanceUntilIdle()
        assertTrue(journal.rows.isEmpty())
        assertEquals(1, journal.writes.size)
        assertEquals(listOf("stop rtc_old"), api.events)
    }

    @Test fun ordinaryDialNeverDisplaysPreviousCallAndIgnoresForeignReferences() = runTest {
        journal.rows = listOf(otherAccount, otherDot)
        call.cleanup()
        assertTrue(phases.isEmpty())
        call.connect(peer)
        assertFalse(CallPhase.Cleanup in phases)
        assertEquals(listOf("create", "attach rtc_new"), api.events)
        assertTrue(call.finish())
        assertEquals(listOf(otherAccount, otherDot), journal.rows)
    }

    @Test fun cleanupHasOneDeadlineAcrossOldCallsAndKeepsOnlyUnconfirmedIds() = runTest {
        val second = old.copy(id = "rtc_interrupted")
        journal.rows = listOf(otherAccount, old, second)
        api.stop = { delay(5200L) }
        val error = runCatching { call.cleanup(); call.connect(peer) }.exceptionOrNull()
        assertEquals("cleanup", (error as Failure).kind)
        assertEquals(8000L, testScheduler.currentTime)
        assertEquals(listOf(otherAccount, second), journal.rows)
        assertEquals(listOf("stop rtc_old", "stop rtc_interrupted"), api.events)
    }

    @Test fun slowDocumentCanRecoverWithoutReplayingTheCall() = runTest {
        var attempts = 0
        var slow = 0
        checkCallChannel({ if (++attempts == 1) awaitCancellation() }, { slow++ })
        call.cleanup()
        call.connect(peer)
        assertEquals(1, slow)
        assertEquals(2000L, testScheduler.currentTime)
        assertEquals(1, api.events.count { it == "create" })
        assertTrue(call.finish())
    }

    @Test fun suspendedDocumentNeverSendsADeferredDialOrStop() = runTest {
        val error = runCatching {
            checkCallChannel({ awaitCancellation() }, {})
            call.cleanup()
            call.connect(peer)
        }.exceptionOrNull()
        assertEquals("channel", (error as Failure).kind)
        assertEquals(10000L, testScheduler.currentTime)
        assertTrue(api.events.isEmpty())
        assertTrue(old in journal.rows)
    }

    @Test fun hangupDuringChannelCheckCancelsBothProbeAndDial() = runTest {
        val task = launch {
            checkCallChannel({ delay(3000L) }, {})
            call.cleanup()
            call.connect(peer)
        }
        delay(2300L)
        task.cancelAndJoin()
        assertTrue(api.events.isEmpty())
    }

    @Test fun oneExplicitDialCleansOnlyItsOwnPreviouslyAllocatedCalls() = runTest {
        call.cleanup()
        assertEquals(listOf("stop rtc_old"), api.events)
        assertEquals(listOf(otherAccount, otherDot), journal.rows)
        call.connect(peer)
        assertEquals(listOf(CallPhase.Cleanup, CallPhase.Create, CallPhase.Attach, CallPhase.Negotiating), phases)
        assertEquals(audio, peer.answer)
        assertEquals(listOf(otherAccount, otherDot, current), journal.rows)
        assertTrue(call.finish())
        assertTrue(call.finish())
        assertEquals(listOf("stop rtc_old", "create", "attach rtc_new", "stop rtc_new"), api.events)
        assertEquals(listOf(otherAccount, otherDot), journal.rows)
    }

    @Test fun aPreviousStopConflictAllowsOneNewAllocation() = runTest {
        api.stop = { if (it == old.id) throw StopConflict() }
        call.cleanup()
        assertTrue(old in journal.rows)
        api.onAttach = { assertTrue(old in journal.rows && current in journal.rows) }
        call.connect(peer)
        assertFalse(old in journal.rows)
        assertTrue(call.finish())
        assertEquals(listOf(otherAccount, otherDot), journal.rows)
        assertEquals(1, api.events.count { it == "create" })
    }

    @Test fun allocationConflictDoesNotRetryAndKeepsOldCleanup() = runTest {
        api.stop = { throw StopConflict() }
        api.allocate = { throw webFailure("http", 409) }
        call.cleanup()
        val error = runCatching { call.connect(peer) }.exceptionOrNull()
        assertEquals(409, (error as Failure).status)
        assertNull(peer.answer)
        assertTrue(call.finish())
        assertEquals(listOf("stop rtc_old", "create"), api.events)
        assertTrue(old in journal.rows)
    }

    @Test fun staleStopNetworkErrorBlocksCalling() = runTest {
        api.stop = { throw IOException() }
        val error = runCatching { call.cleanup(); call.connect(peer) }.exceptionOrNull()
        assertTrue(error is IOException)
        assertEquals(listOf("stop rtc_old"), api.events)
        assertTrue(old in journal.rows)
        assertNull(peer.answer)
    }

    @Test fun invalidSdpStillCleansAllocatedId() = runTest {
        api.allocate = { Answer(current.id, "v=0\r\nm=video 9\r\n") }
        call.cleanup()
        assertTrue(runCatching { call.connect(peer) }.exceptionOrNull() is Failure)
        assertNull(peer.answer)
        assertTrue(current in journal.rows)
        assertTrue(call.finish())
        assertFalse(current in journal.rows)
        assertEquals(listOf("stop rtc_old", "create", "stop rtc_new"), api.events)
    }

    @Test fun badServerIdProducesNoUnsafeCleanupPath() = runTest {
        api.allocate = { Answer("../bad/id", audio) }
        call.cleanup()
        val result = runCatching { call.connect(peer) }.exceptionOrNull()
        assertEquals("unknownCall", (result as Failure).kind)
        assertTrue(call.finish())
        assertEquals(listOf("stop rtc_old", "create"), api.events)
    }

    @Test fun lateCreateAfterHangupGetsJournalledThenClosedWithoutAttach() = runTest {
        val received = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<Answer>()
        api.allocate = { received.complete(Unit); reply.await() }
        val task = launch {
            try { call.cleanup(); call.connect(peer) }
            finally { withContext(NonCancellable) { call.finish() } }
        }
        received.await()
        task.cancel()
        reply.complete(Answer(current.id, audio))
        task.join()
        assertTrue(task.isCancelled)
        assertNull(peer.answer)
        assertTrue(journal.writes.any { current in it })
        assertFalse(current in journal.rows)
        assertEquals(listOf("stop rtc_old", "create", "stop rtc_new"), api.events)
    }

    @Test fun cancellationWhileAttachingClosesOnlyAllocatedCall() = runTest {
        val accepted = CompletableDeferred<Unit>()
        api.onAttach = { accepted.complete(Unit); awaitCancellation() }
        val task = launch {
            try { call.cleanup(); call.connect(peer) }
            finally { withContext(NonCancellable) { call.finish() } }
        }
        accepted.await()
        task.cancelAndJoin()
        assertEquals(listOf("stop rtc_old", "create", "attach rtc_new", "stop rtc_new"), api.events)
        assertFalse(CallPhase.Negotiating in phases)
        assertEquals(listOf(otherAccount, otherDot), journal.rows)
    }

    @Test fun offerTimeoutDoesNotAllocate() = runTest {
        peer.offerDelay = 12000
        call.cleanup()
        assertTrue(runCatching { call.connect(peer) }.exceptionOrNull() is Failure)
        assertEquals(listOf("stop rtc_old"), api.events)
        assertEquals(10000L, testScheduler.currentTime)
    }

    @Test fun connectBudgetDoesNotRedial() = runTest {
        peer.connected = false
        call.cleanup()
        val result = runCatching { call.connect(peer) }.exceptionOrNull()
        assertTrue(result is Failure)
        assertEquals(25000L, testScheduler.currentTime)
        assertTrue(call.finish())
        assertEquals(1, api.events.count { it == "create" })
    }

    @Test fun failedAttachmentAndUnconfirmedHangupSurviveForNextPreflight() = runTest {
        call.cleanup()
        api.onAttach = { throw Failure("Attach failed") }
        assertTrue(runCatching { call.connect(peer) }.isFailure)
        api.stop = { throw StopConflict() }
        assertFalse(call.finish())
        assertTrue(current in journal.rows)
        val next = Handshake(dot, api, journal, {}, {})
        api.stop = {}
        next.cleanup()
        assertFalse(current in journal.rows)
        assertEquals(listOf(otherAccount, otherDot), journal.rows)
    }

    @Test fun unresponsiveServerCannotDelayFinishForever() = runTest {
        call.cleanup()
        call.connect(peer)
        api.stop = { delay(60000) }
        assertFalse(call.finish())
        assertEquals(4500L, testScheduler.currentTime)
        assertTrue(current in journal.rows)
    }
}
