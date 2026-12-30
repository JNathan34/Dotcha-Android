package uk.plexpoint.dotcha

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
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

    @Test fun hiddenStandbyKeepsTheServiceAndRemovesOnlyItsIndependentCallControls() {
        val app = ApplicationProvider.getApplicationContext<DotchaApp>()
        val m = app.model
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
        val notices = app.getSystemService(NotificationManager::class.java)
        notices.createNotificationChannel(android.app.NotificationChannel(CallChannels.standby, "Glasses",
            NotificationManager.IMPORTANCE_NONE))
        assertFalse(CallChannels.visible(app))
        assertEquals(NotificationManager.IMPORTANCE_LOW, notices.getNotificationChannel(CallChannels.calls).importance)
        state(m, "visible", true)
        m.startService()
        val controller = Robolectric.buildService(CallService::class.java).create()
        val service = controller.get()
        try {
            service.onStartCommand(Intent(app, CallService::class.java), 0, 1)
            m.background()
            service.onTaskRemoved(null)
            fun phase(value: CallPhase) {
                state(m.call, "phase", value)
                m.refreshNotification()
            }
            phase(CallPhase.Live)
            val controls = notices.activeNotifications.single { it.id == 5111 }.notification
            assertEquals(CallChannels.calls, controls.channelId)
            assertEquals(listOf("End call", "Mute"), controls.actions.map { it.title.toString() })
            assertTrue(m.serviceActive)
            phase(CallPhase.Idle)
            assertFalse(notices.activeNotifications.any { it.id == 5111 })
            assertTrue(m.serviceActive)
            assertFalse(CallChannels.visible(app))
            shadowOf(notices).setNotificationsEnabled(false)
            assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, CallChannels.settings(app).action)
        } finally {
            m.stopService()
            controller.destroy()
        }
    }

    @Test fun androidRestartRequiresAnExistingUnlimitedRemoteAndNeverDials() {
        val app = ApplicationProvider.getApplicationContext<DotchaApp>()
        val m = app.model
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS)
        m.storage.selection = Dot("space", "one", "thread", "Test")
        val token = m.call.callToken
        val controller = Robolectric.buildService(CallService::class.java).create()
        val service = controller.get()
        try {
            assertFalse(m.resumeStandbyService { fail("No known pair") })
            m.storage.knownPair = Binding("pair", "audio").key
            for (blocked in listOf(Options(remote = false), Options(continuous = false), Options(minutes = 10),
                Options(autoConnect = false))) {
                m.edit(blocked)
                assertFalse(m.resumeStandbyService { fail("Not automatic unlimited standby") })
            }
            m.edit(Options())
            shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
            assertFalse(m.resumeStandbyService { fail("No microphone permission") })
            shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
            state(m.glasses, "registration", RegistrationState.AVAILABLE)
            assertFalse(m.resumeStandbyService { fail("Unregistered") })
            state(m.glasses, "registration", RegistrationState.UNAVAILABLE)
            // Keep both external connections offline. Android must be able to
            // recreate the foreground slot before account restoration, and
            // inability to verify a session must release that slot again.
            state(m.glasses, "initialized", true)
            service.onStartCommand(null, 0, 1)
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, service.foregroundServiceType)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(34))
            assertFalse(m.visible || m.remote.armed || m.call.busy || m.vision.listening || m.serviceRequested)
            assertTrue(m.options.remote)
            assertEquals(token, m.call.callToken)
            assertTrue(m.metrics.calls.isEmpty())
            assertEquals(CameraPhase.Idle, m.camera.phase)
        } finally {
            m.stopService()
            controller.destroy()
        }
    }

    @Test fun firstWearAndRepeatedHeadsetPausesRearmWhileTheActivityIsGone() {
        val app = ApplicationProvider.getApplicationContext<DotchaApp>()
        val m = app.model
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.RECORD_AUDIO,
            Manifest.permission.POST_NOTIFICATIONS)
        val device = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP).build()
        val manager = shadowOf(app.getSystemService(AudioManager::class.java))
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        fun wait(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        val dot = Dot("space", "one", "thread", "Test")
        m.storage.selection = dot
        state(m, "visible", true)
        state(m, "restoring", true)
        state(m.glasses, "registration", RegistrationState.REGISTERED)
        m.remote.reconcile()
        assertTrue(m.serviceRequested)
        val controller = Robolectric.buildService(CallService::class.java).create()
        val service = controller.get()
        try {
            assertEquals(Service.START_STICKY, service.onStartCommand(Intent(app, CallService::class.java), 0, 1))
            m.background()
            service.onTaskRemoved(null)
            assertFalse(m.remote.armed)
            state(m, "dot", dot)
            state(m, "restoring", false)
            m.remote.reconcile()
            assertTrue(m.serviceActive)
            assertNull(m.storage.knownPair)
            manager.setAudioDevicesForAttributes(media, ImmutableList.of(device))
            val glasses = GlassesInfo("pair", requireNotNull(m.audio.mediaRoute()).name, true, true)
            state(m.glasses, "info", glasses)
            manager.addOutputDevice(device, true)
            wait(450)
            assertTrue(m.remote.state.toString(), m.remote.armed)
            val pair = requireNotNull(m.remote.target)
            val originalToken = m.call.callToken
            for (key in listOf(RemoteKey.Pause, RemoteKey.Toggle, RemoteKey.Stop, RemoteKey.Play)) {
                m.remote.handle(key)
                assertTrue(m.options.remote && m.serviceActive)
                state(m.glasses, "info", glasses.copy(worn = false))
                m.remote.reconcile()
                assertEquals(RemoteState.Paused, m.remote.state)
                state(m.glasses, "registration", RegistrationState.UNAVAILABLE)
                m.remote.reconcile()
                assertTrue(m.serviceActive && !m.remote.armed)
                assertTrue(service.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE != 0)
                state(m.glasses, "registration", RegistrationState.REGISTERED)
                state(m.glasses, "info", glasses)
                m.remote.reconcile()
                wait(450)
                assertTrue(m.remote.armed)
                assertEquals(pair, m.remote.target)
                assertEquals(pair.key, m.storage.knownPair)
            }
            // A media command can race the audio route callback.
            manager.setAudioDevicesForAttributes(media, ImmutableList.of())
            m.remote.handle(RemoteKey.Next)
            assertFalse(m.remote.armed)
            manager.removeOutputDevice(device, true)
            manager.setAudioDevicesForAttributes(media, ImmutableList.of(device))
            manager.addOutputDevice(device, true)
            wait(450)
            assertTrue(m.remote.armed)
            manager.setIsMusicActive(true)
            m.remote.handle(RemoteKey.Next)
            assertEquals(RemoteState.Busy, m.remote.state)
            manager.setIsMusicActive(false)
            m.remote.reconcile()
            wait(450)
            assertTrue(m.remote.armed)
            assertTrue(m.serviceActive && Storage(app).readOptions().remote)
            assertFalse(m.visible || m.call.busy || m.vision.listening)
            assertEquals(CameraPhase.Idle, m.camera.phase)
            assertEquals(originalToken, m.call.callToken)
            m.edit(m.options.copy(autoConnect = false))
            state(m.glasses, "info", glasses.copy(worn = false))
            m.remote.reconcile()
            state(m.glasses, "info", glasses)
            m.remote.reconcile()
            wait(500)
            assertFalse(m.remote.armed)
            assertTrue(m.options.remote)
            m.edit(m.options.copy(autoConnect = true))
            m.remote.reconcile()
            wait(450)
            assertTrue(m.remote.armed)
            state(m.glasses, "info", glasses.copy(worn = false))
            m.remote.reconcile()
            state(m.glasses, "info", glasses)
            m.remote.reconcile()
            m.remote.switch(false)
            wait(500)
            assertFalse(m.serviceActive || m.remote.armed || Storage(app).readOptions().remote)
        } finally {
            m.stopService()
            controller.destroy()
        }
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
            assertEquals(CallChannels.standby, notices.activeNotifications.single().notification.channelId)
            assertEquals("Turn off remote", notices.activeNotifications.single().notification.actions.single().title)
            assertTrue(CallChannels.visible(app))
            val settings = CallChannels.settings(app)
            assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, settings.action)
            assertEquals(CallChannels.standby, settings.getStringExtra(Settings.EXTRA_CHANNEL_ID))
            assertEquals(app.packageName, settings.getStringExtra(Settings.EXTRA_APP_PACKAGE))
            assertEquals(0L, m.storage.lastRecoveryNotice)
            assertFalse(m.call.busy || m.vision.listening)
            assertEquals(CameraPhase.Idle, m.camera.phase)

            // Do not recreate or open the Activity. Check the trailing notification
            // and its actions after the whole call setup runs inside one frame.
            fun phase(value: CallPhase) {
                state(m.call, "phase", value)
                m.refreshNotification()
            }
            fun detail() = notices.activeNotifications.single().notification.extras
                .getCharSequence(Notification.EXTRA_TEXT)?.toString()
            phase(CallPhase.Starting)
            phase(CallPhase.Session)
            phase(CallPhase.Cleanup)
            phase(CallPhase.Audio)
            phase(CallPhase.Create)
            phase(CallPhase.Attach)
            phase(CallPhase.Negotiating)
            phase(CallPhase.Live)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(450))
            assertEquals("In call", detail())
            assertEquals(5101, notices.activeNotifications.single().id)
            assertEquals(CallChannels.calls, notices.activeNotifications.single().notification.channelId)
            assertTrue(notices.activeNotifications.single().notification.actions.any { it.title == "Mute" })
            phase(CallPhase.Ending)
            phase(CallPhase.Idle)
            settle()
            assertEquals("Dot call · Continuous standby", detail())
            assertEquals(CallChannels.standby, notices.activeNotifications.single().notification.channelId)
            assertFalse(m.visible)

            // Simulate an active SCO call and the short interval without an
            // A2DP route, without ever attaching a WebView or a real account.
            fun key(code: Int, down: Long, action: Int = KeyEvent.ACTION_DOWN, repeat: Int = 0) =
                m.remote.mediaButton(KeyEvent(down, down, action, code, repeat))
            fun wait(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
            fun begin() {
                phase(CallPhase.Starting)
                m.remote.beginCall()
                key(KeyEvent.KEYCODE_MEDIA_PLAY, 101)
                assertEquals(CallPhase.Starting, m.call.phase)
                phase(CallPhase.Live)
            }
            begin()
            shadowOf(manager).setAudioDevicesForAttributes(media, ImmutableList.of())
            assertTrue(key(KeyEvent.KEYCODE_MEDIA_PLAY, 110))
            assertEquals(CallPhase.Ending, m.call.phase)
            phase(CallPhase.Idle)
            m.remote.afterCall(Trigger.Remote)
            assertEquals(RemoteState.Returning, m.remote.state)
            key(KeyEvent.KEYCODE_MEDIA_PLAY, 110, KeyEvent.ACTION_UP)
            key(KeyEvent.KEYCODE_MEDIA_NEXT, 115)
            assertFalse(m.remote.redialQueued)
            wait(410L)
            key(KeyEvent.KEYCODE_MEDIA_NEXT, 115, repeat = 1)
            assertFalse(m.remote.redialQueued)
            key(KeyEvent.KEYCODE_MEDIA_NEXT, 600)
            assertTrue(m.remote.redialQueued)
            val token = m.call.callToken
            assertFalse(m.call.busy)
            shadowOf(manager).setAudioDevicesForAttributes(media, ImmutableList.of(device))
            wait(300L)
            assertNotEquals(token, m.call.callToken)
            assertEquals(Trigger.Remote, m.call.source)
            assertFalse(m.remote.redialQueued)
            // There is no real WebView. The single offline attempt exits and
            // re-arms without a second gesture or a delayed automatic dial.
            val next = m.call.callToken
            wait(650L)
            assertFalse(m.call.busy)
            assertTrue(m.remote.armed)
            assertEquals(next, m.call.callToken)
            assertEquals(1, m.metrics.calls.size)
            begin()
            val power = requireNotNull(org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock())
            assertTrue(power.isHeld)
            key(KeyEvent.KEYCODE_MEDIA_NEXT, 2000)
            assertEquals(CallPhase.Ending, m.call.phase)
            state(m.call, "phase", CallPhase.Idle)
            m.remote.afterCall(Trigger.Remote)
            assertTrue(power.isHeld)
            wait(200L)
            assertTrue(m.remote.armed)
            assertFalse(power.isHeld)
            wait(400L)
            assertEquals(next, m.call.callToken)
            key(KeyEvent.KEYCODE_MEDIA_NEXT, 2000)
            assertEquals(next, m.call.callToken)

            // A queued tap is discarded when the glasses come off.
            begin()
            key(KeyEvent.KEYCODE_HEADSETHOOK, 2900)
            assertEquals(CallPhase.Ending, m.call.phase)
            phase(CallPhase.Idle)
            shadowOf(manager).setAudioDevicesForAttributes(media, ImmutableList.of())
            m.remote.afterCall(Trigger.Remote)
            wait(370L)
            key(KeyEvent.KEYCODE_MEDIA_NEXT, 3300)
            assertTrue(m.remote.redialQueued)

            state(m.glasses, "info", glasses.copy(worn = false))
            m.remote.reconcile()
            service.onTaskRemoved(null)
            assertEquals(RemoteState.Paused, m.remote.state)
            assertFalse(m.remote.redialQueued)
            shadowOf(manager).setAudioDevicesForAttributes(media, ImmutableList.of(device))
            assertTrue(m.serviceActive)
            state(m.glasses, "info", glasses)
            settle()
            assertTrue(m.remote.armed)
            assertFalse(m.call.busy)
            assertEquals(next, m.call.callToken)
            m.page = Page.Camera
            m.remote.reconcile()
            assertEquals(RemoteState.Camera, m.remote.state)
            assertTrue(m.serviceActive)
            m.stopCamera()
            settle()
            assertTrue(m.remote.armed)
            assertEquals(Service.START_NOT_STICKY, service.onStartCommand(Intent("stop"), 0, 2))
            assertTrue(shadowOf(service).isStoppedBySelf)
            assertFalse(m.serviceRequested || m.remote.armed || m.options.remote)
            assertFalse(Storage(app).readOptions().remote)
        } finally {
            m.remote.deactivate(true)
            controller.destroy()
        }
    }
}
