package uk.plexpoint.dotcha

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Regenerate with :app:testDebugUnitTest --tests '*PetArtworkTest'. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PetArtworkTest {
    private fun save(image: Bitmap, name: String) {
        val file = File("build/pets/$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun renderEveryStaticLauncherVariantAndCheckDistinctMotion() {
        val app = ApplicationProvider.getApplicationContext<DotchaApp>()
        val classic = BitmapFactory.decodeResource(app.resources, R.drawable.dot_avatar)
        val chart = Bitmap.createBitmap(4 * 260, 3 * 260, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(chart)
        canvas.drawColor(0xfff1f2f6.toInt())
        val names = mutableSetOf<String>()
        for ((index, shape) in PetShape.entries.withIndex()) {
            val left = index % 4 * 260 + 10
            val top = index / 4 * 260 + 10
            for ((i, tint) in DotTint.entries.withIndex()) {
                val picture = DotPicture(tint = tint, shape = shape)
                val frame = PetIcon.bitmap(app, picture, null, 288, classic = classic)
                assertTrue(frame.getPixel(144, 144) ushr 24 > 180)
                val name = "pet_" + PetIcon.suffix(shape, tint)
                assertTrue(names.add(name))
                if (picture != DotPicture()) save(frame, "launcher/" + name)
                if (i == index % DotTint.entries.size) {
                    canvas.drawBitmap(frame, null, Rect(left, top, left + 240, top + 240), null)
                }
                frame.recycle()
            }
            if (shape != PetShape.Classic) {
                val artist = PetPainter(DotPicture(shape = shape, style = PetStyle(
                    Face.Smile, Frames.Round, Headwear.Headphones, Collar.Bow)))
                val first = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
                val last = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
                artist.draw(Canvas(first), 256f, moving = true)
                artist.draw(Canvas(last), 256f, 3.37f, .65f, .5f, moving = true)
                assertFalse(first.sameAs(last))
                if (shape == PetShape.Cloud) save(first, "dressed")
            }
        }
        save(chart, "lineup")
        if (System.getenv("DOTCHA_MOTION_PREVIEW") == "1") exportMotion()
    }

    private fun exportMotion() {
        val pets = listOf(
            DotPicture(DotTint.Lemon, shape = PetShape.Kitten,
                style = PetStyle(Face.Wink, hat = Headwear.Daisy, collar = Collar.Bandana)),
            DotPicture(DotTint.Lilac, shape = PetShape.Cloud,
                style = PetStyle(Face.Smile, Frames.Round, Headwear.Headphones, Collar.Bow, Cheeks.Freckles)),
            DotPicture(DotTint.Mint, shape = PetShape.Moth,
                style = PetStyle(Face.Smile, hat = Headwear.Crown, accent = DotTint.Lilac))
        ).map(::PetPainter)
        val image = Bitmap.createBitmap(720, 240, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        repeat(112) { index ->
            canvas.drawColor(0xfff5f5f9.toInt())
            for ((slot, painter) in pets.withIndex()) {
                val start = canvas.save()
                canvas.translate(slot * 240f, 0f)
                val time = (index / 24f + slot * 1.48f) % 4.65f
                painter.draw(canvas, 240f, time, greet = ((time - .8f) / 1.2f).coerceIn(0f, 1f), moving = true)
                canvas.restoreToCount(start)
            }
            save(image, "motion/frame" + index.toString().padStart(3, '0'))
        }
    }
}
