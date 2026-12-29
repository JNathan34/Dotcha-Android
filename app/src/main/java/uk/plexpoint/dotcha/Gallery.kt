package uk.plexpoint.dotcha

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

data class GalleryItem(
    val uri: Uri, val name: String, val video: Boolean, val date: Long, val duration: Long,
    val width: Int, val height: Int
)

/** Scoped storage. Only query published Dotcha media, including photos saved by older versions. */
internal object GalleryMedia {
    fun read(context: Context): List<GalleryItem> {
        val resolver = context.contentResolver
        val items = mutableListOf<GalleryItem>()
        fun add(video: Boolean) {
            val path = (if (video) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/Dotcha/"
            val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT)
                .let { if (video) it + MediaStore.MediaColumns.DURATION else it }
            val where = "relative_path = ? AND owner_package_name = ? AND is_pending = 0 AND is_trashed = 0"
            val args = arrayOf(path, context.packageName)
            resolver.query(base, columns, where, args, null)?.use { rows ->
                while (rows.moveToNext()) {
                    val name = rows.getString(1) ?: continue
                    if (!name.startsWith("Dotcha_")) continue
                    items.add(GalleryItem(ContentUris.withAppendedId(base, rows.getLong(0)), name, video,
                        rows.getLong(2) * 1000L, if (video) rows.getLong(5) else 0L, rows.getInt(3), rows.getInt(4)))
                }
            }
        }
        add(false)
        add(true)
        return items.sortedWith(compareByDescending<GalleryItem> { it.date }.thenByDescending { it.uri.lastPathSegment?.toLongOrNull() })
    }

    fun image(resolver: ContentResolver, item: GalleryItem, thumb: Boolean): Bitmap {
        if (thumb) {
            try { return resolver.loadThumbnail(item.uri, Size(420, 420), null) }
            catch (e: java.io.IOException) { if (item.video) throw e }
        }
        return Imaging.loadPhoto(resolver, item.uri, if (thumb) 420 else 2560)
    }

    fun share(item: GalleryItem) = Intent(Intent.ACTION_SEND).apply {
        type = if (item.video) "video/mp4" else "image/*"
        putExtra(Intent.EXTRA_STREAM, item.uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

@Composable
private fun MediaImage(item: GalleryItem, thumb: Boolean, modifier: Modifier) {
    val context = LocalContext.current
    val photo by produceState<Result<Bitmap>?>(null, item, thumb) {
        value = withContext(Dispatchers.IO) {
            try { Result.success(GalleryMedia.image(context.contentResolver, item, thumb)) }
            catch (c: CancellationException) { throw c }
            catch (e: Exception) { Result.failure(e) }
        }
    }
    val image = photo?.getOrNull()
    Box(modifier.background(colors.panel), contentAlignment = Alignment.Center) {
        if (image != null) Image(image.asImageBitmap(), if (thumb) null else item.name,
            Modifier.fillMaxSize(), contentScale = if (thumb) ContentScale.Crop else ContentScale.Fit)
        else if (photo == null) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
        else if (thumb) Glyph(if (item.video) Symbol.Play else Symbol.Photo, tint = colors.detail)
        else Note(tr("This item is no longer available."), center = true)
    }
}

@Composable
private fun ClipPlayer(item: GalleryItem) {
    var failed by remember(item.uri) { mutableStateOf(false) }
    var position by rememberSaveable(item.uri) { mutableIntStateOf(0) }
    if (failed) {
        Note(tr("This item is no longer available."))
        return
    }
    val aspect = if (item.width > 0 && item.height > 0) item.width.toFloat() / item.height else 9f / 16f
    AndroidView(modifier = Modifier.aspectRatio(aspect).testTag("clipPlayer"), factory = { context ->
        VideoView(context).apply {
            val controls = MediaController(context)
            controls.setAnchorView(this)
            setMediaController(controls)
            setOnPreparedListener {
                seekTo(position.coerceAtLeast(1))
                post { if (isAttachedToWindow) controls.show(0) }
            }
            setOnErrorListener { _, _, _ -> failed = true; true }
            setVideoURI(item.uri)
        }
    }, onReset = null, onRelease = { view ->
        position = view.currentPosition.coerceAtLeast(0)
        view.setMediaController(null)
        view.stopPlayback()
    })
}

@Composable
private fun GalleryDetail(m: Dotcha, item: GalleryItem) {
    val context = LocalContext.current
    val share = tr("Share")
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        TopBar(tr(if (item.video) "Video" else "Photo"), m::back) {
            IconTap(Symbol.Share, share, Modifier.testTag("shareMedia")) {
                runCatching { context.startActivity(Intent.createChooser(GalleryMedia.share(item), share)) }
                    .onFailure { m.report(tr("This item is no longer available.")) }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(colors.panel),
            contentAlignment = Alignment.Center) {
            if (item.video) {
                if (m.visible) ClipPlayer(item)
            } else MediaImage(item, false, Modifier.fillMaxSize())
        }
        val size = if (item.width > 0 && item.height > 0) "  ·  " + item.width + " × " + item.height else ""
        Note(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Language.locale)
            .format(Date(item.date)) + size, center = true)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
internal fun GalleryScreen(m: Dotcha) {
    val current = m.galleryItem
    val grid = rememberLazyGridState()
    var filter by rememberSaveable { mutableIntStateOf(0) }
    val media by produceState<Result<List<GalleryItem>>?>(null, m.galleryRevision, m.visible) {
        if (m.visible) value = withContext(Dispatchers.IO) {
            try { Result.success(GalleryMedia.read(m.app)) }
            catch (c: CancellationException) { throw c }
            catch (e: Exception) { Result.failure(e) }
        }
    }
    if (current != null) {
        GalleryDetail(m, current)
        return
    }
    val recent = m.latest?.takeIf { !m.saved && filter != 2 }
    val items = media?.getOrNull().orEmpty().filter { filter == 0 || it.video == (filter == 2) }
    Column(Modifier.fillMaxSize().testTag("galleryScreen"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TopBar(tr("Gallery"), m::back)
        val filters = listOf(tr("All"), tr("Photos"), tr("Videos"))
        if (largeText) {
            var expanded by remember { mutableStateOf(false) }
            Box {
                RowAction(filters[filter], Modifier.testTag("galleryFilter"), Symbol.Photo) { expanded = true }
                androidx.compose.material3.DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                    filters.forEachIndexed { index, name ->
                        androidx.compose.material3.DropdownMenuItem(text = { Label(name) },
                            trailingIcon = { if (index == filter) Glyph(Symbol.Check) },
                            onClick = { filter = index; expanded = false })
                    }
                }
            }
        } else Segment(filters, filter, Modifier.fillMaxWidth().testTag("galleryFilter")) { filter = it }
        LazyVerticalGrid(GridCells.Adaptive(98.dp), state = grid, modifier = Modifier.weight(1f).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(bottom = 18.dp)) {
            if (recent != null) item(span = { GridItemSpan(maxLineSpan) }) {
                Group(Modifier.padding(bottom = 10.dp).testTag("unsavedPhoto")
                    .clickable(role = Role.Button) { m.reviewLatest() }, inset = 12.dp) {
                    Row(Modifier.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Image(recent.preview.asImageBitmap(), null,
                            Modifier.size(60.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
                        Column(Modifier.weight(1f)) {
                            Label(tr("Unsaved photo"), size = 16, weight = FontWeight.Medium)
                            Note(tr("Review and save before taking another photo."))
                        }
                        Glyph(Symbol.Chevron, size = 15.dp, tint = colors.detail)
                    }
                }
            }
            if (items.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (media == null) CircularProgressIndicator()
                    else {
                        if (recent == null || media?.isFailure == true) {
                            Glyph(Symbol.Photo, size = 42.dp, tint = colors.detail)
                            Label(tr(if (media?.isFailure == true) "Couldn’t load Gallery." else "Nothing saved here yet"),
                                size = 18, weight = FontWeight.SemiBold, center = true)
                        }
                        Note(tr("Photos you save and videos you record in Dotcha appear here."), center = true)
                    }
                }
            }
            items(items, key = { it.uri.toString() }) { entry ->
                val description = tr(if (entry.video) "Video" else "Photo") + " " + entry.name
                Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) { m.gallery(entry) }
                    .semantics { contentDescription = description }) {
                    MediaImage(entry, true, Modifier.fillMaxSize())
                    if (entry.video) Row(Modifier.align(Alignment.BottomStart).padding(6.dp).clip(CircleShape)
                        .background(Color.Black.copy(.76f)).padding(horizontal = 6.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Glyph(Symbol.Play, size = 12.dp, tint = Color.White)
                        Label(durationText(entry.duration), size = 12, color = Color.White)
                    }
                }
            }
        }
    }
}
