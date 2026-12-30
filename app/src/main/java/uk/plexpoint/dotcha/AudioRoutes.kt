package uk.plexpoint.dotcha

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.SoundPool
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

enum class Cue(val resource: Int, val title: String, val pattern: String, val durationMs: Long) {
    Connecting(R.raw.call_ring, "Connecting", "Two rings every 2.8 seconds", 400),
    Connected(R.raw.call_connected, "Call connected", "Two rising tones", 230),
    Ended(R.raw.call_ended, "Call ended", "Two falling tones, also when you cancel", 204),
    Remote(R.raw.remoteready, "Remote standby", "Long then short", 590),
    Ready(R.raw.handsfreeready, "Hands-free ready", "Three short tones", 335),
    Confirm(R.raw.confirmphoto, "Awaiting photo confirmation", "Rising then falling", 490),
    Capture(R.raw.capture, "Capture requested", "Once", 85),
    Sent(R.raw.sent, "Message accepted", "Twice", 190),
    Stop(R.raw.stopped, "Hands-free stopped", "Long low tone", 270);

    fun gain(options: Options) = if (this == Remote && options.quiet) .12f else options.gain
}

/**
 * SoundPool decodes ahead of the gesture. Media and communication use different
 * Android routes and volume streams, so each has its own application-lifetime pool.
 * Readiness is passive: a load callback must never play an obsolete cue.
 */
internal class CuePool(app: Context, attributes: AudioAttributes) {
    private val pool = SoundPool.Builder().setAudioAttributes(attributes).setMaxStreams(1).build()
    private val loaded = mutableSetOf<Int>()
    private val samples: Map<Cue, Int>
    private var stream = 0

    init {
        pool.setOnLoadCompleteListener { _, id, status -> if (status == 0) loaded.add(id) }
        samples = Cue.entries.associateWith { pool.load(app, it.resource, 1) }
    }

    fun play(cue: Cue, gain: Float): Boolean {
        val id = samples.getValue(cue)
        if (id !in loaded) return false
        stop()
        stream = pool.play(id, gain, gain, 1, 0, 1f)
        return stream != 0
    }

    fun pause() {
        if (stream != 0) runCatching { pool.pause(stream) }
    }

    fun resume() {
        if (stream != 0) runCatching { pool.resume(stream) }
    }

    fun stop() {
        if (stream != 0) runCatching { pool.stop(stream) }
        stream = 0
    }
}

fun namesMatch(a: String, b: String): Boolean {
    fun key(text: String) = text.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
    val first = key(a)
    val second = key(b)
    return first.length >= 3 && first == second
}

class AudioRoutes(private val app: Context, private val scope: CoroutineScope, private val interrupted: () -> Unit) {
    private val manager = app.getSystemService(AudioManager::class.java)
    private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val voice = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private var active = false
    private val mediaCues = runCatching { CuePool(app, media) }.getOrNull()
    private val voiceCues = runCatching { CuePool(app, voice) }.getOrNull()
    private var previewJob: Job? = null
    var previewCue by mutableStateOf<Cue?>(null)
        private set
    var previewPaused by mutableStateOf(false)
        private set
    private var previewIndex = 0
    private var nextPreviewAt = 0L
    private var pausedAt = 0L
    private val sounds = CallSounds(scope, ::silence, ::releaseRoute)
    private var cueUntil = 0L
    private var previousMode = AudioManager.MODE_NORMAL
    private var focus: AudioFocusRequest? = null
    var route by mutableStateOf<Route?>(null)
        private set
    var devices by mutableStateOf<List<Route>>(emptyList())
        private set
    val otherAudio get() = !active && nowMs() > cueUntil && manager.isMusicActive
    val systemMuted get() = manager.isMicrophoneMute
    val permitted get() = app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
        android.content.pm.PackageManager.PERMISSION_GRANTED

    private fun route(info: AudioDeviceInfo): Route {
        val bt = info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            info.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        val name = when (info.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> tr("Speaker")
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> tr("Earpiece")
            else -> info.productName?.toString().orEmpty().ifBlank { tr("Bluetooth call audio") }
        }
        // Address is held in memory only. Media and SCO normally expose the same address.
        val address = if (bt) info.address.orEmpty().uppercase(Locale.ROOT).takeUnless {
            it == "00:00:00:00:00:00" || it == "02:00:00:00:00:00"
        }.orEmpty() else ""
        return Route(info.id.toString(), name, bt, address)
    }

    fun binding(device: GlassesInfo, output: Route?, known: String? = null): Binding? {
        if (!device.available || output?.bluetooth != true) return null
        val address = output.address.ifBlank { output.name.lowercase(Locale.ROOT) }
        if (address.isBlank()) return null
        val candidate = Binding(device.id, address)
        return candidate.takeIf {
            if (known != null) known == candidate.key
            else namesMatch(device.name, output.name) || device.id.equals(address, true)
        }
    }

    fun mediaRoute(): Route? = runCatching {
        manager.getAudioDevicesForAttributes(media).map(::route).firstOrNull { it.bluetooth }
    }.getOrNull()

    private fun available() = runCatching { manager.availableCommunicationDevices }.getOrDefault(emptyList())
    fun refresh() {
        devices = available().map(::route)
        route = runCatching { manager.communicationDevice?.let(::route) }.getOrNull()
    }

    suspend fun begin(device: GlassesInfo, required: Binding?, known: String?) {
        if (!permitted) throw Failure("Check microphone access.")
        // Late LOSS callbacks for a released call must not cancel its successor.
        lateinit var request: AudioFocusRequest
        request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(voice).setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener {
                if (focus === request && it < 0) {
                    sounds.cancelPlayback()
                    interrupted()
                    releaseRoute()
                }
            }.build()
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            sounds.reset()
            throw Failure("Another app started using audio.")
        }
        focus = request
        active = true
        val mediaOutput = mediaRoute()
        previousMode = manager.mode
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        fun candidate() = available().firstOrNull {
            val current = route(it)
            val paired = binding(device, current, known)
            if (required != null) paired == required
            else current.bluetooth && (paired != null || (mediaOutput != null &&
                (current.address.isNotEmpty() && current.address == mediaOutput.address ||
                    namesMatch(current.name, mediaOutput.name))))
        }
        val output = candidate()
        var selected = output?.takeIf { manager.setCommunicationDevice(it) }?.id
        if (output == null && required == null) available().firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            ?.let { manager.setCommunicationDevice(it) }
        refresh()
        if (required != null || output != null) {
            val connected = withTimeoutOrNull(6500) {
                while (true) {
                    refresh()
                    if (route?.bluetooth == true && (required == null || binding(device, route, known) == required)) break
                    // SCO often disappears briefly after a quick redial. Request
                    // the matching device when Android actually offers it again.
                    if (required != null) {
                        val next = candidate()
                        if (next == null) selected = null
                        else if (next.id != selected && manager.setCommunicationDevice(next)) selected = next.id
                    }
                    delay(80)
                }
                true
            }
            if (connected == null && required != null) throw Failure("Audio didn’t switch to the glasses.")
        }
    }

    fun select(id: String): Boolean {
        val info = available().firstOrNull { it.id.toString() == id } ?: return false
        return runCatching { manager.setCommunicationDevice(info) }.getOrDefault(false)
    }

    /** Start immediately on the existing media route. Once SCO is active only
     * play on the selected call route. Never fall back to the phone for a
     * glasses gesture, including during the end-of-call profile switch. */
    fun startSounds(device: GlassesInfo, required: Binding?, options: Options) {
        sounds.start(if (!options.callSounds) null else { cue ->
            runCatching {
                val useVoice = active
                if (required != null) {
                    val output = if (useVoice) manager.communicationDevice?.let(::route) else mediaRoute()
                    if (binding(device, output, required.key) != required) return@runCatching false
                }
                play(cue, options, useVoice)
            }.getOrDefault(false)
        })
    }

    fun connected() = sounds.connected()
    fun reconnecting() = sounds.connecting()
    fun end() = sounds.end()

    private fun play(cue: Cue, options: Options, useVoice: Boolean): Boolean {
        val pool = (if (useVoice) voiceCues else mediaCues) ?: return false
        if (runCatching { pool.play(cue, cue.gain(options)) }.getOrDefault(false)) {
            if (useVoice) mediaCues?.stop() else voiceCues?.stop()
            if (!useVoice) cueUntil = nowMs() + cue.durationMs + 350L
            return true
        }
        return false
    }

    fun cue(cue: Cue, options: Options) {
        if (cue == Cue.Remote) {
            if (active || previewCue != null || !sounds.canPlayStandby || mediaRoute() == null) return
        } else if (!active || route?.bluetooth != true) return
        stopPreview()
        play(cue, options, active)
    }

    fun preview(cue: Cue, options: Options) {
        val now = nowMs()
        if (previewCue != cue) {
            silence()
            previewCue = cue
            previewIndex = 0
            nextPreviewAt = now
        } else if (!previewPaused) {
            previewJob?.cancel()
            mediaCues?.pause()
            voiceCues?.pause()
            pausedAt = now
            previewPaused = true
            return
        } else {
            // Preserve the remainder of both a sample and any silent gap.
            nextPreviewAt += now - pausedAt
            if (cueUntil > pausedAt) cueUntil += now - pausedAt
            mediaCues?.resume()
            voiceCues?.resume()
            previewPaused = false
        }
        previewJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val count = if (cue == Cue.Connecting) 6 else 1
            while (previewIndex < count) {
                delay(nextPreviewAt - nowMs())
                val until = nowMs() + 300L
                while (!play(cue, options, active)) {
                    if (nowMs() >= until) {
                        stopPreview()
                        return@launch
                    }
                    delay(40L)
                }
                val start = nowMs()
                if (previewIndex == 0 || start - nextPreviewAt > 120L) nextPreviewAt = start
                previewIndex++
                nextPreviewAt = if (previewIndex == count) start + cue.durationMs
                    else nextPreviewAt + CallSounds.ringStep(previewIndex - 1)
            }
            delay(nextPreviewAt - nowMs())
            // Let SoundPool finish the tail naturally, including Bluetooth
            // output latency. A new preview always stops its predecessor.
            previewCue = null
        }
    }

    fun stopPreview() {
        if (previewCue != null) silence()
    }

    fun silence() {
        previewCue = null
        previewPaused = false
        previewJob?.cancel()
        previewJob = null
        mediaCues?.stop()
        voiceCues?.stop()
    }

    private fun releaseRoute() {
        if (!active) return
        active = false
        runCatching { manager.clearCommunicationDevice() }
        runCatching { manager.mode = if (previousMode == AudioManager.MODE_IN_COMMUNICATION) AudioManager.MODE_NORMAL else previousMode }
        val previous = focus
        focus = null
        if (previous != null) runCatching { manager.abandonAudioFocusRequest(previous) }
        route = null
        devices = emptyList()
    }
}
