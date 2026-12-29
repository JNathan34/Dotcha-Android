package uk.plexpoint.dotcha

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.core.graphics.scale
import android.graphics.ImageDecoder
import android.os.Environment
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

object Imaging {
    /** Meta's decoded frame is planar I420 (Y, U, V), not Android camera NV21. */
    fun preview(data: ByteBuffer, width: Int, height: Int): Bitmap? {
        if (width !in 2..4096 || height !in 2..4096 || width % 2 != 0 || height % 2 != 0) return null
        val count = width * height
        val input = data.duplicate()
        if (input.remaining() < count * 3 / 2) return null
        val planes = ByteArray(count * 3 / 2)
        input.get(planes)
        val pixels = IntArray(count)
        var i = 0
        for (row in 0 until height) {
            val chroma = count + (row shr 1) * (width shr 1)
            for (x in 0 until width) {
                val off = chroma + (x shr 1)
                val y = ((planes[i].toInt() and 255) - 16).coerceAtLeast(0) * 298
                val u = (planes[off].toInt() and 255) - 128
                val v = (planes[off + count / 4].toInt() and 255) - 128
                val r = ((y + 409 * v + 128) shr 8).coerceIn(0, 255)
                val g = ((y - 100 * u - 208 * v + 128) shr 8).coerceIn(0, 255)
                val b = ((y + 516 * u + 128) shr 8).coerceIn(0, 255)
                pixels[i++] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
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

    fun fromBitmap(bitmap: Bitmap, start: Long, simulated: Boolean = false): Shot {
        val original = encode(bitmap, 98)
        return Shot(resized(bitmap, 1600), original, "image/jpeg", bitmap.width, bitmap.height, nowMs() - start, simulated)
    }

    /** ImageDecoder applies HEIC/JPEG orientation. Hold the original for local Gallery export,
     * but use a separate, metadata-free re-encode for the one still sent during a call. */
    fun fromBytes(bytes: ByteArray, start: Long): Shot {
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
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
            if (info.outWidth <= 0 || info.outHeight <= 0 || info.outWidth.toLong() * info.outHeight > 32_000_000)
                throw Failure("Couldn’t open the photo. Take another one.")
            width = info.outWidth
            height = info.outHeight
            mime = info.outMimeType ?: "image/jpeg"
            resized(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw Failure("Couldn’t open the photo. Take another one."), 1600)
        }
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
