package uk.plexpoint.dotcha

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import kotlin.math.ceil

@SuppressLint("SetJavaScriptEnabled")
internal fun configureBrowser(settings: WebSettings) = with(settings) {
    javaScriptEnabled = true
    domStorageEnabled = true
    // Honour the site's mobile viewport. Also fit wide identity-provider pages.
    useWideViewPort = true
    loadWithOverviewMode = true
    setSupportZoom(true)
    builtInZoomControls = true
    displayZoomControls = false
    allowFileAccess = false
    allowContentAccess = false
    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    setGeolocationEnabled(false)
    // User-initiated target=_blank links stay in the checked top-level WebView.
    setSupportMultipleWindows(false)
    javaScriptCanOpenWindowsAutomatically = false
    mediaPlaybackRequiresUserGesture = true
}

/** Wait for the first *visible* layout. A previous session may still be mounted
 * in the 1dp background host when the user chooses to sign in again. */
internal class SignInNavigation : View.OnAttachStateChangeListener {
    private var waiting: WebView? = null
    private var destination = LoginPolicy.Entry.SignIn
    private val load = Runnable {
        val page = waiting ?: return@Runnable
        if (hasViewport(page)) {
            cancel()
            page.loadUrl(destination.url)
        }
    }
    private val listener = View.OnLayoutChangeListener { view, _, _, _, _, _, _, _, _ ->
        if (view === waiting && hasViewport(view)) schedule(view)
    }
    override fun onViewAttachedToWindow(view: View) = schedule(view)
    override fun onViewDetachedFromWindow(view: View) {
        view.removeCallbacks(load)
    }
    private fun schedule(view: View) {
        view.removeCallbacks(load)
        view.post(load)
    }
    private fun hasViewport(view: View): Boolean {
        val minimum = 32 * view.resources.displayMetrics.density
        return view.isAttachedToWindow && view.width > minimum && view.height > minimum
    }

    fun open(page: WebView, entry: LoginPolicy.Entry) {
        cancel()
        page.stopLoading()
        CookieManager.getInstance().setAcceptThirdPartyCookies(page, entry.interactive)
        if (!entry.interactive || hasViewport(page)) {
            page.loadUrl(entry.url)
            return
        }
        destination = entry
        waiting = page
        page.addOnAttachStateChangeListener(this)
        page.addOnLayoutChangeListener(listener)
    }

    fun cancel() {
        waiting?.apply {
            removeOnLayoutChangeListener(listener)
            removeOnAttachStateChangeListener(this@SignInNavigation)
            removeCallbacks(load)
        }
        waiting = null
    }
}

/** Let a clipped site dialog reflow into a larger CSS viewport without a reload,
 * user-agent changes or script access to the form. Android maps touch coordinates
 * through the child transform, including after the keyboard resizes the host. */
internal class SignInViewport(context: Context) : ViewGroup(context) {
    var fitPage = false
        set(value) {
            if (field == value) return
            field = value
            requestLayout()
        }

    constructor(context: Context, page: WebView) : this(context) {
        page.pivotX = 0f
        page.pivotY = 0f
        addView(page)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)
        // The page can move between this host and the hidden call host.
        val page = getChildAt(0) ?: return
        val scale = if (fitPage) 0.7f else 1f
        page.scaleX = scale
        page.scaleY = scale
        fun expanded(size: Int) = MeasureSpec.makeMeasureSpec(ceil(size / scale).toInt(), MeasureSpec.EXACTLY)
        page.measure(expanded(width), expanded(height))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        // The physical origin must match the transform pivot in either text direction.
        getChildAt(0)?.let { it.layout(0, 0, it.measuredWidth, it.measuredHeight) }
    }
}
