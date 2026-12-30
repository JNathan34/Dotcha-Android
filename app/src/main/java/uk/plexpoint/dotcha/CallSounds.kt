package uk.plexpoint.dotcha

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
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
        timer = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var due = clock()
            var index = 0
            while (isActive) {
                delay(due - clock())
                // Verify the output for each ring. The first can go to media
                // and the second to Bluetooth call audio without an extra beep.
                val now = clock()
                if (!output(Cue.Connecting)) {
                    delay(RETRY)
                    continue
                }
                // Keep the beat anchored to its start. A slightly late second
                // ring is still the second one. Only start a fresh pair if the
                // route missed a whole beat, and never play a catch-up burst.
                if (now - due > 120L) {
                    if (now - due >= ringStep(0)) index = 0
                    due = now
                }
                due += ringStep(index++)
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
        // Ring 400 ms, rest 200 ms, ring 400 ms, rest 1.8 s.
        fun ringStep(index: Int) = if (index % 2 == 0) 600L else 2200L
        private const val RETRY = 60L
    }
}
