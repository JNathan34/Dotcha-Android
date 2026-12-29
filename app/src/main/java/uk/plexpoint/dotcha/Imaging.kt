package uk.plexpoint.dotcha

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.graphics.get
import androidx.core.graphics.scale
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.abs
import kotlin.math.roundToInt

object Imaging {
    /** Some providers expose a stream but no usable, seekable file descriptor.
     * Keep the same EXIF-aware decoder and dimension limit on both paths. */
    fun loadPhoto(resolver: ContentResolver, uri: Uri, edge: Int): Bitmap {
        fun decode(source: ImageDecoder.Source) = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val (width, height) = targetSize(info.size.width, info.size.height, edge)
            decoder.setTargetSize(width, height)
        }
        return try { decode(ImageDecoder.createSource(resolver, uri)) }
        catch (e: java.io.IOException) {
            val max = 32 * 1024 * 1024
            val bytes = resolver.openInputStream(uri)?.use { it.readNBytes(max + 1) } ?: throw e
            if (bytes.isEmpty() || bytes.size > max) throw e
            decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
        }
    }

    /** One collector owns these reusable arrays. A bitmap copied from them can safely
     * stay on screen while the next frame is decoded. */
    class PreviewBuffers {
        var planes = ByteArray(0)
        var pixels = IntArray(0)
    }

    /** DAT's decoded frame is planar I420 (Y, U, V). */
    fun preview(data: ByteBuffer, width: Int, height: Int, edge: Int = 4096,
                buffers: PreviewBuffers = PreviewBuffers()): Bitmap? {
        if (width !in 2..4096 || height !in 2..4096 || width % 2 != 0 || height % 2 != 0) return null
        val count = width * height
        val input = data.duplicate()
        if (input.remaining() < count * 3 / 2) return null
        val length = count * 3 / 2
        if (buffers.planes.size < length) buffers.planes = ByteArray(length)
        val planes = buffers.planes
        input.get(planes, 0, length)
        val (outWidth, outHeight) = targetSize(width, height, edge)
        if (buffers.pixels.size < outWidth * outHeight) buffers.pixels = IntArray(outWidth * outHeight)
        val pixels = buffers.pixels
        var i = 0
        for (outY in 0 until outHeight) {
            val row = outY * height / outHeight
            val chroma = count + (row shr 1) * (width shr 1)
            for (outX in 0 until outWidth) {
                val x = outX * width / outWidth
                val off = chroma + (x shr 1)
                val y = ((planes[row * width + x].toInt() and 255) - 16).coerceAtLeast(0) * 298
                val u = (planes[off].toInt() and 255) - 128
                val v = (planes[off + count / 4].toInt() and 255) - 128
                val r = ((y + 409 * v + 128) shr 8).coerceIn(0, 255)
                val g = ((y - 100 * u - 208 * v + 128) shr 8).coerceIn(0, 255)
                val b = ((y + 516 * u + 128) shr 8).coerceIn(0, 255)
                pixels[i++] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, outWidth, outHeight, Bitmap.Config.ARGB_8888)
    }

    fun targetSize(width: Int, height: Int, edge: Int): Pair<Int, Int> {
        require(width > 0 && height > 0 && edge > 0)
        val factor = (edge.toDouble() / max(width, height)).coerceAtMost(1.0)
        return max(1, (width * factor).roundToInt()) to max(1, (height * factor).roundToInt())
    }

    fun resized(bitmap: Bitmap, edge: Int): Bitmap {
        val (w, h) = targetSize(bitmap.width, bitmap.height, edge)
        return if (w == bitmap.width && h == bitmap.height) bitmap else bitmap.scale(w, h)
    }

    private fun encode(bitmap: Bitmap, quality: Int): ByteArray {
        val output = ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, output)) throw Failure("Couldn’t convert the photo to JPEG.")
        return output.toByteArray()
    }

    fun fromBitmap(bitmap: Bitmap, start: Long, simulated: Boolean = false, reference: Bitmap? = null): Shot {
        val upright = matchPreview(bitmap, reference)
        val original = encode(upright, 98)
        return Shot(resized(upright, 1600), original, "image/jpeg", upright.width, upright.height, nowMs() - start, simulated)
    }

    private fun transform(bitmap: Bitmap, matrix: Matrix): Bitmap =
        if (matrix.isIdentity) bitmap else Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)

    internal fun orient(bitmap: Bitmap, tag: Int): Bitmap = transform(bitmap, Matrix().apply {
        when (tag) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    })

    private fun fallback(bytes: ByteArray): Bitmap {
        val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
        if (info.outWidth <= 0 || info.outHeight <= 0 || info.outWidth.toLong() * info.outHeight > 32_000_000)
            throw Failure("Couldn’t open the photo. Take another one.")
        val tag = runCatching {
            ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
        }.getOrDefault(1)
        return orient(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            ?: throw Failure("Couldn’t open the photo. Take another one."), tag)
    }

    // Some glasses return a sensor-native bitmap without orientation metadata.
    // Compare only when the decoded still disagrees with a portrait live frame.
    // A sparse colour comparison chooses between the two possible quarter turns.
    internal fun matchPreview(source: Bitmap, reference: Bitmap?): Bitmap {
        if (reference == null || reference.height <= reference.width || source.width <= source.height) return source
        val bitmap = if (source.config == Bitmap.Config.HARDWARE)
            requireNotNull(source.copy(Bitmap.Config.ARGB_8888, false)) else source
        fun pixel(image: Bitmap, x: Double, y: Double) =
            image[(x * image.width).toInt(), (y * image.height).toInt()]
        fun distance(a: Int, b: Int) = abs((a and 255) - (b and 255)) +
            abs(((a shr 8) and 255) - ((b shr 8) and 255)) + abs(((a shr 16) and 255) - ((b shr 16) and 255))
        var clockwise = 0
        var counter = 0
        for (i in 2..14) for (j in 2..14) {
            val x = i / 16.0
            val y = j / 16.0
            val p = pixel(reference, x, y)
            clockwise += distance(p, pixel(bitmap, y, 1 - x))
            counter += distance(p, pixel(bitmap, 1 - y, x))
        }
        return orient(bitmap, if (counter < clockwise) ExifInterface.ORIENTATION_ROTATE_270
            else ExifInterface.ORIENTATION_ROTATE_90)
    }

    private fun fullBitmap(bytes: ByteArray): Bitmap = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            require(info.size.width.toLong() * info.size.height <= 32_000_000L)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (_: Exception) { fallback(bytes) }

    fun rotate(shot: Shot): Shot {
        val original = fullBitmap(shot.original)
        return fromBitmap(orient(original, ExifInterface.ORIENTATION_ROTATE_90), nowMs(), shot.simulated)
            .copy(elapsed = shot.elapsed)
    }

    /** ImageDecoder honours EXIF and HEIF transforms. Only re-encode a corrected
     * image at its native resolution. Never export the scaled preview in its place. */
    fun fromBytes(bytes: ByteArray, start: Long, reference: Bitmap? = null): Shot {
        if (bytes.isEmpty() || bytes.size > 64_000_000) throw Failure("Couldn’t open the photo. Take another one.")
        var width = 0
        var height = 0
        var mime = ""
        val preview = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                width = info.size.width
                height = info.size.height
                mime = info.mimeType
                val target = targetSize(width, height, 1600)
                decoder.setTargetSize(target.first, target.second)
            }
        } catch (_: Exception) {
            return fromBitmap(fallback(bytes), start, reference = reference)
        }
        if (reference != null && reference.height > reference.width && preview.width > preview.height)
            return fromBitmap(fullBitmap(bytes), start, reference = reference)
        return Shot(preview, bytes, mime, width, height, nowMs() - start)
    }

    suspend fun jpeg(shot: Shot, size: UploadSize) = withContext(Dispatchers.Default) {
        val bytes = encode(resized(shot.preview, size.edge), size.quality)
        if (bytes.size > 4_500_000) throw Failure("Couldn’t convert the photo to JPEG.")
        bytes
    }

    suspend fun save(context: Context, shot: Shot) = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val suffix = when (shot.mime) {
            "image/heic", "image/heif" -> "heic"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/jpeg" -> "jpg"
            else -> throw Failure("Couldn’t open the photo. Take another one.")
        }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.ROOT).format(Date())
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "Dotcha_$stamp.$suffix")
            put(MediaStore.Images.Media.MIME_TYPE, shot.mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Dotcha")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw Failure("Couldn’t save. Check available storage.")
        try {
            val stream = resolver.openOutputStream(uri) ?: throw Failure("Couldn’t save. Check available storage.")
            stream.use { it.write(shot.original) }
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            check(resolver.update(uri, values, null, null) == 1)
        } catch (error: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            throw error
        }
    }
}
