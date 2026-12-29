package uk.plexpoint.dotcha

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.test.core.app.ApplicationProvider
import com.google.common.collect.ImmutableList
import com.meta.wearable.dat.core.types.RegistrationState
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35, 36], qualifiers = "en-rGB")
class ActiveAppsTest {
    // Only inject the external pairing and sign-in results. Exercise the real
    // media routing, foreground notification, timer and Android service callbacks.
    @Suppress("UNCHECKED_CAST")
    private fun <T> state(owner: Any, field: String, value: T) {
        val delegate = owner.javaClass.getDeclaredField(field + "\$delegate").apply { isAccessible = true }
        (delegate.get(owner) as MutableState<T>).value = value
    }

    @Test fun removingTaskKeepsServiceAndPairedRemoteUntilExplicitStop() {
        val app = ApplicationProvider.getApplicationContext<DotchaApp>()
        val m = app.model
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS)
        val device = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build()
        val manager = app.getSystemService(AudioManager::class.java)
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        shadowOf(manager).setAudioDevicesForAttributes(media, ImmutableList.of(device))
        val route = requireNotNull(m.audio.mediaRoute())
        state(m, "visible", true)
        state(m, "dot", Dot("space", "one", "thread", "Test"))
        state(m.glasses, "registration", RegistrationState.REGISTERED)
        val glasses = GlassesInfo("pair", route.name, linked = true, worn = true)
        state(m.glasses, "info", glasses)
        m.remote.reconcile()
        assertTrue(m.serviceRequested)
        val controller = Robolectric.buildService(CallService::class.java).create()
        val service = controller.get()
        val notices = app.getSystemService(NotificationManager::class.java)
        fun settle() {
            m.remote.reconcile()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(550))
            m.remote.reconcile()
        }
        try {
            service.onStartCommand(Intent(app, CallService::class.java), 0, 1)
            settle()
            assertTrue(m.remote.state.toString(), m.remote.armed)
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, service.foregroundServiceType)
            val target = m.remote.target
            m.background()
            service.onTaskRemoved(Intent(app, MainActivity::class.java))
            settle()
            assertTrue(m.serviceActive && m.remote.armed)
            assertEquals(target, m.remote.target)
            assertEquals(5101, notices.activeNotifications.single().id)
            assertEquals(0L, m.storage.lastRecoveryNotice)
            assertFalse(m.call.busy || m.vision.listening)
            assertEquals(CameraPhase.Idle, m.camera.phase)

            state(m.glasses, "info", glasses.copy(worn = false))
            m.remote.reconcile()
            service.onTaskRemoved(null)
            assertEquals(RemoteState.Paused, m.remote.state)
            assertTrue(m.serviceActive)
            state(m.glasses, "info", glasses)
            settle()
            assertTrue(m.remote.armed)
            assertFalse(m.call.busy)
            m.page = Page.Camera
            m.remote.reconcile()
            assertEquals(RemoteState.Camera, m.remote.state)
            assertTrue(m.serviceActive)
            m.stopCamera()
            settle()
            assertTrue(m.remote.armed)
            service.onStartCommand(Intent("stop"), 0, 2)
            assertTrue(shadowOf(service).isStoppedBySelf)
            assertFalse(m.serviceRequested || m.remote.armed || m.options.remote)
            assertFalse(Storage(app).readOptions().remote)
        } finally {
            m.remote.deactivate(true)
            controller.destroy()
        }
    }
}
