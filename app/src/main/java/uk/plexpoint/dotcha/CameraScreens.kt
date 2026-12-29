package uk.plexpoint.dotcha

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
private fun QualityMenu(label: String, value: String, icon: Symbol, tag: String, modifier: Modifier,
                        enabled: Boolean, choices: @Composable (close: () -> Unit) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
            .background(colors.panel).testTag(tag).clickable(enabled, role = Role.Button) { menu = true }
            .heightIn(min = 52.dp)
            .padding(horizontal = 11.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Glyph(icon, size = 19.dp)
            Column(Modifier.weight(1f)) {
                Note(label, size = 12)
                Label(value, size = 14, weight = FontWeight.SemiBold)
            }
            Glyph(Symbol.Down, size = 14.dp, tint = colors.detail)
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) { choices { menu = false } }
    }
}

@Composable
internal fun QualityControls(m: Dotcha, vertical: Boolean = false) {
    val o = m.options
    val enabled = !m.clips.busy && !m.takingPhoto && !m.videoPermissionPending && !m.cameraPending
    val photo: @Composable (Modifier) -> Unit = { modifier ->
        QualityMenu(tr("Photo"), tr(o.still.title), Symbol.Camera, "stillSize", modifier, enabled) { close ->
            StillSize.entries.filter { it != StillSize.Snapshot || o.mode == CaptureMode.Preview }.forEach { size ->
                DropdownMenuItem(text = { Label(tr(size.title)) },
                    trailingIcon = { if (size == o.still) Glyph(Symbol.Check) }, onClick = {
                        close()
                        m.changeCameraOptions(o.copy(still = size))
                    })
            }
        }
    }
    val video: @Composable (Modifier) -> Unit = { modifier ->
        if (o.mode == CaptureMode.Preview) {
            QualityMenu(tr("Video"), o.videoSize.width.toString() + "p · " + o.frameRate + " fps",
                Symbol.Video, "videoSize", modifier, enabled) { close ->
                VideoSize.entries.reversed().forEach { size ->
                    DropdownMenuItem(text = { Label(size.label) }, trailingIcon = { if (size == o.videoSize) Glyph(Symbol.Check) },
                        onClick = { close(); m.changeCameraOptions(o.copy(videoSize = size)) })
                }
                DividerLine()
                listOf(15, 24, 30).forEach { fps ->
                    DropdownMenuItem(text = { Label("${fps} fps") }, trailingIcon = { if (fps == o.frameRate) Glyph(Symbol.Check) },
                        onClick = { close(); m.changeCameraOptions(o.copy(frameRate = fps)) })
                }
            }
        }
    }
    if (vertical || largeText) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            photo(Modifier.fillMaxWidth())
            video(Modifier.fillMaxWidth())
        }
    } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        photo(Modifier.weight(1f))
        video(Modifier.weight(1f))
    }
}

@Composable
private fun CameraFrame(m: Dotcha, modifier: Modifier) {
    val c = m.camera
    val ready = m.cameraReady
    val frame = if (m.simulated && m.cameraMode == CaptureMode.Preview) m.mockFrame?.preview else c.frame ?: m.shutterPreview
    val size = c.frameSize
    Box(modifier.clip(RoundedCornerShape(24.dp)).background(Color(0xff151516)).testTag("finder"),
        contentAlignment = Alignment.Center) {
        when {
            frame != null -> Image(frame.asImageBitmap(), tr("Glasses preview"), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            ready && !m.takingPhoto -> Column(Modifier.padding(24.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(15.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Glyph(Symbol.Camera, size = 48.dp, tint = Color.White)
                Label(tr("Get one photo from the glasses without a preview."), size = 17, color = Color.White,
                    weight = FontWeight.Medium, center = true)
            }
            else -> CircularProgressIndicator(color = Color.White)
        }
        if (m.shutterPreview != null) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .35f)),
                contentAlignment = Alignment.Center) {
                if (c.progress > 0f) CircularProgressIndicator(progress = { c.progress }, color = Color.White)
                else CircularProgressIndicator(color = Color.White)
            }
        }
        val status = when (m.clips.phase) {
            ClipPhase.Recording -> tr("Recording") + "  " + durationText((m.time - m.clips.since).coerceAtLeast(0))
            ClipPhase.Starting -> tr("Starting video…")
            ClipPhase.Saving -> tr("Saving video…")
            ClipPhase.Idle -> if (m.takingPhoto) tr("Receiving photo") else if (m.mockReady) tr("Ready to shoot") else tr(c.phase.title)
        }
        Row(Modifier.align(Alignment.TopStart).padding(12.dp).clip(CircleShape).background(Color.Black.copy(.72f))
            .padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Box(Modifier.size(8.dp).background(if (m.clips.busy) colors.red else if (ready) colors.ready else Color.LightGray, CircleShape))
            Label(status, Modifier.testTag("cameraStatus"), size = 13, color = Color.White,
                weight = FontWeight.SemiBold, maxLines = 2)
        }
        val detail = m.notice ?: if (size != null) size.first.toString() + " × " + size.second
            else if (m.simulated) tr("Simulated glasses") else m.glassesText
        Label(detail, size = 12, color = Color.White, center = true, maxLines = 3,
            modifier = Modifier.align(Alignment.BottomCenter).padding(12.dp).clip(RoundedCornerShape(16.dp))
                .background(Color.Black.copy(.7f)).padding(horizontal = 12.dp, vertical = 5.dp))
        if (c.phase == CameraPhase.Capture && c.progress > 0f)
            LinearProgressIndicator({ c.progress }, Modifier.align(Alignment.BottomCenter).padding(8.dp).fillMaxWidth(), color = Color.White)
    }
}

@Composable
private fun CameraControls(m: Dotcha, landscape: Boolean) {
    val clip = m.clips
    val stream = m.cameraMode == CaptureMode.Preview
    val ready = m.cameraReady && !m.takingPhoto && !m.videoPermissionPending
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        if (clip.busy) {
            if (clip.phase != ClipPhase.Saving)
                Note(tr(if (m.options.sound) "Recording with sound" else "Recording without sound"), center = true)
            val stop = tr("Stop recording")
            Box(Modifier.size(76.dp).border(3.dp, colors.ink, CircleShape).clip(CircleShape).testTag("stopRecord")
                .clickable(clip.phase != ClipPhase.Saving, role = Role.Button) { m.toggleRecording() }
                .semantics { contentDescription = stop }, contentAlignment = Alignment.Center) {
                if (clip.phase == ClipPhase.Saving) CircularProgressIndicator(Modifier.size(28.dp))
                else Box(Modifier.size(33.dp).background(colors.red, RoundedCornerShape(7.dp)))
            }
            if (clip.phase != ClipPhase.Saving)
                Note(tr("Leaving the camera stops and saves your video."), center = true)
            return@Column
        }
        QualityControls(m, vertical = landscape)
        BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 84.dp), contentAlignment = Alignment.Center) {
            if (stream) {
                // Reserve the shutter plus 8 dp clearance on each side. The labels
                // can use all remaining room when the system text size is large.
                val sideWidth = ((maxWidth - 92.dp) / 2).coerceAtLeast(48.dp)
                val sound = m.options.sound
                val mic = tr("Record sound")
                Column(Modifier.align(Alignment.CenterStart).widthIn(min = minOf(64.dp, sideWidth), max = sideWidth)
                    .clip(RoundedCornerShape(12.dp)).testTag("videoSound")
                    .clickable(!m.takingPhoto && !m.videoPermissionPending, role = Role.Switch) {
                        m.changeCameraOptions(m.options.copy(sound = !sound))
                    }.semantics { contentDescription = mic
                        toggleableState = androidx.compose.ui.state.ToggleableState(sound)
                    }.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(48.dp).background(colors.panel, CircleShape), contentAlignment = Alignment.Center) {
                        Glyph(if (sound) Symbol.Mic else Symbol.Muted)
                    }
                    Note(tr(if (sound) "Sound on" else "Sound off"), size = 12, center = true)
                }
                val record = tr("Record video")
                Column(Modifier.align(Alignment.CenterEnd).widthIn(min = minOf(64.dp, sideWidth), max = sideWidth)
                    .clip(RoundedCornerShape(12.dp)).testTag("record")
                    .clickable(ready && !m.simulated, role = Role.Button) { m.toggleRecording() }
                    .semantics { contentDescription = record }.padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.size(48.dp).background(colors.panel, CircleShape), contentAlignment = Alignment.Center) {
                        Box(Modifier.size(27.dp).background(if (ready && !m.simulated) colors.red else colors.muted, CircleShape))
                    }
                    Note(tr("Record"), size = 12, center = true)
                }
            }
            val shoot = tr("Take a photo with glasses")
            Box(Modifier.size(76.dp).border(3.dp, colors.ink, CircleShape).clip(CircleShape).testTag("shutter")
                .clickable(ready, role = Role.Button) { m.takeLocalPhoto() }.semantics { contentDescription = shoot },
                contentAlignment = Alignment.Center) {
                Box(Modifier.size(62.dp).background(if (ready) colors.ink else colors.ink.copy(alpha = .18f), CircleShape))
                if (!ready && m.camera.phase != CameraPhase.Paused) CircularProgressIndicator(Modifier.size(25.dp), strokeWidth = 2.dp)
            }
        }
    }
}

@Composable
fun Viewfinder(m: Dotcha) {
    val view = LocalView.current
    LaunchedEffect(m.notice) {
        val message = m.notice ?: return@LaunchedEffect
        kotlinx.coroutines.delay(6000L)
        if (m.notice == message) m.notice = null
    }
    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconTap(Symbol.Close, tr("Disconnect camera"), Modifier.testTag("stopCamera")) { m.stopCamera() }
            Label(tr("Camera"), Modifier.weight(1f), size = 18, weight = FontWeight.SemiBold, center = true, maxLines = 1)
            IconTap(Symbol.Photo, tr("Gallery"), Modifier.testTag("cameraGallery"),
                enabled = !m.clips.busy && !m.takingPhoto && !m.videoPermissionPending) { m.gallery() }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val controlsHeight = maxHeight * .58f
            if (maxWidth >= 480.dp && maxHeight < 480.dp) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    CameraFrame(m, Modifier.weight(1f).fillMaxHeight())
                    Box(Modifier.width(250.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
                        contentAlignment = Alignment.Center) { CameraControls(m, true) }
                }
            } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                CameraFrame(m, Modifier.fillMaxWidth().weight(1f))
                Box(Modifier.heightIn(max = controlsHeight).verticalScroll(rememberScrollState())) {
                    CameraControls(m, false)
                }
            }
        }
    }
}

@Composable
fun PhotoReview(m: Dotcha) {
    val shot = m.latest ?: return
    Column(Modifier.fillMaxSize().testTag("photoReview"), verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Label(if (shot.simulated) tr("Test photo") else tr("Received photo"),
                size = 17, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            IconTap(Symbol.Rotate, tr("Rotate photo"), Modifier.testTag("rotatePhoto"),
                enabled = !m.saving && !m.saved && !m.rotating) { m.rotateLatest() }
            IconTap(Symbol.Close, tr("Close")) { m.back() }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Image(shot.preview.asImageBitmap(), tr("Received photo"),
                Modifier.fillMaxSize().clip(RoundedCornerShape(22.dp)), contentScale = ContentScale.Fit)
            if (m.rotating) CircularProgressIndicator()
        }
        Label("${shot.width} × ${shot.height}    ${shot.original.size / 1024} KB    ${elapsedText(shot.elapsed)}",
            size = 15, center = true)
        Action(if (m.saved) tr("Saved") else tr("Save to Gallery"), Modifier.fillMaxWidth().testTag("save"),
            if (m.saved) Symbol.Check else Symbol.Save, enabled = !m.saved && !m.rotating, busy = m.saving) { m.savePhoto() }
    }
}
