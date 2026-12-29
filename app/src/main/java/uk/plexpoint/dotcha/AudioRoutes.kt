package uk.plexpoint.dotcha

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

enum class Cue(val resource: Int, val title: String, val pattern: String) {
    Remote(R.raw.remoteready, "Remote standby", "Long then short"),
    Ready(R.raw.handsfreeready, "Hands-free ready", "Three short tones"),
    Confirm(R.raw.confirmphoto, "Awaiting photo confirmation", "Rising then falling"),
    Capture(R.raw.capture, "Capture requested", "Once"),
    Sent(R.raw.sent, "Message accepted", "Twice"),
    Stop(R.raw.stopped, "Hands-free stopped", "Long low tone")
}

fun namesMatch(a: String, b: String): Boolean {
    fun key(text: String) = text.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
    val first = key(a)
    val second = key(b)
    return first.length >= 3 && first == second
}

class AudioRoutes(private val app: Context, private val interrupted: () -> Unit) {
    private val manager = app.getSystemService(AudioManager::class.java)
    private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val voice = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private var active = false
    private var player: MediaPlayer? = null
    private var cueUntil = 0L
    private var previousMode = AudioManager.MODE_NORMAL
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(voice).setAcceptsDelayedFocusGain(false)
        .setOnAudioFocusChangeListener { if (active && it < 0) interrupted() }.build()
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
        if (manager.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            throw Failure("Another app started using audio.")
        active = true
        silence()
        previousMode = manager.mode
        manager.mode = AudioManager.MODE_IN_COMMUNICATION
        val mediaOutput = mediaRoute()
        val candidate = available().firstOrNull {
            val current = route(it)
            val paired = binding(device, current, known)
            if (required != null) paired == required
            else current.bluetooth && (paired != null || (mediaOutput != null &&
                (current.address.isNotEmpty() && current.address == mediaOutput.address ||
                    namesMatch(current.name, mediaOutput.name))))
        }
        if (candidate != null) manager.setCommunicationDevice(candidate)
        else if (required == null) available().firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            ?.let { manager.setCommunicationDevice(it) }
        refresh()
        if (required != null || candidate != null) {
            val connected = withTimeoutOrNull(6500) {
                while (true) {
                    refresh()
                    if (route?.bluetooth == true && (required == null || binding(device, route, known) == required)) break
                    delay(100)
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

    fun cue(cue: Cue, options: Options, preview: Boolean = false) {
        if (!preview && (if (cue == Cue.Remote) mediaRoute()?.bluetooth != true else route?.bluetooth != true)) return
        silence()
        val gain = if (cue == Cue.Remote && options.quiet) .12f else options.gain
        val sound = MediaPlayer()
        try {
            sound.setAudioAttributes(if (active) voice else media)
            app.resources.openRawResourceFd(cue.resource).use {
                sound.setDataSource(it.fileDescriptor, it.startOffset, it.length)
            }
            sound.setVolume(gain, gain)
            sound.setOnCompletionListener {
                if (player === it) { player = null; it.release() }
            }
            sound.setOnErrorListener { p, _, _ ->
                if (player === p) { player = null; p.release() }
                true
            }
            sound.prepare()
            cueUntil = nowMs() + sound.duration + 650L
            player = sound
            sound.start()
        } catch (_: Exception) {
            player = null
            sound.release()
        }
    }

    fun silence() {
        val old = player
        player = null
        old?.release()
    }

    fun end() {
        if (!active) return
        active = false
        silence()
        runCatching { manager.clearCommunicationDevice() }
        runCatching { manager.mode = if (previousMode == AudioManager.MODE_IN_COMMUNICATION) AudioManager.MODE_NORMAL else previousMode }
        manager.abandonAudioFocusRequest(request)
        route = null
        devices = emptyList()
    }
}
