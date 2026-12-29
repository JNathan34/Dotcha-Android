package uk.plexpoint.dotcha

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One handshake per explicit dial. The server can allocate a call even when the UI has
 * already hung up, so the create response is journalled before checking cancellation.
 */
class Handshake(
    private val dot: Dot, private val signal: Signaling, private val journal: CallJournal,
    private val step: (CallPhase) -> Unit, private val report: (String) -> Unit
) {
    private var pending: PendingCall? = null
    private val conflicts = mutableSetOf<PendingCall>()
    private fun forget(row: PendingCall) = journal.write(journal.read() - row)

    suspend fun cleanup() {
        step(CallPhase.Cleanup)
        for (row in journal.read().filter { it.matches(dot) }) {
            try {
                signal.stop(dot, row.id)
                forget(row)
                report("Previous call closed")
            } catch (_: StopConflict) {
                conflicts += row
                report("Previous hangup 409 · Checking new call")
            }
        }
    }

    suspend fun connect(peer: VoiceMedia) {
        val sdp = withTimeoutOrNull(10000) { peer.offer() } ?: throw Failure("Couldn’t prepare voice connection.")
        currentCoroutineContext().ensureActive()
        step(CallPhase.Create)
        val answer = withContext(NonCancellable) {
            val response = signal.create(dot, sdp)
            if (!validCallId(response.id)) throw webFailure("unknownCall", 0)
            val allocated = PendingCall(dot.workspace, dot.id, response.id)
            pending = allocated
            journal.write((journal.read() + allocated).distinct())
            response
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
