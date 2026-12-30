package uk.plexpoint.dotcha

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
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

    @Test fun adaptiveIconsAndDressedShortcutsLeaveSpaceInsideTheLauncherMask() {
        val app = ApplicationProvider.getApplicationContext<DotchaApp>()
        val launcher = PetLauncher(app)
        val size = 160
        val chart = Bitmap.createBitmap(6 * 180, 4 * 180, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(chart)
        canvas.drawColor(0xffe5e6ec.toInt())
        val pixels = IntArray(size * size)
        val background = app.getColor(R.color.icon_background)
        fun checkFrame(value: DotPicture, shortcut: Boolean, slot: Int?) {
            val frame = launcher.preview(value, size, shortcut)
            frame.getPixels(pixels, 0, size, 0, 0, size, size)
            var radius = 0f
            var edge = 0f
            for ((index, color) in pixels.withIndex()) {
                if (Color.alpha(color) < 180 || color == background ||
                    maxOf(Color.red(color), Color.green(color), Color.blue(color)) < 40) continue
                val x = (index % size + .5f) / size - .5f
                val y = (index / size + .5f) / size - .5f
                radius = maxOf(radius, kotlin.math.sqrt(x * x + y * y))
                edge = maxOf(edge, kotlin.math.abs(x), kotlin.math.abs(y))
            }
            val description = "${value.shape} ${value.tint} shortcut=$shortcut radius=$radius edge=$edge"
            assertTrue(description, radius in 0.25f..0.458f)
            assertTrue(description, edge in 0.22f..0.405f)
            if (slot != null) canvas.drawBitmap(frame, (slot % 6 * 180 + 10).toFloat(),
                (slot / 6 * 180 + 10).toFloat(), null)
            frame.recycle()
        }
        for ((index, shape) in PetShape.entries.withIndex()) {
            for ((i, tint) in DotTint.entries.withIndex()) {
                checkFrame(DotPicture(tint, shape = shape), false,
                    index.takeIf { i == index % DotTint.entries.size })
            }
            val styled = DotPicture(DotTint.Lilac, shape = shape, style = PetStyle(
                Face.Smile, Frames.Round, Headwear.Headphones, Collar.Bow))
            checkFrame(styled, true, 12 + index)
        }
        save(chart, "launcher-layout")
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
