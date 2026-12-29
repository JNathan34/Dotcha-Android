package uk.plexpoint.dotcha

import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rGB-w384dp-h832dp-450dpi", shadows = [LayoutWebViewShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SignInScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    private fun screen(): WebView {
        val model = (ui.activity.application as DotchaApp).model
        val web = ui.runOnUiThread { WebView(ui.activity) }
        ui.setContent {
            DotchaTheme {
                Box(Modifier.fillMaxSize().safeDrawingPadding()) { SignInScreen(model, web) }
            }
        }
        ui.onNodeWithTag("signInViewport").assertIsDisplayed()
        ui.onNodeWithTag("loadDot").assertIsDisplayed().assertIsNotEnabled()
        val frame = ui.onNodeWithTag("signInScreen").fetchSemanticsNode().boundsInRoot
        val area = ui.onNodeWithTag("signInViewport").fetchSemanticsNode().boundsInRoot
        assertEquals(frame.width, area.width, 1f)
        assertTrue(area.height >= frame.height * 0.52f)
        ui.runOnIdle {
            assertEquals(area.width, web.width.toFloat(), 1f)
            assertEquals(area.height, web.height.toFloat(), 1f)
            assertTrue(web.isEnabled && web.isFocusable && web.isAttachedToWindow)
        }
        return web
    }

    @Test fun fullWidthAndFitTogglePreserveOneWebView() {
        val web = screen()
        val original = web.width
        val height = web.height
        val root = ui.onNodeWithTag("signInScreen").fetchSemanticsNode().boundsInRoot
        assertTrue(height > root.height * .74f)
        ui.onNodeWithTag("fitPage").assertIsDisplayed().performClick()
        ui.onNodeWithText("Actual size").assertIsDisplayed()
        ui.runOnIdle {
            assertTrue(web.width > original * 1.4 && web.height > height * 1.4)
            assertEquals(original.toFloat(), web.width * web.scaleX, 1f)
            assertTrue(web.isAttachedToWindow)
            assertNull(web.url)
        }
        ui.onNodeWithTag("fitPage").performClick()
        ui.runOnIdle { assertEquals(original, web.width) }
        ui.onNodeWithTag("signInOptions").performClick()
        ui.onNodeWithTag("signInHome").assertIsDisplayed()
        ui.onNodeWithTag("signInDirect").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "en-rGB-w320dp-h568dp-320dpi")
    fun narrowPhonesCanFitFromOptions() {
        val web = screen()
        ui.onNodeWithTag("signInOptions").performClick()
        ui.onNodeWithTag("fitPage").assertIsDisplayed().performClick()
        ui.runOnIdle { assertTrue(web.scaleX < 1) }
    }

    @Test @Config(qualifiers = "en-rGB-w832dp-h384dp-land-night-450dpi")
    fun shortLandscapeWindowPreservesThePageAndLoadButton() {
        screen()
        ui.onNodeWithTag("fitPage").assertIsDisplayed()
    }
}
