package uk.plexpoint.dotcha

import android.webkit.WebView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SignInScreen(m: Dotcha, web: WebView?) {
    val browser = m.browser
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val typing = WindowInsets.isImeVisible
    var fit by rememberSaveable { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    fun dismissKeyboard() {
        keyboard?.hide()
        focus.clearFocus()
        web?.clearFocus()
    }
    BoxWithConstraints(Modifier.fillMaxSize().testTag("signInScreen")) {
        val short = maxHeight < 480.dp
        val showFit = !m.simulated && web != null && !typing && !largeText && maxWidth >= 340.dp
        val fitLabel = tr(if (fit) "Actual size" else "Fit page")
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().background(colors.panel).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconTap(Symbol.Back, tr("Close"), Modifier.testTag("closeSignIn")) { m.cancelLogin() }
                Label(if (m.simulated) "chatgpt.com" else browser.origin.ifEmpty { tr("Opening page") },
                    size = 14, weight = FontWeight.Medium, modifier = Modifier.weight(1f)
                        .testTag("signInOrigin"), maxLines = 2)
                if (typing) TextAction(tr("Done")) { dismissKeyboard() }
                else if (showFit) {
                    Box(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                        .testTag("fitPage").clickable(enabled = !m.loading, role = Role.Button) { fit = !fit }
                        .padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                        Label(fitLabel, size = 14, weight = FontWeight.SemiBold)
                    }
                }
                if (!m.simulated) Box {
                    IconTap(Symbol.More, tr("Sign-in options"), Modifier.testTag("signInOptions"),
                        enabled = !m.loading) { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        fun navigate(entry: LoginPolicy.Entry) {
                            menu = false
                            dismissKeyboard()
                            browser.open(entry)
                        }
                        DropdownMenuItem(text = { Label(tr("Sign-in page")) }, modifier = Modifier.testTag("signInDirect"),
                            onClick = { navigate(LoginPolicy.Entry.SignIn) })
                        DropdownMenuItem(text = { Label(tr("ChatGPT home")) }, modifier = Modifier.testTag("signInHome"),
                            onClick = { navigate(LoginPolicy.Entry.Home) })
                        if (!showFit && web != null) DropdownMenuItem(text = { Label(fitLabel) },
                            modifier = Modifier.testTag("fitPage"), onClick = { menu = false; dismissKeyboard(); fit = !fit })
                        DropdownMenuItem(text = { Label(tr("Update WebView")) }, onClick = { menu = false; m.updateWebView() })
                        DropdownMenuItem(text = { Label(tr("Settings")) }, onClick = { menu = false; m.sheet = Sheet.Settings })
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth().testTag("signInViewport"), contentAlignment = Alignment.Center) {
                when {
                    m.simulated -> Note(tr("Simulator · No account connected"))
                    web != null -> BrowserView(web, Modifier.fillMaxSize(), !m.loading, fit)
                    else -> Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Action(tr("Update WebView"), Modifier.testTag("webViewUpdate"), Symbol.External) { m.updateWebView() }
                        Action(tr("Reopen"), symbol = Symbol.Retry, primary = false) { browser.open() }
                    }
                }
                if (browser.busy) LinearProgressIndicator(Modifier.align(Alignment.TopCenter).fillMaxWidth())
            }
            if (!typing) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (short) 4.dp else 10.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (!short || browser.issue != null) {
                    Note(browser.issue ?: when {
                        m.loading -> tr("Checking your Dot…")
                        m.simulated || fit -> tr("Finish signing in, then load your Dot.")
                        showFit -> tr("Page dimmed? Tap Fit page to see the whole form.")
                        else -> tr("Finish signing in and return to ChatGPT.")
                    }, Modifier.fillMaxWidth().heightIn(max = if (short) 42.dp else 80.dp)
                        .verticalScroll(rememberScrollState()), center = true,
                        tint = if (browser.issue != null) colors.caution else colors.detail)
                }
                Action(tr("Load my Dot"), Modifier.widthIn(max = 560.dp).fillMaxWidth().testTag("loadDot"), Symbol.Person,
                    enabled = browser.canLoad || m.simulated, compact = short, busy = m.loading) { m.loadDots() }
            }
        }
    }
}
