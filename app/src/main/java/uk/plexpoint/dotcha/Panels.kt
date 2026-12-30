package uk.plexpoint.dotcha

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.window.Dialog as ComposeDialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import java.text.DateFormat
import java.util.Date

@Composable
fun TextAction(title: String, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.heightIn(min = 46.dp).clip(RoundedCornerShape(10.dp)).clickable(enabled, role = Role.Button, onClick = onClick)
        .padding(vertical = 7.dp, horizontal = 4.dp), contentAlignment = Alignment.Center) {
        Label(title, size = 15, color = if (!enabled) colors.muted else if (danger) colors.caution else colors.ink,
            weight = FontWeight.Medium, center = true)
    }
}

@Composable
fun Section(title: String, help: String = "", content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
        if (title.isNotEmpty()) Label(title, size = 15, color = colors.detail, weight = FontWeight.Medium, modifier = Modifier.padding(start = 14.dp).semantics { heading() })
        Group {
            Spacer(Modifier.height(6.dp))
            content()
            Spacer(Modifier.height(6.dp))
        }
        if (help.isNotBlank()) Note(help, Modifier.padding(horizontal = 13.dp))
    }
}

@Composable
fun ValueRow(label: String, value: String, strong: Boolean = false) {
    if (largeText || value.length > 35) Column(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Label(label, size = 15, weight = if (strong) FontWeight.SemiBold else FontWeight.Normal)
        Note(value, size = 15)
    } else Row(Modifier.fillMaxWidth().heightIn(min = 43.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Label(label, size = 15, weight = if (strong) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.weight(1f))
        Box(Modifier.widthIn(max = 160.dp)) { Note(value, size = 15) }
    }
}

/** A stationary surface with one scroll owner. Nothing at the end of a fling
 * can drag the window, stretch its contents or change its bottom inset. */
@Composable
fun Panel(m: Dotcha, sheet: Sheet) {
    val title = tr(when (sheet) {
        Sheet.Picture -> "Dot picture"
        Sheet.Settings -> "Settings"
        Sheet.Connection -> "Connection details"
        Sheet.Stats -> "Speed and battery"
        Sheet.Recovery -> "Remote recovery history"
        Sheet.Guide -> "Auto-connect glasses"
        Sheet.Tones -> "Preview sounds"
        Sheet.Calls -> "Recent calls"
        Sheet.Output -> "Bluetooth call audio"
        Sheet.Updates -> "App updates"
    })
    val pages = rememberSaveableStateHolder()
    val dismissPanel = { if (sheet == Sheet.Picture) m.back() else m.sheet = null }
    ComposeDialog(onDismissRequest = m::back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect { window?.setDimAmount(0f) }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Spacer(Modifier.matchParentSize().background(Color.Black.copy(alpha = .34f))
                .clickable(interactionSource = null, indication = null,
                onClick = dismissPanel).clearAndSetSemantics { })
            Surface(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .widthIn(max = 640.dp).fillMaxWidth().fillMaxHeight(.96f)
                .semantics { paneTitle = title; dismiss { dismissPanel(); true } },
                color = colors.paper, contentColor = colors.ink,
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)) {
                if (sheet == Sheet.Picture) {
                    PictureEditor(m)
                    return@Surface
                }
                Column(Modifier.fillMaxSize().padding(horizontal = 18.dp).navigationBarsPadding()
                    .testTag("sheet" + sheet.name), horizontalAlignment = Alignment.CenterHorizontally) {
                    // Swiping the header is deliberate. The body can only scroll.
                    val header = Modifier.pointerInput(sheet) {
                        var travel = 0f
                        detectVerticalDragGestures(onDragStart = { travel = 0f }, onDragEnd = {
                            if (travel > 64.dp.toPx()) dismissPanel()
                        }) { _, delta -> travel = (travel + delta).coerceAtLeast(0f) }
                    }
                    Column(header.fillMaxWidth().testTag("sheetHeader"), horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(9.dp))
                        Box(Modifier.size(38.dp, 5.dp).background(colors.separator, RoundedCornerShape(10.dp)))
                        TopBar(title, m::back) {
                            TextAction(tr("Done")) { m.sheet = null }
                        }
                        Spacer(Modifier.height(10.dp))
                    }
                    pages.SaveableStateProvider(sheet.name) {
                        Column(Modifier.fillMaxWidth().weight(1f).testTag("sheetScroll")
                            .verticalScroll(rememberScrollState(), overscrollEffect = null),
                            verticalArrangement = Arrangement.spacedBy(20.dp)) {
                            when (sheet) {
                                Sheet.Picture -> Unit
                                Sheet.Settings -> SettingsPanel(m)
                                Sheet.Connection -> ConnectionPanel(m)
                                Sheet.Stats -> StatsPanel(m)
                                Sheet.Recovery -> RecoveryPanel(m)
                                Sheet.Guide -> GuidePanel(m)
                                Sheet.Tones -> TonePanel(m)
                                Sheet.Calls -> CallHistory(m)
                                Sheet.Output -> OutputPanel(m)
                                Sheet.Updates -> UpdatesPanel(m)
                            }
                            Spacer(Modifier.fillMaxWidth().height(12.dp).testTag("sheetEnd"))
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DurationPicker(m: Dotcha) {
    val options = listOf(10, 30, 60, 0)
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Label(tr("Standby time"), size = 16, weight = FontWeight.Medium)
        Segment(options.map { if (it == 0) tr("No limit") else tr("%@ min", it) }, options.indexOf(m.options.minutes)) {
            m.edit(m.options.copy(minutes = options[it]))
        }
        if (m.options.minutes == 0)
            Note(tr("Music pauses standby. During playback a double-tap can skip a track. In standby, Next Track calls your Dot."))
    }
}

@Composable
fun CaptureSettings(m: Dotcha) {
    val o = m.options
    ToggleLine(tr("Quick capture"), o.quick, Modifier.testTag("quick"), Symbol.Bolt,
        subtitle = tr("Takes one photo per request. Turn off quick capture for small print.")) { m.edit(o.copy(quick = it)) }
    if (o.quick) {
        DividerLine()
        ToggleLine(tr("Keep camera connected"), o.keep, Modifier.testTag("keep"), Symbol.Camera,
            subtitle = tr("After each photo, the glasses stream a preview to your phone for 60 seconds, even when locked. Video is never saved or sent to Dot. This may use more battery.")) {
            m.edit(o.copy(keep = it))
        }
        if (o.keep) {
            DividerLine()
            ToggleLine(tr("Prepare for the first photo"), o.prepare, Modifier.testTag("prepare"), Symbol.Clock,
                subtitle = tr("When hands-free starts, the glasses camera opens even if your phone is locked. Once ready, it waits 60 seconds and takes a photo only on request.")) {
                m.edit(o.copy(prepare = it))
            }
        }
    }
    DividerLine()
    ToggleLine(tr("Send with glasses button"), o.button, Modifier.testTag("button"), Symbol.Glasses,
        subtitle = tr("Experimental · During a hands-free call, a short press on the top button takes one photo and sends it to the current Dot for a description, even while locked.")) {
        m.edit(o.copy(button = it))
    }
    DividerLine()
    Label(tr("Photo upload"), size = 16, weight = FontWeight.Medium, modifier = Modifier.padding(vertical = 12.dp))
    Segment(UploadSize.entries.map { tr(it.title) + " · " + it.edge + "px" }, o.size.ordinal, Modifier.testTag("uploadSize")) {
        m.edit(o.copy(size = UploadSize.entries[it]))
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun SettingsPanel(m: Dotcha) {
    val o = m.options
    if (m.page == Page.Home && !m.cameraPending) {
        Group {
            Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).testTag("pictureSettings")
                .clickable(role = Role.Button) { m.openPicture() },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Avatar(44.dp)
                Label(tr("Edit Dot picture"), Modifier.weight(1f), size = 17, weight = FontWeight.Medium)
                Glyph(Symbol.Chevron, size = 15.dp, tint = colors.detail)
            }
        }
    }
    Section(tr("Glasses remote"), tr("Once ready, Dotcha stays in Active apps when you swipe it away from Recents.") +
        " " + tr("Standby keeps the mic and camera off. Turn off Glasses remote to stop it.") +
        " " + tr("Hide the standby notification in Android settings. Call controls stay separate.")) {
        DurationPicker(m)
        DividerLine()
        var shown by remember { mutableStateOf(CallChannels.visible(m.app)) }
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { shown = CallChannels.visible(m.app) }
        RowAction(tr("Standby notification"), Modifier.testTag("standbyNotifications"), Symbol.External,
            value = tr(if (shown) "On" else "Off")) { m.openStandbyNotification() }
    }
    Section(tr("Auto-connect glasses")) {
        ToggleLine(tr("Auto-connect glasses"), o.autoConnect,
            subtitle = tr("Resume standby when the same glasses and Bluetooth audio reconnect.")) { m.edit(o.copy(autoConnect = it)) }
        DividerLine()
        RowAction(tr("Connect glasses"), symbol = Symbol.Glasses) { m.sheet = Sheet.Guide }
        DividerLine()
        RowAction(tr("Remote recovery history"), symbol = Symbol.Clock) { m.sheet = Sheet.Recovery }
        if (m.remote.grant != null) {
            DividerLine()
            TextAction(tr("Forget auto-start setting"), danger = true) { m.remote.forgetGrant() }
        }
    }
    if (m.page == Page.Home) {
        Section(tr("Camera"), tr("Full resolution pauses the preview for a sharper photo. Quick shot keeps it running.") +
            "\n" + tr("Meta’s live video supports up to 720p at 30 fps.")) {
            QualityControls(m)
        }
    }
    Section(tr("Sounds"), tr("This controls Dotcha’s sound effects. Voice volume stays the same.")) {
        ToggleLine(tr("Call sounds"), o.callSounds, Modifier.testTag("callSounds"), Symbol.Wave,
            subtitle = tr("A double ring repeats while connecting. Two tones rise when connected and fall when the call ends.")) {
            m.edit(o.copy(callSounds = it))
        }
        DividerLine()
        ToggleLine(tr("Quieter standby tone"), o.quiet, Modifier.testTag("quietStandby")) { m.edit(o.copy(quiet = it)) }
        DividerLine()
        Label(tr("Sound effect volume"), size = 16, weight = FontWeight.Medium, modifier = Modifier.padding(vertical = 12.dp))
        Segment(listOf("Low", "Normal", "High").map { tr(it) }, o.volume, Modifier.testTag("effectVolume")) {
            m.edit(o.copy(volume = it))
        }
        Spacer(Modifier.height(12.dp))
        DividerLine()
        RowAction(tr("Preview sounds"), Modifier.testTag("previewSounds"), Symbol.Play) { m.sheet = Sheet.Tones }
    }
    Section(tr("Hands-free")) {
        CaptureSettings(m)
    }
    Section("Dotcha", tr("%@ is an unofficial app that connects to ChatGPT.", "Dotcha")) {
        ToggleLine(tr("Show tips and examples"), !o.hints, Modifier.testTag("showTips"),
            subtitle = tr("Show extra help on the call screen, including things you can say.")) { m.edit(o.copy(hints = !it)) }
        DividerLine()
        if (!BuildConfig.DEBUG) {
            val updates = m.app.updates
            RowAction(tr("App updates"), Modifier.testTag("updates"), Symbol.Retry,
                value = updates.pending?.version ?: BuildConfig.VERSION_NAME) {
                m.sheet = Sheet.Updates
            }
            DividerLine()
        }
        RowAction(tr("Language"), symbol = Symbol.External, value = Language.locale.getDisplayLanguage(Language.locale)) { m.openAppLanguage() }
        DividerLine()
        RowAction(tr("Speed and battery"), symbol = Symbol.Bars) { m.sheet = Sheet.Stats }
        if (m.dot != null || m.browser.needsLogin || m.storage.selection != null || m.storage.signInOpened) {
            DividerLine()
            TextAction(tr("Disconnect"), true, !m.call.busy && !m.loading) { m.dialog = Dialog.Disconnect }
        }
        DividerLine()
        Box(Modifier.testTag("settingsVersion")) {
            ValueRow("Dotcha", BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")")
        }
    }
}

@Composable
private fun ConnectionPanel(m: Dotcha) {
    val g = m.glasses
    val linked = g.info
    val canChange = !m.standalone && !m.call.busy && !m.cameraPending && !g.registering
    Section(tr("Glasses")) {
        ValueRow(tr("Registration"), when {
            m.registered -> tr("Done")
            g.registering -> tr("Registering")
            else -> tr("Required")
        })
        DividerLine()
        ValueRow(tr("Status"), m.glassesText)
        if (!m.simulated && BuildConfig.META_DEVELOPMENT) {
            DividerLine()
            ValueRow(tr("Developer Mode"), tr(when (g.developerMode) {
                null -> "Not checked"
                true -> "Allowed"
                false -> "Off"
            }))
            if (g.developerMode != true) {
                Note(tr("In Meta AI, open App settings → App info. Tap App version five times to reveal Developer Mode."),
                    Modifier.padding(bottom = 6.dp))
                m.registrationIssue?.let { Note(it, tint = colors.caution) }
                TextAction(tr("Register with Meta Wearables")) { m.openMetaGuide(signUp = true) }
                TextAction(tr("Meta setup guide")) { m.openMetaGuide() }
            }
        }
        DividerLine()
        ValueRow(tr("Camera access"), if (m.simulated) tr("Allowed in demo") else when (g.allowed) {
            true -> tr("Allowed")
            false -> tr("Denied")
            null -> tr("Not checked")
        })
        DividerLine()
        ValueRow(tr("Selected mode"), tr(m.cameraMode.title))
        if (linked.updateRequired) Note(tr("Update the glasses firmware and Meta AI, then reconnect."))
        if (!m.simulated) {
            DividerLine()
            RowAction(tr("Open Meta AI"), symbol = Symbol.External) { m.openMeta() }
            if (!m.registered) {
                DividerLine()
                RowAction(tr("Register glasses in Meta AI"), symbol = Symbol.Glasses, enabled = canChange) {
                    m.sheet = null
                    m.requestRegistration()
                }
                Note(tr("You can sign in to ChatGPT without glasses."), Modifier.padding(bottom = 12.dp))
            } else {
                DividerLine()
                TextAction(tr("Unregister glasses"), true, canChange) { m.dialog = Dialog.Unregister }
            }
        }
    }
    Section(tr("Current connection"), tr("Pairing alone cannot confirm the transfer route for each photo.")) {
        ValueRow(tr("Default network"), m.network())
        DividerLine()
        ValueRow(tr("Photo transfer route"), tr("Unknown"))
        DividerLine()
        val route = remember(m.time / 2000L) { m.audio.mediaRoute() }
        ValueRow(tr("Bluetooth call audio"), route?.name ?: tr("Not connected"))
        if (!m.simulated && linked.available && route != null && canChange &&
            m.audio.binding(linked, route, m.storage.knownPair) == null) {
            Note(tr("Select this only if the audio output is your registered pair of glasses."))
            TextAction(tr("Use this audio output for my glasses")) {
                m.remote.forgetGrant()
                m.storage.knownPair = Binding(linked.id, route.address.ifBlank { route.name.lowercase(java.util.Locale.ROOT) }).key
                m.remote.reconcile()
            }
        }
    }
    if (BuildConfig.DEBUG) {
        Section(tr("Simulator"), tr("Disconnect first. Switching clears the latest photo and measurements.")) {
            ToggleLine(tr("Use simulated glasses"), m.simulated, Modifier.testTag("simulate"), enabled = canChange && m.dot == null) {
                m.useSimulation(if (it) simulationForDebug() else null)
                m.metrics.camera.clear()
            }
        }
    }
    Section(tr("Test captures"), tr("Only photos you save go to Gallery. The latest shot and up to 100 measurements stay in memory.")) {
        val rows = m.metrics.camera
        if (rows.isEmpty()) Note(tr("No photos yet."), Modifier.padding(vertical = 12.dp))
        else {
            val elapsed = rows.mapNotNull { it.duration }
            ValueRow(tr("Successful / total"), elapsed.size.toString() + " / " + rows.size)
            ValueRow(tr("Median / longest"), elapsedText(elapsed.median()) + " / " + elapsedText(elapsed.maxOrNull()))
            rows.take(100).forEach {
                DividerLine()
                ValueRow(tr(it.mode.title) + " · " + it.network, elapsedText(it.duration) + " · " + it.size / 1024 + " KB")
            }
            TextAction(tr("Clear measurements"), true) { m.metrics.camera.clear() }
        }
    }
}

@Composable
private fun GuidePanel(m: Dotcha) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Avatar(112.dp)
        Label(tr("Auto-connect glasses"), size = 22, weight = FontWeight.Bold, center = true)
        Note(tr("Resume standby when the same glasses and Bluetooth audio reconnect."), center = true, size = 15)
    }
    Section("Meta AI") {
        Note(tr("Connect your glasses in Meta AI and enable developer mode."), Modifier.padding(top = 12.dp), size = 15)
        RowAction(tr("Open Meta AI"), symbol = Symbol.External) { m.openMeta() }
    }
    Section("Dotcha") {
        Note(tr("Allow Nearby devices, microphone and notifications. Choose No limit for continuous standby.") +
            " " + tr("Once ready, Dotcha stays in Active apps when you swipe it away from Recents."),
            Modifier.padding(top = 12.dp), size = 15)
        RowAction(tr("Open Settings"), symbol = Symbol.External) { m.openSettings() }
    }
    Section(tr("Shortcut")) {
        Note(tr("Long-press the Dotcha app icon for Call Dot or Auto-connect glasses. Only Call Dot dials."),
            Modifier.padding(top = 12.dp), size = 15)
        RowAction(tr("Remote recovery history"), symbol = Symbol.Clock) { m.sheet = Sheet.Recovery }
    }
}

@Composable
private fun RecoveryPanel(m: Dotcha) {
    Section(tr("Auto-connect glasses")) {
        val row = m.remote.shortcut
        if (row != null) ValueRow(stamp(row.time), tr(row.outcome))
        else Note(tr("No shortcut runs yet"), Modifier.padding(vertical = 10.dp))
    }
    Section(tr("Last 20 events")) {
        if (m.remote.events.isEmpty()) Note(tr("No recovery events yet."), Modifier.padding(vertical = 10.dp))
        m.remote.events.forEachIndexed { i, item ->
            if (i > 0) DividerLine()
            ValueRow(stamp(item.time) + "\n" + tr(item.source), tr(item.outcome))
        }
        if (m.remote.events.isNotEmpty() || m.remote.shortcut != null)
            TextAction(tr("Clear history"), true) { m.remote.clearHistory() }
    }
}

@Composable
private fun TonePanel(m: Dotcha) {
    DisposableEffect(m) { onDispose { m.audio.stopPreview() } }
    val groups = listOf(
        "Call sounds" to listOf(Cue.Connecting, Cue.Connected, Cue.Ended),
        "Glasses remote" to listOf(Cue.Remote),
        "Hands-free" to listOf(Cue.Ready, Cue.Confirm, Cue.Capture, Cue.Sent, Cue.Stop)
    )
    groups.forEach { (name, sounds) ->
        Section(tr(name)) {
            sounds.forEachIndexed { i, cue ->
                if (i > 0) DividerLine()
                Row(Modifier.fillMaxWidth().testTag("soundRow" + cue.name)
                    .heightIn(min = 64.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Label(tr(cue.title), size = 16, weight = FontWeight.Medium)
                        Note(tr(cue.pattern))
                    }
                    PreviewButton(m, cue)
                }
            }
        }
    }
}

@Composable
private fun PreviewButton(m: Dotcha, cue: Cue) {
    val selected = m.audio.previewCue == cue
    val playing = selected && !m.audio.previewPaused
    val label = tr(when {
        playing -> "Pause %@"
        selected -> "Resume %@"
        else -> "Play %@"
    }, tr(cue.title))
    val enabled = !m.call.busy || m.call.live
    Box(Modifier.size(48.dp).testTag("sound" + cue.name).clip(CircleShape)
        .clickable(enabled, role = Role.Button) { m.audio.preview(cue, m.options) }
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(40.dp).background(if (selected) colors.ink else colors.paper, CircleShape)
            .border(1.dp, colors.separator, CircleShape), contentAlignment = Alignment.Center) {
            Glyph(if (playing) Symbol.Pause else Symbol.Play, size = if (playing) 24.dp else 19.dp,
                tint = if (!enabled) colors.muted else if (selected) colors.paper else colors.ink)
        }
    }
}

@Composable
private fun OutputPanel(m: Dotcha) {
    Section(tr("Bluetooth call audio")) {
        m.audio.devices.forEachIndexed { i, route ->
            if (i > 0) DividerLine()
            RowAction(route.name, symbol = when {
                route.id == m.audio.route?.id -> Symbol.Check
                route.bluetooth -> Symbol.Bluetooth
                else -> Symbol.Speaker
            }) { m.sheet = null; m.call.selectRoute(route) }
        }
    }
}

fun stamp(time: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, Language.locale).format(Date(time))
