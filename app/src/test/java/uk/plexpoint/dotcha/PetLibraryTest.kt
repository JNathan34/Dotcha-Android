package uk.plexpoint.dotcha

import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rGB")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PetLibraryTest {
    private val app get() = ApplicationProvider.getApplicationContext<DotchaApp>()

    private fun png(first: Int = 0, width: Int = 1536, height: Int = 1872): ByteArray {
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        for (y in 0 until (height / 208)) for (x in 0 until 8) {
            val paint = Paint().apply { color = Color.rgb(first, y * 20, x * 30) }
            canvas.drawRect(x * 192f, y * 208f, (x + 1) * 192f, (y + 1) * 208f, paint)
        }
        val out = ByteArrayOutputStream()
        assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, out))
        image.recycle()
        return out.toByteArray()
    }

    private fun archive(vararg files: Pair<String, ByteArray>) = ByteArrayOutputStream().apply {
        ZipOutputStream(this).use { stream ->
            for ((name, data) in files) {
                stream.putNextEntry(ZipEntry(name))
                stream.write(data)
                stream.closeEntry()
            }
        }
    }.toByteArray()

    @Test fun importsMultipleSheetsLocallyHandlesMetadataOrderAndCanRemoveOne() {
        val pets = PetLibrary(app)
        val raw = png()
        val zip = archive("first/spritesheet.png" to raw,
            "first/pet.json" to """{"displayName":"Grove","spritesheetPath":"https://invalid.test/test"}""".toByteArray(),
            "two/pet.json" to """{"name":"Sail"}""".toByteArray(),
            "two/spritesheet.png" to png(77),
            "preview.png" to png(5, 96, 104))
        val entries = pets.read(zip.inputStream(), "samples.zip")
        assertEquals(listOf("Grove", "Sail"), entries.map { it.name })
        val id = entries.first().key
        val sheet = requireNotNull(pets.load(id))
        val frame = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        for (move in PetMove.entries - PetMove.Look) {
            val seen = mutableSetOf<Int>()
            for (time in 0L..1350L step 65L) {
                drawPetFrame(canvas, sheet, move, time, 192f)
                val pixel = frame.getPixel(96, 96)
                assertEquals(move.ordinal * 20, Color.green(pixel))
                assertTrue(Color.blue(pixel) / 30 in 0 until move.frames)
                seen.add(Color.blue(pixel))
            }
            assertEquals(move.name, move.frames, seen.size)
        }
        assertEquals(id, pets.read(raw.inputStream(), "copy.png").single().key)
        assertEquals(2, PetLibrary(app).list().size)
        val choice = DotPicture(petId = id, move = PetMove.Wave)
        PictureFile(app).write(choice)
        assertEquals(choice, PictureFile(app).read())
        pets.remove(entries.last().key)
        assertEquals(id, pets.list().single().key)
        assertNull(pets.load(entries.last().key))
        assertTrue(app.noBackupFilesDir.resolve("pets").listFiles()!!.all { PetLibrary.validKey(it.name) })
    }

    @Test fun codexDirectionalSheetsUseBothExtraRowsAndOldSheetsFallBackToIdle() {
        val library = PetLibrary(app)
        val sheet = requireNotNull(library.load(library.read(png(33, height = 2288).inputStream(), "new.png").single().key))
        val frame = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(frame)
        for (index in 0..31) {
            drawPetFrame(canvas, sheet, PetMove.Look, index.toLong() * PetMove.Look.duration, 192f)
            assertEquals(Color.rgb(33, (9 + index / 8 % 2) * 20, index % 8 * 30), frame.getPixel(96, 96))
        }
        val old = requireNotNull(library.load(library.read(png(123).inputStream(), "old.png").single().key))
        drawPetFrame(canvas, old, PetMove.Look, 0L, 192f)
        assertEquals(Color.rgb(123, 0, 0), frame.getPixel(96, 96))
    }

    @Test fun multiplePickedFilesImportTogetherAndRollbackOnlyNewEntriesOnFailure() {
        val library = PetLibrary(app)
        fun file(name: String, content: ByteArray): android.net.Uri {
            val uri = android.net.Uri.parse("content://uk.plexpoint.dotcha.test/$name")
            org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStream(uri, content.inputStream())
            return uri
        }
        val saved = png(8)
        val entries = library.importFrom(listOf(file("old.png", saved), file("frames.png", png(24, height = 2288))))
        assertEquals(2, entries.size)
        val attempt = listOf(file("duplicate.png", saved), file("new.png", png(36)), file("bad.png", byteArrayOf(4)))
        assertTrue(runCatching { library.importFrom(attempt) }.isFailure)
        assertEquals(entries.map { it.key }.toSet(), library.list().map { it.key }.toSet())
        assertTrue(runCatching { library.importFrom(listOf(android.net.Uri.parse("https://invalid.test/pet.png"))) }.isFailure)
    }

    @Test fun rejectsPathTraversalInvalidDimensionsCorruptMetadataAndUnknownFiles() {
        val pets = PetLibrary(app)
        val raw = png()
        val bad = listOf(archive("../other.png" to raw), archive("one/a.png" to raw, "one/pet.json" to byteArrayOf(3)),
            archive("a.png" to ByteArray(10)), png(width = 1534), png(height = 1800), "not a png".toByteArray())
        for (bytes in bad) {
            assertTrue(runCatching { pets.read(bytes.inputStream(), "invalid.zip") }.isFailure)
            assertTrue(pets.list().isEmpty())
        }
        assertNull(pets.load("../dot-picture"))
        assertFalse(app.noBackupFilesDir.resolve("other.png").exists())
    }

    @Test fun everyPetFromAnImportCanBeSelectedAndRelaunched() {
        // Optional external fixture for local testing. Never log names or copy
        // source sheets to a resource folder, screenshot or test report.
        val sample = System.getenv("DOTCHA_TEST_PET_FILE")?.let(::File)
        val library = PetLibrary(app)
        val entries = if (sample == null) library.read(png(123).inputStream(), "Sample.png")
            else sample.inputStream().use { library.read(it, sample.name) }
        val count = System.getenv("DOTCHA_TEST_PET_COUNT")?.toInt() ?: entries.size
        assertEquals(count, entries.size)
        assertEquals(count, library.list().size)
        val store = PictureFile(app)
        for (entry in entries) {
            store.write(DotPicture(petId = entry.key))
            val picture = store.read()
            val sheet = requireNotNull(PetLibrary(app).load(requireNotNull(picture.petId)))
            assertEquals(1536, sheet.width)
            assertEquals(1872, sheet.height)
            val icon = PetIcon.bitmap(app, picture, sheet, 128, adaptive = true)
            assertTrue(icon.width == 128)
            sheet.recycle()
            icon.recycle()
        }
    }

    @Test fun v1TintAndCropSurviveUpgradeAndAllStyleFieldsRoundTrip() {
        val file = app.noBackupFilesDir.resolve("dot-picture")
        val store = PictureFile(app)
        DataOutputStream(file.outputStream()).use {
            it.writeInt(1)
            it.writeUTF("Sky")
            it.writeBoolean(false)
        }
        assertEquals(DotPicture(DotTint.Sky), store.read())
        DataOutputStream(file.outputStream()).use {
            it.writeInt(1)
            it.writeUTF("Original")
            it.writeBoolean(true)
            it.writeFloat(1.8f)
            it.writeFloat(.45f)
            it.writeFloat(.6f)
            it.write(png(33, 256, 256))
        }
        val photo = store.read()
        assertEquals(PictureCrop(1.8f, .45f, .6f), photo.crop)
        assertEquals(33, Color.red(requireNotNull(photo.photo).getPixel(30, 20)))
        val value = DotPicture(tint = DotTint.Mint, shape = PetShape.Bun, animate = false, matchIcon = false,
            style = PetStyle(Face.Joy, Frames.Shades, Headwear.Headphones, Collar.Bow, Cheeks.Stars, DotTint.Lilac))
        store.write(value)
        assertEquals(value, PictureFile(app).read())
        store.write(DotPicture())
        assertFalse(file.exists())
    }

    @Suppress("DEPRECATION")
    @Test fun existingPinnedArtworkUpdatesInPlaceOnlyOnce() {
        val manager = app.getSystemService(ShortcutManager::class.java)
        val launcher = PetLauncher(app)
        shadowOf(manager).setIsRequestPinShortcutSupported(true)
        val value = DotPicture(DotTint.Sky, shape = PetShape.Moth)
        val previous = Bitmap.createBitmap(288, 288, Bitmap.Config.ARGB_8888)
        assertTrue(launcher.syncShortcut(previous, true))
        assertTrue(launcher.pinned())
        val original = manager.pinnedShortcuts.single()
        launcher.refreshPinnedLayout(value, null)
        val updated = manager.pinnedShortcuts.single()
        assertEquals(original.id, updated.id)
        assertEquals(original.activity, updated.activity)
        assertNotSame(original, updated)
        launcher.refreshPinnedLayout(value, null)
        assertSame(updated, manager.pinnedShortcuts.single())
    }

    @Test fun refreshNeverRequestsANewHomeScreenShortcut() {
        val manager = app.getSystemService(ShortcutManager::class.java)
        shadowOf(manager).setIsRequestPinShortcutSupported(true)
        PetLauncher(app).refreshPinnedLayout(DotPicture(), null)
        assertTrue(manager.pinnedShortcuts.isEmpty())
    }

    @Test fun everyBundledIconTargetsTheSameActivityAndOnlyTheDefaultStartsEnabled() {
        val launcher = PetLauncher(app)
        val original = launcher.target(DotPicture())
        val choices = PetShape.entries.flatMap { pet -> DotTint.entries.map { tint ->
            launcher.target(DotPicture(shape = pet, tint = tint))
        } }.toSet()
        assertEquals(120, choices.size)
        val icons = mutableSetOf<Int>()
        for (name in choices) {
            val info = app.packageManager.getActivityInfo(name, PackageManager.MATCH_DISABLED_COMPONENTS)
            assertEquals(MainActivity::class.java.name, info.targetActivity)
            assertTrue(info.exported)
            assertEquals(name.className, name == original, info.enabled)
            assertTrue(info.iconResource != 0)
            icons += info.iconResource
        }
        assertEquals(120, icons.size)
        assertEquals(original, launcher.target(DotPicture(petId = "test")))
        assertEquals(original, launcher.target(DotPicture(shape = PetShape.Cloud, matchIcon = false)))
        assertEquals(setOf(original), launcher.enabled())
        for (value in listOf(DotPicture(DotTint.Peach, shape = PetShape.Orbit),
            DotPicture(DotTint.Lemon, shape = PetShape.Moth), DotPicture())) {
            assertTrue(launcher.apply(value))
            assertEquals(setOf(launcher.target(value)), launcher.enabled())
        }
    }
}
