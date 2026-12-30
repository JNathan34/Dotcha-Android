package uk.plexpoint.dotcha

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class PreviewFramesTest {
    @Test fun measuresRealDeliveryRatherThanEchoingTheSettingAndResetsAfterPause() {
        for (fps in listOf(15, 18, 24, 27, 30)) {
            val clock = StreamRate()
            for (i in 0 until fps) assertNull(clock.frame(1000L * i / fps))
            assertEquals(fps, clock.frame(1000L))
            assertEquals(fps, clock.frame(1018L))
            assertNull(clock.frame(3020L))
            assertNull(clock.frame(2500L))
        }
    }

    @Test fun aSlowRendererKeepsOnlyTheNewestImageAndNeverMutatesAnInFlightFrame() {
        val preview = PreviewFrames()
        val input = ByteBuffer.allocateDirect(8).apply { position(2) }
        assertTrue(preview.offer(input, 2, 2, 0))
        val drawing = preview.frames.tryReceive().getOrThrow()
        repeat(90) { i ->
            input.put(2, (i + 1).toByte())
            assertTrue(preview.offer(input, 2, 2, (i + 1) * 1000L / 30))
        }
        input.put(2, 99)
        val latest = preview.frames.tryReceive().getOrThrow()
        assertEquals(30, latest.fps)
        assertEquals(90, latest.data[0].toInt())
        assertEquals(0, drawing.data[0].toInt())
        assertEquals(2, input.position())
        assertTrue(preview.frames.tryReceive().isFailure)
        preview.recycle(drawing)
        preview.recycle(latest)
        assertTrue(preview.offer(ByteBuffer.allocate(12), 2, 4, 3100))
        assertNull(preview.frames.tryReceive().getOrThrow().fps)
    }

    @Test fun recorderGetsEveryFrameEvenWhenPreviewNeverDraws() {
        val preview = PreviewFrames()
        val recording = FrameQueue(720, 1280)
        val input = ByteBuffer.allocateDirect(720 * 1280 * 3 / 2)
        repeat(31) { i ->
            input.put(0, i.toByte())
            val now = i * 1_000_000_000L / 30
            assertTrue(recording.offer(input, 720, 1280, now))
            assertTrue(preview.offer(input, 720, 1280, now / 1_000_000))
            val clip = recording.frames.tryReceive().getOrThrow()
            assertEquals(i, clip.data[0].toInt())
            assertEquals(now, clip.atNanos)
            recording.recycle(clip)
        }
        val last = preview.frames.tryReceive().getOrThrow()
        assertEquals(30, last.data[0].toInt())
        assertEquals(30, last.fps)
        assertTrue(preview.frames.tryReceive().isFailure)
        recording.finish()
    }
}
