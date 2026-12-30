package uk.plexpoint.dotcha

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Runs on the same main dispatcher as DotCall. Only the current state owns a
 * timer. A missing Bluetooth route can be retried, never queued for later.
 */
internal class CallSounds(
    private val scope: CoroutineScope,
    private val stop: () -> Unit,
    private val releaseRoute: () -> Unit,
    private val clock: () -> Long = ::nowMs
) {
    private var timer: Job? = null
    private var play: ((Cue) -> Boolean)? = null
    private var current: Cue? = null
    private var lastPulse: Long? = null
    private var standbyAfter = 0L
    val canPlayStandby get() = clock() >= standbyAfter

    fun start(output: ((Cue) -> Boolean)?) {
        // Redial owns the route immediately, even halfway through an end sound.
        reset()
        play = output
        connecting()
    }

    fun connecting() {
        val output = play ?: return
        if (current == Cue.Connecting || current == Cue.Ended) return
        replace(Cue.Connecting)
        lastPulse = null
        pulse(output)
    }

    fun switchingToBluetoothCall() {
        // Android can suspend media in the middle of the first pulse. Give
        // the call profile one early chance without playing two on top of
        // each other or holding up connection setup.
        val output = play ?: return
        val elapsed = clock() - (lastPulse ?: return)
        if (current != Cue.Connecting || elapsed !in 0L..300L) return
        timer?.cancel()
        pulse(output, 640L - elapsed)
    }

    private fun pulse(output: (Cue) -> Boolean, wait: Long = 0L) {
        timer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (wait > 0L) delay(wait)
            while (true) {
                // Schedule the next pulse only after a successful playback.
                // Never catch up by playing a burst after a blocked main loop.
                if (output(Cue.Connecting)) {
                    lastPulse = clock()
                    delay(INTERVAL)
                } else delay(RETRY)
            }
        }
    }

    fun connected() {
        val output = play ?: return
        if (current != Cue.Connecting) return
        replace(Cue.Connected)
        timer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val until = clock() + 300L
            while (clock() < until && !output(Cue.Connected)) delay(RETRY)
        }
    }

    fun end() {
        if (current == Cue.Ended) return
        val output = play
        play = null
        replace(Cue.Ended)
        if (output == null) {
            releaseRoute()
            return
        }
        // Do not let the automatic return-to-standby chime cut off the exit.
        standbyAfter = clock() + 1500L
        timer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (output(Cue.Ended)) {
                // WebRTC is already muted in both directions. Only retain the
                // verified output for the short tail, never suspend hangup.
                delay(Cue.Ended.durationMs + 36L)
                releaseRoute()
            } else {
                // Canceled while Android was switching profiles. Drop SCO first,
                // then briefly look for the same pair on media audio.
                releaseRoute()
                val until = clock() + 650L
                while (clock() < until && !output(Cue.Ended)) delay(RETRY)
            }
        }
    }

    fun cancelPlayback() {
        replace(null)
        play = null
    }

    fun reset() {
        cancelPlayback()
        releaseRoute()
    }

    private fun replace(cue: Cue?) {
        timer?.cancel()
        timer = null
        current = cue
        stop()
    }

    companion object {
        const val INTERVAL = 1450L
        private const val RETRY = 60L
    }
}
