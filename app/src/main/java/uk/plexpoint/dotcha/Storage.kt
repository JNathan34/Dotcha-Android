package uk.plexpoint.dotcha

import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

data class PendingCall(val workspace: String, val dotId: String, val id: String) {
    fun matches(dot: Dot) = workspace == dot.workspace && dotId == dot.id
}

interface CallJournal {
    fun read(): List<PendingCall>
    fun write(calls: List<PendingCall>)
}

/** Only unfinished call references survive process death. The file is outside the backup set. */
class DiskJournal(private val file: AtomicFile) : CallJournal {
    @Synchronized override fun read(): List<PendingCall> {
        if (!file.baseFile.exists()) return emptyList()
        val values = JSONArray(file.openRead().bufferedReader().use { it.readText() })
        return List(values.length()) {
            val row = values.getJSONObject(it)
            PendingCall(row.getString("workspace"), row.getString("dot"), row.getString("call")).also { call ->
                if (!validId(call.workspace) || !validId(call.dotId) || !validCallId(call.id))
                    throw IOException("Invalid pending call")
            }
        }
    }

    @Synchronized override fun write(calls: List<PendingCall>) {
        if (calls.isEmpty()) {
            file.delete()
            if (file.baseFile.exists()) throw IOException("Pending call cleanup failed")
            return
        }
        val data = JSONArray().apply {
            calls.forEach { call ->
                put(JSONObject().put("workspace", call.workspace).put("dot", call.dotId).put("call", call.id))
            }
        }.toString().toByteArray()
        val out = file.startWrite()
        try {
            out.write(data)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }
}

data class RecoveryEvent(val time: Long, val source: String, val outcome: String) {
    fun json() = JSONArray().put(time).put(source).put(outcome)
    companion object {
        fun from(json: JSONArray) = RecoveryEvent(json.getLong(0), json.getString(1), json.getString(2))
    }
}

class Storage(context: Context) {
    val journal = DiskJournal(AtomicFile(File(context.noBackupFilesDir, "pending-calls.json")))
    private val prefs: SharedPreferences = context.getSharedPreferences("dotcha", Context.MODE_PRIVATE)
    private fun remoteEnabled(): Boolean {
        val enabled = prefs.getBoolean("remote", true)
        if (prefs.contains("remoteChoiceV2")) return enabled
        // Through 1.0.7, an automatic headset pause could write exactly the
        // same Off record as the switch. Restore the default once for previously
        // ready, unlimited automatic standby. Never recreate a camera grant.
        val restore = !enabled && prefs.getBoolean("continuous", true) &&
            prefs.getBoolean("autoConnect", true) && prefs.getInt("minutes", 0) == 0 &&
            selection != null && standbyUntil == 0L && knownPair == null && autoGrant == null &&
            events.firstOrNull { it.source != "Shortcut" }?.outcome == "Turned off manually" &&
            events.any { it.outcome == "Glasses reconnected" }
        prefs.edit {
            putBoolean("remoteChoiceV2", true)
            if (restore) putBoolean("remote", true)
        }
        if (restore) events = listOf(RecoveryEvent(System.currentTimeMillis(), "App", "Automatic standby restored")) + events
        return enabled || restore
    }

    fun readOptions() = with(prefs) {
        Options(
            remote = remoteEnabled(), continuous = getBoolean("continuous", true),
            minutes = getInt("minutes", 0), quick = getBoolean("quick", false),
            keep = getBoolean("keep", false), prepare = getBoolean("prepare", false),
            button = getBoolean("button", false),
            size = if (getBoolean("economy", false)) UploadSize.Economy else UploadSize.Standard,
            volume = getInt("volume", 1), quiet = getBoolean("quiet", false), hints = getBoolean("hints", false),
            mode = if (getBoolean("full", false)) CaptureMode.Full else CaptureMode.Preview,
            autoConnect = getBoolean("autoConnect", true),
            videoSize = VideoSize.entries.find { it.name == getString("videoSize", null) } ?: VideoSize.High,
            frameRate = getInt("frameRate", VideoSize.DEFAULT_FPS),
            still = StillSize.entries.find { it.name == getString("stillSize", null) } ?: StillSize.Full,
            sound = getBoolean("videoSound", true),
            callSounds = getBoolean("callSounds", true)
        ).normalized()
    }
    fun writeOptions(o: Options) {
        prefs.edit {
            putBoolean("remoteChoiceV2", true)
            putBoolean("remote", o.remote).putBoolean("continuous", o.continuous)
            .putInt("minutes", o.minutes).putBoolean("quick", o.quick).putBoolean("keep", o.keep)
            .putBoolean("prepare", o.prepare).putBoolean("button", o.button)
            .putBoolean("economy", o.size == UploadSize.Economy).putInt("volume", o.volume)
            .putBoolean("quiet", o.quiet).putBoolean("hints", o.hints)
            .putBoolean("full", o.mode == CaptureMode.Full).putBoolean("autoConnect", o.autoConnect)
            .putString("videoSize", o.videoSize.name).putInt("frameRate", o.frameRate)
            .putString("stillSize", o.still.name).putBoolean("videoSound", o.sound)
            .putBoolean("callSounds", o.callSounds)
        }
    }

    // Only the selected IDs are stored. Names are read afresh from the signed-in account.
    var signInOpened: Boolean
        get() = prefs.getBoolean("signInOpened", false)
        set(value) { prefs.edit { putBoolean("signInOpened", value) } }
    var selection: Dot?
        get() = runCatching { Dot.from(JSONObject(prefs.getString("selected", null) ?: return null)) }.getOrNull()
        set(value) { prefs.edit { putString("selected", value?.target()?.toString()) } }
    var autoGrant: String?
        get() = prefs.getString("grant", null)
        set(value) { prefs.edit { putString("grant", value) } }
    var knownPair: String?
        get() = prefs.getString("pair", null)
        set(value) { prefs.edit { putString("pair", value) } }
    var standbyUntil: Long
        get() = prefs.getLong("until", 0)
        set(value) { prefs.edit { putLong("until", value) } }
    var lastRecoveryNotice: Long
        get() = prefs.getLong("lastRecoveryNotice", 0L)
        set(value) { prefs.edit { putLong("lastRecoveryNotice", value) } }
    var lastShortcut: RecoveryEvent?
        get() = runCatching { RecoveryEvent.from(JSONArray(prefs.getString("lastShortcut", null) ?: return null)) }.getOrNull()
        set(value) { prefs.edit { putString("lastShortcut", value?.json()?.toString()) } }
    var events: List<RecoveryEvent>
        get() = runCatching {
            val array = JSONArray(prefs.getString("events", "[]") ?: "[]")
            List(array.length().coerceAtMost(20)) { RecoveryEvent.from(array.getJSONArray(it)) }
        }.getOrDefault(emptyList())
        set(value) { prefs.edit { putString("events", JSONArray(value.take(20).map { it.json() }).toString()) } }

    fun forget() {
        prefs.edit { remove("selected").remove("grant").remove("pair").remove("until").remove("lastRecoveryNotice") }
        journal.write(emptyList())
    }
}
