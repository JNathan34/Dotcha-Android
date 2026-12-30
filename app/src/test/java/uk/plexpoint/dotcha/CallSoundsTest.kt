package uk.plexpoint.dotcha

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CallSoundsTest {
    @Test fun startsImmediatelyRepeatsDuringSetupAndRecoveryThenStopsOnConnection() = runTest {
        val notes = mutableListOf<Pair<Cue, Long>>()
        val sounds = CallSounds(this, {}, {}) { testScheduler.currentTime }
        sounds.start { notes.add(it to testScheduler.currentTime) }
        assertEquals(listOf(Cue.Connecting to 0L), notes)
        advanceTimeBy(500)
        sounds.connecting()
        advanceTimeBy(2600)
        sounds.connected()
        sounds.connected()
        advanceTimeBy(6000)
        assertEquals(listOf(Cue.Connecting to 0L, Cue.Connecting to 600L, Cue.Connecting to 2800L,
            Cue.Connected to 3100L), notes)
        sounds.connecting()
        advanceTimeBy(1550)
        sounds.connected()
        assertEquals(listOf(Cue.Connecting, Cue.Connecting, Cue.Connected), notes.takeLast(3).map { it.first })
        sounds.end()
        advanceTimeBy(4000)
        assertEquals(Cue.Ended, notes.last().first)
        assertEquals(8, notes.size)
    }

    @Test fun pairedRingsKeepTheSamePaceUntilConnectionOrCancellation() = runTest {
        val notes = mutableListOf<Pair<Cue, Long>>()
        val sounds = CallSounds(this, {}, {}) { testScheduler.currentTime }
        sounds.start { notes.add(it to testScheduler.currentTime) }
        advanceTimeBy(8350)
        assertEquals(listOf(0L, 600L, 2800L, 3400L, 5600L, 6200L), notes.map { it.second })
        sounds.end()
        sounds.start { notes.add(it to testScheduler.currentTime) }
        advanceTimeBy(200)
        sounds.connected()
        advanceTimeBy(3000)
        assertEquals(Cue.Connected, notes.last().first)
        assertEquals(9, notes.size)
        sounds.end()
    }

    @Test fun missedBluetoothDeadlineStartsAFreshPairWithoutBunching() = runTest {
        val times = mutableListOf<Long>()
        val sounds = CallSounds(this, {}, {}) { testScheduler.currentTime }
        var ready = true
        sounds.start { ready && times.add(testScheduler.currentTime) }
        ready = false
        advanceTimeBy(1300)
        ready = true
        advanceTimeBy(3600)
        assertEquals(listOf(0L, 1320L, 1920L, 4120L, 4720L), times)
        sounds.reset()
    }

    @Test fun shortBluetoothDelayCannotAddAThirdRing() = runTest {
        val times = mutableListOf<Long>()
        val sounds = CallSounds(this, {}, {}) { testScheduler.currentTime }
        sounds.start { (testScheduler.currentTime !in 500L..830L) && times.add(testScheduler.currentTime) }
        advanceTimeBy(4000)
        assertEquals(listOf(0L, 840L, 3040L, 3640L), times)
        sounds.reset()
    }

    @Test fun cancelBeforeConnectedDoesNotWaitForHangupOrPlayTheOldConnectionSound() = runTest {
        val notes = mutableListOf<Cue>()
        var releases = 0
        val sounds = CallSounds(this, {}, { releases++ }) { testScheduler.currentTime }
        sounds.start { notes.add(it) }
        releases = 0
        advanceTimeBy(120)
        sounds.end()
        sounds.end()
        sounds.connected()
        assertEquals(listOf(Cue.Connecting, Cue.Ended), notes)
        assertFalse(sounds.canPlayStandby)
        assertEquals(0, releases)
        advanceTimeBy(250)
        assertEquals(1, releases)
        advanceTimeBy(2400)
        assertTrue(sounds.canPlayStandby)
        assertEquals(2, notes.size)
    }

    @Test fun redialDuringExitNeverReleasesTheNewRouteOrReplaysCanceledWork() = runTest {
        val notes = mutableListOf<Cue>()
        var releases = 0
        var stops = 0
        val sounds = CallSounds(this, { stops++ }, { releases++ }) { testScheduler.currentTime }
        sounds.start { notes.add(it) }
        sounds.connected()
        sounds.end()
        advanceTimeBy(30)
        val before = stops
        sounds.start { notes.add(it) }
        assertTrue(stops > before)
        val acquired = releases
        advanceTimeBy(440)
        sounds.connected()
        advanceTimeBy(3000)
        assertEquals(acquired, releases)
        assertEquals(listOf(Cue.Connecting, Cue.Connected, Cue.Ended, Cue.Connecting, Cue.Connected), notes)
        sounds.end()
    }

    @Test fun temporaryRouteLossRetriesOnlyTheCurrentSoundWithinItsDeadline() = runTest {
        val notes = mutableListOf<Cue>()
        var ready = false
        val sounds = CallSounds(this, {}, {}) { testScheduler.currentTime }
        sounds.start { ready && notes.add(it) }
        advanceTimeBy(530)
        assertTrue(notes.isEmpty())
        ready = true
        advanceTimeBy(60)
        assertEquals(listOf(Cue.Connecting), notes)
        ready = false
        sounds.connected()
        advanceTimeBy(320)
        ready = true
        advanceTimeBy(1000)
        assertEquals(listOf(Cue.Connecting), notes)
        ready = false
        sounds.end()
        advanceTimeBy(300)
        ready = true
        runCurrent()
        assertEquals(listOf(Cue.Connecting, Cue.Ended), notes)
        advanceTimeBy(3000)
        assertEquals(2, notes.size)
    }

    @Test fun outputWhichNeverComesBackCannotLeakAToneIntoTheNextCall() = runTest {
        var available = false
        val notes = mutableListOf<Cue>()
        val sounds = CallSounds(this, {}, {}) { testScheduler.currentTime }
        sounds.start { available && notes.add(it) }
        sounds.end()
        advanceTimeBy(720)
        available = true
        advanceTimeBy(2000)
        assertTrue(notes.isEmpty())
        available = false
        sounds.start { available && notes.add(it) }
        sounds.end()
        advanceTimeBy(100)
        sounds.start { notes.add(it) }
        available = true
        advanceTimeBy(850)
        assertEquals(listOf(Cue.Connecting, Cue.Connecting), notes)
        sounds.reset()
        sounds.end()
        advanceTimeBy(4000)
        assertEquals(2, notes.size)
    }

    @Test fun disabledSoundsAndAudioFocusLossStopBothTimersAndOutput() = runTest {
        val notes = mutableListOf<Cue>()
        var released = false
        val sounds = CallSounds(this, {}, { released = true }) { testScheduler.currentTime }
        sounds.start(null)
        released = false
        sounds.connected()
        sounds.connecting()
        sounds.end()
        assertTrue(released)
        assertTrue(sounds.canPlayStandby)
        sounds.start { notes.add(it) }
        sounds.reset()
        sounds.end()
        advanceTimeBy(5000)
        assertEquals(listOf(Cue.Connecting), notes)
        val quiet = Options(quiet = true, volume = 2)
        assertTrue(Cue.Remote.gain(quiet) < Cue.Connecting.gain(quiet))
        assertEquals(quiet.gain, Cue.Connected.gain(quiet))
        assertTrue(Options().callSounds)
    }
}
