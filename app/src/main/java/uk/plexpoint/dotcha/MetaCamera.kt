package uk.plexpoint.dotcha

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.meta.wearable.dat.camera.Camera
import com.meta.wearable.dat.camera.addCamera
import com.meta.wearable.dat.camera.photo.Photo
import com.meta.wearable.dat.camera.photo.types.PhotoQuality
import com.meta.wearable.dat.camera.photo.types.PhotoResolution
import com.meta.wearable.dat.camera.photo.types.PhotoState
import com.meta.wearable.dat.camera.removeCamera
import com.meta.wearable.dat.camera.types.PhotoData
import com.meta.wearable.dat.camera.types.StreamConfiguration
import com.meta.wearable.dat.camera.types.StreamError
import com.meta.wearable.dat.camera.types.StreamState
import com.meta.wearable.dat.camera.types.VideoQuality
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.SpecificDeviceSelector
import com.meta.wearable.dat.core.session.DeviceSession
import com.meta.wearable.dat.core.session.DeviceSessionState
import com.meta.wearable.dat.inputs.Inputs
import com.meta.wearable.dat.inputs.addInputs
import com.meta.wearable.dat.inputs.removeInputs
import com.meta.wearable.dat.inputs.types.CapturePressType
import com.meta.wearable.dat.inputs.types.InputEvent
import com.meta.wearable.dat.inputs.types.InputSource
import com.meta.wearable.dat.inputs.types.InputsConfiguration
import com.meta.wearable.dat.inputs.types.InputsState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer

/**
 * A single selected device owns both optional inputs and camera. Stopping a warm preview
 * detaches only the camera if the user opted into the shutter. Only the standalone
 * viewfinder can feed raw video to the on-device recorder.
 */
class MetaCamera(
    private val app: Context, private val parent: CoroutineScope, private val glasses: MetaGlasses,
    private val onPress: () -> Boolean, private val onFailure: (String) -> Unit,
    private val onVideo: (ByteBuffer, Int, Int) -> Unit = { _, _, _ -> },
    private val onPause: () -> Unit = {}
) {
    var phase by mutableStateOf(CameraPhase.Idle)
        private set
    var mode by mutableStateOf(CaptureMode.Preview)
        private set
    var frame by mutableStateOf<Bitmap?>(null)
        private set
    var frameSize by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    var receivedFps by mutableStateOf<Int?>(null)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var shutter by mutableStateOf(Shutter.Off)
        private set
    var until by mutableStateOf<Long?>(null)
        private set
    var prepared by mutableStateOf(false)
        private set
    var firstFrameAt: Long? = null
        private set
    var readyTime by mutableStateOf<Long?>(null)
        private set
    val held get() = until?.let { nowMs() < it } == true && phase == CameraPhase.Ready
    private var session: DeviceSession? = null
    private var closing: DeviceSession? = null
    private var owner: String? = null
    private var sessionScope: CoroutineScope? = null
    private var cameraScope: CoroutineScope? = null
    private var inputScope: CoroutineScope? = null
    private var inputs: Inputs? = null
    @Volatile private var camera: Camera? = null
    private var activePhoto: Photo? = null
    private var first: CompletableDeferred<Unit>? = null
    private var waiting: CompletableDeferred<ByteArray>? = null
    private var holdJob: Job? = null
    private var buttonJob: Job? = null
    private val gate = ShutterGate()
    private var generation = 0L
    private val lifecycle = Mutex()

    private fun child() = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))
    private fun valid(id: String) = glasses.registered && glasses.info.available &&
        glasses.info.id == id && glasses.hasBluetooth
    fun matchesSelection(): Boolean = owner?.let(::valid) ?: (glasses.registered &&
        glasses.info.available && glasses.hasBluetooth)

    private suspend fun ensureSession(id: String): DeviceSession {
        if (!valid(id)) throw Failure("Put on the glasses and check Bluetooth and Wi-Fi.")
        if (owner != null && owner != id) throw Failure("The glasses linked to the remote changed.")
        val previous = closing
        if (previous != null) {
            val done = withTimeoutOrNull(4500) { previous.state.first { it == DeviceSessionState.STOPPED } }
            if (done == null) throw Failure("The previous camera session is still closing. Try again shortly.")
            closing = null
        }
        if (!valid(id)) throw Failure("Glasses disconnected. Reconnect to continue.")
        val selected = glasses.device?.takeIf { it.identifier == id } ?: throw Failure("Waiting for glasses")
        val active = session ?: run {
            val created = Wearables.createSession(SpecificDeviceSelector(selected)).requireData(app)
            val scope = child()
            sessionScope = scope
            session = created
            owner = id
            scope.launch {
                created.errors.collect { error -> if (session === created) fail(error.getLocalizedDescription(app)) }
            }
            scope.launch {
                created.state.collect { state ->
                    if (session !== created) return@collect
                    when (state) {
                        DeviceSessionState.STOPPED -> fail(tr("Glasses disconnected. Reconnect to continue."))
                        DeviceSessionState.PAUSED -> {
                            onPause()
                            if (shutter != Shutter.Off) shutter = Shutter.Paused
                            receivedFps = null
                            if (camera != null) phase = CameraPhase.Paused
                            waiting?.completeExceptionally(Failure("Connection paused. Put on the glasses and reconnect."))
                        }
                        DeviceSessionState.STARTED -> {
                            if (inputs?.state?.value == InputsState.ACTIVE) shutter = Shutter.Ready
                            if (phase == CameraPhase.Paused && mode == CaptureMode.Full &&
                                activePhoto?.state?.value == PhotoState.STARTED) phase = CameraPhase.Ready
                        }
                        else -> Unit
                    }
                }
            }
            created.start()
            created
        }
        val state = active.state.first {
            it == DeviceSessionState.STARTED || it == DeviceSessionState.STOPPED || it == DeviceSessionState.PAUSED
        }
        if (state != DeviceSessionState.STARTED || active !== session || !valid(id))
            throw Failure("Connection paused. Put on the glasses and reconnect.")
        return active
    }

    private fun fail(message: String) {
        if (session == null && camera == null) return
        releaseAll()
        onFailure(message)
    }

    private fun disarmTimer() {
        holdJob?.cancel()
        holdJob = null
        until = null
    }

    fun hold(firstShot: Boolean) {
        disarmTimer()
        if (phase != CameraPhase.Ready || mode != CaptureMode.Preview) return
        prepared = firstShot
        val deadline = nowMs() + 60000L
        until = deadline
        holdJob = parent.launch {
            delay(60000L)
            if (until == deadline) releasePreview()
        }
    }

    suspend fun open(requested: CaptureMode, display: Boolean, id: String, prewarm: Boolean = false,
                     options: Options = Options()) {
        val token = generation
        val started = nowMs()
        val result = withTimeoutOrNull(23000) {
            lifecycle.withLock {
                if (generation != token) throw CancellationException()
                if (camera != null && phase == CameraPhase.Ready && mode == requested &&
                    owner == id && valid(id) && (display || held)) {
                    disarmTimer()
                    prepared = false
                    return@withLock
                }
                if (camera != null) detachCamera()
                mode = requested
                prepared = prewarm
                phase = CameraPhase.Starting
                readyTime = null
                firstFrameAt = null
                val live = ensureSession(id)
                if (generation != token) throw CancellationException()
                val quality = when (options.videoSize) {
                    VideoSize.Low -> VideoQuality.LOW
                    VideoSize.Medium -> VideoQuality.MEDIUM
                    VideoSize.High -> VideoQuality.HIGH
                }
                val config = StreamConfiguration(videoQuality = if (display) quality else VideoQuality.LOW,
                    frameRate = if (display) options.frameRate else 2, compressVideo = false)
                val cam = live.addCamera(config).requireData(app)
                camera = cam
                val scope = child()
                cameraScope = scope
                val ready = CompletableDeferred<Unit>()
                first = ready
                if (requested == CaptureMode.Preview) {
                    phase = CameraPhase.Frames
                    val stream = cam.stream
                    scope.launch {
                        stream.errorStream.collect {
                            if (cam === camera && it != StreamError.STREAM_ERROR) fail(it.getLocalizedDescription(app))
                        }
                    }
                    scope.launch {
                        var began = false
                        stream.state.collect { state ->
                            if (camera !== cam) return@collect
                            when (state) {
                                StreamState.STARTING, StreamState.STARTED, StreamState.STREAMING -> began = true
                                StreamState.PAUSED -> {
                                    onPause()
                                    receivedFps = null
                                    phase = CameraPhase.Paused
                                    if (inputs != null) shutter = Shutter.Paused
                                }
                                StreamState.STOPPING -> Unit
                                StreamState.CLOSED, StreamState.STOPPED -> if (began) fail(tr("Preview stopped. Reconnect the camera."))
                            }
                        }
                    }
                    fun running() = camera === cam && live.state.value == DeviceSessionState.STARTED &&
                        stream.state.value != StreamState.PAUSED

                    fun show(bitmap: Bitmap?, fps: Int?) {
                        if (!running()) return
                        if (bitmap != null) {
                            if (frameSize?.first != bitmap.width || frameSize?.second != bitmap.height)
                                frameSize = bitmap.width to bitmap.height
                            receivedFps = fps
                            frame = bitmap
                        }
                        if (!ready.isCompleted) {
                            firstFrameAt = nowMs()
                            ready.complete(Unit)
                        }
                        if (phase == CameraPhase.Paused) {
                            phase = CameraPhase.Ready
                            if (inputs?.state?.value == InputsState.ACTIVE) shutter = Shutter.Ready
                        }
                    }

                    val preview = if (display) PreviewFrames() else null
                    if (preview != null) scope.launch(Dispatchers.Default) {
                        val buffers = Imaging.PreviewBuffers()
                        for (sample in preview.frames) {
                            val fps = sample.fps
                            val bitmap = try {
                                Imaging.fullPreview(sample.data, sample.width, sample.height, buffers)
                            } finally { preview.recycle(sample) }
                            withContext(Dispatchers.Main.immediate) { show(bitmap, fps) }
                        }
                    }
                    scope.launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                        stream.videoStream.collect { video ->
                            if (!running() || video.isCodecConfig || video.isCompressed) return@collect
                            if (preview != null) {
                                // Recording gets first access to every incoming frame. Rendering
                                // and UI work may skip a stale preview but never stall this stream.
                                val arrived = nowMs()
                                onVideo(video.buffer, video.width, video.height)
                                preview.offer(video.buffer, video.width, video.height, arrived)
                            } else {
                                // No image copies, FPS sampling or recording for hands-free standby.
                                withContext(Dispatchers.Main.immediate) { show(null, null) }
                            }
                        }
                    }
                    stream.start().requireData(app)
                } else {
                    val photo = cam.photo
                    activePhoto = photo
                    scope.launch {
                        photo.errors.collect { if (camera === cam) fail(it.getLocalizedDescription(app)) }
                    }
                    scope.launch {
                        photo.photoStream.collect { if (camera === cam) waiting?.complete(it.imageData) }
                    }
                    scope.launch {
                        photo.transferProgressStream.collect {
                            if (camera === cam) progress = it.fraction.toFloat().coerceIn(0f, 1f)
                        }
                    }
                    scope.launch {
                        photo.state.collect { state ->
                            if (camera !== cam) return@collect
                            if (state == PhotoState.STARTED) ready.complete(Unit)
                            if (state == PhotoState.STOPPED && ready.isCompleted && waiting?.isCompleted != true)
                                fail(tr("Photo session ended."))
                        }
                    }
                }
                ready.await()
                if (generation != token || cam !== camera || !valid(id)) throw Failure("Glasses changed. Sending stopped.")
                readyTime = nowMs() - started
                phase = CameraPhase.Ready
                if (prewarm) hold(true)
            }
            true
        }
        if (result == null) throw Failure("Connection timed out. Reconnect the camera.")
    }

    suspend fun capture(id: String, resolution: PhotoResolution = PhotoResolution.FULL,
                        reference: Bitmap? = frame): Shot {
        val cam = camera
        if (phase != CameraPhase.Ready || cam == null || !valid(id) || id != owner ||
            session?.state?.value != DeviceSessionState.STARTED) throw Failure("Reconnect the camera.")
        disarmTimer()
        prepared = false
        val started = nowMs()
        progress = 0f
        phase = CameraPhase.Capture
        try {
            val image = withTimeoutOrNull(22000L) {
                if (mode == CaptureMode.Full) {
                    val data = CompletableDeferred<ByteArray>()
                    waiting = data
                    checkNotNull(activePhoto).capturePhoto(resolution = resolution, quality = PhotoQuality.HIGH)
                    val bytes = data.await()
                    withContext(Dispatchers.Default) { Imaging.fromBytes(bytes, started, reference) }
                } else {
                    if (cam.stream.state.value != StreamState.STREAMING)
                        cam.stream.state.first { it == StreamState.STREAMING }
                    val result = cam.stream.capturePhoto().requireData(app)
                    withContext(Dispatchers.Default) {
                        when (result) {
                            is PhotoData.Bitmap -> Imaging.fromBitmap(result.bitmap, started, reference = reference)
                            is PhotoData.HEIC -> {
                                val source = result.data.duplicate().apply { rewind() }
                                val bytes = ByteArray(source.remaining())
                                source.get(bytes)
                                Imaging.fromBytes(bytes, started, reference)
                            }
                        }
                    }
                }
            } ?: throw Failure("No photo received. Reconnect the camera.")
            currentCoroutineContext().ensureActive()
            if (camera !== cam || !valid(id) || phase != CameraPhase.Capture) throw Failure("Glasses changed. Sending stopped.")
            return image
        } finally {
            if (cam === camera) {
                waiting = null
                if (phase == CameraPhase.Capture) phase = CameraPhase.Ready
            }
        }
    }

    fun enableButton(id: String) {
        if (inputs != null || buttonJob?.isActive == true) return
        shutter = Shutter.Connecting
        buttonJob = parent.launch {
            try {
                val added = withTimeoutOrNull(15000L) {
                    lifecycle.withLock {
                        val live = ensureSession(id)
                        currentCoroutineContext().ensureActive()
                        val config = InputsConfiguration(sources = setOf(InputSource.CAPTURE_BUTTON), consumeBack = false)
                        val input = live.addInputs(config).requireData(app)
                        inputs = input
                        val scope = child()
                        inputScope = scope
                        scope.launch {
                            input.state.collect { state ->
                                if (input !== inputs) return@collect
                                if (state == InputsState.ACTIVE && live.state.value == DeviceSessionState.STARTED)
                                    shutter = Shutter.Ready
                                else if (shutter == Shutter.Ready) shutter = Shutter.Unavailable
                            }
                        }
                        scope.launch {
                            input.errors.collect { error ->
                                if (error != null && input === inputs) shutter = Shutter.Unavailable
                            }
                        }
                        scope.launch {
                            input.events.collect { event ->
                                if (event !is InputEvent.Capture || event.source != InputSource.CAPTURE_BUTTON ||
                                    inputs !== input) return@collect
                                if (gate.accept(
                                        event.timestampMs, event.pressType == CapturePressType.SHORT_PRESS,
                                        shutter == Shutter.Ready && input.state.value == InputsState.ACTIVE &&
                                            live.state.value == DeviceSessionState.STARTED && valid(id),
                                        phase !in listOf(CameraPhase.Capture, CameraPhase.Paused)
                                    )) onPress()
                            }
                        }
                    }
                    true
                }
                if (added == null) shutter = Shutter.Unavailable
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) { shutter = Shutter.Unavailable }
            if (shutter == Shutter.Unavailable && camera == null && inputs == null) closeSession()
        }
    }

    fun disableButton() {
        buttonJob?.cancel()
        buttonJob = null
        inputScope?.cancel()
        inputScope = null
        val attached = inputs != null
        inputs = null
        gate.clear()
        shutter = Shutter.Off
        if (attached) runCatching { session?.removeInputs() }
        if (camera == null && phase == CameraPhase.Idle) closeSession()
    }

    private fun detachCamera() {
        disarmTimer()
        prepared = false
        frame = null
        frameSize = null
        receivedFps = null
        first?.completeExceptionally(Failure("Preview stopped. Reconnect the camera."))
        waiting?.completeExceptionally(Failure("Capture canceled."))
        first = null
        waiting = null
        cameraScope?.cancel()
        cameraScope = null
        val attached = camera
        camera = null
        // The SDK's photo getter starts capture mode, even on a preview-only camera.
        activePhoto?.let { runCatching { it.stop() } }
        activePhoto = null
        if (attached != null) {
            runCatching { session?.removeCamera()?.onFailure { _, _ -> attached.stop() } }
        }
        progress = 0f
        phase = CameraPhase.Idle
    }

    private fun closeSession() {
        sessionScope?.cancel()
        sessionScope = null
        owner = null
        session?.let {
            session = null
            if (it.state.value !in listOf(DeviceSessionState.STOPPED, DeviceSessionState.IDLE)) {
                closing = it
                if (it.state.value != DeviceSessionState.STOPPING) runCatching { it.stop() }
            }
        }
    }

    fun releasePreview() {
        generation++
        detachCamera()
        if (inputs == null && buttonJob?.isActive != true) closeSession()
    }

    fun releaseAll() {
        generation++
        detachCamera()
        disableButton()
        closeSession()
    }

    suspend fun awaitClose() {
        val previous = closing ?: return
        withTimeoutOrNull(4000) { previous.state.first { it == DeviceSessionState.STOPPED } }
    }
}
