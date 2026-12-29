package uk.plexpoint.dotcha

import android.graphics.Bitmap
import android.view.WindowManager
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
    @Test fun privateUpdatesSetupHasNoSavedCredentialAndCannotSubmitInvalidInput() {
        val app = ui.activity.application as DotchaApp
        val updates = app.updates
        assertFalse(updates.connected)
        assertNull(updates.pending)
        assertFalse(ui.activity.model.safeToUpdate(false))
        ui.onNodeWithTag("preferences").performClick()
        ui.onNodeWithTag("updates").performScrollTo().performClick()
        ui.onNodeWithTag("sheetUpdates").assertIsDisplayed()
        ui.onNodeWithTag("createToken").assertIsDisplayed()
        ui.onNodeWithTag("connectUpdates").assertIsNotEnabled()
        assertTrue((ui.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0)
        assertTrue(ui.activity.model.safeToUpdate(true))
        if (android.os.Build.VERSION.SDK_INT == 35) {
            val file = File("build/screens/16-updates.png")
            file.parentFile?.mkdirs()
            val bitmap = ui.onNodeWithTag("sheetUpdates").captureToImage().asAndroidBitmap()
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
        ui.onNodeWithTag("updateToken").performTextInput("not-a-token")
        ui.onNodeWithTag("connectUpdates").assertIsNotEnabled()
        ui.onNodeWithTag("updateToken").performTextClearance()
        ui.onNodeWithTag("autoUpdate").performScrollTo().assertIsOn().performClick()
        assertFalse(updates.enabled)
        ui.onNodeWithTag("autoUpdate").assertIsOff().performClick()
        assertTrue(updates.enabled)
        assertFalse(updates.connected)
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
