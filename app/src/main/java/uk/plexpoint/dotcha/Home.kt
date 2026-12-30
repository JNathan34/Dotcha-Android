package uk.plexpoint.dotcha

import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat

@Composable
fun DotchaRoot(m: Dotcha) {
    CompositionLocalProvider(LocalOverscrollFactory provides null,
        LocalPicture provides m.pictures.current, LocalPetSheet provides m.pictures.sheet,
        LocalPetMotion provides (m.visible && m.sheet == null && m.dialog == null)) { DotchaContent(m) }
}

@Composable
private fun DotchaContent(m: Dotcha) {
    DotchaTheme {
        val activity = LocalActivity.current
        val login = m.page == Page.Login
        val web = m.browser.web
        val palette = colors
        val secure = !m.simulated && (login || m.page == Page.SavedPhoto || m.page == Page.Call ||
            m.page == Page.Camera || m.page == Page.Choose || m.page == Page.Gallery || m.sheet == Sheet.Picture)
        SideEffect {
            activity?.let {
                val controller = WindowCompat.getInsetsController(it.window, it.window.decorView)
                controller.isAppearanceLightStatusBars = palette.light
                controller.isAppearanceLightNavigationBars = palette.light
                if (secure) it.window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                else it.window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
        BackHandler(m.page != Page.Home || m.sheet != null || m.dialog != null || m.problem != null || m.restoring) { m.back() }
        Box(Modifier.fillMaxSize().background(colors.paper).safeDrawingPadding().imePadding(),
            contentAlignment = Alignment.TopCenter) {
            // Keep the isolated document alive for signaling and receipts, including outside sign-in.
            if (!login && web != null) BrowserView(web, Modifier.size(1.dp).alpha(0f), false)
            val frame = if (login) Modifier.fillMaxSize() else Modifier.widthIn(max = 600.dp)
                .fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)
            Box(frame.background(colors.paper)) {
                when (m.page) {
                    Page.Home -> Home(m)
                    Page.Login -> SignInScreen(m, web)
                    Page.Choose -> ChooseDot(m)
                    Page.Camera -> Viewfinder(m)
                    Page.SavedPhoto -> PhotoReview(m)
                    Page.Gallery -> GalleryScreen(m)
                    Page.Options -> OptionsScreen(m)
                    Page.Call -> CallScreen(m)
                }
            }
        }
        m.sheet?.let { Panel(m, it) }
        Dialogs(m)
    }
}

@Composable
fun Header(m: Dotcha, camera: Boolean = false) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Column(Modifier.weight(1f)) {
            Label("Dotcha", size = 28, weight = FontWeight.Bold, tracking = -1.0f,
                modifier = Modifier.semantics { heading() }, maxLines = 1)
            if (!camera) Note(tr("Your Dot just got eyes."), Modifier.padding(top = 1.dp))
        }
        IconTap(Symbol.Glasses, tr("Connection details"), Modifier.testTag("diagnostics"), size = 30.dp) {
            m.sheet = Sheet.Connection
        }
        IconTap(Symbol.Gear, tr("Settings"), Modifier.testTag("preferences"), size = 21.dp) { m.sheet = Sheet.Settings }
    }
}

@Composable
fun GlassesStatus(m: Dotcha) {
    val ready = m.glasses.info.available && !m.simulated
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = Modifier.semantics(mergeDescendants = true) {}) {
        Glyph(Symbol.Glasses, size = 23.dp, tint = colors.detail)
        Note(m.glassesText, center = true, size = 15, tint = if (ready) colors.ready else colors.detail)
    }
}

@Composable
private fun Home(m: Dotcha) {
    val connected = m.dot != null && !m.browser.needsLogin
    val name = m.dot?.name
    val loginExpired = m.browser.needsLogin
    val enabled = !m.glasses.registering && !m.loading && !m.cameraPending
    Column(Modifier.fillMaxSize().testTag("home"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Header(m)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val height = maxHeight
            val horizontal = height < 365.dp && maxWidth >= 430.dp && !largeText
            val tight = height < 500.dp || maxWidth < 310.dp
            val cloud = when {
                horizontal -> 70.dp
                largeText -> 100.dp
                height < 270.dp -> 90.dp
                tight -> (height * .29f).coerceIn(94.dp, 140.dp)
                else -> (height * .38f).coerceIn(126.dp, 248.dp)
            }
            val intro: @Composable () -> Unit = {
                Label(when {
                    loginExpired -> tr("Check ChatGPT connection")
                    connected -> name.orEmpty()
                    else -> tr("Call my Dot")
                }, size = if (horizontal) 20 else 28, weight = FontWeight.Bold, center = true, maxLines = 3,
                    modifier = Modifier.testTag("headline"))
                if (!horizontal || loginExpired) {
                    Spacer(Modifier.height(6.dp))
                    Note(if (loginExpired) tr("Sign in to ChatGPT and load your Dot.")
                        else tr("Look through your glasses and ask %@.", name ?: "Dot"), center = true, size = 15)
                }
                Spacer(Modifier.height(if (tight) 5.dp else 10.dp))
                GlassesStatus(m)
            }
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = height),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.height(if (tight) 2.dp else 12.dp))
                Spacer(Modifier.weight(1f))
                if (horizontal) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        EditableAvatar(m, cloud)
                        Column(horizontalAlignment = Alignment.CenterHorizontally) { intro() }
                    }
                } else {
                    EditableAvatar(m, cloud)
                    Spacer(Modifier.height(if (tight) 8.dp else 16.dp))
                    intro()
                }
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.height(if (tight) 10.dp else 26.dp))
                Group {
                    if (connected) {
                        RemoteSwitch(m, home = true)
                        DividerLine(if (largeText) 0.dp else 36.dp)
                    }
                    CameraStart(m, enabled && !m.restoring)
                    DividerLine(if (largeText) 0.dp else 36.dp)
                    RowAction(tr("Gallery"), Modifier.testTag("gallery"), Symbol.Photo,
                        enabled = enabled && !m.clips.busy && !m.restoring) { m.gallery() }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
        val notice = m.notice
        if (!notice.isNullOrBlank()) {
            Note(notice, Modifier.fillMaxWidth().clickable { m.notice = null }, center = true)
        } else if (!BuildConfig.DEBUG && m.app.updates.pending != null && !m.restoring) {
            Note(tr("Dotcha %@ is ready. Open App updates to install it.", m.app.updates.pending!!.version),
                Modifier.fillMaxWidth().clickable { m.sheet = Sheet.Updates }.padding(vertical = 6.dp), center = true)
        } else if (!connected && !m.restoring) {
            Note(tr("%@ is an unofficial app that connects to ChatGPT.", "Dotcha"), Modifier.fillMaxWidth(), center = true)
        } else if (connected && !m.simulated && !m.glasses.info.linked) {
            Note(tr("Sound may play on your phone until the glasses connect."), Modifier.fillMaxWidth(), center = true)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (m.restoring) {
                Row(Modifier.weight(1f).heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Label(tr("Checking previous Dot"))
                }
                IconTap(Symbol.Close, tr("Cancel")) { m.cancelLogin() }
            } else {
                val action = when {
                    connected -> tr("Call %@", name.orEmpty())
                    loginExpired -> tr("Sign in to ChatGPT again")
                    else -> tr("Sign in to ChatGPT")
                }
                Action(action, Modifier.weight(1f).testTag("dotVoice"),
                    if (connected) Symbol.Call else Symbol.Person, enabled = !m.cameraPending && (!connected || enabled), busy = m.loading) {
                    if (connected) m.dial() else m.openLogin()
                }
                if (connected) {
                    Row(Modifier.weight(.80f).heightIn(min = 56.dp).clip(RoundedCornerShape(18.dp))
                        .background(colors.panel).testTag("callOptions")
                        .clickable(enabled, role = Role.Button) { m.page = Page.Options }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (!largeText) Glyph(Symbol.Settings, size = 19.dp)
                        Label(tr("Call options"), Modifier.weight(1f, fill = false), size = 15,
                            weight = FontWeight.SemiBold, center = true)
                    }
                }
            }
        }
    }
}

@Composable
private fun CameraStart(m: Dotcha, enabled: Boolean) {
    var menu by remember { mutableStateOf(false) }
    val registered = m.registered
    val title = when {
        m.cameraPending -> tr("Checking camera access")
        m.glasses.registering -> tr("Finish registering in Meta AI")
        registered -> tr("Connect camera")
        else -> tr("Register glasses in Meta AI")
    }
    val stacked = largeText || m.options.mode == CaptureMode.Full && Language.locale.language != "en"
    val mode: @Composable () -> Unit = {
        Box {
            Row(Modifier.clickable(enabled, role = Role.Button) { menu = true }.heightIn(min = 48.dp).testTag("captureMode"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Note(tr(m.options.mode.title), size = 15)
                Glyph(Symbol.Mode, size = 15.dp, tint = colors.detail)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                CaptureMode.entries.forEach { option ->
                    DropdownMenuItem(text = { Label(tr(option.title)) }, onClick = {
                        m.edit(m.options.copy(mode = option))
                        menu = false
                    }, trailingIcon = { if (option == m.options.mode) Glyph(Symbol.Check, size = 18.dp) })
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            ControlTitle(title, symbol = if (registered) Symbol.Camera else Symbol.External,
                modifier = Modifier.weight(1f).testTag("start").clickable(enabled, role = Role.Button) { m.connectCamera() }
                    .heightIn(min = 48.dp).padding(vertical = 5.dp))
            if (registered && !stacked) mode()
        }
        if (stacked && registered) mode()
    }
}

@Composable
fun RemoteSwitch(m: Dotcha, home: Boolean) {
    val enabled = m.options.remote
    val ready = m.remote.armed
    val badge = when {
        !enabled -> tr("Off")
        ready && home && !m.options.continuous -> tr("One call")
        ready && home -> if (m.options.minutes == 0) tr("No limit") else tr("Standby")
        home -> tr(m.remote.state.label)
        else -> ""
    }
    val hint = when {
        !enabled -> ""
        ready -> tr("Double-tap your glasses or tap Next Track in Android media controls to call.")
        m.remote.state == RemoteState.Busy -> tr("Standby resumes when other audio stops.")
        m.remote.state == RemoteState.Paused -> ""
        m.remote.state == RemoteState.Audio -> tr("Connect your glasses and select them as the audio output in Android media controls.")
        m.remote.state == RemoteState.Microphone -> tr("Open microphone settings")
        else -> tr("Standby resumes when you put the same glasses back on and their audio reconnects.")
    }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = if (home && hint.isNotBlank()) 13.dp else 6.dp)) {
        ToggleLine(tr("Glasses remote"), enabled, Modifier.testTag(if (home) "homeRemote" else "remote"),
            icon = Symbol.Glasses, badge = badge, badgeGreen = ready, padding = 5.dp) { m.remote.switch(it) }
        if (home && hint.isNotEmpty()) {
            Note(hint, Modifier.fillMaxWidth().padding(start = if (largeText) 0.dp else 36.dp).then(
                if (m.remote.state == RemoteState.Microphone) Modifier.clickable { m.openSettings() } else Modifier))
        }
    }
}

@Composable
internal fun BrowserView(web: WebView, modifier: Modifier, interactive: Boolean, fit: Boolean = false) {
    key(web) {
        AndroidView(factory = { context ->
            (web.parent as? ViewGroup)?.removeView(web)
            SignInViewport(context, web)
        }, modifier = modifier, onReset = null, onRelease = { host ->
            // The app's signing and call channel outlives the activity. Detach
            // the old host without destroying a page already in a newer host.
            if (web.parent === host) host.removeView(web)
        }, update = { host ->
            host.fitPage = fit
            web.importantForAccessibility = if (interactive) View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            web.isFocusable = interactive
            web.isFocusableInTouchMode = interactive
            web.isEnabled = interactive
            if (!interactive) web.clearFocus()
        })
    }
}

@Composable
fun AccountMenu(m: Dotcha) {
    var show by remember { mutableStateOf(false) }
    Box {
        IconTap(Symbol.More, tr("Account settings"), Modifier.testTag("accountMenu"), 22.dp) { show = true }
        DropdownMenu(expanded = show, onDismissRequest = { show = false }) {
            if (m.dots.size > 1 && m.page != Page.Choose)
                DropdownMenuItem(text = { Label(tr("My Dots")) }, onClick = { show = false; m.chooseOther() })
            DropdownMenuItem(text = { Label(tr("Recent calls")) }, onClick = { show = false; m.sheet = Sheet.Calls })
            DropdownMenuItem(text = { Label(tr("Reopen ChatGPT")) }, onClick = { show = false; m.openLogin() })
            DropdownMenuItem(text = { Label(tr("Disconnect"), color = colors.caution) }, onClick = { show = false; m.dialog = Dialog.Disconnect })
        }
    }
}

@Composable
private fun ChooseDot(m: Dotcha) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar(tr("My Dots"), m::cancelLogin) { AccountMenu(m) }
        Column(Modifier.verticalScroll(rememberScrollState()).fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(22.dp))
            Avatar(110.dp)
            Spacer(Modifier.height(18.dp))
            Label(tr("Choose a Dot to call"), size = 28, weight = FontWeight.Bold, center = true)
            Spacer(Modifier.height(12.dp))
            Note(tr("Select a Dot to open the call screen."), center = true, size = 15)
            Spacer(Modifier.height(26.dp))
            Group {
                m.dots.forEachIndexed { index, item ->
                    if (index != 0) DividerLine()
                    Row(Modifier.fillMaxWidth().testTag("dot$index").clickable(role = Role.Button) { m.select(item) }
                        .heightIn(min = 74.dp).padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Label(item.name, size = 17, weight = FontWeight.SemiBold)
                            Note(tr("Chat · ") + item.thread.takeLast(6))
                        }
                        Glyph(Symbol.Chevron, size = 16.dp, tint = colors.muted)
                    }
                }
            }
        }
    }
}
