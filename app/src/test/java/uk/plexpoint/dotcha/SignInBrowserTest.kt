package uk.plexpoint.dotcha

import android.app.Activity
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.webkit.WebSettings
import android.webkit.WebView
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.shadows.ShadowWebView

// Android delegates WebView.setFrame to Chromium. The provider in Robolectric
// 4.16 is a no-op proxy, so even after layout WebView.width is always zero.
// Apply the actual bounds assigned by the Android parent in these JVM tests.
@Implements(WebView::class)
class LayoutWebViewShadow : ShadowWebView() {
    @RealObject private lateinit var page: WebView
    @Implementation
    protected fun setFrame(left: Int, top: Int, right: Int, bottom: Int): Boolean {
        val changed = left != page.left || right != page.right || top != page.top || bottom != page.bottom
        page.left = left
        page.top = top
        page.right = right
        page.bottom = bottom
        return changed
    }
}

/** Only the host, sizing, routing and browser settings are real here. Robolectric
 * does not run Chromium. The separate device test uses a local HTML document. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rGB-w384dp-h832dp-450dpi", shadows = [LayoutWebViewShadow::class])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SignInBrowserTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup()
    private val requests = mutableListOf<String>()
    private val page = object : WebView(activity.get()) {
        override fun loadUrl(url: String) { requests += url }
    }
    private val host = SignInViewport(activity.get(), page)
    private val navigation = SignInNavigation()
    private fun geometry() = "host ${host.width}x${host.height} page ${page.width}x${page.height} " +
        "measured ${page.measuredWidth}x${page.measuredHeight} attached ${page.isAttachedToWindow} scale ${page.scaleX}"
    private fun size(width: Int, height: Int) {
        fun exact(size: Int) = View.MeasureSpec.makeMeasureSpec(size, View.MeasureSpec.EXACTLY)
        host.measure(exact(width), exact(height))
        host.layout(0, 0, width, height)
    }

    @After fun close() {
        navigation.cancel()
        activity.pause().stop().destroy()
        host.removeView(page)
        page.destroy()
    }

    @Test fun signInWaitsForVisibleLayoutAndDoesNotRestartOnResize() {
        navigation.open(page, LoginPolicy.Entry.SignIn)
        size(3, 3)
        assertTrue(requests.isEmpty())
        activity.get().setContentView(host)
        shadowOf(Looper.getMainLooper()).idle()
        size(1080, 1700)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(geometry(), listOf("https://chatgpt.com/auth/login_with?callback_path=%2F"), requests)
        host.fitPage = true
        size(1080, 700)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, requests.size)
        navigation.open(page, LoginPolicy.Entry.Home)
        assertEquals("https://chatgpt.com/", requests.last())
        assertEquals(2, requests.size)
        navigation.open(page, LoginPolicy.Entry.SignIn)
        assertEquals("The native sign-in action must escape the site modal", requests.first(), requests.last())
        assertEquals(3, requests.size)
    }

    @Test fun cancelAndRestoreSupersedeUnattachedLogin() {
        navigation.open(page, LoginPolicy.Entry.SignIn)
        navigation.cancel()
        navigation.open(page, LoginPolicy.Entry.SignIn)
        navigation.open(page, LoginPolicy.Entry.Restore)
        assertEquals(listOf("https://chatgpt.com/"), requests)
        activity.get().setContentView(host)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, requests.size)
    }

    @Test fun aDetachedHostCannotResizeThePageAfterItMoves() {
        host.fitPage = true
        size(1080, 1750)
        assertTrue(page.scaleY < 1)
        host.removeView(page)
        val hidden = SignInViewport(activity.get(), page)
        val tiny = View.MeasureSpec.makeMeasureSpec(3, View.MeasureSpec.EXACTLY)
        hidden.measure(tiny, tiny)
        hidden.layout(0, 0, 3, 3)
        assertEquals(1f, page.scaleX)
        size(2160, 790)
        assertEquals(3, page.measuredWidth)
        assertEquals(1f, page.scaleX)
        hidden.removeView(page)
    }

    @Test fun closingBetweenLayoutAndThePostedRequestPreventsNavigation() {
        navigation.open(page, LoginPolicy.Entry.SignIn)
        activity.get().setContentView(host)
        size(1080, 1640)
        navigation.cancel()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(requests.isEmpty())
    }

    @Test fun mobileViewportAndPinchZoomKeepTopLevelNavigationRestrictions() {
        val settings = page.settings
        configureBrowser(settings)
        assertTrue(settings.useWideViewPort)
        assertTrue(settings.loadWithOverviewMode)
        assertTrue(settings.builtInZoomControls)
        assertFalse(settings.displayZoomControls)
        assertTrue(settings.javaScriptEnabled && settings.domStorageEnabled)
        assertFalse(settings.javaScriptCanOpenWindowsAutomatically)
        assertFalse(settings.supportMultipleWindows())
        assertFalse(settings.allowFileAccess || settings.allowContentAccess)
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, settings.mixedContentMode)
    }

    @Test fun expandedViewportReceivesATapAtTheDisplayedPositionWithoutReplacingThePage() {
        for ((w, h) in listOf(1080 to 1770, 1080 to 880, 1440 to 2450, 960 to 1194, 2170 to 590)) {
            host.fitPage = true
            size(w, h)
            assertTrue(geometry(), page.width > w * 1.4f && page.height > h * 1.4f)
            assertEquals(w.toFloat(), page.scaleX * page.width, 1f)
            assertEquals(h.toFloat(), page.scaleY * page.height, 1f)
            var tap: Pair<Float, Float>? = null
            page.setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_DOWN) tap = event.x to event.y
                true
            }
            val x = w * .73f
            val y = h * .96f
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                val event = MotionEvent.obtain(10, 20, action, x, y, 0)
                try { assertTrue(host.dispatchTouchEvent(event)) } finally { event.recycle() }
            }
            val hit = requireNotNull(tap)
            assertEquals(page.width * .73f, hit.first, 1f)
            assertEquals(page.height * .96f, hit.second, 1f)
            host.fitPage = false
            size(w, h)
            assertEquals(w, page.width)
            assertEquals(h, page.height)
            assertEquals(1f, page.scaleY)
            assertSame(page, host.getChildAt(0))
        }
        assertTrue(requests.isEmpty())
    }
}
