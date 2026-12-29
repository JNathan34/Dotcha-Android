package uk.plexpoint.dotcha

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Empty local documents in the debug package. Networking stays blocked throughout. */
@RunWith(AndroidJUnit4::class)
class WebChannelTest {
    @Test fun onlyTheIsolatedTopLevelWorldCanUseTheChannel() = runBlocking {
        withTimeout(24000L) {
            withContext(Dispatchers.Main) {
                val browser = DotBrowser(ApplicationProvider.getApplicationContext<DotchaApp>()) { fail("Page lost") }
                try {
                    val view = browser.obtainView()
                    view.settings.blockNetworkLoads = true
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
