package uk.plexpoint.dotcha

import android.Manifest
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.mockdevice.MockDeviceKit
import com.meta.wearable.dat.mockdevice.api.MockDeviceKitConfig
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class RegistrationTest {
    @Test fun nearbyDevicesPermissionPrecedesSdkInitializationAndNoMetaAppHasAnActionableError() {
        val app = ApplicationProvider.getApplicationContext<DotchaApp>()
        val messages = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val glasses = MetaGlasses(app, scope, {}, { messages += it })
            shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
            glasses.start()
            assertFalse(glasses.initialized)
            shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
            glasses.start()
            assertTrue(messages.toString(), glasses.initialized)
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(glasses.info.available)
            assertFalse(glasses.registered)
            assertNull(glasses.developerMode)
            assertFalse(glasses.registering)
            assertTrue(messages.isEmpty())
            val view = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup()
            glasses.register(view.get())
            assertEquals(listOf(tr("Install Meta AI and connect your glasses first.")), messages)
            view.pause().stop().destroy()

            // Developer mode is a result of a successful Meta AI registration.
            val kit = MockDeviceKit.getInstance(app)
            kit.enable(MockDeviceKitConfig(initiallyRegistered = true, initialPermissionsGranted = true, isDevMode = true))
            try {
                repeat(50) {
                    if (!glasses.registered) {
                        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20))
                        Thread.sleep(10)
                    }
                }
                assertTrue(glasses.registration.toString(), glasses.registered)
                assertTrue(Wearables.isDevMode)
                assertEquals(true, glasses.developerMode)
                fun query(): Boolean {
                    val task = scope.async { glasses.checkCamera() }
                    repeat(200) {
                        if (!task.isCompleted) {
                            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100))
                            Thread.sleep(5)
                        }
                    }
                    assertTrue("Camera permission query did not finish", task.isCompleted)
                    return runBlocking { task.await() }
                }
                // Registered is a relationship with Meta AI. No glasses are paired in this JVM.
                assertFalse(glasses.info.available)
                assertThrows(Failure::class.java) { query() }
                assertNull(glasses.allowed)
            } finally { kit.disable() }
        } finally { scope.cancel() }
    }
}
