package uk.plexpoint.dotcha

enum class RemoteKey { Next, Previous, Toggle, Pause, Play, Stop }
enum class RemoteEffect { Call, End, ChangeMode, Recheck, Ignore }
enum class RemoteState(val label: String) {
    Off("Off"), Waiting("Waiting for glasses"), Audio("Waiting for glasses audio"), Busy("Waiting for playback"),
    Paused("Standby resumes when you put the same glasses back on and their audio reconnects."),
    Microphone("Check microphone access."), Camera("Camera open · Remote paused"),
    Ready("Remote standby"), Calling("In call"), Returning("Restoring glasses audio")
}

/** A single, short-lived request bound to the exact Dot and glasses that just
 * ended the call. Never persisted, extended by reconnecting or replayed. */
internal class RemoteHandoff(private val dot: Dot, val pair: Binding, private val ended: Long) {
    var queued = false
        private set
    fun valid(now: Long, current: Dot?, device: GlassesInfo, known: String?) =
        now - ended in 0L until 4000L && dot.same(current) &&
            device.available && device.id == pair.device && known == pair.key

    fun request(key: RemoteKey): Boolean {
        if (key != RemoteKey.Next || queued) return false
        queued = true
        return true
    }
}

/** Snapshot the exact recipient shown before leaving Dotcha for a Meta AI permission prompt. */
data class AutoRequest(val dot: Dot, val pair: Binding, val revision: Long) {
    fun matches(current: Dot?, route: Binding?, version: Long) =
        dot.same(current) && route == pair && version == revision
}

object RemotePolicy {
    /** Reconnecting is never a call gesture. Only the explicitly armed Next Track input dials. */
    fun effect(key: RemoteKey, state: RemoteState, valid: Boolean, playing: Boolean, live: Boolean = true): RemoteEffect {
        if (state == RemoteState.Calling) return when (key) {
            RemoteKey.Next, RemoteKey.Toggle, RemoteKey.Pause, RemoteKey.Stop -> RemoteEffect.End
            RemoteKey.Play -> if (live) RemoteEffect.End else RemoteEffect.Ignore
            else -> RemoteEffect.Ignore
        }
        if (state != RemoteState.Ready) return RemoteEffect.Ignore
        // Android and headsets can send Pause/Stop when removed, folded or
        // changing audio profiles. Transport keys never edit the user's switch.
        if (!valid || playing) return RemoteEffect.Recheck
        return when (key) {
            RemoteKey.Next -> RemoteEffect.Call
            RemoteKey.Previous -> RemoteEffect.ChangeMode
            else -> RemoteEffect.Ignore
        }
    }

    fun afterCall(trigger: Trigger, options: Options) = options.remote &&
        (options.continuous || trigger != Trigger.Remote)

    fun mayAutoStart(grant: String?, binding: Binding?, dot: Dot, trigger: Trigger, muted: Boolean, available: Boolean) =
        trigger == Trigger.Remote && !muted && available && grant != null && binding?.scope(dot) == grant

    fun expired(until: Long, time: Long) = until > 0 && time >= until
}
