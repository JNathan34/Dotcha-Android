package uk.plexpoint.dotcha

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun Thumbnail(m: Dotcha) {
    val label = tr("Latest photo")
    Box(Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(colors.panel)
        .clickable(m.latest != null && (m.cameraReady || !m.standalone), role = Role.Button) { m.reviewLatest() }
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        val shot = m.latest
        if (shot == null) Glyph(Symbol.Photo, size = 23.dp, tint = colors.muted)
        else Image(shot.preview.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
fun Viewfinder(m: Dotcha) {
    val c = m.camera
    val ready = m.cameraReady
    val mode = m.cameraMode
    val frame = if (m.simulated && mode == CaptureMode.Preview) m.mockFrame?.preview else c.frame
    val title = if (m.mockReady) tr("Ready to shoot") else tr(c.phase.title)
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Header(m, camera = true)
        Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(28.dp)).background(Color(0xff1c1c1c))
            .testTag("finder"), contentAlignment = Alignment.Center) {
            when {
                frame != null -> Image(frame.asImageBitmap(), tr("Glasses preview"), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                ready -> Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(15.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Glyph(Symbol.Camera, size = 48.dp, tint = Color.White)
                    Label(tr("Get one photo from the glasses without a preview."), size = 17, color = Color.White,
                        weight = FontWeight.Medium, center = true)
                }
                else -> CircularProgressIndicator(color = Color.White)
            }
            Row(Modifier.align(Alignment.TopStart).padding(14.dp).clip(CircleShape).background(Color.Black.copy(.6f))
                .padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Glyph(Symbol.Glasses, size = 20.dp, tint = Color.White)
                Label(if (m.simulated) tr("Simulated glasses") else m.glasses.info.name.ifBlank { tr("Glasses") },
                    size = 12, color = Color.White, weight = FontWeight.Medium, maxLines = 1)
            }
            if (ready) Label(tr("Ready in %.2f s", (c.readyTime ?: 10L) / 1000.0), size = 12, color = Color.White, weight = FontWeight.Medium,
                modifier = Modifier.align(Alignment.BottomCenter).padding(15.dp).clip(CircleShape)
                    .background(Color.Black.copy(.57f)).padding(horizontal = 11.dp, vertical = 6.dp))
            if (c.phase == CameraPhase.Capture && c.progress > 0f)
                LinearProgressIndicator({ c.progress }, Modifier.align(Alignment.BottomCenter).padding(24.dp).fillMaxWidth(), color = Color.White)
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(7.dp).background(if (ready) colors.green else colors.muted, CircleShape))
                Label(title, size = 15, weight = FontWeight.Medium, modifier = Modifier.weight(1f).testTag("cameraStatus"))
                Note(tr(mode.title))
            }
            Note(if (m.simulated) tr("Mock pairing complete") else m.glassesText, Modifier.fillMaxWidth(), center = true, size = 12)
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically) {
            Thumbnail(m)
            val shoot = tr("Take a photo with glasses")
            Box(Modifier.size(78.dp).border(3.dp, colors.ink, CircleShape).clip(CircleShape).testTag("shutter")
                .clickable(ready, role = Role.Button) { m.takeLocalPhoto() }.semantics { contentDescription = shoot },
                contentAlignment = Alignment.Center) {
                Box(Modifier.size(64.dp).background(if (ready) colors.ink else colors.ink.copy(alpha = .18f), CircleShape))
                if (!ready && c.phase != CameraPhase.Paused) CircularProgressIndicator(Modifier.size(25.dp), strokeWidth = 2.dp)
            }
            IconTap(Symbol.Stop, tr("Disconnect camera"), Modifier.size(52.dp).background(colors.panel, CircleShape)
                .testTag("stopCamera"), 20.dp) { m.stopCamera() }
        }
    }
}

@Composable
fun PhotoReview(m: Dotcha) {
    val shot = m.latest ?: return
    Column(Modifier.fillMaxSize().testTag("photoReview"), verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Label(if (shot.simulated) tr("Test photo") else tr("Received photo"),
                size = 17, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            IconTap(Symbol.Close, tr("Close")) { m.back() }
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Image(shot.preview.asImageBitmap(), tr("Received photo"),
                Modifier.fillMaxWidth().wrapContentHeight().clip(RoundedCornerShape(22.dp)), contentScale = ContentScale.Fit)
        }
        Label("${shot.width} × ${shot.height}    ${shot.original.size / 1024} KB    ${elapsedText(shot.elapsed)}",
            size = 15, center = true)
        Action(if (m.saved) tr("Saved") else tr("Save to Gallery"), Modifier.fillMaxWidth().testTag("save"),
            if (m.saved) Symbol.Check else Symbol.Save, enabled = !m.saved, busy = m.saving) { m.savePhoto() }
    }
}
