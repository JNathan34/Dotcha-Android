package uk.plexpoint.dotcha

import android.os.SystemClock
import android.view.MotionEvent
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Local documents in the debug package. Networking stays blocked throughout. */
@RunWith(AndroidJUnit4::class)
class WebChannelTest {
    @Test fun onlyTheChatDocumentCanLoadDotsAfterAnAccountRoundTrip() = runBlocking {
        withTimeout(24000L) {
            withContext(Dispatchers.Main) {
                val browser = DotBrowser(ApplicationProvider.getApplicationContext<DotchaApp>()) { fail("Page lost") }
                try {
                    val view = browser.obtainView()
                    view.settings.blockNetworkLoads = true
                    suspend fun visit(url: String, title: String, expected: LoginPolicy.Stage) {
                        val html = "<!doctype html><title>$title</title><p>Local navigation test</p>"
                        view.loadDataWithBaseURL(url, html, "text/html", "UTF-8", null)
                        while (view.title != title || browser.busy || browser.stage != expected) delay(40)
                        if (expected != LoginPolicy.Stage.Chat) {
                            assertFalse(browser.canLoad)
                            val failure = runCatching { browser.list() }.exceptionOrNull()
                            assertTrue(failure is Failure && failure.kind == "login")
                        }
                    }
                    visit(LoginPolicy.Entry.SignIn.url, "Entry", LoginPolicy.Stage.Handoff)
                    visit("https://auth.openai.com/log-in", "Account", LoginPolicy.Stage.Account)
                    visit("https://chatgpt.com/api/auth/callback/openai", "Return", LoginPolicy.Stage.Handoff)
                    visit(LoginPolicy.Entry.Home.url, "Workspace", LoginPolicy.Stage.Chat)
                    while (!browser.canLoad) delay(40)
                    // The WebView has no parent Activity and networking is off.
                    // A call should check the isolated channel without loading a URL.
                    assertNull(view.parent)
                    browser.locked = true
                    checkCallChannel(browser::checkChannel) { fail("Detached document stalled") }
                    browser.locked = false
                    visit("https://chatgpt.com/auth/login", "Old dialog", LoginPolicy.Stage.Handoff)
                } finally { browser.close() }
            }
        }
    }

    @Test fun aClippedPanelCanReflowAndReceiveATapWithoutReloading() = runBlocking {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            withTimeout(15000L) {
                withContext(Dispatchers.Main) {
                    lateinit var host: SignInViewport
                    lateinit var page: WebView
                    scenario.onActivity { activity ->
                        page = WebView(activity)
                        configureBrowser(page.settings)
                        page.settings.blockNetworkLoads = true
                        host = SignInViewport(activity, page)
                        activity.setContentView(host)
                    }
                    try {
                        while (page.width < 100 || page.height < 100) delay(20)
                        // The coloured panel begins just below the original viewport.
                        // The title records actual reflow and a click in Chromium.
                        val html = """
                            <!doctype html><meta name="viewport" content="width=device-width,initial-scale=1">
                            <style>body{margin:0;overflow:hidden;background:#333}
                            button{position:fixed;left:0;width:100%;height:15vh}</style>
                            <button type="button" onclick="document.title='pressed'">Test</button>
                            <script>
                              const first = innerHeight;
                              document.querySelector('button').style.top = first + 'px';
                              document.title = 'clipped';
                              onresize = () => { if (innerHeight > first * 1.35) document.title = 'fits' };
                            </script>
                        """.trimIndent()
                        page.loadDataWithBaseURL("https://example.org/", html, "text/html", "UTF-8", null)
                        while (page.title != "clipped") delay(20)
                        host.fitPage = true
                        while (page.title != "fits") delay(20)
                        val drawn = CompletableDeferred<Unit>()
                        page.postVisualStateCallback(1L, object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) { drawn.complete(Unit) }
                        })
                        drawn.await()
                        val start = SystemClock.uptimeMillis()
                        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action,
                                host.width * .5f, host.height * .77f, 0)
                            try { host.dispatchTouchEvent(event) } finally { event.recycle() }
                        }
                        while (page.title != "pressed") delay(20)
                        assertFalse(page.canGoBack())
                    } finally {
                        host.removeView(page)
                        page.destroy()
                    }
                }
            }
        }
    }

    @Test fun onlyTheIsolatedTopLevelWorldCanUseTheChannel() = runBlocking {
        withTimeout(24000L) {
            withContext(Dispatchers.Main) {
                val browser = DotBrowser(ApplicationProvider.getApplicationContext<DotchaApp>()) { fail("Page lost") }
                try {
                    val view = browser.obtainView()
                    view.settings.blockNetworkLoads = true
                    val cookies = CookieManager.getInstance()
                    assertFalse(cookies.acceptThirdPartyCookies(view))
                    browser.open()
                    assertTrue(cookies.acceptThirdPartyCookies(view))
                    browser.locked = true
                    assertFalse(cookies.acceptThirdPartyCookies(view))
                    browser.locked = false
                    val document = "<!doctype html><title>Local test</title><script>" +
                        "document.title = typeof globalThis.DotchaPort;</script>"
                    view.loadDataWithBaseURL("https://chatgpt.com/", document, "text/html", "UTF-8", null)
                    while (!browser.canLoad) delay(50)
                    assertEquals("undefined", view.title)
                    // Reaching a network failure through the isolated result channel confirms a round trip.
                    val error = runCatching { browser.list() }.exceptionOrNull()
                    assertTrue(error is Failure && error.kind == "network")
                    view.loadDataWithBaseURL("https://example.org/", document, "text/html", "UTF-8", null)
                    while (browser.canLoad) delay(50)
                    assertFalse(browser.canLoad)
                } finally { browser.close() }
            }
        }
    }
}
