package uk.plexpoint.dotcha

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class DotTint(val label: String) {
    Original("Original"), Sky("Sky"), Rose("Rose"), Peach("Peach"), Graphite("Graphite")
}

/** Centre as a fraction of the source, so the preview, home and call all show the same crop. */
internal data class PictureCrop(val zoom: Float = 1f, val x: Float = .5f, val y: Float = .5f) {
    fun bounds(width: Int, height: Int): android.graphics.Rect {
        val edge = (min(width, height) / zoom.coerceIn(1f, 4f)).roundToInt().coerceAtLeast(1)
        val left = (width * x - edge * .5f).roundToInt().coerceIn(0, width - edge)
        val top = (height * y - edge * .5f).roundToInt().coerceIn(0, height - edge)
        return android.graphics.Rect(left, top, left + edge, top + edge)
    }

    fun adjust(width: Int, height: Int, scale: Float, dx: Float = 0f, dy: Float = 0f): PictureCrop {
        val newZoom = (zoom * scale).coerceIn(1f, 4f)
        val edge = min(width, height) / newZoom
        fun coord(value: Float, delta: Float, extent: Int): Float {
            val radius = edge / (2f * extent)
            return (value - delta * edge / extent).coerceIn(radius, 1f - radius)
        }
        return PictureCrop(newZoom, coord(x, dx, width), coord(y, dy, height))
    }
}

internal data class DotPicture(
    val tint: DotTint = DotTint.Original, val photo: Bitmap? = null,
    val crop: PictureCrop = PictureCrop()
)

/** Only a bounded local copy of a user-selected image is saved. No picker URI, EXIF,
 * account identifier or connection to the photo upload path is retained. */
internal class PictureFile(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "dot-picture"))
    fun read(): DotPicture {
        return runCatching {
            DataInputStream(file.openRead().buffered()).use { input ->
                check(input.readInt() == 1)
                val tint = DotTint.valueOf(input.readUTF())
                if (!input.readBoolean()) return@use DotPicture(tint)
                val crop = PictureCrop(input.readFloat(), input.readFloat(), input.readFloat())
                check(crop.zoom in 1f..4f && crop.x in 0f..1f && crop.y in 0f..1f)
                val bitmap = requireNotNull(BitmapFactory.decodeStream(input))
                DotPicture(photo = bitmap, crop = crop)
            }
        }.getOrDefault(DotPicture())
    }

    fun write(picture: DotPicture) {
        if (picture == DotPicture()) {
            file.delete()
            check(!file.baseFile.exists())
            return
        }
        val stream = file.startWrite()
        try {
            val output = DataOutputStream(stream.buffered())
            output.writeInt(1)
            output.writeUTF(picture.tint.name)
            val bitmap = picture.photo
            output.writeBoolean(bitmap != null)
            if (bitmap != null) {
                output.writeFloat(picture.crop.zoom)
                output.writeFloat(picture.crop.x)
                output.writeFloat(picture.crop.y)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            }
            output.flush()
            file.finishWrite(stream)
        } catch (error: Throwable) {
            file.failWrite(stream)
            throw error
        }
    }
}

/** Keep a draft through rotation without putting a large photo in the activity's saved state. */
internal class PictureDraft(initial: DotPicture) {
    val selection = mutableStateOf(initial)
    val custom = mutableStateOf(initial.takeIf { it.photo != null })
}

internal class DotPictures(private val app: Context, private val scope: CoroutineScope) {
    private val store = PictureFile(app)
    var current by mutableStateOf(DotPicture())
        private set
    var busy by mutableStateOf(true)
        private set
    var failed by mutableStateOf(false)
        private set
    var edit by mutableStateOf(PictureDraft(current))
        private set

    fun resetEditor() {
        failed = false
        edit = PictureDraft(current)
    }

    init {
        scope.launch {
            current = withContext(Dispatchers.IO) { store.read() }
            resetEditor()
            busy = false
        }
    }

    suspend fun decode(uri: Uri): DotPicture = withContext(Dispatchers.IO) {
        require(uri.scheme == "content")
        DotPicture(photo = Imaging.loadPhoto(app.contentResolver, uri, 1600))
    }

    fun save(value: DotPicture, done: () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                withContext(Dispatchers.IO) { store.write(value) }
                current = value
                done()
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
}
