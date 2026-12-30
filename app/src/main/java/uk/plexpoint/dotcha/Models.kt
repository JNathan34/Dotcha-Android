package uk.plexpoint.dotcha

import android.graphics.Bitmap
import android.os.SystemClock
import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.sqrt

fun nowMs() = SystemClock.elapsedRealtime()

data class Dot(val workspace: String, val id: String, val thread: String, val name: String) {
    fun target() = JSONObject().put("workspace", workspace).put("id", id).put("thread", thread)
    fun same(other: Dot?) = other != null && workspace == other.workspace && id == other.id && thread == other.thread
    fun valid() = validId(workspace) && validId(id) && validId(thread)
    companion object {
        fun from(json: JSONObject) = Dot(
            json.getString("workspace"), json.getString("id"), json.getString("thread"),
            json.optString("name", "Dot").replace(Regex("[\\p{Cc}\\p{Cf}]"), "").trim().take(80).ifBlank { "Dot" }
        ).also { if (!it.valid()) throw Failure("Unsupported ChatGPT response format.") }
    }
}

private val identifier = Regex("[a-zA-Z0-9_~-][a-zA-Z0-9_~.\\-]{0,199}")
private val callIdentifier = Regex("rtc_[a-zA-Z0-9_-]{1,150}")
fun validId(text: String) = identifier.matches(text)
fun validCallId(text: String) = callIdentifier.matches(text)
fun validSdp(sdp: String): Boolean {
    if (sdp.length > 131072 || '\u0000' in sdp || sdp.lineSequence().first() != "v=0") return false
    val media = sdp.lineSequence().filter { it.startsWith("m=") }.toList()
    return media.count { it.startsWith("m=audio ") } == 1 &&
        media.all { it.startsWith("m=audio ") || it.startsWith("m=application ") }
}

object LoginPolicy {
    // OpenAI's own “Log in” link starts a fresh browser flow and returns to /.
    // Keep the callback fixed. Never construct an authorization URL or copy a
    // provider URL from a previous attempt, since either can contain state.
    enum class Entry(val url: String, val interactive: Boolean) {
        SignIn("https://chatgpt.com/auth/login_with?callback_path=%2F", true),
        Home("https://chatgpt.com/", true),
        Restore("https://chatgpt.com/", false)
    }

    enum class Stage { Opening, Handoff, Account, Chat }

    // A successful document load on chatgpt.com can just be a redirect page.
    // Only keep the stage in memory, never an OAuth query or fragment.
    fun stage(url: String?): Stage {
        val host = allowedHost(url) ?: return Stage.Opening
        if (host != "chatgpt.com") return Stage.Account
        val path = URI(url).normalize().path.trim('/').lowercase(Locale.ROOT)
        return when {
            path == "auth" || path.startsWith("auth/") || path == "api/auth" ||
                path.startsWith("api/auth/") || path.startsWith("cdn-cgi/") -> Stage.Handoff
            else -> Stage.Chat
        }
    }

    // pushState/replaceState can change the path before onPageFinished arrives.
    // Never use the completion of an old host to mark a new host ready.
    fun completedHost(current: String?, finished: String, progress: Int): String? {
        val host = allowedHost(current) ?: return null
        return host.takeIf { current == finished || (progress == 100 && allowedHost(finished) == host) }
    }

    private val providers = setOf(
        "accounts.google.com", "appleid.apple.com", "account.apple.com", "login.live.com", "login.microsoftonline.com"
    )
    fun allowedHost(url: String?): String? = runCatching {
        val uri = URI(url ?: return null)
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (!uri.scheme.equals("https", true) || uri.port !in setOf(-1, 443) || uri.rawUserInfo != null) return null
        host.takeIf {
            it == "chatgpt.com" || it == "openai.com" || it.endsWith(".openai.com") ||
                it.endsWith(".chatgpt.com") || it in providers
        }
    }.getOrNull()
}

/** Persist only a binding, never a Bluetooth name/address or a call transcript. */
fun fingerprint(vararg fields: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fields.forEach {
        val bytes = it.toByteArray()
        digest.update(bytes.size.toString().toByteArray())
        digest.update(':'.code.toByte())
        digest.update(bytes)
    }
    return digest.digest().joinToString("") { "%02x".format(Locale.ROOT, it) }
}

open class Failure(val reason: String, val kind: String = "", val status: Int = 0) : Exception(reason)
class StopConflict : Failure("Hangup 409 · Will recheck next call", "stopConflict", 409)
class Uncertain : Failure("Receipt unknown. Check the Dot chat before sending again.", "uncertain")

fun webFailure(kind: String, code: Int): Failure = when {
    kind == "stopConflict" && code == 409 -> StopConflict()
    kind == "uncertain" -> Uncertain()
    kind == "login" || code == 401 -> Failure("Sign in to ChatGPT and try again.", "login", code)
    kind == "changed" -> Failure("Account or conversation changed. Reconnect.", "changed", code)
    kind == "expired" -> Failure("Transfer timed out. Unlock and retry.", kind)
    kind == "unknownCall" -> Failure("Call status unknown. Check ChatGPT before retrying.", kind)
    code == 403 -> Failure("Check Dot access in ChatGPT. (403)", kind, code)
    code == 409 -> Failure("Check ChatGPT for an active call. (409)", kind, code)
    code == 429 -> Failure("Rate or usage limit reached. Try later. (429)", kind, code)
    code > 0 -> Failure(tr("ChatGPT rejected the request. (HTTP %@)", code), kind, code)
    kind == "network" -> Failure("Can’t connect to ChatGPT. Check internet access and sign-in.", kind)
    else -> Failure("Unsupported ChatGPT response format.", kind)
}

enum class Page { Home, Login, Choose, Options, Camera, SavedPhoto, Gallery, Call }
enum class Sheet { Settings, Connection, Stats, Recovery, Guide, Calls, Tones, Output, Updates, Picture }
enum class Dialog { Disconnect, HandsFree, AutoHandsFree, Voice, Unregister, ClearHistory, ClearCalls, Register, Permission }
enum class CallPhase(val title: String) {
    Idle("Ready to call"), Starting("Starting call"), Session("Checking ChatGPT connection"),
    Resume("Tap to resume call setup"), Cleanup("Closing previous call"), Audio("Preparing audio"),
    Create("Connecting to Dot"), Attach("Waiting for Dot"), Negotiating("Connecting audio"),
    Live("In call"), Recovering("Reconnecting"), Ending("Ending call")
}
enum class CaptureMode(val title: String) { Preview("Preview"), Full("Photo only") }
enum class VideoSize(val width: Int, val height: Int, val bitrate: Int) {
    Low(360, 640, 3_000_000), Medium(504, 896, 6_000_000), High(720, 1280, 12_000_000);
    val shortLabel get() = "${width}p"
    val label get() = "${width} × ${height}"

    companion object {
        const val DEFAULT_FPS = 30
        val frameRates = listOf(30, 24, 15)
    }
}
enum class StillSize(val title: String) {
    Snapshot("Quick shot"), Medium("Medium"), Large("Large"), Full("Full resolution")
}
enum class CameraPhase(val title: String) {
    Idle("Camera on standby"), Permission("Checking camera access"), Starting("Connecting camera"),
    Frames("Waiting for first frame"), Ready("Ready to shoot"), Capture("Receiving photo"),
    Paused("Connection paused. Put on the glasses and reconnect."), Closing("Closing camera session")
}
enum class Shutter(val title: String) {
    Off("Shutter button off"), Connecting("Connecting glasses button"),
    Ready("Press the top button once to send a photo"), Unavailable("Button unavailable · Ask by voice"),
    Paused("Glasses session paused · Button sending stopped")
}
enum class PhotoPhase(val title: String) {
    Idle(""), Listening("Listening for a command"), Confirm("Take and send a photo?"),
    Capture("Receiving photo"), Review("Ask about the photo"), Prepare("Preparing transfer"),
    Upload("Uploading photo"), Post("Sending question"), Waiting("Checking for new text"), Received("Message accepted"),
    Error("Failed")
}
enum class UploadSize(val title: String, val edge: Int, val quality: Int) {
    Standard("Standard", 1600, 86), Economy("Economy", 1280, 78)
}
enum class Trigger(val title: String) { App("App"), Remote("Remote"), Shortcut("Shortcut") }
data class Shot(
    val preview: Bitmap, val original: ByteArray, val mime: String, val width: Int, val height: Int,
    val elapsed: Long, val simulated: Boolean = false
)
data class Options(
    val remote: Boolean = true, val continuous: Boolean = true, val minutes: Int = 0,
    val quick: Boolean = false, val keep: Boolean = false, val prepare: Boolean = false,
    val button: Boolean = false, val size: UploadSize = UploadSize.Standard,
    val volume: Int = 1, val quiet: Boolean = false, val hints: Boolean = false,
    val mode: CaptureMode = CaptureMode.Preview, val autoConnect: Boolean = true,
    val videoSize: VideoSize = VideoSize.High, val frameRate: Int = VideoSize.DEFAULT_FPS,
    val still: StillSize = StillSize.Full, val sound: Boolean = true,
    val callSounds: Boolean = true
) {
    fun normalized() = copy(
        minutes = if (minutes in listOf(10, 30, 60)) minutes else 0, volume = volume.coerceIn(0, 2),
        keep = quick && keep, prepare = quick && keep && prepare,
        frameRate = if (frameRate in VideoSize.frameRates) frameRate else VideoSize.DEFAULT_FPS,
        still = if (mode == CaptureMode.Full && still == StillSize.Snapshot) StillSize.Full else still
    )
    val gain: Float get() = listOf(.18f, .35f, .65f)[volume]
}

data class Route(val id: String, val name: String, val bluetooth: Boolean, val address: String = "")
data class Binding(val device: String, val audio: String) {
    val key: String get() = fingerprint(device, audio)
    fun scope(dot: Dot): String = fingerprint(dot.workspace, dot.id, dot.thread, device, audio)
}
data class VoiceLevels(val incoming: Double = 0.0, val mic: Double = 0.0)
data class AudioEnergy(val id: String, val energy: Double, val duration: Double) {
    fun rms(last: AudioEnergy?): Double? {
        if (last == null || last.id != id) return null
        val seconds = duration - last.duration
        val delta = energy - last.energy
        return if (seconds > 0 && seconds <= 1 && delta in 0.0..seconds) sqrt(delta / seconds) else null
    }
}
class ActivityLevel {
    var lastVoice: Long = -1000L
        private set
    var voice = 0f
        private set
    var mic = 0f
        private set
    fun observe(level: VoiceLevels, now: Long) {
        if (level.incoming in .014..1.0) {
            lastVoice = now
            voice = sqrt(level.incoming * 5).coerceAtMost(1.0).toFloat()
        }
        mic = if (level.mic in .025..1.0) sqrt(level.mic * 6).coerceAtMost(1.0).toFloat() else 0f
    }
    fun speaking(now: Long) = now - lastVoice in 0..559
}
fun durationText(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds < 3600) "%d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60)
    else "%d:%02d:%02d".format(Locale.ROOT, seconds / 3600, seconds / 60 % 60, seconds % 60)
}
fun elapsedText(ms: Long?) = ms?.let { tr("%.2f s", it / 1000.0) } ?: "—"
