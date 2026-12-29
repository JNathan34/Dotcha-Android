package uk.plexpoint.dotcha

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal val LocalPicture = compositionLocalOf { DotPicture() }

internal fun DotTint.filter(): ColorFilter? {
    if (this == DotTint.Original) return null
    // Preserve the shading, transparent edges and black glasses of the original art.
    val (r, g, b) = when (this) {
        DotTint.Sky -> Triple(.70f, 1f, 1f)
        DotTint.Rose -> Triple(1.13f, .80f, .91f)
        DotTint.Peach -> Triple(1.14f, .92f, .70f)
        else -> Triple(.72f, .72f, .72f)
    }
    return ColorFilter.colorMatrix(ColorMatrix().apply {
        setToSaturation(0f)
        for (i in 0..2) {
            this[0, i] *= r
            this[1, i] *= g
            this[2, i] *= b
        }
    })
}

@Composable
internal fun CroppedPicture(picture: DotPicture, modifier: Modifier) {
    val image = remember(picture.photo) { requireNotNull(picture.photo).asImageBitmap() }
    Canvas(modifier.clip(CircleShape).background(colors.panel)) {
        val crop = picture.crop.bounds(image.width, image.height)
        drawImage(image, srcOffset = IntOffset(crop.left, crop.top),
            srcSize = IntSize(crop.width(), crop.height()),
            dstSize = IntSize(size.width.toInt(), size.height.toInt()), filterQuality = FilterQuality.Medium)
    }
}

@Composable
internal fun EditableAvatar(m: Dotcha, size: androidx.compose.ui.unit.Dp) {
    val label = tr("Edit Dot picture")
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    Box(Modifier.size(size).testTag("avatar").alpha(if (pressed) .80f else 1f)
        .clickable(interactionSource = touch, indication = null, role = Role.Button) { m.openPicture() }
        .semantics { contentDescription = label }) {
        Avatar(size)
        val badge = (size * .18f).coerceIn(24.dp, 36.dp)
        val inset = (size * .105f)
        Box(Modifier.align(Alignment.BottomEnd).padding(end = inset, bottom = inset)
            .size(badge).background(colors.ink, CircleShape).border(2.dp, colors.paper, CircleShape),
            contentAlignment = Alignment.Center) {
            Glyph(Symbol.Edit, size = badge * .50f, tint = colors.paper)
        }
    }
}

@Composable
internal fun PictureEditor(m: Dotcha) {
    val pictures = m.pictures
    val edit = pictures.edit
    var draft by edit.selection
    var custom by edit.custom
    var decoding by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val busy = decoding || pictures.busy
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            decoding = true
            error = false
            try {
                val result = pictures.decode(uri)
                custom = result
                draft = result
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) { error = true }
            finally { decoding = false }
        }
    }
    Column(Modifier.fillMaxWidth().fillMaxHeight(.94f).navigationBarsPadding().padding(horizontal = 20.dp)
        .testTag("pictureEditor"), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(10.dp))
        TopBar(tr("Dot picture"), m::back) {
            TextAction(tr("Save"), enabled = !busy) {
                pictures.save(draft) { if (m.sheet == Sheet.Picture) m.back() }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val edge = minOf(maxWidth * .8f, (maxHeight * .4f).coerceAtLeast(142.dp), 260.dp)
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState(), overscrollEffect = null)
                .padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val bitmap = draft.photo
                fun adjust(zoom: Float, dx: Float = 0f, dy: Float = 0f) {
                    if (bitmap == null || busy) return
                    draft = draft.copy(crop = draft.crop.adjust(bitmap.width, bitmap.height, zoom, dx, dy))
                    custom = draft
                }
                val name = if (bitmap == null) tr(draft.tint.label) else tr("My photo")
                if (bitmap != null) {
                    CroppedPicture(draft, Modifier.size(edge).testTag("pictureCrop")
                        .semantics { contentDescription = name }
                        .pointerInput(bitmap, busy) {
                            detectTransformGestures { _, pan, zoom, _ ->
                                adjust(zoom, pan.x / size.width, pan.y / size.height)
                            }
                        })
                    Note(tr("Drag to move or pinch to zoom."), center = true)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconTap(Symbol.Minus, tr("Zoom out"), enabled = !busy && draft.crop.zoom > 1f) { adjust(.8f) }
                        Slider(value = draft.crop.zoom, onValueChange = { adjust(it / draft.crop.zoom) },
                            modifier = Modifier.weight(1f).semantics { contentDescription = tr("Zoom") },
                            enabled = !busy, valueRange = 1f..4f)
                        IconTap(Symbol.Plus, tr("Zoom in"), enabled = !busy && draft.crop.zoom < 4f) { adjust(1.25f) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconTap(Symbol.Back, tr("Move left"), enabled = !busy) { adjust(1f, -.08f) }
                        IconTap(Symbol.Up, tr("Move up"), enabled = !busy) { adjust(1f, dy = -.08f) }
                        IconTap(Symbol.Retry, tr("Reset crop"), enabled = !busy) {
                            draft = draft.copy(crop = PictureCrop())
                            custom = draft
                        }
                        IconTap(Symbol.Down, tr("Move down"), enabled = !busy) { adjust(1f, dy = .08f) }
                        IconTap(Symbol.Chevron, tr("Move right"), enabled = !busy) { adjust(1f, .08f) }
                    }
                } else {
                    CompositionLocalProvider(LocalPicture provides draft) { Avatar(edge) }
                }
                Label(name, size = 17, weight = FontWeight.SemiBold)
                Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.SpaceBetween) {
                    DotTint.entries.forEach { tint ->
                        val selected = bitmap == null && tint == draft.tint
                        val description = tr(tint.label)
                        Box(Modifier.size(48.dp).clip(CircleShape)
                            .border(2.dp, if (selected) colors.ink else colors.separator, CircleShape)
                            .selectable(selected, !busy, Role.RadioButton) { draft = DotPicture(tint) }
                            .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
                            CompositionLocalProvider(LocalPicture provides DotPicture(tint)) { Avatar(38.dp) }
                        }
                    }
                }
                if (custom != null && bitmap == null)
                    TextAction(tr("Use my photo"), enabled = !busy) { custom?.let { draft = it } }
                Action(tr(if (bitmap == null) "Choose photo" else "Change photo"),
                    Modifier.fillMaxWidth().testTag("choosePicture"), Symbol.Photo, enabled = !busy, busy = decoding) {
                    try { pick.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
                    catch (_: Exception) { error = true }
                }
                if (busy && !decoding) CircularProgressIndicator(Modifier.size(22.dp))
                if (error || pictures.failed) Note(tr("Couldn’t update the picture. Try another photo."), tint = colors.caution)
                Note(tr("Only on this phone. Your picture won’t be sent to ChatGPT."), center = true)
                if (draft != DotPicture()) TextAction(tr("Restore original"), enabled = !busy) {
                    draft = DotPicture()
                }
                Spacer(Modifier.height(12.dp))
            }
        }
    }
}
