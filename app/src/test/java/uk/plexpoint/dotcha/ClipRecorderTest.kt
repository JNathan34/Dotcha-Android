package uk.plexpoint.dotcha

import android.net.Uri
import android.os.Looper
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipRecorderTest {
    @Test fun framePoolKeepsPositionsAndCopiesAllThreePlanesWithoutBlocking() {
        for (size in VideoSize.entries) {
            val w = size.width
            val h = size.height
            val pixels = w * h
            val bytes = pixels * 3 / 2
            val data = ByteBuffer.allocateDirect(bytes + 12)
            data.position(8)
            data.put(8, 82)
            data.put(8 + pixels, 90)
            data.put(8 + pixels + pixels / 4, 240.toByte())
            val queue = FrameQueue(w, h)
            assertFalse(queue.offer(data, w / 2, h))
            assertFalse(queue.offer(data.duplicate().apply { limit(bytes) }, w, h))
            repeat(3) { assertTrue(queue.offer(data, w, h, it.toLong())) }
            data.put(8, 0)
            assertEquals(8, data.position())
            assertEquals(bytes + 12, data.limit())
            assertFalse(queue.offer(data, w, h))
            val a = queue.frames.tryReceive().getOrThrow()
            assertEquals(0L, a.atNanos)
            assertEquals(82, a.plane(0, pixels).get().toInt())
            assertEquals(90, a.plane(pixels, pixels / 4).get().toInt())
            assertEquals(240, a.plane(pixels + pixels / 4, pixels / 4).get().toInt() and 255)
            assertTrue(a.plane(0, pixels).isDirect)
            assertTrue(queue.offer(data, w, h))
            queue.recycle(a)
            queue.finish()
            assertFalse(queue.offer(data, w, h))
            repeat(3) { queue.recycle(queue.frames.tryReceive().getOrThrow()) }
            assertTrue(queue.frames.tryReceive().isClosed)
        }
    }

    private class Sink(private val error: String = "") : ClipSink {
        val events = CopyOnWriteArrayList<String>()
        val threads = mutableSetOf<Thread>()
        val result = Uri.parse("content://media/external/video/media/51")
        fun step(key: String) {
            threads.add(Thread.currentThread())
            events.add(key)
            if (key == error) throw IllegalStateException("Simulated encoder failure")
        }
        override fun start(queue: FrameQueue, options: Options) {
            check(!options.sound && options.frameRate == 30)
            step("start")
        }
        override fun draw(frame: ClipFrame) { step("frame") }
        override fun publish(): Uri { step("publish"); return result }
        override fun close() { step("close") }
    }

    private fun waitFor(condition: () -> Boolean) {
        val limit = System.nanoTime() + 5_000_000_000L
        while (!condition() && System.nanoTime() < limit) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(3)
        }
        assertTrue("Encoder thread did not finish", condition())
    }

    private fun record(total: Int, error: String = ""): List<String> {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val sink = Sink(error)
        val results = mutableListOf<Uri?>()
        val recorder = ClipRecorder(scope, { sink }, { results.add(it) })
        val frame = ByteBuffer.allocate(12)
        try {
            recorder.start(2, 4, Options(sound = false, frameRate = 30))
            recorder.start(2, 4, Options())
            assertEquals(ClipPhase.Starting, recorder.phase)
            repeat(total) { recorder.offer(frame, 2, 4) }
            if (total > 0) waitFor { sink.events.contains("frame") || !recorder.busy }
            if (error.isBlank() && total > 0) assertEquals(ClipPhase.Recording, recorder.phase)
            recorder.stop()
            recorder.stop()
            recorder.offer(frame, 2, 4)
            waitFor { !recorder.busy }
            assertEquals(1, results.size)
            assertEquals(if (total >= 2 && error.isBlank()) sink.result else null, results.single())
            assertEquals(ClipPhase.Idle, recorder.phase)
            assertEquals(0L, recorder.since)
            assertEquals(1, sink.threads.size)
            assertFalse(sink.threads.contains(Thread.currentThread()))
            return sink.events.toList()
        } finally { scope.cancel() }
    }

    @Test fun stoppingDrainsTheQueueAndPublishesOnceOnTheEncoderThread() {
        assertEquals(listOf("start", "frame", "frame", "frame", "publish", "close"), record(3))
    }

    @Test fun cancellingBeforeFramesAndTruncatedClipsNeverPublish() {
        assertEquals(listOf("close"), record(0))
        assertEquals(listOf("start", "frame", "close"), record(1))
    }

    @Test fun failuresReleaseTheRecorderAndReturnToIdle() {
        assertEquals(listOf("start", "close"), record(3, "start"))
        assertEquals(listOf("start", "frame", "close"), record(3, "frame"))
        assertEquals(listOf("start", "frame", "frame", "publish", "close"), record(2, "publish"))
    }
}
