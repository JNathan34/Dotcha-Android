package uk.plexpoint.dotcha

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

data class Palette(val paper: Color, val ink: Color, val detail: Color, val panel: Color,
                   val ready: Color, val light: Boolean) {
    val separator get() = ink.copy(alpha = if (light) .12f else .18f)
    val muted get() = ink.copy(alpha = .45f)
    val caution get() = if (light) Color(0xffb72a26) else Color(0xffff817d)
    val green get() = Color(0xff30c759)
    val red get() = Color(0xffff3b3b)
}
private val light = Palette(Color.White, Color.Black, Color(0xff616161), Color(0xfff4f4f6), Color(0xff146e33), true)
private val dark = Palette(Color.Black, Color.White, Color(0xffb5b5b5), Color(0xff1b1b1d), Color(0xff5ed67d), false)
private val LocalPalette = staticCompositionLocalOf { light }
val colors: Palette @Composable get() = LocalPalette.current
val largeText @Composable get() = LocalDensity.current.fontScale > 1.23f

@Composable
fun DotchaTheme(darkMode: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val p = if (darkMode) dark else light
    val scheme = (if (darkMode) darkColorScheme() else lightColorScheme()).copy(
        primary = p.ink, onPrimary = p.paper, onBackground = p.ink, background = p.paper,
        surface = p.paper, onSurface = p.ink, onSurfaceVariant = p.detail, surfaceContainer = p.panel,
        surfaceContainerHigh = p.panel, surfaceTint = Color.Transparent, primaryContainer = p.panel,
        onPrimaryContainer = p.ink, outline = p.detail, outlineVariant = p.separator, error = p.caution
    )
    CompositionLocalProvider(LocalPalette provides p) { MaterialTheme(colorScheme = scheme, content = content) }
}

@Composable
fun Label(
    text: String, modifier: Modifier = Modifier, size: Int = 15, color: Color = colors.ink,
    weight: FontWeight = FontWeight.Normal, center: Boolean = false, maxLines: Int = Int.MAX_VALUE,
    tracking: Float = if (size >= 22) -.55f else if (size >= 15) -.2f else 0f
) {
    Text(text, modifier, color, fontSize = size.sp, fontWeight = weight,
        textAlign = if (center) TextAlign.Center else TextAlign.Start,
        lineHeight = (size * (if (size < 16) 1.32f else 1.23f)).sp,
        letterSpacing = tracking.sp, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
        style = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false)))
}

@Composable
fun Note(text: String, modifier: Modifier = Modifier, center: Boolean = false, size: Int = 13, tint: Color = colors.detail) {
    if (text.isNotBlank()) Label(text, size = size, color = tint, modifier = modifier, center = center)
}

enum class Symbol {
    Glasses, Gear, Camera, Person, Mic, Muted, Call, HangUp, Close, Settings, Check, More, Wave, Ear,
    Chevron, Back, Mode, External, Photo, Stop, Save, Speaker, Bluetooth, Bars, Retry, Play, Clock, Bolt, Info, Trash,
    Edit, Minus, Plus, Up, Down, Share, Video, Rotate, Shuffle, Pause
}

// Small single-colour glyphs matching the weight of the original controls. All use a 24pt grid.
private fun lineFor(symbol: Symbol) = when (symbol) {
    Symbol.Pause -> "M8 5V19M16 5V19"
    Symbol.Shuffle -> "M3 6H6C11 6 13 18 18 18H21M3 18H6Q8 18 10 15M14 9Q16 6 18 6H21M18 3L21 6L18 9M18 15L21 18L18 21"
    Symbol.Share -> "M12 15V2M7.5 6.5L12 2L16.5 6.5M7.5 10H5Q3 10 3 12V20Q3 22 5 22H19Q21 22 21 20V12Q21 10 19 10H16.5"
    Symbol.Video -> "M4 5H13Q15 5 15 7V17Q15 19 13 19H4Q2 19 2 17V7Q2 5 4 5ZM15 10L22 6V18L15 14"
    Symbol.Rotate -> "M9 3H4V8 M4 3Q20 3 20 14 M4 12H14V22H4Z"
    Symbol.Edit -> "M4 16L17 3Q18 2 19 3L21 5Q22 6 21 7L8 20L3 21Z M15 5L19 9"
    Symbol.Minus -> "M5 12H19"
    Symbol.Plus -> "M5 12H19 M12 5V19"
    Symbol.Up -> "M5 15L12 8L19 15"
    Symbol.Down -> "M5 9L12 16L19 9"
    Symbol.Camera -> "M4 6.7H7L8.8 4H15.3L17.2 6.7H20Q22 6.7 22 9V18Q22 20 20 20H4Q2 20 2 18V9Q2 6.7 4 6.7Z M16.2 13A4.2 4.2 0 1 1 7.8 13A4.2 4.2 0 1 1 16.2 13M19.2 9.5h.1"
    Symbol.Person -> "M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12 M19 19C18 13 6 13 5 19"
    Symbol.Gear -> "M10 2H14L14.6 4.9L16.1 5.5L18.6 3.9L21 6.4L19.5 8.9L20.1 10.4L23 11V14L20 14.6L19.3 16.3L20.9 18.5L18.4 21L15.9 19.5L14.4 20.1L13.8 23H10.2L9.6 20.1L8.1 19.5L5.6 21L3.1 18.5L4.7 16.3L4 14.6L1 14V11L3.9 10.4L4.5 8.9L3 6.4L5.4 3.9L7.9 5.5L9.4 4.9Z M15.6 12.5A3.6 3.6 0 1 1 8.4 12.5A3.6 3.6 0 1 1 15.6 12.5"
    Symbol.Close -> "M5 5L19 19M5 19L19 5"
    Symbol.Check -> "M4 12L10 18L21 5"
    Symbol.Chevron -> "M8 4L16 12L8 20"
    Symbol.Back -> "M16 4L8 12L16 20"
    Symbol.Mode -> "M6 9L12 3L18 9M6 15L12 21L18 15"
    Symbol.External -> "M4 20L20 4H5 M20 4V19"
    Symbol.Settings -> "M2 5H13M18 5H22 M13 5A2.5 2.5 0 1 1 18 5A2.5 2.5 0 1 1 13 5 M2 12H6M11 12H22M6 12A2.5 2.5 0 1 1 11 12A2.5 2.5 0 1 1 6 12M2 19H14M19 19H22M14 19A2.5 2.5 0 1 1 19 19A2.5 2.5 0 1 1 14 19"
    Symbol.Mic -> "M8.5 5A3.5 3.5 0 0 1 15.5 5V12A3.5 3.5 0 0 1 8.5 12ZM5.5 11V12A6.5 6.5 0 0 0 18.5 12V11 M12 18.5V22 M9 22H15"
    Symbol.Muted -> "M3 3L21 21M9 5.2A3.4 3.4 0 0 1 15.5 5V11.5 M8.5 9V12Q8.5 16 13 15 M5.5 11V12A6.5 6.5 0 0 0 15.5 17.5M18 14.5Q18.5 13 18.5 11M12 18.5V22M9 22H15"
    Symbol.Wave -> "M2 10V14M6 6V18M10 3V21M14 8V16M18 5V19M22 10V14"
    Symbol.Ear -> "M5 10C5 0 19 0 19 9C19 14 15 13 14 18C13 23 6 23 6 18M8 11C8 3 16 5 16 9M8 11C8 13 12 11 11 15"
    Symbol.Speaker -> "M2 9H6L11 4V20L6 15H2Z M15 9Q18 12 15 15 M18 6Q24 12 18 18"
    Symbol.Bluetooth -> "M5 6L18 18L12 23V1L18 6L5 18"
    Symbol.Bars -> "M2 11Q2 10 3 10H6V21H3Q2 21 2 20Z M10 7H14V21H10Z M18 4H21Q22 4 22 5V20Q22 21 21 21H18Z"
    Symbol.Save -> "M12 2V16 M7 11L12 16L17 11 M7 6H5Q3 6 3 9V19Q3 21 5 21H19Q21 21 21 19V9Q21 6 19 6H17"
    Symbol.Photo -> "M4 4H20Q22 4 22 6V18Q22 20 20 20H4Q2 20 2 18V6Q2 4 4 4Z M2 17L8 11L12 15L15 12L22 18"
    Symbol.Retry -> "M20 9A8.5 8.5 0 1 0 20 16 M20 3V9H14"
    Symbol.Clock -> "M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12 M12 6V12L16 14"
    Symbol.Info -> "M22 12A10 10 0 1 1 2 12A10 10 0 1 1 22 12 M12 7h.1 M11 11H12V17 M10 17H14"
    Symbol.Trash -> "M3 6H21M9 6V3H15V6M5 6L6.5 21H17.5L19 6M10 10V17M14 10V17"
    Symbol.Call -> "M5 2Q6 1 7 2L10 7Q11 8 9 10L8 11Q10 15 14 16L16 14Q17 13 18 14L22 17Q23 18 22 20Q20 24 15 22Q5 18 2 9Q0 5 5 2Z"
    Symbol.HangUp -> "M1 14Q1 8 12 8Q23 8 23 14L23 15Q23 16 21 16H18Q16 16 16 14L15.5 12.5Q12 11.3 8.5 12.5L8 14Q8 16 6 16H3Q1 16 1 15Z"
    Symbol.Play -> "M6 3L21 12L6 21Z"
    Symbol.Bolt -> "M14 1L3 14H11L9 23L21 9H13Z"
    else -> ""
}

@Composable
fun Glyph(symbol: Symbol, modifier: Modifier = Modifier, size: Dp = 21.dp, tint: Color = colors.ink) {
    val path = remember(symbol) { lineFor(symbol).takeIf { it.isNotEmpty() }?.let { PathParser().parsePathString(it).toPath() } }
    val filled = symbol in listOf(Symbol.Call, Symbol.HangUp, Symbol.Play, Symbol.Bolt)
    Canvas(modifier.size(size)) {
        val unit = this.size.minDimension / 24f
        withTransform({ scale(unit, unit, Offset.Zero) }) {
            if (path != null) {
                if (filled) drawPath(path, tint)
                else drawPath(path, tint, style = Stroke(if (symbol == Symbol.Close) 2f else 1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            when (symbol) {
                Symbol.Glasses -> {
                    drawCircle(tint, 4.2f, Offset(6.25f, 12f), style = Stroke(1.38f))
                    drawCircle(tint, 4.2f, Offset(17.75f, 12f), style = Stroke(1.38f))
                    val bridge = Path().apply { moveTo(10.4f, 11.6f); quadraticTo(12f, 10.6f, 13.6f, 11.6f) }
                    drawPath(bridge, tint, style = Stroke(1.38f))
                    drawLine(tint, Offset(.5f, 12f), Offset(2f, 12f), 1.38f, StrokeCap.Round)
                    drawLine(tint, Offset(22f, 12f), Offset(23.5f, 12f), 1.38f, StrokeCap.Round)
                }
                Symbol.Person -> drawCircle(tint, 3.45f, Offset(12f, 9f))
                Symbol.Photo -> drawCircle(tint, 1.8f, Offset(16f, 8f))
                Symbol.More -> for (i in 0..2) drawCircle(tint, 2f, Offset(4f + 8 * i, 12f))
                Symbol.Stop -> drawRoundRect(tint, Offset(3f, 3f), androidx.compose.ui.geometry.Size(18f, 18f),
                    androidx.compose.ui.geometry.CornerRadius(3f, 3f))
                else -> Unit
            }
        }
    }
}

@Composable
fun Avatar(size: Dp, modifier: Modifier = Modifier, motion: Boolean = false,
           voice: Float = 0f, greeting: Int = 0) {
    val picture = LocalPicture.current
    if (picture.photo != null) {
        CroppedPicture(picture, modifier.size(size))
        return
    }
    if (picture.canMove) {
        AnimatedPet(picture, modifier.size(size), motion, voice, greeting)
        return
    }
    val art = painterResource(R.drawable.dot_avatar)
    Box(modifier.size(size)) {
        if (colors.light) {
            Image(art, null, Modifier.fillMaxSize().offset(y = size * .028f).blur(size * .042f).alpha(.075f),
                colorFilter = ColorFilter.tint(Color.Black))
        }
        Image(art, null, Modifier.fillMaxSize(), colorFilter = remember(picture.tint) { picture.tint.filter() })
    }
}

@Composable
fun IconTap(symbol: Symbol, description: String, modifier: Modifier = Modifier, size: Dp = 22.dp,
            tint: Color = colors.ink, enabled: Boolean = true, action: () -> Unit) {
    Box(modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).clip(CircleShape)
        .clickable(enabled, role = Role.Button, onClick = action).semantics { contentDescription = description },
        contentAlignment = Alignment.Center) { Glyph(symbol, size = size, tint = tint.copy(alpha = if (enabled) tint.alpha else .35f)) }
}

@Composable
fun Action(
    title: String, modifier: Modifier = Modifier, symbol: Symbol? = null, enabled: Boolean = true,
    primary: Boolean = true, compact: Boolean = false, busy: Boolean = false, action: () -> Unit
) {
    val shape = RoundedCornerShape(if (compact) 14.dp else 18.dp)
    val fill = if (primary) colors.ink else colors.ink.copy(alpha = .17f)
    val text = if (primary) colors.paper else colors.ink
    val active = enabled && !busy
    Row(modifier.clip(shape).alpha(if (active || busy) 1f else .36f).background(fill)
        .clickable(active, role = Role.Button, onClick = action)
        .heightIn(min = if (compact) 48.dp else 56.dp).padding(horizontal = 11.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        if (busy) CircularProgressIndicator(Modifier.size(19.dp), color = text, strokeWidth = 2.dp)
        else if (symbol != null) Glyph(symbol, size = if (compact) 18.dp else 20.dp, tint = text)
        if (busy || symbol != null) Spacer(Modifier.width(9.dp))
        Label(title, size = if (compact) 15 else 17, color = text, weight = if (compact) FontWeight.Medium else FontWeight.SemiBold,
            center = true, maxLines = if (largeText) 5 else 3)
    }
}

@Composable
fun Group(modifier: Modifier = Modifier, inset: Dp = 18.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(colors.panel).padding(horizontal = inset),
        content = content)
}

@Composable
fun DividerLine(indent: Dp = 0.dp) {
    HorizontalDivider(Modifier.padding(start = indent), thickness = .7.dp, color = colors.separator)
}

@Composable
fun ControlTitle(title: String, modifier: Modifier = Modifier, symbol: Symbol? = null, size: Int = 17) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        if (symbol != null) {
            Box(Modifier.width(25.dp), contentAlignment = Alignment.Center) {
                Glyph(symbol, size = if (symbol == Symbol.Glasses) 25.dp else 21.dp)
            }
            Spacer(Modifier.width(11.dp))
        }
        Label(title, size = size, weight = FontWeight.Medium)
    }
}

@Composable
fun ToggleLine(
    title: String, value: Boolean, modifier: Modifier = Modifier, icon: Symbol? = null,
    enabled: Boolean = true, subtitle: String = "", badge: String = "", badgeGreen: Boolean = false,
    padding: Dp = 10.dp, changed: (Boolean) -> Unit
) {
    val track by animateColorAsState(if (value) colors.ink else Color(0xff79797f), tween(155))
    val offset by animateDpAsState(if (value) 21.dp else 3.dp, tween(155))
    val wide = largeText
    Column(modifier.fillMaxWidth().alpha(if (enabled) 1f else .47f)
        .toggleable(value = value, enabled = enabled, role = Role.Switch, onValueChange = changed).heightIn(min = 48.dp).padding(vertical = padding),
        verticalArrangement = Arrangement.Center) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ControlTitle(title, symbol = icon, modifier = Modifier.weight(1f, fill = false))
                    if (badge.isNotEmpty() && !wide && badge.length < 10) {
                        Spacer(Modifier.width(8.dp))
                        Note(badge, tint = if (badgeGreen) colors.ready else colors.detail)
                    }
                }
                if (badge.isNotEmpty() && (wide || badge.length >= 10))
                    Note(badge, Modifier.padding(start = if (icon == null || wide) 0.dp else 36.dp),
                        tint = if (badgeGreen) colors.ready else colors.detail)
            }
            Box(Modifier.requiredSize(48.dp, 30.dp).background(track, CircleShape).testTag("switchTrack")) {
                Box(Modifier.align(Alignment.CenterStart)
                    .offset { androidx.compose.ui.unit.IntOffset(offset.roundToPx(), 0) }
                    .requiredSize(24.dp).background(colors.paper, CircleShape).testTag("switchThumb"))
            }
        }
        if (subtitle.isNotEmpty()) Note(subtitle, Modifier.padding(top = 5.dp))
    }
}

@Composable
fun RowAction(title: String, modifier: Modifier = Modifier, symbol: Symbol? = null, value: String = "",
              enabled: Boolean = true, action: () -> Unit) {
    Row(modifier.fillMaxWidth().alpha(if (enabled) 1f else .45f)
        .clickable(enabled, role = Role.Button, onClick = action).heightIn(min = 54.dp).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ControlTitle(title, symbol = symbol, modifier = Modifier.weight(1f))
        if (value.isNotEmpty()) Note(value, size = 15)
        Glyph(Symbol.Chevron, size = 15.dp, tint = colors.muted)
    }
}

@Composable
fun Segment(items: List<String>, selected: Int, modifier: Modifier = Modifier, changed: (Int) -> Unit) {
    if (largeText) {
        Column(modifier.selectableGroup()) {
            items.forEachIndexed { index, item ->
                Row(Modifier.fillMaxWidth().selectable(selected == index, role = Role.RadioButton) { changed(index) }
                    .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Label(item, modifier = Modifier.weight(1f))
                    if (index == selected) Glyph(Symbol.Check)
                }
            }
        }
    } else Row(modifier.fillMaxWidth().selectableGroup().clip(RoundedCornerShape(13.dp))
        .background(colors.ink.copy(alpha = .075f)).padding(3.dp), verticalAlignment = Alignment.CenterVertically) {
        items.forEachIndexed { index, item ->
            Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (selected == index) colors.paper else Color.Transparent)
                .selectable(selected == index, role = Role.RadioButton) { changed(index) }
                .heightIn(min = 48.dp).padding(4.dp), contentAlignment = Alignment.Center) {
                Label(item, size = 13, weight = if (index == selected) FontWeight.SemiBold else FontWeight.Normal, center = true)
            }
        }
    }
}

@Composable
fun TopBar(title: String, close: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        IconTap(Symbol.Close, tr("Close"), action = close)
        Label(title, size = 17, weight = FontWeight.SemiBold, center = true, maxLines = 2,
            modifier = Modifier.weight(1f).semantics { heading() })
        Box(Modifier.widthIn(min = 46.dp), contentAlignment = Alignment.CenterEnd) { actions() }
    }
}
