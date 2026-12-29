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

    @Test fun standbyReminderNeedsConsentAndIsThrottledAcrossLaunches() {
        val store = Storage(app)
        val notice = StandbyNotice(app, store)
        val manager = app.getSystemService(android.app.NotificationManager::class.java)
        val permissions = org.robolectric.Shadows.shadowOf(app)
        permissions.denyPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        assertFalse(notice.show(false, 1000L))
        assertEquals(0L, store.lastRecoveryNotice)
        permissions.grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        assertTrue(notice.show(true, 1000L))
        val alert = manager.activeNotifications.single().notification
        assertEquals("Dotcha", alert.extras.getCharSequence(android.app.Notification.EXTRA_TITLE))
        assertNull(alert.actions)
        assertTrue(alert.contentIntent.isImmutable)
        notice.dismiss()
        assertTrue(manager.activeNotifications.isEmpty())
        val relaunched = StandbyNotice(app, Storage(app))
        assertFalse(relaunched.show(false, 900999L))
        assertTrue(relaunched.show(false, 901000L))
        relaunched.dismiss()
        store.forget()
        assertEquals(0L, store.lastRecoveryNotice)
    }

    @Test fun selectedIdsSurviveButNamesAndAccountHintsDoNotGetSaved() {
        val store = Storage(app)
        assertEquals(Options(), store.readOptions())
        val options = Options(remote = false, minutes = 30, continuous = false, quick = true, keep = true, prepare = true,
            button = true, size = UploadSize.Economy, hints = true, quiet = true, volume = 2, mode = CaptureMode.Full)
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
        val manager = AudioRoutes(app) {}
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
                    assertNotEquals("Connect and check", tr("Connect and check"))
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

    @Test fun previewConvertsI420LumaAndChromaWithoutMutatingSource() {
        val red = ByteBuffer.wrap(byteArrayOf(0, 82, 82, 82, 82, 90, -16)).apply { position(1) }
        val bitmap = Imaging.preview(red, 2, 2)!!
        val pixel = bitmap.getPixel(1, 1)
        assertTrue(Color.red(pixel) >= 250 && Color.green(pixel) < 4 && Color.blue(pixel) < 4)
        assertEquals(1, red.position())
        assertNull(Imaging.preview(red, 1, 1))
        assertNull(Imaging.preview(red, 8, 2))
        assertNull(Imaging.preview(red, 0, 2))
        assertNull(Imaging.preview(red, 8192, 2))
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
