package uk.plexpoint.dotcha

import kotlinx.coroutines.channels.Channel
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import kotlin.math.roundToInt

/** Count incoming intervals, not screen redraws or the requested encoder rate. */
internal class StreamRate {
    private var start = -1L
    private var previous = -1L
    private var intervals = 0
    private var measured: Int? = null

    fun frame(time: Long): Int? {
        if (start < 0L || time < previous || time - previous > 1000L) {
            start = time
            intervals = 0
            measured = null
        } else {
            intervals++
            val elapsed = time - start
            if (elapsed >= 1000L) {
                measured = (intervals * 1000.0 / elapsed).roundToInt()
                intervals = 0
                start = time
            }
        }
        previous = time
        return measured
    }
}

internal class PreviewFrame(var data: ByteArray = ByteArray(0)) {
    var width = 0
    var height = 0
    var fps: Int? = null
}

/**
 * DAT owns the incoming buffer until the collector returns. The renderer can
 * be one frame behind, but must never block the recorder or retain DAT memory.
 * One frame is being drawn, one is waiting and one can be filled by the SDK.
 */
internal class PreviewFrames {
    private val available = ArrayBlockingQueue<PreviewFrame>(3).apply {
        repeat(3) { add(PreviewFrame()) }
    }
    val frames = Channel<PreviewFrame>(Channel.CONFLATED, onUndeliveredElement = ::recycle)
    private var rate = StreamRate()
    private var lastWidth = 0
    private var lastHeight = 0

    fun offer(source: ByteBuffer, width: Int, height: Int, time: Long): Boolean {
        if (width !in 2..1920 || height !in 2..1920 || width % 2 != 0 || height % 2 != 0) return false
        val bytes = width * height * 3 / 2
        if (source.remaining() < bytes) return false
        if (lastWidth != width || lastHeight != height) {
            rate = StreamRate()
            lastWidth = width
            lastHeight = height
        }
        val fps = rate.frame(time)
        val frame = available.poll() ?: return false
        if (frame.data.size < bytes) frame.data = ByteArray(bytes)
        source.duplicate().get(frame.data, 0, bytes)
        frame.width = width
        frame.height = height
        frame.fps = fps
        if (frames.trySend(frame).isSuccess) return true
        recycle(frame)
        return false
    }

    fun recycle(frame: PreviewFrame) { available.offer(frame) }
}
