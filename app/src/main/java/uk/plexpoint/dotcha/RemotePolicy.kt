package uk.plexpoint.dotcha

enum class RemoteKey { Next, Previous, Toggle, Pause, Play, Stop }
enum class RemoteEffect { Call, End, ChangeMode, Disarm, Ignore }
enum class RemoteState(val label: String) {
    Off("Off"), Waiting("Waiting for glasses"), Audio("Waiting for glasses audio"), Busy("Waiting for playback"),
    Paused("Standby resumes when you put the same glasses back on and their audio reconnects."),
    Microphone("Check microphone access."), Camera("Camera open · Remote paused"),
    Ready("Remote standby"), Calling("In call")
}

/** Snapshot the exact recipient shown before leaving Dotcha for a Meta AI permission prompt. */
data class AutoRequest(val dot: Dot, val pair: Binding, val revision: Long) {
    fun matches(current: Dot?, route: Binding?, version: Long) =
        dot.same(current) && route == pair && version == revision
}

object RemotePolicy {
    /** Reconnecting is never a call gesture. Only the explicitly armed Next Track input dials. */
    fun effect(key: RemoteKey, state: RemoteState, valid: Boolean, playing: Boolean): RemoteEffect {
        if (state == RemoteState.Calling) return when (key) {
            RemoteKey.Next, RemoteKey.Toggle, RemoteKey.Pause, RemoteKey.Stop -> RemoteEffect.End
            else -> RemoteEffect.Ignore
        }
        if (state != RemoteState.Ready) return RemoteEffect.Ignore
        if (!valid || playing) return RemoteEffect.Disarm
        return when (key) {
            RemoteKey.Next -> RemoteEffect.Call
            RemoteKey.Previous -> RemoteEffect.ChangeMode
            else -> RemoteEffect.Disarm
        }
    }

    fun afterCall(trigger: Trigger, options: Options) = options.remote &&
        (options.continuous || trigger != Trigger.Remote)

    fun mayAutoStart(grant: String?, binding: Binding?, dot: Dot, trigger: Trigger, muted: Boolean, available: Boolean) =
        trigger == Trigger.Remote && !muted && available && grant != null && binding?.scope(dot) == grant

    fun expired(until: Long, time: Long) = until > 0 && time >= until
}
