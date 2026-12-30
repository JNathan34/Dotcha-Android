package uk.plexpoint.dotcha

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.LocaleList
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rGB")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AndroidDataTest {
    private val app get() = ApplicationProvider.getApplicationContext<DotchaApp>()

    @Test fun previewCorrectsEitherSensorRotationBeforeReviewSaveAndUpload() {
        val upright = Bitmap.createBitmap(200, 360, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(upright)
        upright.eraseColor(Color.RED)
        canvas.drawRect(0f, 180f, 200f, 360f, android.graphics.Paint().apply { color = Color.BLUE })
        val live = Imaging.resized(upright, 90)
        fun checkTopAndBottom(photo: Bitmap) {
            assertEquals(200, photo.width)
            assertEquals(360, photo.height)
            assertTrue(Color.red(photo.getPixel(75, 36)) > 200)
            assertTrue(Color.blue(photo.getPixel(75, 324)) > 200)
        }
        assertSame(upright, Imaging.matchPreview(upright, live))
        for (turn in listOf(androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90,
                androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270)) {
            val raw = Imaging.orient(upright, turn)
            val wire = ByteArrayOutputStream().also { raw.compress(Bitmap.CompressFormat.JPEG, 97, it) }.toByteArray()
            for (shot in listOf(Imaging.fromBitmap(raw, nowMs(), reference = live), Imaging.fromBytes(wire, nowMs(), live))) {
                assertEquals(200 to 360, shot.width to shot.height)
                checkTopAndBottom(shot.preview)
                checkTopAndBottom(BitmapFactory.decodeByteArray(shot.original, 0, shot.original.size)!!)
                val bytes = runBlocking { Imaging.jpeg(shot, UploadSize.Standard) }
                checkTopAndBottom(BitmapFactory.decodeByteArray(bytes, 0, bytes.size)!!)
                val once = Imaging.rotate(shot)
                assertEquals(360 to 200, once.width to once.height)
                checkTopAndBottom(Imaging.rotate(Imaging.rotate(Imaging.rotate(once))).preview)
            }
        }
    }

    @Test fun exifPortraitAndSensorLandscapeYieldOneUprightPhoto() {
        val image = Bitmap.createBitmap(480, 270, Bitmap.Config.ARGB_8888)
        image.eraseColor(Color.RED)
        android.graphics.Canvas(image).drawRect(240f, 0f, 480f, 270f, android.graphics.Paint().apply { color = Color.BLUE })
        val file = java.io.File(app.cacheDir, "sensor-with-rotation.jpg")
        file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 97, it)) }
        val exif = androidx.exifinterface.media.ExifInterface(file)
        exif.setAttribute(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, "6")
        exif.saveAttributes()
        val upright = Imaging.orient(image, 6)
        fun checkVertical(shot: Shot) {
            assertEquals(270, shot.preview.width)
            assertEquals(480, shot.preview.height)
            assertTrue(Color.red(shot.preview.getPixel(110, 30)) > 225)
            assertTrue(Color.blue(shot.preview.getPixel(110, 400)) > 225)
        }
        val bytes = file.readBytes()
        val reviewed = Imaging.fromBytes(bytes, nowMs(), upright)
        checkVertical(reviewed)
        checkVertical(Imaging.fromBytes(reviewed.original, nowMs()))
    }

    @Test fun privatePictureKeepsItsCropAfterReloadAndRestoreRemovesThePhoto() {
        val store = PictureFile(app)
        assertEquals(DotPicture(), store.read())
        store.write(DotPicture(DotTint.Rose))
        assertEquals(DotTint.Rose, PictureFile(app).read().tint)
        val image = Bitmap.createBitmap(360, 240, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.RED) }
        val crop = PictureCrop().adjust(360, 240, 2f, -3f, -3f)
        val picture = DotPicture(photo = image, crop = crop)
        store.write(picture)
        val again = PictureFile(app).read()
        assertEquals(crop, again.crop)
        assertEquals(Color.RED, requireNotNull(again.photo).getPixel(5, 5))
        assertEquals(android.graphics.Rect(240, 120, 360, 240), again.crop.bounds(360, 240))
        val opposite = crop.adjust(360, 240, 20f, 5f, 5f)
        assertEquals(android.graphics.Rect(0, 0, 60, 60), opposite.bounds(360, 240))
        store.write(DotPicture())
        assertEquals(DotPicture(), store.read())
        assertFalse(app.noBackupFilesDir.resolve("dot-picture").exists())
    }

    @Test fun standbyReminderNeedsConsentAndIsThrottledAcrossLaunches() {
        val store = Storage(app)
        val notice = StandbyNotice(app, store)
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        val permissions = org.robolectric.Shadows.shadowOf(app)
        permissions.denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(notice.show(1000L))
        assertEquals(0L, store.lastRecoveryNotice)
        permissions.grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(notice.show(1000L))
        val alert = manager.activeNotifications.single().notification
        assertEquals("Dotcha", alert.extras.getCharSequence(android.app.Notification.EXTRA_TITLE))
        assertNull(alert.actions)
        assertTrue(alert.contentIntent.isImmutable)
        notice.dismiss()
        assertTrue(manager.activeNotifications.isEmpty())
        val relaunched = StandbyNotice(app, Storage(app))
        assertFalse(relaunched.show(900999L))
        assertTrue(relaunched.show(901000L))
        relaunched.dismiss()
        store.forget()
        assertEquals(0L, store.lastRecoveryNotice)
    }

    @Test fun repairOldAutomaticOffOnceAndRememberEveryNewOptOut() {
        val prefs = app.getSharedPreferences("dotcha", Context.MODE_PRIVATE)
        val store = Storage(app)
        fun legacy() {
            prefs.edit().clear().putBoolean("remote", false).apply()
            store.selection = Dot("space", "one", "thread", "Test")
            store.events = listOf(RecoveryEvent(20, "App", "Turned off manually"),
                RecoveryEvent(10, "Glasses status changed", "Glasses reconnected"))
        }
        legacy()
        store.events = listOf(RecoveryEvent(30, "Shortcut", "No continuous standby to resume")) + store.events
        assertTrue(store.readOptions().remote)
        assertTrue(Storage(app).readOptions().remote)
        assertEquals("Automatic standby restored", store.events.first().outcome)
        assertEquals(1, store.events.count { it.outcome == "Automatic standby restored" })
        assertNull(store.knownPair)
        assertNull(store.autoGrant)
        store.writeOptions(Options(remote = false))
        assertFalse(Storage(app).readOptions().remote)
        for (option in listOf("continuous", "autoConnect")) {
            legacy()
            prefs.edit().putBoolean(option, false).apply()
            assertFalse(store.readOptions().remote)
        }
        legacy()
        prefs.edit().putInt("minutes", 30).apply()
        assertFalse(store.readOptions().remote)
        legacy()
        store.events = emptyList()
        assertFalse(store.readOptions().remote)
        legacy()
        store.selection = null
        assertFalse(store.readOptions().remote)
        legacy()
        store.events = listOf(RecoveryEvent(30, "Remote", "One-call mode ended")) + store.events
        assertFalse(store.readOptions().remote)
    }

    @Test fun selectedIdsSurviveButNamesAndAccountHintsDoNotGetSaved() {
        val store = Storage(app)
        assertEquals(Options(), store.readOptions())
        val options = Options(remote = false, minutes = 30, continuous = false, quick = true, keep = true, prepare = true,
            button = true, size = UploadSize.Economy, hints = true, quiet = true, volume = 2, mode = CaptureMode.Full,
            callSounds = false)
        store.writeOptions(options)
        val dot = Dot("space", "dot", "thread", "Confidential name")
        store.selection = dot
        val pair = Binding("registered", "output")
        store.knownPair = pair.key
        store.autoGrant = pair.scope(dot)
        store.standbyUntil = 9000
        val second = Storage(app)
        assertEquals(options, second.readOptions())
        assertTrue(dot.same(second.selection))
        assertEquals("Dot", second.selection?.name)
        val values = app.getSharedPreferences("dotcha", Context.MODE_PRIVATE).all.toString()
        assertFalse(values.contains("Confidential") || values.contains("registered") || values.contains("output"))
        assertEquals(pair.key, second.knownPair)
        assertEquals(pair.scope(dot), second.autoGrant)
        second.forget()
        assertNull(store.selection)
        assertNull(store.knownPair)
        assertNull(store.autoGrant)
        assertEquals(0L, store.standbyUntil)
        assertFalse(store.readOptions().remote)
    }

    @Test fun unfinishedCallReferencesSurviveAndAreRemovedByDisconnect() {
        val store = Storage(app)
        val records = listOf(PendingCall("workspace1", "one", "rtc_1"), PendingCall("workspace2", "two", "rtc_2"))
        assertTrue(store.journal.read().isEmpty())
        store.journal.write(records)
        assertEquals(records, Storage(app).journal.read())
        assertTrue(app.noBackupFilesDir.resolve("pending-calls.json").exists())
        store.forget()
        assertTrue(Storage(app).journal.read().isEmpty())
        assertFalse(app.noBackupFilesDir.resolve("pending-calls.json").exists())
    }

    @Test fun invalidStoredIdentifiersCannotRestoreAccount() {
        val shared = app.getSharedPreferences("dotcha", Context.MODE_PRIVATE)
        shared.edit().putString("selected", """{"id":"../other","workspace":"space","thread":"thread"}""").commit()
        assertNull(Storage(app).selection)
        val dot = Dot.from(JSONObject().put("id","d").put("workspace","s").put("thread","t")
            .put("name", "  \n\u202eLuna\u200b\u0000"))
        assertEquals("Luna", dot.name)
    }

    @Test fun latestShortcutIsSeparateFromTwentyItemHistory() {
        val remote = app.model.remote
        remote.event("Shortcut", "Last recovery succeeded")
        repeat(30) { remote.event("Audio changed", "Waiting for glasses audio") }
        val restored = Storage(app)
        assertEquals(20, restored.events.size)
        assertTrue(restored.events.none { it.source == "Shortcut" })
        assertEquals("Last recovery succeeded", restored.lastShortcut?.outcome)
        remote.clearHistory()
        assertTrue(restored.events.isEmpty())
        assertNull(restored.lastShortcut)
    }

    @Test fun mediaBindingFollowsTheRegisteredBluetoothOutputOnly() {
        val manager = app.model.audio
        val device = GlassesInfo("pair", "My Meta glasses", true, true)
        val output = Route("7", "My Meta glasses", true, "AA:11")
        val approved = manager.binding(device, output)!!
        assertNull(manager.binding(device, output.copy(bluetooth = false)))
        assertNull(manager.binding(device.copy(worn = false), output))
        assertNull(manager.binding(device, output.copy(name = "Other")))
        assertNull(manager.binding(device.copy(id = "other"), output, approved.key))
        assertNull(manager.binding(device, output.copy(address = "AB:11"), approved.key))
        assertEquals(approved, manager.binding(device, output.copy(id = "10", name = "Renamed"), approved.key))
    }

    @Test fun allLanguagesFormatNumbersAndDoNotInterpretNamesAsFormatStrings() {
        val langs = listOf("ko-KR", "ja-JP", "es-ES", "zh-CN", "en-GB", "en-US", "fr-FR")
        val expected = listOf("ko-KR", "ja-JP", "es-ES", "zh-CN", "en-GB", "en-US", "en-US")
        try {
            for ((i, tag) in langs.withIndex()) {
                val config = Configuration(app.resources.configuration)
                config.setLocales(LocaleList(Locale.forLanguageTag(tag)))
                val localized = app.createConfigurationContext(config)
                Language.load(localized)
                assertEquals(tag, expected[i], Language.tag)
                val unsafeName = "Luna 100% %@ %s"
                assertTrue(tr("Call %@", unsafeName).contains(unsafeName))
                if (i < 4) {
                    assertNotEquals("Language", tr("Language"))
                    assertNotEquals("App updates", tr("App updates"))
                    assertNotEquals("Automatic updates", tr("Automatic updates"))
                    assertNotEquals("Check now", tr("Check now"))
                    assertTrue(tr("Dotcha %@ is ready. Open App updates to install it.", "1.10.0").contains("1.10.0"))
                    assertNotEquals("Your Dot just got eyes.", tr("Your Dot just got eyes."))
                    assertNotEquals("Call Dot", localized.getString(R.string.call_shortcut))
                    assertNotEquals("Check with my glasses", Commands(Language.tag).phrases.capture)
                    assertTrue(tr("“Check with my glasses”").isNotEmpty())
                }
                val base = JSONObject(app.assets.open("strings-es.json").bufferedReader().use { it.readText() })
                val token = Regex("%(@|d|[.][0-9]f|%)")
                for (key in base.keys()) {
                    val types = token.findAll(key).map { it.groupValues[1] }.toList()
                    val args = types.filter { it != "%" }.map {
                        when (it) { "@" -> "Value"; "d" -> 7; else -> 1.5 }
                    }.toTypedArray<Any>()
                    if (args.isNotEmpty()) assertTrue("$tag $key", tr(key, *args).isNotEmpty())
                }
            }
        } finally { Language.load(app) }
    }

    @Test fun buffersSurviveAChangeOfResolutionAndDoNotOverwriteThePreviousStill() {
        val buffers = Imaging.PreviewBuffers()
        fun frame(width: Int, height: Int, luma: Int): Bitmap {
            val count = width * height
            val yuv = ByteArray(count * 3 / 2) { if (it < count) luma.toByte() else 128.toByte() }
            return Imaging.fullPreview(yuv, width, height, buffers)
        }
        val first = frame(720, 1280, 235)
        val pixels = buffers.pixels
        val second = frame(360, 640, 16)
        assertSame(pixels, buffers.pixels)
        assertEquals(720, first.width)
        assertEquals(1280, first.height)
        assertEquals(360, second.width)
        assertEquals(640, second.height)
        assertEquals(Color.WHITE, first.getPixel(40, 40))
        assertEquals(Color.BLACK, second.getPixel(40, 40))
    }

    @Test fun previewConvertsI420LumaAndChromaWithoutMutatingSource() {
        val red = ByteBuffer.wrap(byteArrayOf(0, 82, 82, 82, 82, 90, -16)).apply { position(1) }
        val preview = PreviewFrames()
        assertTrue(preview.offer(red, 2, 2, 0))
        val frame = preview.frames.tryReceive().getOrThrow()
        val bitmap = Imaging.fullPreview(frame.data, frame.width, frame.height, Imaging.PreviewBuffers())
        val pixel = bitmap.getPixel(1, 1)
        assertTrue(Color.red(pixel) >= 250 && Color.green(pixel) < 4 && Color.blue(pixel) < 4)
        assertEquals(1, red.position())
        assertFalse(preview.offer(red, 1, 1, 0))
        assertFalse(preview.offer(red, 8, 2, 0))
        assertFalse(preview.offer(red, 0, 2, 0))
        assertFalse(preview.offer(red, 8192, 2, 0))
    }

    @Test fun onlyAnUnmodifiedOriginalIsHeldForExportWhileUploadsAreResizedJpegs() {
        val bitmap = Bitmap.createBitmap(2400, 1800, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.MAGENTA)
        val output = ByteArrayOutputStream()
        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        val original = output.toByteArray()
        val shot = Imaging.fromBytes(original, nowMs())
        assertArrayEquals(original, shot.original)
        assertEquals("image/png", shot.mime)
        assertEquals(2400, shot.width)
        assertEquals(1800, shot.height)
        for (choice in UploadSize.entries) {
            val jpeg = runBlocking { Imaging.jpeg(shot, choice) }
            assertTrue(jpeg.size <= 4500000)
            assertArrayEquals(byteArrayOf(-1, -40, -1), jpeg.copyOfRange(0, 3))
            val uploaded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)!!
            assertEquals(choice.edge, uploaded.width)
            assertEquals(choice.edge * 3 / 4, uploaded.height)
        }
        assertArrayEquals(original, shot.original)
        assertThrows(Failure::class.java) { Imaging.fromBytes(ByteArray(0), nowMs()) }
        assertThrows(Failure::class.java) { Imaging.fromBytes(byteArrayOf(4,5,6), nowMs()) }
    }

    @Test fun webrtcOnlyReactsToTheSmallAudioEvent() {
        fun event(s: String) = VoicePeer.isOutput(ByteBuffer.wrap(s.toByteArray()))
        assertTrue(event("""{"type":"output_audio_buffer.started"}"""))
        assertFalse(event("""{"type":"output_audio_buffer.stopped"}"""))
        assertFalse(event("""{"text":"output_audio_buffer.started"}"""))
        assertFalse(event("not JSON"))
        assertFalse(event(" ".repeat(4097)))
    }

    @Test fun timingAndBatteryAreBoundToASingleCall() {
        val metrics = Metrics(app)
        metrics.current = CallMetric(Trigger.App, started = 100, connected = 1000)
        metrics.audio(800)
        assertNull(metrics.current?.first)
        metrics.audio(1200, true)
        assertEquals(1100L, metrics.current?.estimated)
        metrics.audio(1350)
        assertEquals(1250L, metrics.current?.first)
        metrics.photo(PhotoMetric(2000, mode = CaptureMode.Full, size = UploadSize.Standard,
            background = false, reused = false, accepted = 200))
        metrics.audio(2100)
        assertNull(metrics.photos.first().audio)
        metrics.audio(2300)
        assertEquals(300L, metrics.photos.first().audio)
        metrics.endCall(true)
        assertNull(metrics.current)
        repeat(15) { metrics.current = CallMetric(Trigger.App); metrics.endCall(false) }
        assertEquals(10, metrics.calls.size)
        repeat(105) { metrics.capture(CameraMetric(CaptureMode.Preview, 1000, "Unknown", 1024)) }
        assertEquals(100, metrics.camera.size)
        val point = BatteryPoint(64, false)
        val battery = Interval("Voice call", point, point, false)
        assertEquals(-2, battery.update(BatteryPoint(62, false)).change)
        assertNull(battery.update(BatteryPoint(65, true)).change)
        assertNull(battery.update(BatteryPoint(null, null)).change)
        assertEquals(3L, listOf(6L, 2L, 1L, 4L).median())
        assertNull(emptyList<Long>().median())
    }
}
