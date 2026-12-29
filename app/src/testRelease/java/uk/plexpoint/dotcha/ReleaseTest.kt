package uk.plexpoint.dotcha

import android.graphics.Bitmap
import android.app.job.JobScheduler
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34, 35, 36], qualifiers = "en-rGB-w384dp-h832dp-450dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReleaseTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun developerSetupIsVisibleBeforeRegistrationAndTheGuideHasAFixedDestination() {
        val model = ui.activity.model
        ui.onNodeWithTag("diagnostics").performClick()
        ui.onNodeWithText("Developer Mode").assertIsDisplayed()
        assertNull(model.glasses.developerMode)
        ui.onNodeWithText("Tap App version five times", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Register with Meta Wearables").performScrollTo().performClick()
        val signup = org.robolectric.Shadows.shadowOf(ui.activity).nextStartedActivity
        assertEquals("https://wearables.developer.meta.com/signup/landing/", signup.dataString)
        assertEquals(android.content.Intent.ACTION_VIEW, signup.action)
        ui.runOnIdle { model.back() }
        ui.onNodeWithTag("start").performClick()
        ui.onNodeWithText("Connect glasses").assertIsDisplayed().assertIsEnabled()
        ui.onNodeWithText("Open Meta AI").assertIsDisplayed()
        if (android.os.Build.VERSION.SDK_INT == 35) {
            val file = File("build/screens/26-glasses-setup.png")
            file.parentFile?.mkdirs()
            val bitmap = ui.onNode(isDialog()).captureToImage().asAndroidBitmap()
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
        ui.onNodeWithText("Meta setup guide").performScrollTo().performClick()
        val intent = org.robolectric.Shadows.shadowOf(ui.activity).nextStartedActivity
        assertEquals("https://wearables.developer.meta.com/docs/develop/", intent.dataString)
        assertEquals(android.content.Intent.ACTION_VIEW, intent.action)
        assertFalse(model.cameraPending || model.registered || model.call.busy)
    }

    @Test fun publicUpdatesStartEnabledWithoutSignInAndRespectTheSwitch() {
        val app = ui.activity.application as DotchaApp
        val updates = app.updates
        assertNotNull(app.getSystemService(JobScheduler::class.java).getPendingJob(UPDATE_JOB))
        assertNull(updates.pending)
        assertFalse(ui.activity.model.safeToUpdate(false))
        ui.onNodeWithTag("preferences").performClick()
        ui.onNodeWithTag("updates").performScrollTo().performClick()
        ui.onNodeWithTag("sheetUpdates").assertIsDisplayed()
        ui.onNodeWithTag("createToken").assertDoesNotExist()
        ui.onNodeWithTag("connectUpdates").assertDoesNotExist()
        ui.onNodeWithTag("updateToken").assertDoesNotExist()
        ui.onNodeWithTag("checkUpdates").assertIsDisplayed().assertIsEnabled()
        ui.onNodeWithText("App updates").assertIsDisplayed()
        assertTrue(ui.activity.model.safeToUpdate(true))
        if (android.os.Build.VERSION.SDK_INT == 35) {
            val file = File("build/screens/16-updates.png")
            file.parentFile?.mkdirs()
            val bitmap = ui.onNodeWithTag("sheetUpdates").captureToImage().asAndroidBitmap()
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
        ui.onNodeWithTag("autoUpdate").performScrollTo().assertIsOn().performClick()
        assertFalse(updates.enabled)
        assertNull(app.getSystemService(JobScheduler::class.java).getPendingJob(UPDATE_JOB))
        ui.onNodeWithTag("checkUpdates").assertIsEnabled()
        ui.onNodeWithTag("autoUpdate").assertIsOff().performClick()
        assertTrue(updates.enabled)
        assertNotNull(app.getSystemService(JobScheduler::class.java).getPendingJob(UPDATE_JOB))
        ui.onNodeWithTag("releasePage").performScrollTo().assertIsDisplayed()
        ui.runOnIdle { ui.activity.model.back() }
        ui.onNodeWithTag("sheetSettings").assertIsDisplayed()
        ui.onNodeWithTag("updateToken").assertDoesNotExist()
    }

    @Test fun freshReleaseCannotEnterDemoOrPlaceACall() {
        val model = ui.activity.model
        assertEquals("uk.plexpoint.dotcha", ui.activity.packageName)
        assertFalse(BuildConfig.DEBUG)
        assertNull(simulationForDebug())
        assertFalse(model.simulated || model.call.busy || model.serviceRequested)
        assertNull(model.dot)
        assertNull(model.browser.web)
        assertNull(model.latest)
        ui.onNodeWithText("Register glasses in Meta AI").assertIsDisplayed()
        ui.onNodeWithText("Sign in to ChatGPT").assertIsDisplayed()
        val api = android.os.Build.VERSION.SDK_INT
        val file = File(if (api == 35) "build/screens/15-release.png" else "build/screens/15-release-sdk$api.png")
        file.parentFile?.mkdirs()
        val bitmap = ui.onRoot().captureToImage().asAndroidBitmap()
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        ui.onNodeWithTag("diagnostics").performClick()
        ui.onNodeWithTag("sheetConnection").assertIsDisplayed()
        ui.onNodeWithText("Use simulated glasses").assertDoesNotExist()
        ui.onNodeWithText("Open Meta AI").assertIsDisplayed()
        assertFalse(model.registered)
        assertFalse(model.remote.armed)
    }
}
