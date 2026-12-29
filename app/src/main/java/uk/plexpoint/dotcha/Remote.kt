package uk.plexpoint.dotcha

import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.view.KeyEvent
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Android media control ownership is temporary. Losing a route can only suspend standby.
 * We play the actual ready cue once and never loop silence or change system volume. */
class Remote(private val model: Dotcha) {
    private val prefs get() = model.storage
    private val options get() = model.options
    var state by mutableStateOf(RemoteState.Off)
        private set
    val armed get() = state == RemoteState.Ready
    var target: Binding? = null
        private set
    private var candidate: Binding? = null
    private var candidateSince = 0L
    private var lastAction = -10000L
    private var settlingUntil = 0L
    private var session: MediaSession? = null
    var lastCommand by mutableStateOf("")
        private set
    var events by mutableStateOf(prefs.events)
        private set
    var shortcut by mutableStateOf(prefs.lastShortcut)
        private set
    var grant by mutableStateOf(prefs.autoGrant)
        private set
    var until by mutableLongStateOf(prefs.standbyUntil)
        private set
    private var elapsedDeadline = 0L
    val remaining: Long get() = if (until == 0L) 0L else (until - System.currentTimeMillis()).coerceAtLeast(0)
    private var shortcutDue: Long? = null
    private var approvalRevision = 0L
    private var recoveryAlert: Job? = null

    fun event(source: String, result: String) {
        val row = RecoveryEvent(System.currentTimeMillis(), source, result)
        events = (listOf(row) + events).take(20)
        prefs.events = events
        if (source == "Shortcut") { shortcut = row; prefs.lastShortcut = row }
    }

    fun clearHistory() {
        events = emptyList()
        shortcut = null
        prefs.events = emptyList()
        prefs.lastShortcut = null
    }

    fun forgetGrant() {
        approvalRevision++
        grant = null
        prefs.autoGrant = null
    }

    fun requestAuto(): AutoRequest? {
        val dot = model.dot ?: return null
        val pair = target ?: return null
        if (!armed || !model.visible || pair != currentPair() || !model.audio.permitted) return null
        return AutoRequest(dot, pair, approvalRevision)
    }

    fun allowAuto(request: AutoRequest): Boolean {
        if (!request.matches(model.dot, currentPair(), approvalRevision) || request.pair != target ||
            !armed || !model.visible || !model.audio.permitted || !options.remote || model.call.busy ||
            model.browser.needsLogin || model.glasses.allowed != true) return false
        approvalRevision++
        grant = request.pair.scope(request.dot)
        prefs.autoGrant = grant
        return true
    }

    fun activeGrant(): Boolean {
        val dot = model.dot ?: return false
        return grant != null && currentPair()?.scope(dot) == grant
    }

    fun startTimer() {
        until = if (options.minutes == 0) 0L else System.currentTimeMillis() + options.minutes * 60000L
        elapsedDeadline = if (until > 0L) nowMs() + options.minutes * 60000L else 0L
        prefs.standbyUntil = until
    }

    fun shortcut() {
        if (!options.remote || !options.continuous || options.minutes != 0 || prefs.knownPair == null ||
            model.dot == null || model.call.busy) {
            event("Shortcut", "No continuous standby to resume")
            return
        }
        shortcutDue = nowMs() + 6000L
        reconcile()
    }

    private fun currentPair(): Binding? {
        if (!model.glasses.registered || !model.glasses.hasBluetooth) return null
        return model.audio.binding(model.glasses.info, model.audio.mediaRoute(), prefs.knownPair)
    }

    fun switch(enabled: Boolean) {
        if (model.call.busy) return
        if (!enabled) {
            deactivate(true)
            event("App", "Turned off manually")
            return
        }
        model.edit(options.copy(remote = true))
        startTimer()
        reconcile()
        model.ensureRemotePermissions()
    }

    fun deactivate(manual: Boolean) {
        approvalRevision++
        shortcutDue = null
        if (manual) {
            model.reminders.dismiss()
            model.edit(options.copy(remote = false))
            forgetGrant()
            prefs.knownPair = null
            until = 0
            elapsedDeadline = 0
            prefs.standbyUntil = 0
        }
        target = null
        candidate = null
        transition(RemoteState.Off)
        if (!model.call.busy) {
            closeSession()
            model.stopService()
            model.metrics.mode(null)
        }
    }

    fun beginCall() {
        approvalRevision++
        shortcutDue = null
        transition(RemoteState.Calling)
        if (!model.simulated) startSession()
        publish()
    }

    fun afterCall(trigger: Trigger) {
        closeSession()
        if (!RemotePolicy.afterCall(trigger, options)) {
            if (options.remote) event("Remote", "One-call mode ended")
            deactivate(options.remote)
            return
        }
        target = null
        candidate = null
        settlingUntil = nowMs() + 1500L
        transition(RemoteState.Waiting)
        reconcile()
    }

    private fun transition(next: RemoteState) {
        if (next == state) return
        val was = state
        state = next
        recoveryAlert?.cancel()
        recoveryAlert = null
        if (next == RemoteState.Ready || next == RemoteState.Calling) {
            model.reminders.dismiss()
        } else if (next in setOf(RemoteState.Audio, RemoteState.Microphone) && !model.simulated && !model.visible &&
            prefs.knownPair != null && options.autoConnect) {
            recoveryAlert = model.scope.launch {
                // Give Android time to finish switching from call to media audio.
                delay(6500L)
                if (state == next && !model.visible && options.remote && options.autoConnect &&
                    model.glasses.info.available && !model.audio.otherAudio &&
                    (next == RemoteState.Microphone || currentPair() == null)) {
                    model.reminders.show()
                }
            }
        }
        if (next != RemoteState.Ready && next != RemoteState.Calling) {
            closeSession()
            if (!model.call.busy) model.metrics.mode(null)
        }
        if (next == RemoteState.Ready) {
            model.metrics.mode("Remote standby")
            if (!model.simulated) {
                startSession()
                publish()
                model.audio.cue(Cue.Remote, options)
            }
            event("Glasses status changed", "Glasses reconnected")
        } else if (was == RemoteState.Ready && next != RemoteState.Calling && next != RemoteState.Off) {
            event("Audio changed", next.label)
        }
        model.refreshNotification()
    }

    fun reconcile() {
        if (model.call.busy) return
        val requested = model.dot != null && options.remote && !model.browser.needsLogin && !model.restoring
        if (!requested || model.page == Page.Login || model.page == Page.Choose) {
            if (state != RemoteState.Off || model.serviceRequested) deactivate(false)
            return
        }
        if (RemotePolicy.expired(until, System.currentTimeMillis()) || RemotePolicy.expired(elapsedDeadline, nowMs())) {
            deactivate(true)
            event("Remote", "Remote standby expired.")
            model.notice = tr("Remote standby expired.")
            return
        }
        if (options.minutes > 0 && until == 0L) startTimer()
        // A foreground camera visit should release media controls, not the already
        // running service. Android cannot start that service again from onStop.
        if (model.standalone || model.cameraPending || model.clips.busy) {
            candidate = null
            target = null
            if (model.serviceRequested && (!model.audio.permitted || !model.glasses.hasBluetooth ||
                    !model.glasses.registered)) model.stopService()
            transition(RemoteState.Camera)
            return
        }
        if (model.simulated) { transition(RemoteState.Ready); return }
        val pair = currentPair()
        val linked = model.glasses.registered && model.glasses.info.available
        val readyForBackground = model.audio.permitted && model.glasses.registered && model.glasses.hasBluetooth
        if (readyForBackground && model.visible && (linked || prefs.knownPair != null)) model.startService()
        if (!readyForBackground && !model.call.busy) model.stopService()
        val playback = model.audio.otherAudio
        val stateNow = when {
            !model.glasses.registered -> RemoteState.Waiting
            !model.audio.permitted -> RemoteState.Microphone
            !linked -> if (prefs.knownPair == null) RemoteState.Waiting else RemoteState.Paused
            playback -> RemoteState.Busy
            pair == null -> RemoteState.Audio
            nowMs() < settlingUntil -> RemoteState.Waiting
            !model.serviceActive -> RemoteState.Waiting
            !options.autoConnect && !model.visible && !armed -> RemoteState.Waiting
            else -> RemoteState.Ready
        }
        if (stateNow != RemoteState.Ready || pair == null) {
            candidate = null
            target = null
            transition(stateNow)
        } else {
            if (candidate != pair) {
                candidate = pair
                candidateSince = nowMs()
                transition(RemoteState.Audio)
            } else if (nowMs() - candidateSince >= 400L) {
                target = pair
                if (prefs.knownPair == null) prefs.knownPair = pair.key
                transition(RemoteState.Ready)
            }
        }
        shortcutDue?.let {
            if (armed || nowMs() >= it) {
                event("Shortcut", if (armed) "Last recovery succeeded" else "Last recovery deferred")
                shortcutDue = null
            }
        }
    }

    fun handle(key: RemoteKey) {
        val now = nowMs()
        if (now - lastAction < 800L) return
        val valid = target != null && target == currentPair() && model.audio.permitted &&
            !RemotePolicy.expired(until, System.currentTimeMillis()) && !RemotePolicy.expired(elapsedDeadline, now)
        val effect = RemotePolicy.effect(key, state, valid, model.audio.otherAudio)
        if (effect == RemoteEffect.Ignore) return
        lastAction = now
        lastCommand = when (key) {
            RemoteKey.Next -> "Next track"
            RemoteKey.Previous -> "Previous track"
            RemoteKey.Pause -> "Pause"
            RemoteKey.Play -> "Play"
            RemoteKey.Toggle -> "Play / pause"
            RemoteKey.Stop -> "Stop"
        }
        when (effect) {
            RemoteEffect.Call -> model.dial(Trigger.Remote, target ?: return)
            RemoteEffect.End -> model.call.end()
            RemoteEffect.ChangeMode -> {
                setContinuous(!options.continuous)
                model.audio.cue(Cue.Remote, options)
            }
            RemoteEffect.Disarm -> switch(false)
            RemoteEffect.Ignore -> Unit
        }
    }

    fun setContinuous(value: Boolean) {
        if (!options.remote || model.call.busy || options.continuous == value) return
        model.edit(options.copy(continuous = value))
        publish()
        model.refreshNotification()
    }

    private fun startSession() {
        if (session != null) return
        val active = MediaSession(model.app, "Dotcha")
        active.setCallback(object : MediaSession.Callback() {
            private fun dispatch(key: RemoteKey) {
                if (session === active) handle(key)
            }
            override fun onSkipToNext() = dispatch(RemoteKey.Next)
            override fun onSkipToPrevious() = dispatch(RemoteKey.Previous)
            override fun onPause() = dispatch(RemoteKey.Pause)
            override fun onPlay() = dispatch(RemoteKey.Play)
            override fun onStop() = dispatch(RemoteKey.Stop)
            override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                val key = mediaButtonIntent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    ?: return super.onMediaButtonEvent(mediaButtonIntent)
                if (key.action != KeyEvent.ACTION_DOWN || key.repeatCount != 0) return true
                val event = when (key.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_NEXT -> RemoteKey.Next
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS -> RemoteKey.Previous
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> RemoteKey.Toggle
                    KeyEvent.KEYCODE_MEDIA_STOP -> RemoteKey.Stop
                    KeyEvent.KEYCODE_MEDIA_PAUSE -> RemoteKey.Pause
                    KeyEvent.KEYCODE_MEDIA_PLAY -> RemoteKey.Play
                    else -> return super.onMediaButtonEvent(mediaButtonIntent)
                }
                dispatch(event)
                return true
            }
        })
        active.isActive = true
        session = active
    }

    private fun publish() {
        val title = if (state == RemoteState.Calling) tr("Dot call")
        else if (options.continuous) tr("Dot call · Continuous standby") else tr("Dot call · Next Track to call")
        session?.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).build())
        session?.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP)
            .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f).build())
    }

    private fun closeSession() {
        session?.isActive = false
        session?.release()
        session = null
    }
}
