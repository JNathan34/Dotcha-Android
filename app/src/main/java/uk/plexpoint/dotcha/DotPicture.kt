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

internal enum class DotTint(val label: String, val rgb: Int) {
    Original("Original", 0xd4d6fa), Sky("Sky", 0x8fd4ff), Rose("Rose", 0xffa4c5),
    Peach("Peach", 0xffbf8f), Graphite("Graphite", 0x969fae), Mint("Mint", 0x80dabd),
    Lemon("Lemon", 0xffda65), Lilac("Lilac", 0xb99bff), Coral("Coral", 0xff877b), Teal("Lagoon", 0x5cccd9);
    val color get() = rgb or 0xff000000.toInt()
}

internal enum class PetShape(val title: String, val pixel: Boolean = false) {
    Classic("Classic"), Cloud("Cloud"), Mochi("Mochi"), Kitten("Kitten"),
    Bun("Bunny"), Sprout("Sprout"), Bear("Bear"), Star("Star"), Orbit("Orbit"),
    Chip("Chip", true), Moss("Moss", true), Moth("Moth", true)
}
internal enum class Face(val title: String) {
    Bright("Bright"), Smile("Smile"), Joy("Laughing"), Wink("Wink"),
    Heart("In love"), Calm("Calm"), Wow("Surprised"), Focus("Focused")
}
internal enum class Frames(val title: String) {
    None("No glasses"), Round("Round glasses"), Square("Square glasses"), Shades("Sunglasses"), Heart("Heart glasses")
}
internal enum class Headwear(val title: String) {
    None("No headwear"), Headphones("Headphones"), Cap("Cap"), Bow("Hair bow"), Crown("Crown"), Daisy("Daisy")
}
internal enum class Collar(val title: String) {
    None("No neckwear"), Bow("Bow tie"), Scarf("Scarf"), Bandana("Bandana"), Medal("Medal")
}
internal enum class Cheeks(val title: String) {
    None("Plain"), Blush("Blush"), Freckles("Freckles"), Stars("Star cheeks")
}
internal data class PetStyle(
    val face: Face = Face.Bright,
    val glasses: Frames = Frames.None,
    val hat: Headwear = Headwear.None,
    val collar: Collar = Collar.None,
    val cheeks: Cheeks = Cheeks.Blush,
    val accent: DotTint = DotTint.Coral
)

internal enum class PetMove(val title: String, val frames: Int, val duration: Int) {
    Idle("Idle", 6, 160), Right("Run right", 8, 120), Left("Run left", 8, 120),
    Wave("Wave", 4, 155), Jump("Jump", 5, 145), Rest("Tired", 8, 155),
    Wait("Waiting", 6, 165), Work("Working", 6, 130), Review("Review", 6, 165),
    Look("Look around", 16, 165);

    fun column(elapsed: Long): Int {
        if (this != Idle) return ((elapsed / duration) % frames).toInt()
        val t = (elapsed % 1100L).toInt()
        return when {
            t < 280 -> 0
            t < 390 -> 1
            t < 500 -> 2
            t < 640 -> 3
            t < 780 -> 4
            else -> 5
        }
    }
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
    val crop: PictureCrop = PictureCrop(), val shape: PetShape = PetShape.Classic,
    val style: PetStyle = PetStyle(), val animate: Boolean = true,
    val petId: String? = null, val move: PetMove = PetMove.Idle,
    val matchIcon: Boolean = true
) {
    val builtIn get() = photo == null && petId == null
    val layered get() = builtIn && shape != PetShape.Classic
    val canMove get() = layered || petId != null
    fun asPet(newShape: PetShape) = copy(shape = newShape, photo = null, crop = PictureCrop(), petId = null)
    fun dressed(changes: PetStyle) = asPet(if (shape == PetShape.Classic) PetShape.Cloud else shape)
        .copy(style = changes)
}

/** Only a bounded local copy of a user-selected image is saved. No picker URI, EXIF,
 * account identifier or connection to the photo upload path is retained. */
internal class PictureFile(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "dot-picture"))
    fun read(): DotPicture {
        return runCatching {
            DataInputStream(file.openRead().buffered()).use { input ->
                val version = input.readInt()
                check(version in 1..2)
                val tint = DotTint.valueOf(input.readUTF())
                val picture = if (version == 1) DotPicture(tint) else {
                    val shape = PetShape.valueOf(input.readUTF())
                    val style = PetStyle(Face.valueOf(input.readUTF()), Frames.valueOf(input.readUTF()),
                        Headwear.valueOf(input.readUTF()), Collar.valueOf(input.readUTF()), Cheeks.valueOf(input.readUTF()),
                        DotTint.valueOf(input.readUTF()))
                    val animate = input.readBoolean()
                    val id = input.readUTF().takeIf { it.isNotEmpty() }
                    check(id == null || PetLibrary.validKey(id))
                    DotPicture(tint, shape = shape, style = style, animate = animate, petId = id,
                        move = PetMove.valueOf(input.readUTF()), matchIcon = input.readBoolean())
                }
                if (!input.readBoolean()) return@use picture
                val crop = PictureCrop(input.readFloat(), input.readFloat(), input.readFloat())
                check(crop.zoom in 1f..4f && crop.x in 0f..1f && crop.y in 0f..1f)
                val bitmap = requireNotNull(BitmapFactory.decodeStream(input))
                picture.copy(photo = bitmap, crop = crop, petId = null)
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
            output.writeInt(2)
            output.writeUTF(picture.tint.name)
            output.writeUTF(picture.shape.name)
            val style = picture.style
            listOf(style.face, style.glasses, style.hat, style.collar, style.cheeks, style.accent)
                .forEach { output.writeUTF(it.name) }
            output.writeBoolean(picture.animate)
            output.writeUTF(picture.petId.orEmpty())
            output.writeUTF(picture.move.name)
            output.writeBoolean(picture.matchIcon)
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
    val removals = mutableStateOf(emptySet<String>())
}

internal class DotPictures(private val app: DotchaApp, private val scope: CoroutineScope) {
    private val store = PictureFile(app)
    val library = PetLibrary(app)
    var pets by mutableStateOf<List<PetEntry>>(emptyList())
        private set
    var sheet by mutableStateOf<Bitmap?>(null)
        private set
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
            withContext(Dispatchers.IO) {
                val value = store.read()
                Triple(value, library.list(), value.petId?.let(library::load))
            }.also { (value, entries, atlas) ->
                pets = entries
                sheet = atlas
                current = if (value.petId != null && atlas == null) DotPicture() else value
                if (current == value) PetLauncher(app).refreshPinnedLayout(value, atlas)
            }
            resetEditor()
            busy = false
        }
    }

    suspend fun importPets(files: List<Uri>): List<PetEntry> {
        val (added, entries) = withContext(Dispatchers.IO) {
            val result = library.importFrom(files)
            result to library.list()
        }
        pets = entries
        return added
    }

    suspend fun decode(uri: Uri): DotPicture = withContext(Dispatchers.IO) {
        require(uri.scheme == "content")
        DotPicture(photo = Imaging.loadPhoto(app.contentResolver, uri, 1600))
    }

    fun save(value: DotPicture, done: () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        val removals = edit.removals.value.filter { it != value.petId }
        scope.launch {
            try {
                val (atlas, entries) = withContext(Dispatchers.IO) {
                    val atlas = value.petId?.let { requireNotNull(library.load(it)) }
                    store.write(value)
                    removals.forEach(library::remove)
                    atlas to library.list()
                }
                pets = entries
                sheet = atlas
                current = value
                done()
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
}
