package uk.plexpoint.dotcha

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings

internal object CallChannels {
    const val standby = "dotcha.standby"
    const val calls = "dotcha.calls"

    fun ensure(context: Context): NotificationManager {
        val manager = context.getSystemService(NotificationManager::class.java)
        fun channel(id: String, title: Int) = NotificationChannel(id, context.getString(title),
            NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) }
        // Reusing the IDs preserves the user's channel switches across updates.
        manager.createNotificationChannels(listOf(channel(standby, R.string.standby_channel), channel(calls, R.string.channel)))
        return manager
    }

    fun visible(context: Context): Boolean {
        val manager = ensure(context)
        return manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(standby)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    fun settings(context: Context, appOnly: Boolean = false): Intent {
        val manager = ensure(context)
        return if (appOnly || !manager.areNotificationsEnabled()) Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        else Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, standby)
    }
}

/**
 * Activated from a visible screen after runtime grants. Remote standby owns a foreground
 * service but opens neither the microphone nor the camera. It never redials on restart.
 */
class CallService : Service() {
    private val model get() = (application as DotchaApp).model
    private lateinit var notifications: NotificationManager
    private var wake: PowerManager.WakeLock? = null
    private var finishing = false
    private var lastNotice = ""
    private val updates = Handler(Looper.getMainLooper())
    private val audioManager by lazy { getSystemService(AudioManager::class.java) }
    private val devices = object : AudioDeviceCallback() {
        private fun changed() {
            if (model.service === this@CallService && model.serviceRequested && model.options.remote &&
                !model.call.busy && (model.dot != null || model.restoring)) model.remote.reconcile()
        }
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) = changed()
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) = changed()
    }
    private var nextNoticeAt = 0L
    private val flush = Runnable {
        if (model.service === this && model.serviceRequested) model.refreshNotification()
    }
    private var types = 0
    private val foregroundId = 5101
    private val controlsId = 5111
    private var lastCall: String? = null
    private var separateControls = false
    private var displayingCall = false

    override fun onCreate() {
        super.onCreate()
        notifications = CallChannels.ensure(this)
        notifications.cancel(controlsId)
        model.service = this
        audioManager.registerAudioDeviceCallback(devices, updates)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun restartMode() = if (model.serviceRequested && model.continuousStandby)
        START_STICKY else START_NOT_STICKY

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null && !model.serviceRequested) {
            if (!model.resumeStandbyService(::refresh)) stopSelf()
            return restartMode()
        }
        val callAction = intent?.action in setOf("end", "mute", "handsOff")
        if (callAction && (intent?.identifier != model.call.callToken || !model.call.busy)) {
            if (!model.serviceRequested) stopSelf()
            return restartMode()
        }
        when (intent?.action) {
            "end" -> model.call.end()
            "mute" -> model.call.toggleMute()
            "stop" -> if (!model.call.busy) model.remote.switch(false)
            "handsOff" -> model.vision.stopHandsFree()
        }
        if (!model.serviceRequested || !model.audio.permitted) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            refresh()
            if (model.options.remote && (model.dot != null || model.restoring)) model.remote.reconcile()
        }
        catch (_: Exception) {
            model.serviceError()
            stopSelf()
        }
        return restartMode()
    }

    private fun action(name: String) = PendingIntent.getService(this, name.hashCode(),
        Intent(this, CallService::class.java).setAction(name).apply {
            if (name != "stop") identifier = model.call.callToken
        }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun refresh() {
        if (!model.serviceRequested) return
        val call = model.call
        val active = call.busy && call.phase != CallPhase.Ending
        val channel = if (active) CallChannels.calls else CallChannels.standby
        if (active && lastCall != call.callToken) {
            lastCall = call.callToken
            separateControls = notifications.getNotificationChannel(CallChannels.standby)?.importance ==
                NotificationManager.IMPORTANCE_NONE
        } else if (!active && lastCall != null) {
            if (separateControls) notifications.cancel(controlsId)
            lastCall = null
            separateControls = false
        }
        // Power and foreground service ownership must never wait for a UI update.
        if (active && (finishing || wake?.isHeld != true)) {
            releasePower()
            wake = getSystemService(PowerManager::class.java).newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "Dotcha:Voice").apply {
                setReferenceCounted(false)
                acquire(4L * 60L * 60L * 1000L)
            }
        } else if (!active) {
            // The display can stay off. Give a just-ended call a bounded
            // window to complete stop and restore its Bluetooth controls.
            val pending = call.phase == CallPhase.Ending || call.waitingForHangup ||
                model.remote.state == RemoteState.Returning
            if (!pending) releasePower()
            else if (!finishing && wake?.isHeld == true) {
                finishing = true
                wake?.acquire(HANGUP_TIMEOUT_MS + 500L)
            }
        }
        val hands = model.vision.handsFree
        val title = if (active) tr("Dot call") else tr("Glasses remote")
        val detail = when {
            active && call.muted -> tr("Mic off")
            active && hands && model.camera.phase != CameraPhase.Idle -> tr("Camera connected")
            active && hands -> tr("Hands-free on · Works while locked")
            active -> tr(call.phase.title)
            model.remote.redialQueued -> tr("Calling again when glasses audio is ready")
            call.backgroundFailure != null -> call.backgroundFailure.orEmpty()
            model.remote.state == RemoteState.Off && model.continuousStandby -> tr("Waiting for glasses")
            model.remote.armed -> tr(if (model.options.continuous) "Dot call · Continuous standby" else "Dot call · Next Track to call")
            else -> tr(model.remote.state.label)
        }
        val connectedType = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        val keepDevice = model.glasses.canKeepStandby &&
            (types and connectedType != 0 || (model.continuousStandby && model.storage.knownPair != null))
        val nextTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
            if (keepDevice || (model.glasses.hasBluetooth && model.glasses.registered)) connectedType else 0
        val signature = listOf(call.callToken, active, title, detail, call.canMute, call.muted, hands, nextTypes).joinToString()
        // Samsung/Android can drop bursts of updates for the same notification.
        // Coalesce intermediate phases, then read the latest state at delivery.
        updates.removeCallbacks(flush)
        if (lastNotice == signature) return
        val remaining = nextNoticeAt - nowMs()
        if (nextTypes == types && active == displayingCall && remaining > 0L) {
            updates.postDelayed(flush, remaining)
            return
        }
        val home = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val note = Notification.Builder(this, channel)
            .setContentTitle(title).setContentText(detail).setContentIntent(home)
            .setSmallIcon(R.drawable.ic_glasses).setOnlyAlertOnce(true)
            .setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (active) {
            // Personal photos and imported artwork stay out of lock-screen notices.
            val person = Person.Builder().setName(title).setImportant(true).apply {
                val picture = model.pictures.current
                if (picture.layered) setIcon(Icon.createWithBitmap(PetIcon.bitmap(this@CallService, picture, null, 156)))
            }.build()
            note.setCategory(Notification.CATEGORY_CALL)
            if (separateControls) {
                // Android reserves CallStyle for the foreground notification.
                // Use ordinary, independently removable actions when standby
                // is blocked, so a blocked update cannot strand the old call.
                person.icon?.let { note.setLargeIcon(it) }
                note.addAction(Notification.Action.Builder(null, tr("End call"), action("end")).build())
            } else note.setStyle(Notification.CallStyle.forOngoingCall(person, action("end")))
            if (call.canMute) note.addAction(Notification.Action.Builder(null,
                tr(if (call.muted) "Unmute" else "Mute"), action("mute")).build())
            if (hands) note.addAction(Notification.Action.Builder(null, tr("Turn off hands-free"), action("handsOff")).build())
        } else {
            note.addAction(Notification.Action.Builder(null, tr("Turn off remote"), action("stop")).build())
        }
        // Re-promoting a service after Recents removal can trigger a fresh
        // background microphone eligibility check. Keep its original slot.
        if (types != nextTypes) {
            val foreground = if (separateControls) Notification.Builder(this, CallChannels.standby)
                .setContentTitle(title).setContentText(detail).setContentIntent(home)
                .setSmallIcon(R.drawable.ic_glasses).setOngoing(true).setOnlyAlertOnce(true).build()
                else note.build()
            startForeground(foregroundId, foreground, nextTypes)
            types = nextTypes
        } else if (!separateControls) notifications.notify(foregroundId, note.build())
        if (separateControls) notifications.notify(controlsId, note.build())
        displayingCall = active
        lastNotice = signature
        nextNoticeAt = nowMs() + 400L
    }

    private fun releasePower() {
        finishing = false
        wake?.let { if (it.isHeld) it.release() }
        wake = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        model.taskRemoved()
        super.onTaskRemoved(rootIntent)
    }
    override fun onDestroy() {
        audioManager.unregisterAudioDeviceCallback(devices)
        updates.removeCallbacks(flush)
        notifications.cancel(controlsId)
        releasePower()
        if (model.service === this) {
            model.service = null
            if (model.serviceRequested) model.serviceError()
        }
        super.onDestroy()
    }
}
