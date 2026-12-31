package uk.plexpoint.dotcha

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val CLEANUP_TIMEOUT_MS = 8000L
// Signal.js allows 7.8 s once the page handles a stop. Leave room for WebView
// dispatch and delivery of the reply without extending the wait on a new dial.
internal const val HANGUP_TIMEOUT_MS = CLEANUP_TIMEOUT_MS + 2000L

/** Retry only the local, side-effect-free round trip. A reply to a cancelled
 * probe has no path that can allocate, attach or resume a voice call. */
internal suspend fun checkCallChannel(probe: suspend () -> Unit, onSlow: () -> Unit) {
    if (withTimeoutOrNull(2000L) { probe(); true } == true) return
    currentCoroutineContext().ensureActive()
    onSlow()
    if (withTimeoutOrNull(8000L) { probe(); true } != true)
        throw Failure("ChatGPT didn’t wake up. Open Dotcha and call again.", "channel")
}

/** Resolve an interrupted hangup as soon as the matching account is back
 * on screen. This path can only stop an ID already in the local journal.
 * An overlapping explicit dial joins the same request instead of repeating it. */
internal class PreviousCalls(private val signal: Signaling, private val journal: CallJournal) {
    private var running: Pair<Dot, Deferred<Result<Set<PendingCall>>>>? = null
    val active get() = running?.second?.isActive == true

    fun foreground(scope: CoroutineScope, dot: Dot) {
        val previous = running
        if (previous != null && previous.first.same(dot) && previous.second.isActive) return
        cancel()
        val rows = try { matching(dot) } catch (_: Exception) { return }
        if (rows.isEmpty()) return
        launch(scope, dot, CLEANUP_TIMEOUT_MS) { rows }
    }

    /** Own a hangup independently of the screen or the next call. Only the
     * exact IDs supplied here are stopped. A later dial may join, never cancel,
     * this operation. Disconnect explicitly cancels it before clearing storage. */
    fun launch(
        scope: CoroutineScope, dot: Dot, timeoutMs: Long, rows: suspend () -> List<PendingCall>
    ): Deferred<Result<Set<PendingCall>>> {
        val job = scope.async(start = CoroutineStart.LAZY) {
            try { Result.success(stop(dot, rows(), timeoutMs) {}) }
            catch (c: CancellationException) { throw c }
            catch (e: Exception) { Result.failure(e) }
        }
        running = dot to job
        job.start()
        return job
    }

    fun cancel() {
        running?.second?.cancel()
        running = null
    }

    private fun matching(dot: Dot) = journal.read().filter { it.matches(dot) }.distinct()

    suspend fun beforeDial(dot: Dot, step: (CallPhase) -> Unit, report: (String) -> Unit): Set<PendingCall> {
        return withTimeoutOrNull(CLEANUP_TIMEOUT_MS) { check(dot, step, report) }
            ?: throw Failure("Couldn’t confirm the previous call ended. Check ChatGPT and try again.", "cleanup")
    }

    private suspend fun check(dot: Dot, step: (CallPhase) -> Unit, report: (String) -> Unit): Set<PendingCall> {
        val check = running?.takeIf { it.first.same(dot) }?.second
        val resolved = if (check != null && check.isActive) {
            step(CallPhase.Cleanup)
            check.await().getOrThrow()
        } else check?.takeIf { !it.isCancelled }?.await()?.getOrNull().orEmpty()
        if (running?.second === check) running = null
        val rows = matching(dot)
        if (rows.isEmpty()) return emptySet()
        // A 409 does not establish a successful hangup. Only a successful attach
        // of the new explicit call can retire these remaining conflicting IDs.
        val conflicts = rows.intersect(resolved)
        val remaining = rows - conflicts
        if (remaining.isEmpty()) return conflicts
        step(CallPhase.Cleanup)
        return conflicts + stop(dot, remaining, CLEANUP_TIMEOUT_MS, report)
    }

    private suspend fun stop(
        dot: Dot, rows: List<PendingCall>, timeoutMs: Long, report: (String) -> Unit
    ): Set<PendingCall> {
        val conflicts = mutableSetOf<PendingCall>()
        // One deadline, independent of the number of stale IDs. Retain each
        // unsuccessful reference. Never redial because a request timed out.
        withTimeoutOrNull(timeoutMs) {
            for (row in rows) {
                try {
                    signal.stop(dot, row.id)
                    currentCoroutineContext().ensureActive()
                    journal.write(journal.read() - row)
                    report("Previous call closed")
                } catch (_: StopConflict) {
                    conflicts += row
                    report("Previous hangup 409 · Checking new call")
                }
            }
            true
        } ?: throw Failure("Couldn’t confirm the previous call ended. Check ChatGPT and try again.", "cleanup")
        return conflicts
    }
}

/**
 * One handshake per explicit dial. The server can allocate a call even when the UI has
 * already hung up, so the create response is journalled before checking cancellation.
 */
class Handshake(
    private val dot: Dot, private val signal: Signaling, private val journal: CallJournal,
    private val step: (CallPhase) -> Unit, private val report: (String) -> Unit
) {
    private var pending: PendingCall? = null
    private var creating: Deferred<Answer>? = null
    private val conflicts = mutableSetOf<PendingCall>()
    private fun forget(row: PendingCall) = journal.write(journal.read() - row)

    suspend fun cleanup() {
        cleanup(PreviousCalls(signal, journal))
    }

    internal suspend fun cleanup(previous: PreviousCalls) {
        conflicts += previous.beforeDial(dot, step, report)
    }

    /** Route negotiation, the local WebView probe and a muted SDP offer are
     * independent. Never send a new offer until all checks have passed. */
    internal suspend fun prepare(
        lifetime: CoroutineScope, audio: suspend () -> Unit, preflight: suspend () -> Unit,
        verifyRoute: () -> Unit, open: suspend () -> VoiceMedia
    ) = coroutineScope {
        val route = async(start = CoroutineStart.UNDISPATCHED) { audio() }
        currentCoroutineContext().ensureActive()
        val ready = async(start = CoroutineStart.UNDISPATCHED) { preflight() }
        currentCoroutineContext().ensureActive()
        val peer = open()
        connect(peer, lifetime) {
            ready.await()
            if (!route.isCompleted) step(CallPhase.Audio)
            route.await()
            verifyRoute()
        }
        peer
    }

    private fun record(response: Answer): Answer {
        if (!validCallId(response.id)) throw webFailure("unknownCall", 0)
        val allocated = PendingCall(dot.workspace, dot.id, response.id)
        pending = allocated
        journal.write((journal.read() + allocated).distinct())
        return response
    }

    /** A cancelled dial must release the local controls even if the server has
     * yet to return an ID. Only the cleanup owner can consume that late result. */
    internal fun finishLater(scope: CoroutineScope, previous: PreviousCalls): Deferred<Result<Set<PendingCall>>>? {
        val late = creating
        if (pending == null && late == null) return null
        return previous.launch(scope, dot, HANGUP_TIMEOUT_MS) {
            if (pending == null && late != null) {
                val response = late.await()
                currentCoroutineContext().ensureActive()
                record(response)
            }
            listOfNotNull(pending)
        }
    }

    suspend fun connect(peer: VoiceMedia, lifetime: CoroutineScope? = null, beforeCreate: suspend () -> Unit = {}) {
        val sdp = withTimeoutOrNull(10000) { peer.offer() } ?: throw Failure("Couldn’t prepare voice connection.")
        beforeCreate()
        currentCoroutineContext().ensureActive()
        step(CallPhase.Create)
        val answer = if (lifetime == null) {
            withContext(NonCancellable) { record(signal.create(dot, sdp)) }
        } else {
            val task = lifetime.async(start = CoroutineStart.UNDISPATCHED) { signal.create(dot, sdp) }
            creating = task
            val result = try { task.await() }
            catch (c: CancellationException) { throw c }
            catch (e: Exception) { creating = null; throw e }
            record(result)
        }
        currentCoroutineContext().ensureActive()
        if (!validSdp(answer.sdp)) throw Failure("Unknown Dot audio response format.")
        step(CallPhase.Attach)
        withTimeoutOrNull(10000L) { peer.accept(answer.sdp) } ?: throw Failure("Unknown Dot audio response format.")
        signal.attach(dot, answer.id)
        currentCoroutineContext().ensureActive()
        if (conflicts.isNotEmpty()) {
            journal.write(journal.read().filterNot { it != pending && it in conflicts })
            report("Previous hangup 409 · New call accepted")
        }
        step(CallPhase.Negotiating)
        val success = withTimeoutOrNull(25000L) {
            while (!peer.connected) {
                if (peer.failed) return@withTimeoutOrNull false
                delay(100)
            }
            true
        }
        if (success != true) throw Failure("Audio unavailable. Try another Wi-Fi or cellular network.")
    }

    suspend fun finish(): Boolean {
        val call = pending ?: return true
        return try {
            if (withTimeoutOrNull(4500L) { signal.stop(dot, call.id); true } == true) {
                forget(call)
                pending = null
                report("Server confirmed hangup")
                true
            } else {
                report("Waiting for server hangup. Will recheck before calling.")
                false
            }
        } catch (_: StopConflict) {
            report("Hangup 409 · Will recheck next call")
            false
        } catch (c: CancellationException) { throw c }
        catch (_: Exception) {
            report("Hangup unconfirmed. Will retry cleanup before calling.")
            false
        }
    }
}

class OutputDetector {
    private var quiet = false
    private var elevated = 0
    fun observe(level: Double): Boolean {
        if (level !in 0.0..1.0) { elevated = 0; return false }
        if (level < 0.008) quiet = true
        elevated = if (quiet && level >= 0.02) elevated + 1 else 0
        if (elevated < 2) return false
        quiet = false
        elevated = 0
        return true
    }
}
