package uk.plexpoint.dotcha

import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer

/** Device-only integration check. No API account, glasses, microphone or other media required. */
@RunWith(AndroidJUnit4::class)
class ClipRecordingTest {
    private fun bands(w: Int, h: Int): ByteBuffer {
        val pixels = w * h
        val bytes = ByteArray(pixels * 3 / 2)
        fun plane(offset: Int, length: Int, top: Int, bottom: Int) {
            bytes.fill(top.toByte(), offset, offset + length / 2)
            bytes.fill(bottom.toByte(), offset + length / 2, offset + length)
        }
        plane(0, pixels, 82, 41)
        plane(pixels, pixels / 4, 90, 240)
        plane(pixels + pixels / 4, pixels / 4, 240, 110)
        return ByteBuffer.wrap(bytes)
    }

    @Test fun glassesFramesBecomePortraitMp4sInGallery() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<DotchaApp>()
        for (size in VideoSize.entries) {
            val w = size.width
            val h = size.height
            val frames = bands(w, h)
            val completion = CompletableDeferred<Uri?>()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
            val recorder = ClipRecorder(app, scope) { completion.complete(it) }
            try {
                withContext(Dispatchers.Main) {
                    recorder.start(w, h, Options(videoSize = size, sound = false))
                }
                for (i in 1..60) {
                    if (completion.isCompleted) break
                    recorder.offer(frames, w, h)
                    delay(42)
                }
                withContext(Dispatchers.Main) { recorder.stop() }
                val uri = checkNotNull(withTimeout(30000) { completion.await() }) { "No MP4 for $size" }
                val item = GalleryMedia.read(app).single { it.video && it.uri == uri }
                assertTrue(item.name.startsWith("Dotcha_") && item.name.endsWith(".mp4"))
                val media = MediaMetadataRetriever()
                try {
                    media.setDataSource(app, uri)
                    assertEquals(w.toString(), media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH))
                    assertEquals(h.toString(), media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT))
                    assertNull(media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                    val frame = checkNotNull(media.frameAtTime)
                    val top = frame.getPixel(w / 2, h / 4)
                    val bottom = frame.getPixel(w / 2, 3 * h / 4)
                    assertTrue("Red top band", Color.red(top) > Color.blue(top) + 100)
                    assertTrue("Blue bottom band", Color.blue(bottom) > Color.red(bottom) + 100)
                } finally { media.release() }
            } finally {
                withContext(Dispatchers.Main) { recorder.stop() }
                withTimeoutOrNull(10000) { completion.await() }?.let { app.contentResolver.delete(it, null, null) }
                scope.cancel()
            }
        }
    }
}
