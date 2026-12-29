package uk.plexpoint.dotcha

import android.graphics.Bitmap
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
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
@Config(sdk = [35], qualifiers = "en-rGB-w384dp-h832dp-450dpi", shadows = [LayoutWebViewShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SignInScreenTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun aSlowRedirectNeedsAUserTapAndNeverRestartsAnAccountForm() {
        val stage = mutableStateOf(LoginPolicy.Stage.Handoff)
        val attempt = mutableIntStateOf(1)
        var loads = 0
        ui.setContent {
            DotchaTheme {
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    SignInActions(stage.value, attempt.intValue, ready = true, issue = null,
                        loading = false, short = false, simulated = false,
                        signIn = { attempt.intValue++ }, load = { loads++ })
                }
            }
        }
        ui.onNodeWithText("Opening OpenAI sign-in…").assertIsDisplayed()
        ui.onNodeWithTag("loadDot").assertDoesNotExist()
        ui.onNodeWithTag("retrySignIn").assertDoesNotExist()
        ui.mainClock.advanceTimeBy(12500)
        ui.onNodeWithTag("retrySignIn").assertIsDisplayed()
        assertEquals(1, attempt.intValue)
        ui.onNodeWithTag("retrySignIn").performClick()
        ui.onNodeWithTag("retrySignIn").assertDoesNotExist()
        assertEquals(2, attempt.intValue)
        ui.runOnIdle { stage.value = LoginPolicy.Stage.Account }
        ui.mainClock.advanceTimeBy(15000)
        ui.onNodeWithTag("loadDot").assertDoesNotExist()
        ui.onNodeWithTag("retrySignIn").assertDoesNotExist()
        ui.runOnIdle { stage.value = LoginPolicy.Stage.Chat }
        ui.onNodeWithTag("loadDot").assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(1, loads)
        assertEquals(2, attempt.intValue)
    }

    @Test @Config(qualifiers = "en-rGB-w320dp-h568dp-320dpi")
    fun dimmedChatPageHasAnIndependentNativeSignInButton() {
        var opens = 0
        val ready = mutableStateOf(false)
        ui.setContent {
            DotchaTheme {
                Box(Modifier.background(colors.paper).testTag("returnActions")) {
                    SignInActions(LoginPolicy.Stage.Chat, 1, ready.value, null, false, false, false,
                        signIn = { opens++ }, load = { fail("Unexpected Dot lookup") })
                }
            }
        }
        ui.onNodeWithTag("loadDot").assertIsNotEnabled()
        ui.onNodeWithTag("openAccountForm").assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(1, opens)
        ui.runOnIdle { ready.value = true }
        ui.onNodeWithTag("loadDot").assertIsEnabled()
        val signIn = ui.onNodeWithTag("openAccountForm").fetchSemanticsNode().boundsInRoot
        val load = ui.onNodeWithTag("loadDot").fetchSemanticsNode().boundsInRoot
        assertTrue(signIn.right < load.left)
        val buttons = ui.onNodeWithTag("returnActions").captureToImage().asAndroidBitmap()
        val file = File("build/screens/27-sign-in-actions.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(buttons.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        ui.onNodeWithTag("openAccountForm").assertIsDisplayed().performClick()
        assertEquals(2, opens)
    }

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
        ui.onNodeWithText("OpenAI sign-in").assertIsDisplayed()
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
