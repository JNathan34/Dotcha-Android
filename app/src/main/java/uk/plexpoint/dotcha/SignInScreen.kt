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
import kotlinx.coroutines.delay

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
    fun navigate(entry: LoginPolicy.Entry) {
        menu = false
        dismissKeyboard()
        fit = false
        browser.open(entry)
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
                        DropdownMenuItem(text = { Label(tr("OpenAI sign-in")) }, modifier = Modifier.testTag("signInDirect"),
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
            if (!typing && (web != null || m.simulated)) SignInActions(
                browser.stage, browser.attempt, browser.canLoad, browser.issue, m.loading, short, m.simulated,
                signIn = { navigate(LoginPolicy.Entry.SignIn) }, load = m::loadDots
            )
        }
    }
}

/** Keep recovery controls outside the website, even if its own modal is blank.
 * A delayed redirect must never replace a verification page or a partially filled form. */
@Composable
internal fun SignInActions(
    stage: LoginPolicy.Stage, attempt: Int, ready: Boolean, issue: String?,
    loading: Boolean, short: Boolean, simulated: Boolean, signIn: () -> Unit, load: () -> Unit
) {
    val waiting = !simulated && stage == LoginPolicy.Stage.Handoff
    var slow by remember(stage, attempt) { mutableStateOf(false) }
    LaunchedEffect(stage, attempt) {
        if (waiting) {
            delay(12000)
            slow = true
        }
    }
    val retry = !simulated && (slow || (issue != null && stage != LoginPolicy.Stage.Chat))
    val message = issue ?: when {
        loading -> tr("Checking your Dot…")
        simulated -> tr("Finish signing in, then load your Dot.")
        slow -> tr("Complete any browser check above. If the page is blank, retry sign-in.")
        waiting -> tr("Opening OpenAI sign-in…")
        stage == LoginPolicy.Stage.Account -> tr("Finish signing in and return to ChatGPT.")
        else -> null
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (short) 4.dp else 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        if (message != null && (!short || retry || issue != null)) {
            Note(message, Modifier.fillMaxWidth().heightIn(max = if (short) 42.dp else 80.dp)
                .verticalScroll(rememberScrollState()), center = true,
                tint = if (issue != null) colors.caution else colors.detail)
        }
        if (retry) {
            Action(tr("Retry sign-in"), Modifier.widthIn(max = 560.dp).fillMaxWidth().testTag("retrySignIn"),
                Symbol.Retry, enabled = !loading, compact = true, action = signIn)
        } else if (simulated || stage == LoginPolicy.Stage.Chat || stage == LoginPolicy.Stage.Opening) {
            Row(Modifier.widthIn(max = 560.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (!simulated && stage == LoginPolicy.Stage.Chat) {
                    Action(tr("OpenAI sign-in"), Modifier.weight(1f).testTag("openAccountForm"),
                        primary = false, enabled = !loading, compact = true, action = signIn)
                }
                Action(tr("Load my Dot"), Modifier.weight(1f).testTag("loadDot"),
                    enabled = ready || simulated, compact = short || !simulated, busy = loading, action = load)
            }
        }
    }
}
