package uk.plexpoint.dotcha

import android.animation.ValueAnimator
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlin.math.sin

@Composable
fun OptionsScreen(m: Dotcha) {
    val dot = m.dot ?: return
    val needsLogin = m.browser.needsLogin
    Column(Modifier.fillMaxSize().testTag("options"), verticalArrangement = Arrangement.spacedBy(13.dp)) {
        TopBar(tr("Call with %@", dot.name), { m.page = Page.Home }) { AccountMenu(m) }
        Column(Modifier.weight(1f).testTag("optionsScroll").verticalScroll(rememberScrollState()).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically) {
                Avatar(if (largeText) 68.dp else 102.dp)
                Spacer(Modifier.width(17.dp))
                Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Label(dot.name, size = 22, weight = FontWeight.SemiBold, maxLines = 2)
                    Note(tr(if (needsLogin) "Please reconnect" else "Ready to call"), size = 15)
                    GlassesStatus(m)
                }
            }
            Group {
                Spacer(Modifier.height(6.dp))
                RemoteSwitch(m, false)
                if (m.options.remote) {
                    Row(Modifier.fillMaxWidth().padding(start = if (largeText) 0.dp else 36.dp, bottom = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val status = if (m.remote.armed) m.glassesText else tr(m.remote.state.label)
                        Note(status, Modifier.weight(1f), tint = if (m.remote.armed) colors.ready else colors.detail)
                        val left = if (m.options.minutes == 0) tr("No limit") else {
                            m.time
                            durationText(m.remote.remaining)
                        }
                        Note(left, tint = if (m.remote.armed) colors.ready else colors.detail)
                    }
                    DividerLine()
                    ToggleLine(tr("Continuous standby"), m.options.continuous, Modifier.testTag("continuous"), Symbol.Clock,
                        subtitle = if (m.options.hints) "" else tr("Stay ready after a remote call. Turn off for one call only."),
                        changed = m.remote::setContinuous)
                    DividerLine()
                    val grant = m.remote.activeGrant()
                    ToggleLine(tr("Auto-start hands-free"), grant, Modifier.testTag("autoHands"),
                        Symbol.Wave, enabled = !m.simulated && (grant || m.remote.armed)) {
                        if (it) m.dialog = Dialog.AutoHandsFree else m.remote.forgetGrant()
                    }
                    if (m.remote.grant != null && !grant) TextAction(tr("Forget auto-start setting")) { m.remote.forgetGrant() }
                    if (!m.options.hints) {
                        Note(tr("Once ready, Dotcha stays in Active apps when you swipe it away from Recents."))
                        Spacer(Modifier.height(9.dp))
                    }
                    Note(tr("Double-tap to call. Triple-tap to switch between continuous standby and one call. Next Track in Android media controls also calls."))
                    if (grant) Note(tr("Auto-start is saved for these glasses and Dot. After three tones, say “%@” to send one photo immediately.",
                        Commands(Language.tag).phrases.capture), Modifier.padding(top = 8.dp))
                } else {
                    DividerLine()
                    DurationPicker(m)
                    Note(tr("Enable to call with a double-tap. Mic and camera stay off during standby."))
                }
                Spacer(Modifier.height(15.dp))
            }
            RowAction(tr("Speed and battery"), symbol = Symbol.Bars, modifier = Modifier.padding(horizontal = 18.dp)) { m.sheet = Sheet.Stats }
            if (m.metrics.calls.isNotEmpty()) RowAction(tr("Recent calls"), symbol = Symbol.Clock, modifier = Modifier.padding(horizontal = 18.dp)) { m.sheet = Sheet.Calls }
            if (m.remote.state == RemoteState.Microphone) TextAction(tr("Open microphone settings")) { m.openSettings() }
        }
        Note(m.notice ?: tr("Sound may play on your phone until the glasses connect."), Modifier.fillMaxWidth(), center = true)
        Action(if (needsLogin) tr("Sign in again") else tr("Call %@", dot.name), Modifier.fillMaxWidth().testTag("dial"),
            if (needsLogin) Symbol.Person else Symbol.Call) {
            if (needsLogin) m.openLogin() else m.dial()
        }
    }
}

@Composable
private fun Portrait(m: Dotcha, compact: Boolean) {
    val c = m.call
    val size = if (compact || largeText) 62.dp else 106.dp
    val picture = LocalPicture.current
    val motion = m.visible && m.sheet == null && c.live && !c.muted && picture.animate && ValueAnimator.areAnimatorsEnabled()
    var time by remember { mutableFloatStateOf(0f) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, motion) {
        if (!motion) { time = 0f; return@LaunchedEffect }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val start = nowMs()
            while (true) {
                time = (nowMs() - start) / 1000f
                delay(42)
            }
        }
    }
    val voice by animateFloatAsState(if (c.sendingAudio) c.voice else 0f, tween(290))
    val attention by animateFloatAsState(c.mic, tween(290))
    val speaking by animateFloatAsState(if (c.sendingAudio) 1f else 0f, tween(290))
    val title = if (c.live || c.phase == CallPhase.Recovering) c.expression else c.phase.title
    val symbol = when (title) {
        "Listening" -> Symbol.Ear
        "Speaking" -> Symbol.Wave
        "Mic off" -> Symbol.Muted
        else -> Symbol.Retry
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (compact) 10.dp else 20.dp),
        modifier = Modifier.semantics(mergeDescendants = true) {}.testTag("callAvatar")) {
        Box(Modifier.size(size * 1.34f, size), contentAlignment = Alignment.Center) {
            Avatar(size, Modifier.graphicsLayer {
                val breath = sin(time * 1.85f)
                val beat = sin(time * 8f) * .65f + sin(time * 12.5f) * .35f
                transformOrigin = TransformOrigin(.5f, 1f)
                rotationZ = if (motion && !picture.canMove) (1 - speaking) * (breath * 2 - attention * 6) + voice * beat * 2.5f else 0f
                translationY = if (motion && !picture.canMove) -size.toPx() * (.018f * breath + voice * (.025f + beat * .037f) - attention * .018f) else 0f
            }, motion = motion, voice = voice)
            if (speaking > 0f) {
                Row(Modifier.fillMaxWidth().alpha(speaking), horizontalArrangement = Arrangement.SpaceBetween) {
                    for (side in listOf(-1, 1)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(size * .025f), verticalAlignment = Alignment.CenterVertically) {
                            repeat(3) { i ->
                                val wave = if (motion) sin(time * 11 + side * i * 1.2f) else 0f
                                val length = (if (i == 1) .18f else .09f) + voice * (.06f + wave * .07f)
                                Box(Modifier.size(size * .03f, size * length).background(colors.ink.copy(alpha = .68f), CircleShape))
                            }
                        }
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f, fill = false)) {
            Label(m.dot?.name ?: "Dot", size = if (compact) 17 else 22, weight = FontWeight.SemiBold, maxLines = 1)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                Glyph(symbol, size = 17.dp)
                Label(tr(title), size = 15, maxLines = 2)
            }
        }
    }
}

@Composable
fun CallScreen(m: Dotcha) {
    val call = m.call
    val vision = m.vision
    var editing by remember { mutableStateOf(false) }
    var diagnostics by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    LaunchedEffect(vision.phase) { if (vision.phase != PhotoPhase.Review) editing = false }
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val compact = editing || largeText || windowHeight < 530.dp
    Column(Modifier.fillMaxSize().testTag("call")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 46.dp), horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            Label(tr("Dot call"), size = 17, weight = FontWeight.SemiBold, center = true)
            call.since?.let {
                Spacer(Modifier.width(9.dp))
                Label(durationText(m.time - it), size = 17, color = colors.muted, weight = FontWeight.SemiBold)
            }
            if (editing) IconTap(Symbol.Check, tr("Finish editing question")) { focus.clearFocus() }
        }
        val scroll = rememberScrollState()
        LaunchedEffect(vision.phase) {
            if (vision.phase == PhotoPhase.Review || vision.phase == PhotoPhase.Confirm) scroll.scrollTo(0)
        }
        Column(Modifier.weight(1f).fillMaxWidth().testTag("callScroll").verticalScroll(scroll), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(if (compact) 2.dp else 14.dp))
            Portrait(m, compact)
            if (!editing) {
                Spacer(Modifier.height(13.dp))
                GlassesStatus(m)
            }
            Spacer(Modifier.height(if (compact) 7.dp else 14.dp))
            if (call.live) {
                VisualPanel(m, editing) { editing = it }
            } else {
                Group {
                    Column(Modifier.fillMaxWidth().padding(vertical = 26.dp), verticalArrangement = Arrangement.spacedBy(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                        Label(tr(call.phase.title), size = 17, weight = FontWeight.Medium, center = true)
                        if (call.phase == CallPhase.Recovering)
                            Note(tr("Microphone and capture paused."), center = true)
                    }
                }
            }
            val bt = m.audio.route?.bluetooth == true
            Row(Modifier.heightIn(min = 52.dp).padding(horizontal = 10.dp)
                .clickable(call.canSelectRoute && m.audio.devices.isNotEmpty(), role = Role.Button) { m.sheet = Sheet.Output },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Glyph(if (bt) Symbol.Bluetooth else Symbol.Speaker, size = 16.dp, tint = colors.detail)
                Note(if (bt) m.audio.route?.name ?: tr("Bluetooth call audio") else tr("Phone call audio"), center = true)
            }
            RowAction(tr("Speed and battery"), symbol = Symbol.Bars, modifier = Modifier.padding(horizontal = 18.dp).testTag("speed")) { m.sheet = Sheet.Stats }
            Row(Modifier.fillMaxWidth().clickable { diagnostics = !diagnostics }.heightIn(min = 52.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Label(tr("Call diagnostics"))
                Glyph(Symbol.Chevron, size = 16.dp, modifier = Modifier.graphicsLayer { rotationZ = if (diagnostics) 90f else 0f })
            }
            AnimatedVisibility(diagnostics) { CallDetails(m) }
            Spacer(Modifier.height(10.dp))
        }
        Row(Modifier.fillMaxWidth().padding(vertical = if (compact) 4.dp else 16.dp),
            horizontalArrangement = Arrangement.spacedBy(36.dp, Alignment.CenterHorizontally)) {
            val diameter = if (compact) 56.dp else 72.dp
            CallButton(if (call.muted) Symbol.Muted else Symbol.Mic, tr(if (call.muted) "Unmute" else "Mute"),
                diameter, if (call.muted) colors.ink else colors.panel, if (call.muted) colors.paper else colors.ink,
                "mute", call.canMute) { call.toggleMute() }
            CallButton(Symbol.HangUp, tr("End call"), diameter, colors.red, Color.White,
                "hangup", call.phase != CallPhase.Ending) { call.end() }
        }
    }
}

@Composable
private fun CallButton(symbol: Symbol, name: String, diameter: Dp, fill: Color, tint: Color, tag: String,
                       enabled: Boolean, action: () -> Unit) {
    Box(Modifier.size(diameter).clip(CircleShape).alpha(if (enabled) 1f else .38f).background(fill)
        .testTag(tag).clickable(enabled, role = Role.Button, onClick = action)
        .semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
        Glyph(symbol, size = if (symbol == Symbol.HangUp) 28.dp else 23.dp, tint = tint)
    }
}

@Composable
private fun VisualPanel(m: Dotcha, editing: Boolean, onEditing: (Boolean) -> Unit) {
    val v = m.vision
    val d = m.dot?.name ?: "Dot"
    val c = m.camera
    val call = m.call
    val button = Modifier.fillMaxWidth()
    val compact = m.options.hints
    Group(inset = 16.dp) {
        Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(11.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            when (v.phase) {
                PhotoPhase.Idle, PhotoPhase.Error -> {
                    if (v.handsFree) {
                        ControlTitle(tr("Hands-free on · Works while locked"), symbol = Symbol.Wave)
                        Note(tr(if (v.listening) "Listening for commands" else "Preparing next request"), center = true, tint = colors.ready)
                        if (!compact) {
                            Label(voiceExample(), weight = FontWeight.Medium, center = true)
                            Note(if (Language.locale.language == "en") "“What am I looking at?” → tone → “Take a photo”"
                                else tr("“What is this?” → tone → “Take a photo”"), center = true)
                            Note(tr("Sends one photo and your original question to %@.", d), center = true)
                            Note(tr("Say “Turn off hands-free” to stop"), center = true)
                        }
                        if (c.shutter != Shutter.Off) Note(tr(c.shutter.title), center = true)
                        if (c.until != null) {
                            val remaining = ((c.until!! - m.time) / 1000).coerceIn(0, 60)
                            Note(tr(if (c.prepared) "Camera ready · %@s left" else "Camera active · %@s left", remaining), center = true)
                            TextAction(tr("Close camera now")) { v.closePreview() }
                        } else if (c.prepared) Note(tr("Preparing camera"))
                        if (v.count > 0) Note(tr("Accepted %@ · ", v.count) +
                            tr(if (v.lastVerified == true) "Last attachment verified" else "Last attachment unverified"), center = true)
                        Action(tr("Turn off hands-free"), button.testTag("disableHands"), primary = false, compact = true) { v.stopHandsFree() }
                    } else {
                        Action(tr("Enable hands-free"), button.testTag("enableHands"), Symbol.Glasses, call.canListen && v.canCapture,
                            primary = call.canListen, compact = true, busy = v.arming) { m.dialog = Dialog.HandsFree }
                        if (!call.canListen) Note(tr("Requires registered glasses and Bluetooth call audio."), center = true, size = 15)
                        else if (!compact) Note(if (Language.locale.language == "en")
                            "Enable hands-free, wait for three tones, then say “Capture” to send one photo."
                            else tr("With hands-free on, a voice command can send a photo immediately."), center = true)
                        if (!m.registered) Note(tr("Connect your glasses in Meta AI and enable developer mode."), center = true)
                        else if (!m.simulated && !m.glasses.info.available)
                            Note(tr("Put on the glasses and check Bluetooth and Wi-Fi."), center = true)
                        else if (!m.simulated && m.glasses.allowed != true) {
                            Action(tr("Allow glasses camera access in Meta AI."), button.testTag("grantCamera"),
                                Symbol.Camera, v.canCapture, primary = false, compact = true) { v.requestAccess() }
                        }
                        val capture = v.canCapture && (m.simulated || m.glasses.allowed == true && m.glasses.info.available)
                        DualActions(tr("Take a photo"), tr("Ask by voice"), "takePhoto", "voicePhoto",
                            { v.manual() }, { m.dialog = Dialog.Voice }, enabledLeft = capture, enabledRight = capture && !call.muted && !m.simulated,
                            iconLeft = Symbol.Camera, iconRight = Symbol.Wave, primaryLeft = true)
                        Note(tr("Review the photo and question before sending."), center = true, size = 15)
                    }
                    if (v.detail.isNotBlank()) Note(v.detail, center = true, tint = if (v.phase == PhotoPhase.Error) colors.caution else colors.detail)
                }
                PhotoPhase.Listening, PhotoPhase.Confirm -> {
                    Glyph(Symbol.Wave, size = 26.dp)
                    Label(tr(v.phase.title), size = 17, weight = FontWeight.SemiBold, center = true)
                    if (v.pendingQuestion) Note(tr("Say “Take a photo” within 10 seconds. Say “Cancel” or stay silent to skip."), center = true)
                    else if (v.phase == PhotoPhase.Listening) Label(voiceExample(), center = true)
                    else {
                        Note(tr("Take one photo with the glasses? Cancels in 10 seconds."), center = true)
                        Action(tr("Take a photo"), button, Symbol.Camera, compact = true) { v.confirmOnce() }
                    }
                    Action(tr("Cancel"), button, primary = false, compact = true) { v.cancel() }
                }
                PhotoPhase.Capture, PhotoPhase.Prepare, PhotoPhase.Upload, PhotoPhase.Post -> {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp)
                    Label(tr(if (v.phase == PhotoPhase.Capture && c.phase != CameraPhase.Idle) c.phase.title else v.phase.title),
                        weight = FontWeight.Medium, center = true)
                    Action(tr(if (v.phase == PhotoPhase.Capture) "Cancel capture" else "Stop sending"),
                        button, primary = false, compact = true) { v.cancel() }
                }
                PhotoPhase.Review -> {
                    val shot = v.photo ?: return@Column
                    if (!editing) {
                        Image(shot.preview.asImageBitmap(), tr("Received photo"),
                            Modifier.heightIn(max = 174.dp).fillMaxWidth().testTag("capturedImage"), contentScale = ContentScale.Fit)
                        Note(tr(if (shot.simulated) "Simulated test photo" else "Glasses photo · JPEG"), size = 15)
                    }
                    val focus = LocalFocusManager.current
                    val label = tr("Ask about the photo")
                    TextField(v.question, { v.question = it.take(2001) },
                        Modifier.fillMaxWidth().testTag("question").onFocusChanged { onEditing(it.isFocused) }
                            .semantics { contentDescription = label },
                        textStyle = TextStyle(fontSize = 15.sp, color = colors.ink),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = colors.paper, unfocusedContainerColor = colors.paper,
                            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                        placeholder = { Label(label, color = colors.detail) }, maxLines = 5,
                        shape = RoundedCornerShape(12.dp),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
                    Label(if (v.question.length > 2000) tr("Shorten your question.") else
                        tr("Sends this photo and question to %@ in ChatGPT.", d), center = true)
                    DualActions(tr("Discard"), tr("Send photo"), "discard", "sendPhoto",
                        { v.cancel() }, { focus.clearFocus(); v.send() }, enabledRight = v.canSend)
                    Note(tr("Received %.1f s", shot.elapsed / 1000.0), size = 12)
                }
                PhotoPhase.Waiting, PhotoPhase.Received -> {
                    Glyph(Symbol.Check, size = 24.dp, tint = colors.ready)
                    Label(tr(if (v.receipt?.verified == true) "Message accepted · Photo verified" else "Message accepted · Photo unverified"),
                        weight = FontWeight.SemiBold, center = true)
                    v.acceptedAt?.let { Note(tr("Accepted %.1f s", it / 1000.0)) }
                    v.reply?.let {
                        Note(tr(if (it.linked) "Answer to photo question" else "New Dot message · Link to question unknown"), center = true)
                        Label(it.text)
                    }
                    if (v.phase == PhotoPhase.Waiting) {
                        Note(tr("Checking for new text"))
                        TextAction(tr("Stop checking")) { v.finishWaiting() }
                    } else {
                        Note(v.detail, center = true)
                        Action(tr("New photo question"), button, compact = true) { v.cancel() }
                    }
                }
            }
        }
    }
}

@Composable
private fun DualActions(left: String, right: String, tagLeft: String, tagRight: String, onLeft: () -> Unit,
                        onRight: () -> Unit, enabledLeft: Boolean = true, enabledRight: Boolean = true,
                        iconLeft: Symbol? = null, iconRight: Symbol? = null, primaryLeft: Boolean = false) {
    if (largeText) {
        Action(left, Modifier.fillMaxWidth().testTag(tagLeft), iconLeft, enabledLeft, primaryLeft, true, action = onLeft)
        Action(right, Modifier.fillMaxWidth().testTag(tagRight), iconRight, enabledRight, enabledRight, true, action = onRight)
    } else Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Action(left, Modifier.weight(1f).testTag(tagLeft), iconLeft, enabledLeft, primaryLeft, true, action = onLeft)
        Action(right, Modifier.weight(1f).testTag(tagRight), iconRight, enabledRight, enabledRight, true, action = onRight)
    }
}
