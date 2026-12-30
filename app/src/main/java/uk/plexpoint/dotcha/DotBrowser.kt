package uk.plexpoint.dotcha

import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID

data class Answer(val id: String, val sdp: String)
data class CheckTiming(val auth: Long, val profile: Long, val transfer: Long, val parallel: Boolean)
data class Uploaded(val room: String, val file: String, val timing: CheckTiming?)
data class Receipt(val room: String, val id: String, val verified: Boolean, val timing: CheckTiming?)
data class Reply(val text: String, val linked: Boolean)

interface Signaling {
    suspend fun create(dot: Dot, sdp: String): Answer
    suspend fun attach(dot: Dot, id: String)
    suspend fun stop(dot: Dot, id: String)
}

interface Photos {
    suspend fun upload(dot: Dot, operation: String, jpeg: ByteArray, expires: Long?): Uploaded
    suspend fun send(dot: Dot, operation: String, photo: Uploaded, prompt: String, expires: Long?): Receipt
    suspend fun reply(dot: Dot, operation: String, receipt: Receipt): Reply?
    fun cancelPhoto(operation: String)
}

private fun JSONObject.timing() = optJSONObject("timing")?.let { time ->
    fun ms(key: String) = (time.optDouble(key, 0.0).coerceIn(0.0, 90.0) * 1000).toLong()
    CheckTiming(ms("auth"), ms("profile"), ms("transfer"), time.optBoolean("parallel"))
}

/** One app-private cookie store. A same-origin, main-frame, isolated-world message channel
 * returns structured results only. No native component receives a password, cookie or token. */
class DotBrowser(private val app: Context, private val lost: () -> Unit) : Signaling, Photos {
    private val wrapper = MutableContextWrapper(app)
    var web by mutableStateOf<WebView?>(null)
        private set
    var origin by mutableStateOf("")
        private set
    var stage by mutableStateOf(LoginPolicy.Stage.Opening)
        private set
    var attempt by mutableIntStateOf(0)
        private set
    var busy by mutableStateOf(false)
        private set
    var issue by mutableStateOf<String?>(null)
    var needsLogin by mutableStateOf(false)
    var locked = false
        set(value) {
            field = value
            if (value) {
                navigation.cancel()
                web?.let { CookieManager.getInstance().setAcceptThirdPartyCookies(it, false) }
            }
        }
    private val navigation = SignInNavigation()
    private var port by mutableStateOf<JavaScriptReplyProxy?>(null)
    val canLoad get() = stage == LoginPolicy.Stage.Chat && origin == "chatgpt.com" && !busy && port != null
    private val pending = mutableMapOf<String, CompletableDeferred<JSONObject>>()
    private val sources by lazy {
        fun read(name: String) = app.assets.open(name).bufferedReader().use { it.readText() }
        read("Bridge.js").replace("/*SIGNAL*/", read("Signal.js")).replace("/*VISUAL*/", read("Visual.js"))
    }

    fun bind(context: Context?) { wrapper.baseContext = context ?: app }

    fun open(entry: LoginPolicy.Entry = LoginPolicy.Entry.SignIn) {
        locked = false
        issue = null
        origin = ""
        attempt++
        stage = if (entry == LoginPolicy.Entry.SignIn) LoginPolicy.Stage.Handoff else LoginPolicy.Stage.Opening
        needsLogin = false
        resetPort()
        try {
            val page = obtainView()
            busy = true
            navigation.open(page, entry)
        } catch (_: Exception) {
            busy = false
            issue = tr("Update Android System WebView to sign in securely.")
        }
    }

    internal fun obtainView(): WebView = web ?: createView().also { web = it }

    private fun createView(): WebView {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            throw UnsupportedOperationException("Isolated WebView required")
        }
        val view = WebView(wrapper)
        configureBrowser(view.settings)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, false)
        view.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest) = request.deny()
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                if (locked) return true
                if (LoginPolicy.allowedHost(request.url.toString()) == null) {
                    issue = tr("Try another sign-in method.")
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                if (web !== view) return
                val host = LoginPolicy.allowedHost(url)
                resetPort()
                if (host == null || locked) {
                    view.stopLoading()
                    busy = false
                    origin = ""
                    stage = LoginPolicy.Stage.Opening
                    if (locked) {
                        needsLogin = true
                        lost()
                    } else issue = tr("Try another sign-in method.")
                    return
                }
                issue = null
                busy = true
                origin = host
                stage = LoginPolicy.stage(url)
            }

            // A same-document return can replace /auth/... with / without
            // another onPageStarted. A history entry must never trust a new host.
            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                if (web !== view || view.url != url || origin != LoginPolicy.allowedHost(url)) return
                stage = LoginPolicy.stage(url)
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (web !== view) return
                origin = LoginPolicy.completedHost(view.url, url, view.progress) ?: return
                stage = LoginPolicy.stage(view.url)
                busy = false
                CookieManager.getInstance().flush()
                // Some versions deliver the first document-start message before WebView.url
                // changes. The isolated script announces itself again once the DOM is ready.
                if (stage == LoginPolicy.Stage.Chat && port == null) {
                    val current = attempt
                    view.postDelayed({
                        if (web === view && attempt == current && !busy && stage == LoginPolicy.Stage.Chat &&
                            port == null && issue == null) issue = tr("Reopen ChatGPT.")
                    }, 5500L)
                }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (web !== view || !request.isForMainFrame) return
                busy = false
                origin = ""
                stage = LoginPolicy.Stage.Opening
                issue = tr("Check your internet connection and retry.")
                resetPort()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view === web) {
                    navigation.cancel()
                    resetPort()
                    web = null
                    origin = ""
                    stage = LoginPolicy.Stage.Opening
                    busy = false
                    issue = tr("Reopen ChatGPT.")
                    needsLogin = true
                    locked = false
                    lost()
                }
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                return true
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD)) {
            val world = WebViewCompat.getExecutionWorld(view, "Dotcha")
            val origins = setOf("https://chatgpt.com")
            WebViewCompat.addWebMessageListener(view, "DotchaPort", origins, world) { sender, msg, source, main, proxy ->
                if (sender !== web || !main || !trusted(source) ||
                    LoginPolicy.allowedHost(sender.url) != "chatgpt.com") return@addWebMessageListener
                val data = msg.data ?: return@addWebMessageListener
                if (data.length > 280000) return@addWebMessageListener
                val response = runCatching { JSONObject(data) }.getOrNull() ?: return@addWebMessageListener
                if (response.optBoolean("ready") && !locked) {
                    port = proxy
                    if (issue == tr("Reopen ChatGPT.")) issue = null
                } else if (port === proxy) {
                    val result = response.optJSONObject("result") ?: return@addWebMessageListener
                    pending.remove(response.optString("id"))?.complete(result)
                }
            }
            WebViewCompat.addJavaScriptOnEvent(view, sources, WebViewCompat.INJECTION_EVENT_DOCUMENT_START, origins, world)
        } else {
            view.destroy()
            throw UnsupportedOperationException("Isolated WebView required")
        }
        return view
    }

    private fun trusted(source: Uri) = source.scheme == "https" && source.host == "chatgpt.com" &&
        source.userInfo == null && source.port in setOf(-1, 443)

    private fun resetPort() {
        port = null
        val requests = pending.values.toList()
        pending.clear()
        requests.forEach { it.complete(JSONObject().put("error", "interrupted")) }
    }

    fun close() {
        resetPort()
        locked = false
        val old = web
        navigation.cancel()
        web = null
        origin = ""
        stage = LoginPolicy.Stage.Opening
        busy = false
        old?.stopLoading()
        (old?.parent as? ViewGroup)?.removeView(old)
        old?.destroy()
    }

    suspend fun forget() {
        web?.clearCache(true)
        close()
        issue = null
        needsLogin = false
        val done = CompletableDeferred<Unit>()
        val data = WebStorage.getInstance()
        val cookies = CookieManager.getInstance()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
            WebStorageCompat.deleteBrowsingData(data) { done.complete(Unit) }
        } else {
            data.deleteAllData()
            cookies.removeAllCookies { done.complete(Unit) }
        }
        val cleared = withTimeoutOrNull(10000) { done.await(); true } == true
        cookies.flush()
        check(cleared && !cookies.hasCookies())
    }

    suspend fun waitForPage(): Boolean = withTimeoutOrNull(32000) {
        while (!canLoad && issue == null && (busy || origin.isEmpty() || origin == "chatgpt.com")) delay(100)
        canLoad
    } == true

    /** The signed-in document can outlive the last Activity. Use the main looper,
     * never View.post (which waits for a window when the view is detached). */
    suspend fun checkChannel() {
        web?.onResume()
        if (!perform("ready").optBoolean("ok")) throw webFailure("network", 0)
    }

    private suspend fun perform(
        action: String, dot: Dot? = null, callId: String = "", offer: String = "",
        operation: String? = null, payload: JSONObject = JSONObject()
    ): JSONObject {
        val channel = port
        if (channel == null || !canLoad || LoginPolicy.stage(web?.url) != LoginPolicy.Stage.Chat ||
            (action != "list" && !locked)) throw webFailure("login", 0)
        val id = UUID.randomUUID().toString()
        val type = when {
            action == "ready" -> "probe"
            operation == null -> "signal"
            else -> "visual"
        }
        val data = JSONObject().put("id", id).put("type", type)
            .put("action", action).put("target", dot?.target() ?: JSONObject())
            .put("callID", callId).put("offer", offer).put("operation", operation).put("payload", payload)
        val encoded = if (action == "upload") withContext(Dispatchers.Default) { data.toString() } else data.toString()
        if (port !== channel) throw webFailure("login", 0)
        val result = CompletableDeferred<JSONObject>()
        pending[id] = result
        val timeout = when (action) {
            "create", "attach" -> 77000L
            "upload" -> 46000L
            "stop" -> 32000L
            "list" -> 32000L
            else -> 16500L
        }
        try {
            val value = try {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                    channel.postMessage(encoded)
                    withTimeoutOrNull(timeout) { result.await() }
                } else throw Failure("Update Android System WebView to sign in securely.")
            } catch (c: kotlinx.coroutines.CancellationException) { throw c }
            catch (_: IllegalStateException) { null }
            if (value == null || value.optString("error") == "interrupted") {
                throw when (action) {
                    "post" -> Uncertain()
                    "create" -> webFailure("unknownCall", 0)
                    else -> webFailure("network", 0)
                }
            }
            if (value.has("error")) {
                val error = webFailure(value.optString("error"), value.optInt("status"))
                if (error.kind in listOf("login", "changed")) needsLogin = true
                throw error
            }
            return value
        } finally { pending.remove(id) }
    }

    suspend fun list(): List<Dot> {
        val page = web
        val result = perform("list").getJSONArray("dots")
        if (web !== page || !canLoad) throw webFailure("login", 0)
        if (result.length() == 0) throw Failure("No Dot found. Check your personal workspace and Dot settings in ChatGPT.")
        needsLogin = false
        val dots = List(result.length().coerceAtMost(25)) { Dot.from(result.getJSONObject(it)) }
        // Multiple Dots can leave the account chooser open indefinitely.
        // Cross-site cookies are no longer needed once the list has loaded.
        page?.let { CookieManager.getInstance().setAcceptThirdPartyCookies(it, false) }
        return dots
    }

    override suspend fun create(dot: Dot, sdp: String): Answer {
        val result = perform("create", dot, offer = sdp)
        val id = result.optString("id")
        if (!validCallId(id)) throw webFailure("unknownCall", 0)
        return Answer(id, result.optString("answer"))
    }

    override suspend fun attach(dot: Dot, id: String) {
        if (!perform("attach", dot, id).optBoolean("ok")) throw webFailure("format", 0)
    }

    override suspend fun stop(dot: Dot, id: String) {
        web?.onResume()
        if (!perform("stop", dot, id).optBoolean("ok")) throw webFailure("format", 0)
    }

    override suspend fun upload(dot: Dot, operation: String, jpeg: ByteArray, expires: Long?): Uploaded {
        val image = withContext(Dispatchers.Default) { android.util.Base64.encodeToString(jpeg, android.util.Base64.NO_WRAP) }
        val body = JSONObject().put("image", image).put("measure", "1").put("expires", expires?.toString())
        val row = perform("upload", dot, operation = operation, payload = body)
        val file = row.optString("file")
        val room = row.optString("room")
        if (!validId(file) || !validId(room)) throw webFailure("format", 0)
        return Uploaded(room, file, row.timing())
    }

    override suspend fun send(dot: Dot, operation: String, photo: Uploaded, prompt: String, expires: Long?): Receipt {
        val payload = JSONObject().put("room", photo.room).put("file", photo.file).put("question", prompt)
            .put("measure", "1").put("expires", expires?.toString())
        val row = perform("post", dot, operation = operation, payload = payload)
        if (row.optString("room") != photo.room || !validId(row.optString("id"))) throw Uncertain()
        return Receipt(photo.room, row.getString("id"), row.optBoolean("confirmed"), row.timing())
    }

    override suspend fun reply(dot: Dot, operation: String, receipt: Receipt): Reply? {
        val payload = JSONObject().put("room", receipt.room).put("message", receipt.id)
        val row = perform("reply", dot, operation = operation, payload = payload)
        return row.optString("text").takeIf { it.isNotBlank() }?.let { Reply(it.take(3000), row.optBoolean("linked")) }
    }

    override fun cancelPhoto(operation: String) {
        if (!locked || !canLoad) return
        val data = JSONObject().put("id", UUID.randomUUID().toString()).put("type", "visual")
            .put("action", "cancel").put("operation", operation)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            try { port?.postMessage(data.toString()) } catch (_: IllegalStateException) { /* Already detached */ }
        }
    }
}
