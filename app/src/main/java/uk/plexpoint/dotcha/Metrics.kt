package uk.plexpoint.dotcha

import android.content.Context
import android.os.BatteryManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.UUID

data class PhotoMetric(
    val start: Long = nowMs(), val date: Long = System.currentTimeMillis(),
    val mode: CaptureMode, val size: UploadSize, val background: Boolean, val reused: Boolean,
    val status: String = "In progress", val first: Long? = null, val shutter: Long? = null,
    val arrival: Long? = null, val prepared: Long? = null, val uploadStart: Long? = null,
    val uploaded: Long? = null, val accepted: Long? = null, val audio: Long? = null,
    val estimated: Long? = null, val bytes: Int? = null, val held: Boolean = false,
    val upload: CheckTiming? = null, val post: CheckTiming? = null
)
data class CallMetric(
    val source: Trigger, val started: Long = nowMs(), val date: Long = System.currentTimeMillis(),
    val audioReady: Long? = null, val connected: Long? = null, val first: Long? = null,
    val estimated: Long? = null, val recoveries: Int = 0, val background: Boolean = false,
    val bluetooth: Boolean = false, val clean: Boolean = false, val automatic: Boolean = false, val end: Long? = null,
    val sessionReady: Long? = null, val cleanupTime: Long? = null, val stalled: Boolean = false,
    val failedAt: CallPhase? = null, val finishing: Boolean = false, val hangupTime: Long? = null,
    val createTime: Long? = null, val attachTime: Long? = null, val routeTime: Long? = null
)
data class CameraMetric(
    val mode: CaptureMode, val duration: Long?, val network: String, val size: Int,
    val date: Long = System.currentTimeMillis()
)
data class BatteryPoint(val level: Int?, val charging: Boolean?, val time: Long = nowMs())
data class Interval(val mode: String, val start: BatteryPoint, val end: BatteryPoint, val charging: Boolean?) {
    val change get() = if (charging == false && start.level != null && end.level != null) end.level - start.level else null
    fun update(point: BatteryPoint): Interval {
        val possible = when {
            charging == true || point.charging == true -> true
            charging == null || point.charging == null -> null
            else -> false
        }
        return copy(end = point, charging = possible)
    }
}

fun List<Long>.median(): Long? {
    if (isEmpty()) return null
    val values = sorted()
    val mid = size / 2
    return if (size % 2 == 1) values[mid] else values[mid - 1] + (values[mid] - values[mid - 1]) / 2
}
private fun <T> MutableList<T>.prepend(value: T, limit: Int) {
    add(0, value)
    while (size > limit) removeAt(lastIndex)
}

class Metrics(context: Context) {
    private val battery = context.getSystemService(BatteryManager::class.java)
    val photos = mutableStateListOf<PhotoMetric>()
    val calls = mutableStateListOf<CallMetric>()
    val intervals = mutableStateListOf<Interval>()
    val camera = mutableStateListOf<CameraMetric>()
    val commands = mutableStateListOf<String>()
    var current by mutableStateOf<CallMetric?>(null)
    private var batteryMode: String? = null

    private fun read(): BatteryPoint = runCatching {
        val percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
        BatteryPoint(percent, if (percent != null) battery.isCharging else null)
    }.getOrElse { BatteryPoint(null, null) }

    fun mode(name: String?) {
        if (name == batteryMode) return
        refresh()
        batteryMode = name
        if (name != null) {
            val point = read()
            intervals.prepend(Interval(name, point, point, point.charging), 30)
        }
    }
    fun refresh() {
        if (batteryMode != null && intervals.isNotEmpty()) intervals[0] = intervals[0].update(read())
    }
    fun note(key: String) { commands.prepend(key, 6) }
    fun photo(value: PhotoMetric) { photos.prepend(value, 50) }
    fun updatePhoto(transform: (PhotoMetric) -> PhotoMetric) {
        if (photos.firstOrNull()?.status == "In progress") photos[0] = transform(photos[0])
    }
    fun capture(value: CameraMetric) { camera.prepend(value, 100) }
    fun endCall(clean: Boolean, finishing: Boolean = false): CallMetric? {
        val entry = current?.copy(clean = clean, end = nowMs(), finishing = finishing)
        entry?.let { calls.prepend(it, 10) }
        current = null
        return entry
    }
    fun confirmed(entry: CallMetric?, clean: Boolean) {
        val index = calls.indexOfFirst { it === entry }
        if (entry == null || index < 0) return
        calls[index] = entry.copy(clean = clean, finishing = false, hangupTime = nowMs() - (entry.end ?: nowMs()))
    }
    fun audio(time: Long, estimated: Boolean = false) {
        current?.let { call ->
            if (call.connected != null && time - call.started >= call.connected) {
                if (!estimated && call.first == null) current = call.copy(first = time - call.started)
                if (estimated && call.first == null && call.estimated == null && time - call.started - call.connected < 15000L)
                    current = call.copy(estimated = time - call.started)
            }
        }
        val row = photos.firstOrNull() ?: return
        val accepted = row.accepted ?: return
        if (time - row.start - accepted !in 0L..30000L || row.audio != null || row.start < (current?.started ?: Long.MAX_VALUE)) return
        if (estimated && row.estimated == null) photos[0] = row.copy(estimated = time - row.start)
        if (!estimated) photos[0] = row.copy(audio = time - row.start)
    }
    fun clear() {
        if (batteryMode != null || current != null) return
        photos.clear()
        calls.clear()
        intervals.clear()
        commands.clear()
    }
}
