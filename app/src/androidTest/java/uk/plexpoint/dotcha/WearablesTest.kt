package uk.plexpoint.dotcha

import android.Manifest
import android.net.Uri
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.core.app.ApplicationProvider
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.inputs.types.CapturePressType
import com.meta.wearable.dat.mockdevice.MockDeviceKit
import com.meta.wearable.dat.mockdevice.api.GlassesModel
import com.meta.wearable.dat.mockdevice.api.MockDeviceKitConfig
import com.meta.wearable.dat.mockdevice.api.MockGlasses
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import java.io.File

/** Runs against Meta DAT's own simulated glasses. No Dotcha debug simulation or external service. */
@RunWith(AndroidJUnit4::class)
class WearablesTest {
    @get:Rule val bluetooth: GrantPermissionRule = GrantPermissionRule.grant(Manifest.permission.BLUETOOTH_CONNECT)
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
    private val context get() = ApplicationProvider.getApplicationContext<DotchaApp>()
    private val kit get() = MockDeviceKit.getInstance(context)
    private val failures = mutableListOf<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val glasses by lazy { MetaGlasses(context, scope, {}, { failures += it }) }
    private var presses = 0
    private val camera by lazy { MetaCamera(context, scope, glasses, { presses++; true }, { failures += it }) }
    private lateinit var pair: MockGlasses

    private fun pump(test: () -> Boolean) {
        val start = SystemClock.elapsedRealtime()
        var done = false
        while (SystemClock.elapsedRealtime() - start < 20_000L) {
            main { done = test() }
            if (done) return
            SystemClock.sleep(50)
        }
        assertTrue("State=" + glasses.registration + " info=" + glasses.info + " camera=" + camera.phase +
            " button=" + camera.shutter + " errors=" + failures, test())
    }

    private fun <T> complete(block: suspend () -> T): T {
        return runBlocking { withTimeout(35000L) { withContext(Dispatchers.Main) { block() } } }
    }

    @Before fun enable() {
        main { glasses.start() }
        assertTrue(failures.toString(), glasses.initialized)
        kit.enable(MockDeviceKitConfig(initialPermissionsGranted = true, isDevMode = true))
        pair = kit.pairGlasses(GlassesModel.RAYBAN_META).getOrThrow()
        pair.powerOn()
        pair.unfold()
        pair.don()
        pump { glasses.registered && glasses.info.available }
    }

    @After fun disable() {
        main { camera.releaseAll(); scope.cancel() }
        if (kit.isEnabled) kit.disable()
    }

    @Test fun registrationAndWearPermissionChanges() {
        assertTrue(Wearables.isDevMode)
        assertTrue(complete { glasses.checkCamera() })
        kit.permissions.set(Permission.CAMERA, PermissionStatus.Denied)
        assertFalse(complete { glasses.checkCamera() })
        pair.doff()
        pump { !glasses.info.available }
        pair.don()
        pump { glasses.info.available }
        pair.fold()
        pump { !glasses.info.available }
        pair.unfold()
        pair.don()
        pump { glasses.info.available }
        pair.powerOff()
        pump { !glasses.info.available }
    }

    @Test fun standaloneStillAndSessionReuse() {
        val bytes = simulationForDebug().shot().original
        val file = File(context.cacheDir, "fixture.jpg").apply { writeBytes(bytes) }
        pair.services.cameraCapture.setCapturedPhoto(Uri.fromFile(file))
        assertTrue(complete { glasses.checkCamera() })
        val device = glasses.info.id
        repeat(2) {
            complete { camera.open(CaptureMode.Full, true, device) }
            assertEquals(CameraPhase.Ready, camera.phase)
            val shot = complete { camera.capture(device) }
            assertFalse(shot.simulated)
            assertTrue(shot.width > 0 && shot.height > 0)
            assertTrue(shot.original.isNotEmpty())
            complete { camera.releaseAll(); camera.awaitClose() }
            assertEquals(CameraPhase.Idle, camera.phase)
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test fun previewDecodesAFrameAndTheShutterReturnsOnlyAStill() {
        val movie = File(context.cacheDir, "bars.mp4")
        instrumentation.context.assets.open("ColorBars.mp4").use { input ->
            movie.outputStream().use { output -> input.copyTo(output) }
        }
        val still = File(context.cacheDir, "still.jpg").apply { writeBytes(simulationForDebug().shot().original) }
        pair.services.camera.setCameraFeed(Uri.fromFile(movie))
        pair.services.camera.setCapturedImage(Uri.fromFile(still))
        val id = glasses.info.id
        complete { camera.open(CaptureMode.Preview, true, id) }
        pump { camera.frame != null }
        val shot = complete { camera.capture(id) }
        assertTrue(shot.preview.width > 0 && shot.preview.height > 0)
        assertFalse(shot.simulated)
        complete { camera.releaseAll(); camera.awaitClose() }
        assertNull(camera.frame)
        assertEquals(CameraPhase.Idle, camera.phase)
    }

    @Test fun shutterMustBeShortAndEnabled() {
        main { camera.enableButton(glasses.info.id) }
        pump { camera.shutter == Shutter.Ready }
        pair.services.input.capture(CapturePressType.HOLD)
        pair.services.input.capture(CapturePressType.DOUBLE_PRESS)
        pair.services.input.capture(CapturePressType.SHORT_PRESS)
        pump { presses > 0 }
        assertEquals(1, presses)
        main { camera.disableButton() }
        pair.services.input.capture(CapturePressType.SHORT_PRESS)
        SystemClock.sleep(500)
        instrumentation.waitForIdleSync()
        assertEquals(1, presses)
        assertEquals(Shutter.Off, camera.shutter)
        assertEquals(CameraPhase.Idle, camera.phase)
    }
}
