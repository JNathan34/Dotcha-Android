package uk.plexpoint.dotcha

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.graphics.get
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.zip.ZipInputStream

internal data class PetEntry(val key: String, val name: String, val preview: Bitmap)

/** ChatGPT and Codex pet sheets. No URL, executable, archive path or account
 * information is followed or kept. Only a short name and decoded pixels survive. */
internal class PetLibrary(private val app: Context) {
    private val folder get() = File(app.noBackupFilesDir, "pets")

    companion object {
        const val WIDTH = 192
        const val HEIGHT = 208
        private const val LIMIT = 24
        private const val MAX_IMAGE = 20 * 1024 * 1024
        private const val MAX_TOTAL = 96 * 1024 * 1024
        private val keyPattern = Regex("[a-f0-9]{32}")
        fun validKey(key: String) = key.matches(keyPattern)
    }

    private fun file(key: String): File {
        require(validKey(key))
        return File(folder, key)
    }

    private fun header(input: DataInputStream, key: String): PetEntry {
        check(input.readInt() == 1)
        val name = input.readUTF()
        val size = input.readInt()
        check(size in 1..256000)
        val image = ByteArray(size).also(input::readFully)
        return PetEntry(key, name, requireNotNull(BitmapFactory.decodeByteArray(image, 0, size)))
    }

    fun list() = folder.listFiles().orEmpty().filter { validKey(it.name) }
        .sortedBy { it.name }.take(LIMIT).mapNotNull { entry ->
            runCatching { DataInputStream(entry.inputStream().buffered()).use { header(it, entry.name) } }.getOrNull()
        }.sortedBy { it.name.lowercase() }

    fun load(key: String): Bitmap? = runCatching {
        DataInputStream(file(key).inputStream().buffered()).use {
            header(it, key)
            requireNotNull(BitmapFactory.decodeStream(it))
        }
    }.getOrNull()

    fun remove(key: String) { file(key).delete() }

    @Synchronized
    fun importFrom(files: List<Uri>): List<PetEntry> {
        require(files.size in 1..LIMIT)
        val existing = folder.listFiles().orEmpty().map { it.name }.toSet()
        val incoming = mutableMapOf<String, PetEntry>()
        try {
            for (uri in files.distinct()) importOne(uri).forEach { incoming[it.key] = it }
            return incoming.values.toList()
        } catch (error: Throwable) {
            (incoming.keys - existing).forEach(::remove)
            throw error
        }
    }

    private fun importOne(uri: Uri): List<PetEntry> {
        require(uri.scheme == "content")
        val resolver = app.contentResolver
        val name = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
        }.getOrNull()
        return requireNotNull(resolver.openInputStream(uri)).use { read(it, name ?: "Pet") }
    }

    private fun InputStream.bounded(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16384)
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            require(out.size() + count <= limit)
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    private fun title(text: String) = text.replace(Regex("[\\p{C}/\\\\]"), "").trim().take(40).ifBlank { "Pet" }

    @Synchronized
    fun read(source: InputStream, filename: String): List<PetEntry> {
        val input = source.buffered()
        input.mark(8)
        val zip = input.read() == 0x50 && input.read() == 0x4b
        input.reset()
        val root = folder
        require(root.isDirectory || root.mkdirs())
        val names = mutableMapOf<String, String>()
        val staged = mutableMapOf<String, Pair<File, String>>()
        val added = mutableListOf<String>()
        try {
            fun candidate(path: String, bytes: ByteArray) {
                require(staged.size < LIMIT)
                val key = MessageDigest.getInstance("SHA-256").digest(bytes).take(16)
                    .joinToString("") { "%02x".format(it) }
                if (key in staged) return
                val temp = File.createTempFile("atlas-", ".tmp", root)
                staged[key] = temp to path
                temp.writeBytes(bytes)
            }
            if (zip) {
                var budget = MAX_TOTAL
                var count = 0
                ZipInputStream(input).use { archive ->
                    while (true) {
                        val entry = archive.nextEntry ?: break
                        require(++count <= 144)
                        val path = entry.name.replace('\\', '/')
                        require(path.length <= 240 && ".." !in path.split('/') && !path.startsWith('/'))
                        val leaf = path.substringAfterLast('/').lowercase()
                        val suffix = leaf.substringAfterLast('.')
                        val metadata = leaf == "pet.json"
                        val bytes = archive.bounded(minOf(budget, if (metadata) 65536 else MAX_IMAGE))
                        budget -= bytes.size
                        if (entry.isDirectory || path.startsWith("__MACOSX/")) continue
                        if (metadata) {
                            val meta = JSONObject(bytes.toString(Charsets.UTF_8))
                            names[path.substringBeforeLast('/', "")] = meta.optString("displayName").ifBlank {
                                meta.optString("name")
                            }
                        } else if (suffix in setOf("png", "webp") && !leaf.startsWith(".")) {
                            candidate(path, bytes)
                        }
                    }
                }
            } else candidate(filename, input.bounded(MAX_IMAGE))

            val imported = mutableListOf<PetEntry>()
            val existing = root.listFiles().orEmpty().count { validKey(it.name) }
            for ((key, data) in staged) {
                val (temp, path) = data
                val dest = file(key)
                if (dest.exists()) {
                    imported += DataInputStream(dest.inputStream().buffered()).use { header(it, key) }
                    continue
                }
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                val pixels = temp.readBytes()
                BitmapFactory.decodeByteArray(pixels, 0, pixels.size, bounds)
                if (bounds.outWidth != WIDTH * 8 || (bounds.outHeight != HEIGHT * 9 && bounds.outHeight != HEIGHT * 11)) continue
                require(bounds.outMimeType in setOf("image/png", "image/webp"))
                require(existing + added.size < LIMIT)
                val image = requireNotNull(BitmapFactory.decodeByteArray(pixels, 0, pixels.size))
                val parent = path.substringBeforeLast('/', "")
                val stem = path.substringAfterLast('/').substringBeforeLast('.')
                val fallback = if (stem.lowercase() in setOf("spritesheet", "atlas", "sheet"))
                    parent.substringAfterLast('/').ifBlank { filename.substringBeforeLast('.') } else stem
                val name = title(names[parent]?.takeIf { it.isNotBlank() } ?: fallback)
                val preview = Bitmap.createBitmap(image, 0, 0, WIDTH, HEIGHT)
                try {
                    require((0 until WIDTH step 4).any { x ->
                        (0 until HEIGHT step 4).any { y -> preview[x, y] ushr 24 > 24 }
                    })
                    val png = ByteArrayOutputStream().also { check(preview.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    DataOutputStream(temp.outputStream().buffered()).use {
                        it.writeInt(1)
                        it.writeUTF(name)
                        it.writeInt(png.size())
                        png.writeTo(it)
                        check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    Files.move(temp.toPath(), dest.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    added += key
                    imported += PetEntry(key, name, preview)
                } finally { image.recycle() }
            }
            require(imported.isNotEmpty())
            return imported
        } catch (error: Throwable) {
            added.forEach(::remove)
            throw error
        } finally {
            staged.values.forEach { it.first.delete() }
        }
    }
}
