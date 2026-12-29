package uk.plexpoint.dotcha

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

/** A local reminder can only reopen the home screen. It cannot dial or take a photo. */
class StandbyNotice(private val app: Context, private val storage: Storage) {
    private val manager get() = app.getSystemService(NotificationManager::class.java)
    private val channel = "dotcha.recovery"
    private val id = 5102

    fun dismiss() {
        runCatching { manager.cancel(id) }
    }

    fun show(ended: Boolean, time: Long = System.currentTimeMillis()): Boolean {
        if (app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            return false
        val last = storage.lastRecoveryNotice
        if (last != 0L && time - last in 0L until 900000L) return false
        return runCatching {
            if (!manager.areNotificationsEnabled()) return false
            manager.createNotificationChannel(NotificationChannel(channel, tr("Remote recovery"),
                NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
            if (manager.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE) return false
            val message = tr(if (ended) "Glasses remote standby ended. Reopen the app and keep it in the background."
                else "Couldn’t restore the glasses remote. Open the app to check the connection.")
            val home = PendingIntent.getActivity(app, id, Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = Notification.Builder(app, channel).setSmallIcon(R.drawable.ic_glasses)
                .setContentTitle("Dotcha").setContentText(message).setAutoCancel(true)
                .setStyle(Notification.BigTextStyle().bigText(message)).setContentIntent(home)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true).build()
            manager.notify(id, notification)
            storage.lastRecoveryNotice = time
            true
        }.getOrDefault(false)
    }
}
