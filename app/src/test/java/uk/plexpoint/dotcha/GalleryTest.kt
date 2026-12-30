package uk.plexpoint.dotcha

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowContentResolver
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryTest {
    private val app get() = ApplicationProvider.getApplicationContext<DotchaApp>()

    /** Only emulate Android's storage provider. Query construction, writing, publishing,
     * reading and sharing are the same operations used by the app. */
    private class Library(val files: File) : ContentProvider() {
        val photo = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val clip = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        val shot = ContentUris.withAppendedId(photo, 74L)
        val output = File(files, "gallery-test.jpg")
        var pending: ContentValues? = null
        var published = false
        var fail = false
        var cleaned = false
        override fun onCreate() = true
        override fun getType(uri: Uri) = if (uri == shot) "image/jpeg" else null
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                           selectionArgs: Array<out String>?, order: String?): Cursor {
            val video = uri == clip
            assertTrue(uri == photo || video)
            assertEquals("relative_path = ? AND owner_package_name = ? AND is_pending = 0 AND is_trashed = 0", selection)
            assertEquals(listOf(if (video) "Movies/Dotcha/" else "Pictures/Dotcha/", context!!.packageName),
                selectionArgs!!.toList())
            return MatrixCursor(checkNotNull(projection)).apply {
                if (video) addRow(arrayOf<Any>(73L, "Dotcha_73.mp4", 120L, 720, 1280, 4310L))
                else {
                    addRow(arrayOf<Any>(26L, "Other.jpg", 195L, 20, 45))
                    addRow(arrayOf<Any>(4L, "Dotcha_old.heic", 114L, 3000, 4000))
                    if (published) addRow(arrayOf<Any>(74L, pending!!.getAsString("_display_name"), 120L, 160, 288))
                }
            }
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            assertEquals(photo, uri)
            pending = ContentValues(values)
            assertEquals(1, pending!!.getAsInteger("is_pending"))
            assertEquals("Pictures/Dotcha", pending!!.getAsString("relative_path"))
            return shot
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            assertEquals(shot, uri)
            return ParcelFileDescriptor.open(output, ParcelFileDescriptor.parseMode(mode))
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?): Int {
            assertEquals(shot, uri)
            assertEquals(0, values!!.getAsInteger("is_pending"))
            assertTrue(output.length() > 0L)
            published = !fail
            return if (fail) 0 else 1
        }
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?): Int {
            assertEquals(shot, uri)
            cleaned = true
            return if (output.delete()) 1 else 0
        }
    }

    private fun provider(): Library {
        val lib = Library(app.cacheDir)
        lib.attachInfo(app, ProviderInfo().apply { authority = MediaStore.AUTHORITY })
        ShadowContentResolver.registerProviderInternal(MediaStore.AUTHORITY, lib)
        return lib
    }

    private fun picture(): Shot {
        val image = Bitmap.createBitmap(160, 288, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.CYAN)
        return Imaging.fromBitmap(image, nowMs())
    }

    @Test fun ownPublishedMediaIsSortedAndTheOriginalIsSharedReadOnly() = runBlocking {
        val library = provider()
        val shot = picture()
        Imaging.save(app, shot)
        assertTrue(library.published)
        assertArrayEquals(shot.original, library.output.readBytes())
        val items = GalleryMedia.read(app)
        assertEquals(3, items.size)
        val first = items.first()
        assertEquals(library.shot, first.uri)
        assertEquals("Dotcha_old.heic", items.last().name)
        assertFalse(first.video)
        val video = items[1]
        assertTrue(video.video)
        assertEquals(4310L, video.duration)
        assertEquals(120000L, video.date)
        assertEquals(1280, video.height)
        for (item in items) {
            val intent = GalleryMedia.share(item)
            assertEquals(Intent.ACTION_SEND, intent.action)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
            assertEquals(item.uri, intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            assertEquals(if (item.video) "video/mp4" else "image/*", intent.type)
        }
        val shown = GalleryMedia.image(app.contentResolver, first, thumb = false)
        assertEquals(160, shown.width)
        assertEquals(288, shown.height)
        val avatar = app.model.pictures.decode(first.uri)
        assertNotNull(avatar.photo)
        assertEquals(288, avatar.photo!!.height)
        assertFalse(library.cleaned)
    }

    @Test fun writeFailureRemovesOnlyThePendingPhoto() = runBlocking {
        val library = provider()
        library.fail = true
        val shot = picture()
        assertTrue(runCatching { Imaging.save(app, shot) }.isFailure)
        assertFalse(library.published)
        assertTrue(library.cleaned)
        assertFalse(library.output.exists())
        assertEquals(listOf("Dotcha_73.mp4", "Dotcha_old.heic"), GalleryMedia.read(app).map { it.name })
    }

    @Test fun cameraQualityUpgradesPreserveOtherSettingsAndGuardInvalidValues() {
        val preferences = app.getSharedPreferences("dotcha", Context.MODE_PRIVATE)
        preferences.edit().putBoolean("quick", true).putBoolean("autoConnect", false).apply()
        val storage = Storage(app)
        val defaults = storage.readOptions()
        assertTrue(defaults.quick)
        assertFalse(defaults.autoConnect)
        assertEquals(VideoSize.High, defaults.videoSize)
        assertEquals(30, defaults.frameRate)
        assertTrue(defaults.callSounds)
        assertEquals(StillSize.Full, defaults.still)
        for (video in VideoSize.entries) for (size in StillSize.entries) for (fps in listOf(15, 24, 30)) {
            val next = defaults.copy(videoSize = video, frameRate = fps, still = size, sound = false)
            storage.writeOptions(next)
            assertEquals(next, Storage(app).readOptions())
        }
        preferences.edit().putString("videoSize", "future").putString("stillSize", "future")
            .putInt("frameRate", 250).apply()
        assertEquals(defaults.copy(sound = false), storage.readOptions())
        assertEquals(StillSize.Full, defaults.copy(mode = CaptureMode.Full, still = StillSize.Snapshot).normalized().still)
    }
}
