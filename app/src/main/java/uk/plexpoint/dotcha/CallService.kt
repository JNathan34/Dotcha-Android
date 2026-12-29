package uk.plexpoint.dotcha

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager

/**
 * Activated from a visible screen after runtime grants. Remote standby owns a foreground
 * service but opens neither the microphone nor the camera. It never redials on restart.
 */
class CallService : Service() {
    private val model get() = (application as DotchaApp).model
    private lateinit var notifications: NotificationManager
    private var wake: PowerManager.WakeLock? = null
    private var lastNotice = ""
    private var types = 0
    private val channel = "dotcha.calls"
    private val id = 5101

    override fun onCreate() {
        super.onCreate()
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel(channel, getString(R.string.channel),
            NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        model.service = this
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val callAction = intent?.action in setOf("end", "mute", "handsOff")
        if (callAction && (intent?.identifier != model.call.callToken || !model.call.busy)) {
            if (!model.serviceRequested) stopSelf()
            return START_NOT_STICKY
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
        try { refresh() }
        catch (_: Exception) {
            model.serviceError()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun action(name: String) = PendingIntent.getService(this, name.hashCode(),
        Intent(this, CallService::class.java).setAction(name).apply {
            if (name != "stop") identifier = model.call.callToken
        }, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun refresh() {
        if (!model.serviceRequested) return
        val call = model.call
        val active = call.busy
        val hands = model.vision.handsFree
        val signature = listOf(call.callToken, call.phase, call.muted, hands, model.remote.state, model.options.continuous,
            model.glasses.registered, model.camera.phase, model.vision.listening).joinToString()
        if (lastNotice == signature) return
        val home = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val title = if (active) tr("Dot call") else tr("Glasses remote")
        val detail = when {
            active && call.muted -> tr("Mic off")
            active && hands && model.camera.phase != CameraPhase.Idle -> tr("Camera connected")
            active && hands -> tr("Hands-free on · Works while locked")
            active -> tr(call.phase.title)
            model.remote.armed -> tr(if (model.options.continuous) "Dot call · Continuous standby" else "Dot call · Next Track to call")
            else -> tr(model.remote.state.label)
        }
        val note = Notification.Builder(this, channel)
            .setContentTitle(title).setContentText(detail).setContentIntent(home)
            .setSmallIcon(R.drawable.ic_glasses).setOnlyAlertOnce(true)
            .setOngoing(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        if (active) {
            val person = Person.Builder().setName(title).setImportant(true).build()
            note.setCategory(Notification.CATEGORY_CALL)
                .setStyle(Notification.CallStyle.forOngoingCall(person, action("end")))
            if (call.canMute) note.addAction(Notification.Action.Builder(null,
                tr(if (call.muted) "Unmute" else "Mute"), action("mute")).build())
            if (hands) note.addAction(Notification.Action.Builder(null, tr("Turn off hands-free"), action("handsOff")).build())
        } else {
            note.addAction(Notification.Action.Builder(null, tr("Stop"), action("stop")).build())
        }
        val nextTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
            if (model.glasses.hasBluetooth && model.glasses.registered) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        if (types != nextTypes) {
            startForeground(id, note.build(), nextTypes)
            types = nextTypes
        } else notifications.notify(id, note.build())
        lastNotice = signature
        if (active && wake?.isHeld != true) {
            wake = getSystemService(PowerManager::class.java).newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "Dotcha:Voice").apply {
                setReferenceCounted(false)
                acquire(4L * 60L * 60L * 1000L)
            }
        } else if (!active) releasePower()
    }

    private fun releasePower() {
        wake?.let { if (it.isHeld) it.release() }
        wake = null
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        model.taskRemoved()
        super.onTaskRemoved(rootIntent)
    }
    override fun onDestroy() {
        releasePower()
        if (model.service === this) {
            model.service = null
            if (model.serviceRequested) model.serviceError()
        }
        super.onDestroy()
    }
}
