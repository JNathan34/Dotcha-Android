package uk.plexpoint.dotcha

import android.animation.ValueAnimator
import android.graphics.Bitmap
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
        DotTint.Graphite -> Triple(.72f, .72f, .72f)
        else -> Triple((rgb shr 16) / 218f, (rgb shr 8 and 255) / 218f, (rgb and 255) / 218f)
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
        Avatar(size, motion = true)
        val badge = (size * .18f).coerceIn(24.dp, 36.dp)
        val inset = (size * .105f)
        Box(Modifier.align(Alignment.BottomEnd).padding(end = inset, bottom = inset)
            .size(badge).background(colors.ink, CircleShape).border(2.dp, colors.paper, CircleShape),
            contentAlignment = Alignment.Center) {
            Glyph(Symbol.Edit, size = badge * .50f, tint = colors.paper)
        }
    }
}


private enum class PicturePage(val title: String) {
    Pet("Pet"), Face("Face"), Wear("Wear"), Motion("Motion"), Icon("Icon")
}

@Composable
internal fun PictureEditor(m: Dotcha) {
    val pictures = m.pictures
    val edit = pictures.edit
    var draft by edit.selection
    var custom by edit.custom
    var removed by edit.removals
    var decoding by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tab by rememberSaveable { mutableStateOf(PicturePage.Pet) }
    var greet by remember { mutableIntStateOf(0) }
    var pin by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val pet = pictures.pets.firstOrNull { it.key == draft.petId }
    val sheet by produceState<Bitmap?>(null, draft.petId, pictures.sheet) {
        value = null
        val id = draft.petId ?: return@produceState
        value = if (id == pictures.current.petId) pictures.sheet else withContext(Dispatchers.IO) { pictures.library.load(id) }
        if (value == null) error = "Couldn’t load this pet. Import it again."
    }
    val busy = decoding || pictures.busy
    val waiting = draft.petId != null && sheet == null
    val tabs = when {
        draft.petId != null -> listOf(PicturePage.Pet, PicturePage.Motion, PicturePage.Icon)
        draft.photo != null -> listOf(PicturePage.Pet, PicturePage.Icon)
        else -> listOf(PicturePage.Pet, PicturePage.Face, PicturePage.Wear, PicturePage.Icon)
    }
    val page = tab.takeIf { it in tabs } ?: PicturePage.Pet
    fun change(value: DotPicture) {
        if (busy) return
        error = null
        draft = value
        if (value.photo != null) custom = value
    }
    val pick = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            decoding = true
            error = null
            try {
                val result = pictures.decode(uri).copy(matchIcon = draft.matchIcon)
                custom = result
                draft = result
                tab = PicturePage.Pet
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) { error = "Couldn’t update the picture. Try another photo." }
            finally { decoding = false }
        }
    }
    val importPets = rememberLauncherForActivityResult(OpenMultipleDocuments()) { files ->
        if (files.isNotEmpty()) scope.launch {
            decoding = true
            error = null
            try {
                val added = pictures.importPets(files)
                removed = removed - added.map { it.key }.toSet()
                draft = draft.copy(petId = added.first().key, photo = null, crop = PictureCrop(), move = PetMove.Idle)
                tab = PicturePage.Pet
                greet++
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) { error = "Choose pet sheets or a pet ZIP. Maximum 20 MB per sheet and 24 pets in the library." }
            finally { decoding = false }
        }
    }
    val title = when {
        draft.photo != null -> tr("My photo")
        pet != null -> pet.name
        else -> tr(draft.shape.title)
    }
    Column(Modifier.fillMaxWidth().fillMaxHeight(.96f).navigationBarsPadding()
        .padding(horizontal = 18.dp).testTag("pictureEditor"), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(8.dp))
        TopBar(tr("Dot picture"), { if (!pictures.busy) m.back() }) {
            TextAction(tr("Save"), enabled = !busy && !waiting) {
                m.savePicture(draft, pin)
            }
        }
        if (busy) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error != null || pictures.failed) {
            Note(tr(error ?: "Couldn’t update the picture. Try another photo."), Modifier.padding(vertical = 6.dp),
                tint = colors.caution)
        }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val sideBySide = maxWidth >= 540.dp && (maxWidth > maxHeight || maxWidth >= 700.dp)
            val edge = if (sideBySide) minOf(maxWidth * .33f, maxHeight * .65f, 248.dp)
                else minOf(maxWidth * .58f, maxHeight * .27f, 212.dp)
            val preview = @Composable { modifier: Modifier ->
                CompositionLocalProvider(LocalPetSheet provides sheet, LocalPetMotion provides m.visible) {
                    PetStage(draft, title, edge, greet, busy, waiting, modifier, { greet++ },
                        { change(it) })
                }
            }
            val tools = @Composable { modifier: Modifier ->
                Column(modifier) {
                    EditorTabs(page, tabs) { tab = it }
                    key(page, draft.photo != null) {
                        Column(Modifier.fillMaxWidth().weight(1f).testTag("petControls")
                            .verticalScroll(rememberScrollState(), overscrollEffect = null)
                            .padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            when (page) {
                                PicturePage.Pet -> {
                                    if (draft.photo != null) CropControls(draft, busy, ::change)
                                    ShapeControls(draft, busy) {
                                        if (it.shape != draft.shape || !draft.builtIn) greet++
                                        change(it)
                                    }
                                    if (draft.builtIn) PalettePicker("Colour", draft.tint, busy) { change(draft.copy(tint = it)) }
                                    if (custom != null && draft.photo == null)
                                        TextAction(tr("Use my photo"), enabled = !busy) { custom?.let(::change) }
                                    Action(tr(if (draft.photo == null) "Choose photo" else "Change photo"),
                                        Modifier.fillMaxWidth().testTag("choosePicture"), Symbol.Photo, enabled = !busy,
                                        primary = false, compact = true) {
                                        try { pick.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
                                        catch (_: Exception) { error = "Couldn’t update the picture. Try another photo." }
                                    }
                                    PetCollection(pictures.pets.filter { it.key !in removed }, pet, busy, { id ->
                                        change(draft.copy(petId = id, photo = null, crop = PictureCrop(), move = PetMove.Idle))
                                        greet++
                                    }, { id ->
                                        removed = removed + id
                                        if (id == draft.petId) change(draft.asPet(draft.shape))
                                    }) {
                                        try { importPets.launch(arrayOf("image/png", "image/webp", "application/zip", "application/x-zip-compressed")) }
                                        catch (_: Exception) { error = "Couldn’t load this pet. Import it again." }
                                    }
                                    if (removed.isNotEmpty()) TextAction(tr("Undo pet removal")) { removed = emptySet() }
                                }
                                PicturePage.Face, PicturePage.Wear -> StyleChoices(page, draft, busy, ::change)
                                PicturePage.Motion -> {
                                    PickerTitle("Animation", tr(draft.move.title))
                                    MoveChoices(draft, sheet, busy, ::change)
                                }
                                PicturePage.Icon -> IconOptions(m, draft, sheet, pin, busy, { pin = it }, ::change)
                            }
                            if (page != PicturePage.Icon && draft.canMove) {
                                Group {
                                    ToggleLine(tr("Animate pet"), draft.animate, Modifier.testTag("animatePet"),
                                        enabled = !busy) { change(draft.copy(animate = it)) }
                                }
                                if (!ValueAnimator.areAnimatorsEnabled()) Note(tr("Animations are turned off in Android."))
                            }
                            if (page == PicturePage.Pet) {
                                if (draft != DotPicture()) TextAction(tr("Restore original"), enabled = !busy) {
                                    pin = false
                                    change(DotPicture())
                                }
                                Note(tr("Only on this phone. Your picture won’t be sent to ChatGPT."), center = true,
                                    modifier = Modifier.fillMaxWidth())
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                    }
                }
            }
            if (sideBySide) Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                preview(Modifier.weight(.85f).padding(end = 16.dp))
                tools(Modifier.weight(1.15f).fillMaxHeight())
            } else Column(Modifier.fillMaxSize()) {
                preview(Modifier.fillMaxWidth())
                tools(Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun PetStage(picture: DotPicture, name: String, edge: Dp, greeting: Int, busy: Boolean,
                     waiting: Boolean, modifier: Modifier, wave: () -> Unit, change: (DotPicture) -> Unit) {
    val bitmap = picture.photo
    val color = Color(picture.tint.color)
    val randomLabel = tr("Surprise me")
    val previewLabel = tr("Wave")
    val movable = picture.canMove && ValueAnimator.areAnimatorsEnabled()
    val latest by rememberUpdatedState(picture)
    Box(modifier.padding(vertical = 4.dp).clip(RoundedCornerShape(26.dp))
        .background(Brush.linearGradient(listOf(color.copy(alpha = if (colors.light) .27f else .20f), colors.panel)))
        .testTag("petStage"), contentAlignment = Alignment.Center) {
        if (waiting) Box(Modifier.size(edge), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(24.dp))
        } else if (bitmap != null) {
            CroppedPicture(picture, Modifier.padding(vertical = 6.dp).size(edge).testTag("pictureCrop")
                .semantics { contentDescription = name }
                .pointerInput(bitmap, busy) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        if (!busy) change(latest.copy(crop = latest.crop.adjust(bitmap.width, bitmap.height, zoom,
                            pan.x / size.width, pan.y / size.height)))
                    }
                })
        } else {
            val tap = if (movable && picture.animate) Modifier.clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button,
                onClickLabel = previewLabel, onClick = wave) else Modifier
            CompositionLocalProvider(LocalPicture provides picture) {
                Avatar(edge, tap.semantics { contentDescription = tr("Preview") + " · " + name }, motion = true, greeting = greeting)
            }
        }
        if (picture.builtIn) IconTap(Symbol.Shuffle, randomLabel,
            Modifier.align(Alignment.BottomStart).padding(5.dp).background(colors.paper.copy(alpha = .84f), CircleShape)
                .testTag("shufflePet"), enabled = !busy) {
            change(picture.asPet(PetShape.entries.drop(1).random()).copy(tint = DotTint.entries.random(),
                style = PetStyle(Face.entries.random(), Frames.entries.random(), Headwear.entries.random(),
                    Collar.entries.random(), Cheeks.entries.random(), DotTint.entries.random())))
            wave()
        }
        if (movable) IconTap(if (picture.animate) Symbol.Pause else Symbol.Play,
            tr(if (picture.animate) "Pause animation" else "Play animation"),
            Modifier.align(Alignment.BottomEnd).padding(5.dp).background(colors.paper.copy(alpha = .84f), CircleShape)
                .testTag("previewMotion"), enabled = !busy) {
            change(picture.copy(animate = !picture.animate))
        }
    }
}

@Composable
private fun EditorTabs(selected: PicturePage, tabs: List<PicturePage>, select: (PicturePage) -> Unit) {
    val scroll = largeText || Language.locale.language != "en"
    Row(Modifier.padding(top = 6.dp).fillMaxWidth().selectableGroup()
        .clip(RoundedCornerShape(17.dp)).background(colors.panel).padding(3.dp)
        .then(if (scroll) Modifier.horizontalScroll(rememberScrollState()) else Modifier)) {
        for (tab in tabs) {
            val active = selected == tab
            Box((if (scroll) Modifier.widthIn(min = 84.dp) else Modifier.weight(1f))
                .clip(RoundedCornerShape(14.dp)).background(if (active) colors.ink else Color.Transparent)
                .testTag("pictureTab" + tab.name).selectable(active, role = Role.Tab) { select(tab) }
                .heightIn(min = 48.dp).padding(horizontal = 9.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
                Label(tr(tab.title), size = 15, weight = FontWeight.SemiBold, color = if (active) colors.paper else colors.detail)
            }
        }
    }
}

@Composable
private fun PickerTitle(title: String, chosen: String? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Label(tr(title), Modifier.weight(1f).semantics { heading() }, size = 16, weight = FontWeight.SemiBold)
        if (chosen != null) Label(chosen, size = 14, color = colors.detail, modifier = Modifier.widthIn(max = 160.dp), maxLines = 2)
    }
}

@Composable
private fun <T> Grid(items: List<T>, columns: Int, content: @Composable (T, Dp) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
        val fit = minOf(columns, (maxWidth.value / 53f).toInt().coerceAtLeast(1))
        val count = if (fit in 4..5 && items.size == 6) 3 else fit
        val size = ((maxWidth - 6.dp * (count - 1)) / count).coerceIn(48.dp, 76.dp)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items.chunked(count).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    row.forEach { value -> Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { content(value, size) } }
                    repeat(count - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun PetTile(active: Boolean, busy: Boolean, name: String, tag: String, edge: Dp,
                    select: () -> Unit, body: @Composable () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Box(Modifier.fillMaxWidth().height(edge).clip(shape)
        .background(if (active) colors.ink.copy(alpha = .10f) else colors.panel)
        .border(if (active) 2.dp else 0.dp, if (active) colors.ink else Color.Transparent, shape)
        .selectable(active, !busy, Role.RadioButton, onClick = select).testTag(tag)
        .semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
        body()
    }
}

@Composable
private fun ShapeControls(draft: DotPicture, busy: Boolean, select: (DotPicture) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PickerTitle("Shape", if (draft.builtIn) tr(draft.shape.title) else null)
        Grid(PetShape.entries, 4) { shape, size ->
            val value = draft.asPet(shape)
            val edge = minOf(size, 65.dp)
            PetTile(draft.builtIn && shape == draft.shape, busy, tr(shape.title), "shape" + shape.name, edge,
                { select(value) }) {
                // Keep outlines legible even with large headphones or a crown
                // selected. The live preview retains the entire outfit.
                CompositionLocalProvider(LocalPicture provides value.copy(style = PetStyle())) { Avatar(edge - 4.dp) }
            }
        }
    }
}

@Composable
private fun PalettePicker(label: String, tint: DotTint, busy: Boolean, select: (DotTint) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        PickerTitle(label, tr(tint.label))
        Grid(DotTint.entries, 5) { item, _ ->
            val selected = item == tint
            val description = tr(item.label)
            val color = Color(item.color)
            Box(Modifier.size(48.dp).clip(CircleShape)
                .border(2.dp, if (selected) colors.ink else Color.Transparent, CircleShape)
                .testTag("tint" + item.name)
                .selectable(selected, !busy, Role.RadioButton) { select(item) }
                .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(38.dp).background(Brush.linearGradient(listOf(
                    lerp(color, Color.White, .28f), color, lerp(color, Color.Black, .1f))), CircleShape)
                    .border(1.dp, Color.Black.copy(alpha = .08f), CircleShape), contentAlignment = Alignment.Center) {
                    if (selected) Glyph(Symbol.Check, size = 19.dp, tint = Color.Black)
                }
            }
        }
    }
}

@Composable
private fun StyleChoices(page: PicturePage, draft: DotPicture, busy: Boolean, change: (DotPicture) -> Unit) {
    val style = draft.style
    if (draft.shape == PetShape.Classic) Note(tr("The original artwork is fixed. Choosing a detail switches to the animated cloud."))
    if (page == PicturePage.Face) {
        StylePicker("Expression", Face.entries, style.face, { it.title }, draft, busy, change) { style.copy(face = it) }
        StylePicker("Cheeks", Cheeks.entries, style.cheeks, { it.title }, draft, busy, change) { style.copy(cheeks = it) }
    } else {
        StylePicker("Eyewear", Frames.entries, style.glasses, { it.title }, draft, busy, change) { style.copy(glasses = it) }
        StylePicker("Headwear", Headwear.entries, style.hat, { it.title }, draft, busy, change) { style.copy(hat = it) }
        StylePicker("Neckwear", Collar.entries, style.collar, { it.title }, draft, busy, change) { style.copy(collar = it) }
        PalettePicker("Accessory colour", style.accent, busy) { change(draft.dressed(style.copy(accent = it))) }
    }
}

@Composable
private fun <T : Enum<T>> StylePicker(title: String, choices: List<T>, selected: T, label: (T) -> String,
                                      draft: DotPicture, busy: Boolean, change: (DotPicture) -> Unit, style: (T) -> PetStyle) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PickerTitle(title, tr(label(selected)))
        Grid(choices, if (choices.size > 6) 4 else choices.size) { item, size ->
            val value = draft.dressed(style(item))
            PetTile(item == selected, busy, tr(label(item)), title + item.name, size, { change(value) }) {
                val shown = when (item) {
                    is Face, is Cheeks -> value.style.copy(glasses = Frames.None, hat = Headwear.None, collar = Collar.None)
                    is Frames -> value.style.copy(hat = Headwear.None, collar = Collar.None)
                    is Headwear -> value.style.copy(glasses = Frames.None, collar = Collar.None)
                    else -> value.style.copy(glasses = Frames.None, hat = Headwear.None)
                }
                CompositionLocalProvider(LocalPicture provides value.copy(style = shown)) { Avatar(size - 3.dp) }
            }
        }
    }
}

@Composable
private fun CropControls(picture: DotPicture, busy: Boolean, change: (DotPicture) -> Unit) {
    val photo = requireNotNull(picture.photo)
    fun adjust(zoom: Float, dx: Float = 0f, dy: Float = 0f) {
        change(picture.copy(crop = picture.crop.adjust(photo.width, photo.height, zoom, dx, dy)))
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Note(tr("Drag to move or pinch to zoom."), center = true)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconTap(Symbol.Minus, tr("Zoom out"), enabled = !busy && picture.crop.zoom > 1f) { adjust(.8f) }
            Slider(value = picture.crop.zoom, onValueChange = { adjust(it / picture.crop.zoom) },
                modifier = Modifier.weight(1f).semantics { contentDescription = tr("Zoom") },
                enabled = !busy, valueRange = 1f..4f)
            IconTap(Symbol.Plus, tr("Zoom in"), enabled = !busy && picture.crop.zoom < 4f) { adjust(1.25f) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
            IconTap(Symbol.Back, tr("Move left"), enabled = !busy) { adjust(1f, -.08f) }
            IconTap(Symbol.Up, tr("Move up"), enabled = !busy) { adjust(1f, dy = -.08f) }
            IconTap(Symbol.Retry, tr("Reset crop"), enabled = !busy) { change(picture.copy(crop = PictureCrop())) }
            IconTap(Symbol.Down, tr("Move down"), enabled = !busy) { adjust(1f, dy = .08f) }
            IconTap(Symbol.Chevron, tr("Move right"), enabled = !busy) { adjust(1f, .08f) }
        }
    }
}

@Composable
private fun PetCollection(pets: List<PetEntry>, selected: PetEntry?, busy: Boolean,
                          choose: (String) -> Unit, remove: (String) -> Unit, add: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PickerTitle("ChatGPT & Codex pets", selected?.name)
        if (pets.isNotEmpty()) Grid(pets, 4) { pet, size ->
            PetTile(selected?.key == pet.key, busy, pet.name, "imported" + pet.key, size, { choose(pet.key) }) {
                Image(pet.preview.asImageBitmap(), null, modifier = Modifier.size(size - 6.dp))
            }
        }
        if (selected != null) TextAction(tr("Remove from library"), danger = true, enabled = !busy) { remove(selected.key) }
        Action(tr("Import pets"), Modifier.fillMaxWidth().testTag("importPets"), Symbol.Plus, enabled = !busy,
            primary = false, compact = true, action = add)
        Note(tr("Select PNG or WebP sheets (1536 × 1872 or 1536 × 2288) or a pet ZIP. Imports stay on this phone."))
    }
}

@Composable
private fun MoveChoices(draft: DotPicture, sheet: Bitmap?, busy: Boolean, select: (DotPicture) -> Unit) {
    val moves = PetMove.entries.filter { it != PetMove.Look || sheet?.height == PetLibrary.HEIGHT * 11 }
    Grid(moves, 3) { move, size ->
        PetTile(draft.move == move, busy, tr(move.title), "move" + move.name, size, { select(draft.copy(move = move)) }) {
            if (sheet != null) Canvas(Modifier.size(size - 4.dp)) {
                drawPetFrame(drawContext.canvas.nativeCanvas, sheet, move, 230L, this.size.minDimension)
            }
        }
    }
    Note(tr("The selected animation plays on Home. Your pet reacts during a call."))
}

@Composable
private fun IconOptions(m: Dotcha, draft: DotPicture, sheet: Bitmap?, pin: Boolean, busy: Boolean,
                        changePin: (Boolean) -> Unit, change: (DotPicture) -> Unit) {
    val launcher = remember(m.app) { PetLauncher(m.app) }
    val available = remember { launcher.canPin() }
    val pinned = remember { launcher.pinned() }
    Section(tr("App icon")) {
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            Box(Modifier.size(72.dp).clip(RoundedCornerShape(19.dp)).background(Color(0xff101116)),
                contentAlignment = Alignment.Center) {
                if (draft.builtIn && draft.matchIcon && draft != DotPicture() &&
                    (draft.shape != PetShape.Classic || draft.tint != DotTint.Original)) {
                    CompositionLocalProvider(LocalPicture provides DotPicture(draft.tint, shape = draft.shape)) { Avatar(70.dp) }
                } else Image(androidx.compose.ui.res.painterResource(R.drawable.dot_specs), null, Modifier.size(66.dp))
            }
            Note(tr(if (draft.builtIn) "The app drawer uses your pet’s shape and colour. Android may take a moment to update."
                else "Imported pets and photos use the original app icon. Add an exact copy to your Home screen below."),
                Modifier.weight(1f))
        }
        if (draft.builtIn) {
            DividerLine()
            ToggleLine(tr("Match app icon"), draft.matchIcon, Modifier.testTag("matchIcon"),
                enabled = !busy) { change(draft.copy(matchIcon = it)) }
        }
    }
    Section(tr("Home screen")) {
        val exact = remember(draft, sheet) { PetIcon.bitmap(m.app, draft, sheet, 192).asImageBitmap() }
        Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            Box(Modifier.size(72.dp).clip(RoundedCornerShape(19.dp)).background(Color(0xff101116)),
                contentAlignment = Alignment.Center) { Image(exact, null, Modifier.size(70.dp)) }
            Note(tr(when {
                pinned -> "Your pinned shortcut will update when you save."
                !available -> "Your launcher doesn’t support pinned shortcuts."
                else -> "Add a separate shortcut with this exact picture, including accessories. Android will ask when you save."
            }), Modifier.weight(1f))
        }
        if (available && !pinned) {
            DividerLine()
            ToggleLine(tr("Add Home screen shortcut"), pin, Modifier.testTag("pinPet"), enabled = !busy, changed = changePin)
        }
    }
    Note(tr("Icons are still images. Changing your app icon can move it on some launchers."))
}
