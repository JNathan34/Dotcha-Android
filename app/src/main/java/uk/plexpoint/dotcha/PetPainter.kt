package uk.plexpoint.dotcha

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.PathParser
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withSave
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

internal fun blend(a: Int, b: Int, amount: Float) = ColorUtils.blendARGB(a, b, amount.coerceIn(0f, 1f))

/** A common 240-unit stage for editor previews, the call, Home and launcher art.
 * The eyes, paws, ears and accessories use independent pivots. The three pixel
 * pets are drawn to a small nearest-neighbour canvas with the same anchors. */
internal class PetPainter(private val picture: DotPicture) {
    private val pet = picture.shape
    private val style = picture.style
    private val coat = picture.tint.color
    private val white = Color.WHITE
    private val ink = 0xff1b1c31.toInt()
    private val iris = 0xff373954.toInt()
    private val mouth = 0xff4b233b.toInt()
    private val rose = 0xffff718f.toInt()
    private val gold = 0xffffca37.toInt()
    private val cream = 0xfffff6dc.toInt()
    private val shade = blend(coat, 0xff342561.toInt(), .42f)
    private val light = blend(coat, white, .64f)
    private val accent = style.accent.color
    private val deep = blend(accent, 0xff331440.toInt(), .45f)
    private val paint = Paint().apply {
        isAntiAlias = !pet.pixel
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val pixelBuffer = if (pet.pixel) createBitmap(64, 64) else null
    private val lowRes = pixelBuffer?.let(::Canvas)
    private val box = RectF()
    private val paths = mutableMapOf<String, Path>()
    private val lights = mutableMapOf<Int, Shader>()
    private val shiny = RadialGradient(91f, 74f, 147f,
        intArrayOf(blend(light, white, .49f), light, coat, shade), floatArrayOf(0f, .42f, .79f, 1f), Shader.TileMode.CLAMP)
    private val bodyShadow = RadialGradient(120f, 213f, 78f, 0x2938335b, 0x0038335b, Shader.TileMode.CLAMP)
    private val glint = LinearGradient(65f, 44f, 93f, 171f, 0xbbffffff.toInt(), 0x00ffffff, Shader.TileMode.CLAMP)
    private val mirror = LinearGradient(70f, 95f, 99f, 143f, iris, ink, Shader.TileMode.CLAMP)

    private fun reset(color: Int, stroke: Float = 0f, shader: Shader? = null): Paint {
        paint.shader = shader
        paint.color = color
        paint.style = if (stroke == 0f) Paint.Style.FILL else Paint.Style.STROKE
        paint.strokeWidth = stroke
        return paint
    }

    private fun Canvas.oval(x: Float, y: Float, w: Float, h: Float, color: Int,
                            stroke: Float = 0f, shader: Shader? = null) {
        drawOval(x - w, y - h, x + w, y + h, reset(color, stroke, shader))
    }
    private fun Canvas.round(l: Float, t: Float, r: Float, b: Float, radius: Float, color: Int,
                             stroke: Float = 0f, shader: Shader? = null) {
        drawRoundRect(l, t, r, b, radius, radius, reset(color, stroke, shader))
    }
    private fun Canvas.path(data: String, color: Int, stroke: Float = 0f, shader: Shader? = null) {
        val path = paths.getOrPut(data) { PathParser.createPathFromPathData(data) }
        drawPath(path, reset(color, stroke, shader))
    }
    private inline fun Canvas.layer(block: Canvas.() -> Unit) {
        withSave { block() }
    }
    private inline fun Canvas.side(block: Canvas.(Float) -> Unit) {
        block(-1f)
        layer { translate(240f, 0f); scale(-1f, 1f); block(1f) }
    }
    private fun Canvas.orb(x: Float, y: Float, w: Float, h: Float, color: Int = coat, edge: Int = shade) = layer {
        translate(x, y)
        scale(w, h)
        val gradient = lights.getOrPut(color) {
            RadialGradient(-.24f, -.51f, 1.62f,
                intArrayOf(blend(color, white, .69f), color, edge), floatArrayOf(0f, .62f, 1f), Shader.TileMode.CLAMP)
        }
        drawCircle(0f, 0f, 1f, reset(white, shader = gradient))
    }
    private fun Canvas.spark(x: Float, y: Float, size: Float, color: Int) = layer {
        translate(x, y)
        scale(size / 10, size / 10)
        path("M0 -11 Q1 -1 10 0 Q1 1 0 11 Q-1 1 -10 0 Q-1 -1 0 -11", color)
    }
    private fun Canvas.heart(x: Float, y: Float, size: Float, color: Int, stroke: Float = 0f) = layer {
        translate(x, y)
        scale(size / 10, size / 10)
        path("M0 -5 C-6 -16 -18 -4 0 9 C18 -4 6 -16 0 -5Z", color, stroke)
    }

    fun draw(target: Canvas, edge: Float, seconds: Float = 0f, voice: Float = 0f, greet: Float = 0f,
             moving: Boolean = false, shadow: Boolean = true) {
        if (lowRes != null && pixelBuffer != null) {
            pixelBuffer.eraseColor(Color.TRANSPARENT)
            lowRes.layer {
                scale(64f / 240, 64f / 240)
                stage(seconds, voice, greet, moving, false)
            }
            box.set(0f, 0f, edge, edge)
            target.drawBitmap(pixelBuffer, null, box, null)
        } else target.layer {
            scale(edge / 240, edge / 240)
            stage(seconds, voice, greet, moving, shadow)
        }
    }

    private fun Canvas.stage(t: Float, volume: Float, greet: Float, moving: Boolean, shadow: Boolean) {
        val breath = if (moving) sin(t * 2.58f) else 0f
        val talk = if (moving) volume.coerceIn(0f, 1f) else 0f
        val hello = if (moving) sin(greet * PI.toFloat()).coerceAtLeast(0f) else 0f
        val airborne = 4f * breath + 10f * hello + 3f * talk
        val glance = if (moving) (sin(t * 1.7f) * 1.5f + sin(t * .6f)) else 0f
        val blink = if (moving) max(0f, 1f - abs((t % 4.65f) - 3.37f) * 8f) else 0f
        if (shadow) layer {
            scale(1f - airborne * .009f, .14f, 120f, 213f)
            oval(120f, 213f, 78f, 78f, white, shader = bodyShadow)
        }
        translate(0f, -airborne)
        rotate(breath * 1.8f + hello * 5f, 120f, 134f)
        val wave = sin(greet * 30f) * hello
        val angular = pet == PetShape.Star || pet == PetShape.Cloud
        if (!angular) side { side ->
            layer {
                rotate(13f + side * breath * 6f, 84f, 192f)
                orb(85f, 191f, 23f, 15f)
            }
        }
        when (pet) {
            PetShape.Bun -> side { side -> layer {
                rotate(-12f + breath * 4f - side * hello * 8f, 85f, 77f)
                orb(86f, 62f, 23f, 51f)
                oval(87f, 55f, 11f, 29f, blend(rose, light, .52f))
            } }
            PetShape.Bear -> side {
                orb(63f, 67f, 34f, 34f)
                oval(63f, 67f, 21f, 21f, blend(coat, ink, .23f))
                oval(63f, 71f, 17f, 16f, blend(coat, rose, .38f))
            }
            PetShape.Kitten -> side { side -> layer {
                rotate(side * (breath * 1.5f + hello * 5f), 55f, 76f)
                path("M39 97 Q26 18 47 28 Q73 34 102 64Z", white, shader = shiny)
                path("M49 81 Q39 31 50 41 Q74 52 83 64Z", blend(coat, rose, .61f))
            } }
            PetShape.Sprout -> layer {
                rotate(-6f * breath + 10f * hello, 120f, 61f)
                path("M120 65 Q119 46 127 32", 0xff487551.toInt(), 6f)
                path("M120 48 Q85 55 81 21 Q122 19 120 48", 0xff76bb61.toInt())
                path("M121 43 Q123 9 165 14 Q158 49 121 43", 0xffa1db65.toInt())
                path("M123 42 L147 25 M116 45 L96 31", 0xff488c56.toInt(), 3f)
            }
            PetShape.Orbit -> layer {
                rotate(5f * breath, 120f, 53f)
                path("M120 60 L132 24", iris, 5f)
                orb(133f, 23f, 11f, 11f, accent, deep)
                side { orb(39f, 123f, 20f, 29f) }
            }
            PetShape.Chip -> side {
                round(67f, 27f, 76f, 65f, 1f, ink)
                round(58f, 20f, 85f, 39f, 3f, accent)
                round(26f, 100f, 46f, 145f, 4f, shade)
            }
            PetShape.Moss -> side { side -> layer {
                rotate(side * breath * 4f, 86f, 77f)
                orb(78f, 64f, 31f, 31f)
                oval(78f, 61f, 17f, 16f, blend(coat, rose, .4f))
            } }
            PetShape.Moth -> side { side -> layer {
                rotate(-6f - side * 2f * wave + breath * 6f, 48f, 122f)
                path("M77 121 Q-14 88 18 36 Q62 35 100 96 M74 119 Q-2 107 25 180 Q57 188 88 146", deep)
                path("M65 105 Q12 83 26 49 Q67 52 86 90 M61 140 Q18 121 32 166 Q56 163 80 136", accent)
                spark(36f, 71f, 9f, cream)
                path("M101 66 Q100 31 81 26", ink, 5f)
                oval(80f, 25f, 7f, 7f, gold)
            } }
            else -> Unit
        }
        body()
        if (pet == PetShape.Moss) {
            round(84f, 159f, 156f, 184f, 13f, light)
            oval(120f, 168f, 8f, 5f, shade)
        }
        if (pet == PetShape.Orbit || pet == PetShape.Chip) {
            round(49f, 78f, 191f, 163f, if (pet.pixel) 13f else 39f, blend(coat, white, .64f))
            round(49f, 78f, 191f, 163f, if (pet.pixel) 13f else 39f, shade, 3f)
        }
        if (pet == PetShape.Bear) oval(120f, 147f, 28f, 22f, cream)
        if (pet == PetShape.Kitten) side {
            path("M56 139 L27 133 M57 147 L28 151", shade, 3.2f)
        }
        layer {
            translate(glance, 1.6f * breath)
            cheeks()
            face(blink, glance, talk)
            spectacles()
        }
        headwear()
        if (!angular || hello > .01f) side { side -> layer {
            val raising = if (side > 0f) hello else 0f
            if (angular) {
                if (side < 0f) return@layer
                scale(raising, raising, 54f, 165f)
            }
            rotate(-28f + breath * 4f, 54f, 166f)
            orb(54f, 165f, 15f, 19f)
            if (raising > 0f) {
                // Keep the shoulder planted as the paw arcs out for a greeting.
                scale(raising, raising, 54f, 166f)
                rotate(165f * raising + 18f * wave, 54f, 166f)
                round(42f, 163f, 64f, 195f, 11f, coat)
                orb(53f, 194f, 17f, 19f)
                oval(52f, 198f, 7f, 6f, blend(rose, light, .45f))
            }
        } }
        collar()
        if (hello > .2f) {
            spark(29f, 90f, 14f * hello, gold)
            spark(208f, 50f, 10f * hello, accent)
        }
    }

    private fun Canvas.body() {
        val path = when (pet) {
            PetShape.Cloud -> "M54 86 C43 50 86 28 111 51 C141 20 189 43 186 81 C223 83 235 135 205 152 C216 184 180 211 150 193 C130 224 87 214 79 187 C41 204 11 177 31 142 C3 115 23 85 54 86Z"
            PetShape.Star -> "M99 41 Q120 1 141 41 L162 79 L207 86 Q244 91 215 122 L181 151 L189 189 Q198 224 160 207 L120 188 L80 207 Q42 224 51 189 L59 151 L25 122 Q-4 91 33 86 L78 79Z"
            PetShape.Mochi -> "M28 154 C29 107 58 47 120 47 C182 47 211 107 212 154 Q213 197 120 197 Q27 197 28 154Z"
            PetShape.Kitten -> "M39 102 Q45 55 120 55 Q195 55 201 102 C227 169 181 193 120 193 C59 193 13 169 39 102"
            PetShape.Orbit, PetShape.Chip -> null
            PetShape.Moss -> "M35 144 Q35 60 120 64 Q205 60 205 144 Q202 192 120 192 Q38 192 35 144"
            else -> "M37 129 C37 28 203 28 203 129 Q203 196 120 196 Q37 196 37 129Z"
        }
        if (path != null) {
            path(path, white, shader = shiny)
            path(path, if (pet.pixel) shade else 0x383f3458, if (pet.pixel) 4.5f else 1.3f)
            path(path, white, 3f, glint)
        } else {
            val corner = if (pet == PetShape.Chip) 19f else 51f
            round(33f, 54f, 207f, 191f, corner, white, shader = shiny)
            round(33f, 54f, 207f, 191f, corner, shade, 3f)
        }
        if (pet != PetShape.Star && pet != PetShape.Moss) layer {
            rotate(-26f, 87f, 73f)
            oval(87f, 73f, 15f, 5f, 0x66ffffff)
        }
    }

    private fun Canvas.cheeks() = side {
        when (style.cheeks) {
            Cheeks.Blush -> oval(70f, 141f, 13f, 6.5f, 0x94ff7396.toInt())
            Cheeks.Freckles -> {
                for (i in 0..2) oval(64f + i * 7f, if (i == 1) 140f else 145f, 2.4f, 2.4f, 0xffab6071.toInt())
            }
            Cheeks.Stars -> spark(68f, 144f, 11f, 0xffffb52d.toInt())
            Cheeks.None -> Unit
        }
    }

    private fun Canvas.face(blink: Float, gaze: Float, speaking: Float) {
        val expression = style.face
        side { side ->
            val close = expression == Face.Calm || expression == Face.Joy ||
                (expression == Face.Wink && side > 0f) || blink > .82f
            when {
                close && expression in setOf(Face.Calm, Face.Bright) ->
                    path("M74 114 Q85 128 96 114", ink, 5.8f)
                close -> path("M74 119 Q85 101 96 119", ink, 6f)
                expression == Face.Heart -> heart(85f, 116f, 16f, 0xffdb2455.toInt())
                else -> layer {
                    translate(-side * gaze, 0f)
                    scale(if (expression == Face.Wow) 1.2f else 1f,
                        (if (expression == Face.Focus) .72f else 1f) * (1f - .94f * blink), 85f, 116f)
                    if (pet.pixel) round(75f, 100f, 94f, 132f, 4f, ink)
                    else oval(85f, 116f, 10.8f, 16.5f, ink)
                    oval(82.5f, 108.5f, 3.9f, 4.3f, white)
                    if (!pet.pixel) oval(88f, 126f, 1.9f, 2f, 0xff8c88b0.toInt())
                }
            }
            if (expression == Face.Focus) path("M73 94 L96 101", ink, 5f)
            if (expression == Face.Wow) path("M77 90 Q85 84 92 89", ink, 3.7f)
        }
        val nose = pet == PetShape.Bear || pet == PetShape.Kitten || pet == PetShape.Bun
        if (nose) {
            path("M113 134 Q120 131 127 134 Q130 137 120 142 Q110 137 113 134", ink)
            translate(0f, 7f)
        }
        when {
            speaking > .025f || expression == Face.Joy -> {
                val size = if (expression == Face.Joy) 10f + speaking * 4f else 3f + speaking * 11f
                oval(120f, 144f, 12f, size, mouth)
                oval(120f, 144f + size * .51f, 8f, size * .34f, rose)
            }
            expression == Face.Wow -> oval(120f, 144f, 7f, 8f, mouth)
            expression == Face.Focus -> path("M112 145 L128 145", ink, 4.5f)
            expression == Face.Bright && !nose -> Unit
            expression == Face.Calm -> path("M113 142 Q120 150 127 142", ink, 3.6f)
            nose || expression == Face.Wink -> path("M106 140 Q114 152 120 140 Q126 152 134 140", ink, 3.8f)
            else -> path("M106 138 Q120 157 134 138", ink, 4.3f)
        }
        if (nose) translate(0f, -7f)
    }

    private fun Canvas.spectacles() {
        if (style.glasses == Frames.None) return
        val rims = if (style.glasses == Frames.Heart) deep else ink
        path("M113 113 Q120 107 127 113", rims, 5.5f)
        side {
            path("M42 114 L57 114", rims, 6f)
            when (style.glasses) {
                Frames.Round -> {
                    oval(85f, 116f, 28f, 28f, 0x16ffffff)
                    oval(85f, 116f, 28f, 28f, rims, 5.8f)
                    path("M64 111 Q66 101 75 97", white, 2.5f)
                }
                Frames.Square -> {
                    round(55f, 91f, 114f, 140f, 14f, rims, 6f)
                    path("M62 104 L65 99 L73 99", white, 2.5f)
                }
                Frames.Shades -> {
                    path("M53 98 Q81 91 114 98 Q111 146 83 141 Q57 139 53 98Z", white, shader = mirror)
                    path("M72 120 L88 102 M85 118 L97 104", 0x99ffffff.toInt(), 4.5f)
                }
                Frames.Heart -> {
                    heart(85f, 116f, 31f, 0x20ff0049)
                    heart(85f, 116f, 31f, rims, 1.9f)
                }
            }
        }
    }

    private fun Canvas.bow() {
        side {
            path("M120 182 Q75 148 82 185 Q75 217 120 191Z", deep)
            path("M120 182 Q77 151 84 182 Q75 210 120 188Z", accent)
            path("M96 181 L111 185 L96 190", deep, 3f)
        }
        round(110f, 174f, 130f, 196f, 6f, deep)
        round(112f, 174f, 128f, 193f, 6f, accent)
    }

    private fun Canvas.headwear() {
        when (style.hat) {
            Headwear.Headphones -> {
                path("M33 116 C26 2 214 2 207 116", ink, 12f)
                path("M33 109 C27 -1 213 -1 207 109", accent, 7f)
                side {
                    round(21f, 93f, 51f, 148f, 12f, ink)
                    round(15f, 98f, 40f, 143f, 10f, deep)
                    round(16f, 97f, 38f, 138f, 9f, accent)
                    round(21f, 105f, 25f, 119f, 2f, 0x88ffffff.toInt())
                }
            }
            Headwear.Cap -> layer {
                rotate(-9f, 120f, 71f)
                path("M57 75 Q60 22 121 22 Q180 25 184 78 Q131 61 57 75Z", deep)
                path("M57 71 Q64 20 118 21 Q169 23 169 69Z", accent)
                path("M92 68 Q93 32 119 23", deep, 3f)
                path("M43 80 Q66 48 177 69 Q123 69 82 85 Q50 92 43 80Z", deep)
                oval(121f, 22f, 8f, 5f, deep)
                spark(129f, 44f, 12f, cream)
            }
            Headwear.Crown -> layer {
                rotate(9f, 120f, 52f)
                path("M78 25 L101 39 L120 15 L139 39 L162 25 L153 67 Q120 60 87 67Z", 0xffba681e.toInt())
                path("M78 25 L101 39 L120 15 L139 39 L162 25 L153 61 Q120 54 87 61Z", gold)
                orb(78f, 24f, 7f, 7f, gold, deep)
                orb(162f, 24f, 7f, 7f, gold, deep)
                orb(120f, 16f, 7f, 7f, gold, deep)
                path("M120 33 L128 44 L120 53 L112 44Z", deep)
            }
            Headwear.Bow -> layer {
                translate(171f, 58f)
                rotate(25f)
                scale(.86f, .86f)
                translate(-120f, -185f)
                bow()
            }
            Headwear.Daisy -> layer {
                translate(172f, 65f)
                repeat(7) {
                    rotate(360f / 7)
                    oval(0f, -16f, 9f, 14f, blend(accent, white, .57f))
                    oval(0f, -16f, 9f, 14f, accent, 1.5f)
                }
                orb(0f, 0f, 12f, 12f, gold, deep)
            }
            Headwear.None -> Unit
        }
    }

    private fun Canvas.collar() {
        when (style.collar) {
            Collar.Bow -> bow()
            Collar.Scarf -> {
                path("M156 182 Q181 187 186 213 L157 216 L143 186Z", deep)
                path("M61 172 Q120 193 179 172 Q190 182 179 197 Q120 211 61 197 Q48 184 61 172", accent)
                path("M66 190 Q120 204 174 189", deep, 4f)
                path("M72 180 Q120 193 168 180", cream, 2f)
            }
            Collar.Bandana -> {
                path("M64 174 Q120 191 176 174 L120 215Z", deep)
                path("M64 174 Q120 184 176 174 L120 209Z", accent)
                spark(120f, 194f, 10f, cream)
            }
            Collar.Medal -> {
                path("M78 177 L120 201 L162 177", deep, 10f)
                orb(120f, 201f, 18f, 18f, gold, 0xffa36021.toInt())
                spark(120f, 201f, 12f, cream)
            }
            Collar.None -> Unit
        }
    }
}

internal fun drawPetFrame(canvas: Canvas, sheet: Bitmap, move: PetMove, time: Long, edge: Float) {
    val width = PetLibrary.WIDTH
    val height = PetLibrary.HEIGHT
    val animation = if (move == PetMove.Look && sheet.height < height * 11) PetMove.Idle else move
    val frame = animation.column(time)
    val column = frame % 8
    val row = animation.ordinal + frame / 8
    val left = (1f - width.toFloat() / height) * edge * .5f
    val src = Rect(column * width, row * height, (column + 1) * width, (row + 1) * height)
    canvas.drawBitmap(sheet, src, RectF(left, 0f, edge - left, edge), null)
}
