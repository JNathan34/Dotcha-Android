package uk.plexpoint.dotcha

import android.content.ContentValues
import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaRecorder
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.webrtc.EglBase
import org.webrtc.GlRectDrawer
import org.webrtc.JavaI420Buffer
import org.webrtc.VideoFrame
import org.webrtc.VideoFrameDrawer
import java.io.Closeable
import java.nio.ByteBuffer
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors

internal enum class ClipPhase { Idle, Starting, Recording, Saving }

internal data class ClipFrame(val data: ByteBuffer, val width: Int, val height: Int, val atNanos: Long) {
    fun plane(offset: Int, length: Int): ByteBuffer = data.duplicate().apply {
        position(offset)
        limit(offset + length)
    }.slice()
}

/** DAT can reuse the source as soon as its collector returns. Bound both the
 * number of copies and the time spent in that collector, even on a slow encoder. */
internal class FrameQueue(val width: Int, val height: Int) {
    private val bytes = width * height * 3 / 2
    private val pool = ArrayBlockingQueue<ByteBuffer>(4)
    val frames = Channel<ClipFrame>(3)
    @Volatile var stopping = false
        private set
    init {
        require(width in 2..1920 && height in 2..1920 && width % 2 == 0 && height % 2 == 0)
        repeat(4) { pool.add(ByteBuffer.allocateDirect(bytes)) }
    }

    fun offer(source: ByteBuffer, w: Int, h: Int, now: Long = System.nanoTime()): Boolean {
        if (stopping || w != width || h != height || source.remaining() < bytes) return false
        val copy = pool.poll() ?: return false
        copy.clear()
        copy.put(source.duplicate().apply { limit(position() + bytes) })
        copy.flip()
        val frame = ClipFrame(copy, width, height, now)
        if (frames.trySend(frame).isSuccess) return true
        recycle(frame)
        return false
    }
    fun recycle(frame: ClipFrame) { pool.offer(frame.data) }
    fun finish() {
        stopping = true
        frames.close()
    }
}

internal interface ClipSink : Closeable {
    fun start(queue: FrameQueue, options: Options)
    fun draw(frame: ClipFrame)
    fun publish(): Uri
}

/** The camera supplies I420 directly to an EGL input surface. Preview scaling,
 * Compose rendering, other apps and the phone screen are never part of the MP4. */
private class AndroidClip(private val app: Context) : ClipSink {
    private var pending: Uri? = null
    private var output: ParcelFileDescriptor? = null
    private var recorder: MediaRecorder? = null
    private var input: Surface? = null
    private var egl: EglBase? = null
    private var drawer: GlRectDrawer? = null
    private var frames: VideoFrameDrawer? = null
    private var first = 0L
    private var last = 0L
    private var sound = false
    @Volatile private var failed = false

    override fun start(queue: FrameQueue, options: Options) {
        VoicePeer.initialize(app)
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "Dotcha_" + System.currentTimeMillis() + ".mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Dotcha")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = requireNotNull(app.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values))
        pending = uri
        val fd = requireNotNull(app.contentResolver.openFileDescriptor(uri, "rw"))
        output = fd
        val writer = MediaRecorder(app)
        recorder = writer
        sound = options.sound
        if (sound) writer.setAudioSource(MediaRecorder.AudioSource.MIC)
        writer.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        writer.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        writer.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        writer.setVideoSize(queue.width, queue.height)
        writer.setVideoFrameRate(options.frameRate)
        writer.setVideoEncodingBitRate(options.videoSize.bitrate)
        if (sound) {
            writer.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            writer.setAudioChannels(1)
            writer.setAudioSamplingRate(48000)
            writer.setAudioEncodingBitRate(128000)
        }
        writer.setOutputFile(fd.fileDescriptor)
        writer.setOnErrorListener { _, _, _ -> failed = true; queue.finish() }
        writer.setOnInfoListener { _, code, _ ->
            if (code == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED ||
                code == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) queue.finish()
        }
        writer.prepare()
        val surface = writer.surface
        input = surface
        val target = EglBase.create(null, EglBase.CONFIG_RECORDABLE)
        egl = target
        target.createSurface(surface)
        target.makeCurrent()
        drawer = GlRectDrawer()
        frames = VideoFrameDrawer()
        check(!queue.stopping)
        writer.start()
        first = System.nanoTime()
    }

    override fun draw(frame: ClipFrame) {
        check(!failed)
        val w = frame.width
        val h = frame.height
        val pixels = w * h
        val buffer = JavaI420Buffer.wrap(w, h, frame.plane(0, pixels), w,
            frame.plane(pixels, pixels / 4), w / 2, frame.plane(pixels + pixels / 4, pixels / 4), w / 2, null)
        val pts = maxOf(first, last + 1_000_000L, frame.atNanos)
        val video = VideoFrame(buffer, 0, pts)
        try {
            requireNotNull(frames).drawFrame(video, requireNotNull(drawer))
            requireNotNull(egl).swapBuffers(pts)
            last = pts
        } finally { video.release() }
    }

    override fun publish(): Uri {
        val writer = requireNotNull(recorder)
        writer.stop()
        check(!failed)
        val uri = requireNotNull(pending)
        val fd = requireNotNull(output)
        val probe = MediaExtractor()
        try {
            probe.setDataSource(fd.fileDescriptor)
            val tracks = (0 until probe.trackCount).map { probe.getTrackFormat(it) }
            val video = tracks.indexOfFirst { it.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_VIDEO_AVC }
            check(video >= 0)
            if (sound) check(tracks.any { it.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC })
            probe.selectTrack(video)
            check(probe.sampleSize > 0 && probe.advance())
        } finally { probe.release() }
        val ready = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
        check(app.contentResolver.update(uri, ready, null, null) == 1)
        pending = null
        return uri
    }

    override fun close() {
        runCatching { frames?.release() }
        runCatching { drawer?.release() }
        runCatching { egl?.release() }
        runCatching { recorder?.release() }
        runCatching { input?.release() }
        runCatching { output?.close() }
        pending?.let { runCatching { app.contentResolver.delete(it, null, null) } }
        pending = null
    }
}

/** One worker owns EGL and MediaRecorder for the lifetime of a clip. Stop detaches
 * the camera producer synchronously, then finalizes the container off the UI thread. */
internal class ClipRecorder(
    private val scope: CoroutineScope,
    private val create: () -> ClipSink,
    private val completed: (Uri?) -> Unit
) {
    constructor(app: Context, scope: CoroutineScope, completed: (Uri?) -> Unit) :
        this(scope, { AndroidClip(app) }, completed)

    var phase by mutableStateOf(ClipPhase.Idle)
        private set
    var since by mutableLongStateOf(0L)
        private set
    val busy get() = phase != ClipPhase.Idle
    @Volatile private var queue: FrameQueue? = null

    fun start(width: Int, height: Int, options: Options) {
        if (busy) return
        val source = FrameQueue(width, height)
        queue = source
        phase = ClipPhase.Starting
        scope.launch {
            var saved: Uri? = null
            try {
                Executors.newSingleThreadExecutor { r -> Thread(r, "Dotcha video") }.asCoroutineDispatcher().use { worker ->
                    saved = withContext(worker) {
                        create().use { sink ->
                            var count = 0
                            while (true) {
                                val frame = withTimeoutOrNull(5000) { source.frames.receiveCatching().getOrNull() } ?: break
                                try {
                                    if (count == 0) {
                                        if (source.stopping) break
                                        sink.start(source, options)
                                        withContext(Dispatchers.Main.immediate) {
                                            if (!source.stopping) {
                                                since = nowMs()
                                                phase = ClipPhase.Recording
                                            }
                                        }
                                    }
                                    sink.draw(frame)
                                    count++
                                } finally { source.recycle(frame) }
                            }
                            source.finish()
                            if (count >= 2) sink.publish() else null
                        }
                    }
                }
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) { /* Unpublished files are rolled back in close(). */ }
            catch (_: LinkageError) { /* Unsupported native decoder. */ }
            finally {
                source.finish()
                queue = null
                since = 0L
                phase = ClipPhase.Idle
                completed(saved)
            }
        }
    }

    fun offer(buffer: ByteBuffer, width: Int, height: Int) {
        queue?.offer(buffer, width, height)
    }
    fun stop() {
        val current = queue ?: return
        phase = ClipPhase.Saving
        current.finish()
    }
}
