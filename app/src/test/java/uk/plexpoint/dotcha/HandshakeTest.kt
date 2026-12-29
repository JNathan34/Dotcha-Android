package uk.plexpoint.dotcha

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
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
