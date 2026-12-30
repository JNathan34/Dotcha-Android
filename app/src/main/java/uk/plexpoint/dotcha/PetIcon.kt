package uk.plexpoint.dotcha

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.core.graphics.createBitmap

internal object PetIcon {
    fun suffix(shape: PetShape, tint: DotTint) = shape.name.lowercase() + "_" + tint.name.lowercase()

    fun bitmap(context: Context, picture: DotPicture, sheet: Bitmap?, size: Int,
               adaptive: Boolean = false, classic: Bitmap? = null): Bitmap {
        val output = createBitmap(size, size)
        val canvas = Canvas(output)
        val side = size.toFloat()
        if (adaptive) {
            canvas.drawColor(context.getColor(R.color.icon_background))
            val wide = picture.shape == PetShape.Moth || picture.petId != null ||
                picture.style.hat != Headwear.None
            val inset = if (wide) R.fraction.pet_wide_inset else R.fraction.pet_inset
            // A photo is an edge-to-edge crop. Character art needs padding
            // inside the part left visible by the launcher's adaptive mask.
            val scale = if (picture.photo != null) 2f / 3f else 1f - 2f * context.resources.getFraction(inset, 1, 1)
            canvas.scale(scale, scale, side / 2f, side / 2f)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val photo = picture.photo
        when {
            photo != null -> {
                val src = picture.crop.bounds(photo.width, photo.height)
                canvas.drawBitmap(photo, src, RectF(0f, 0f, side, side), paint)
            }
            picture.petId != null && sheet != null -> drawPetFrame(canvas, sheet, picture.move, 0L, side)
            picture.layered -> PetPainter(picture).draw(canvas, side, shadow = false)
            else -> {
                val original = classic ?: BitmapFactory.decodeResource(context.resources, R.drawable.dot_avatar,
                    BitmapFactory.Options().apply { inSampleSize = 2 })
                paint.colorFilter = picture.tint.filter()?.asAndroidColorFilter()
                canvas.drawBitmap(original, Rect(0, 0, original.width, original.height), RectF(0f, 0f, side, side), paint)
            }
        }
        return output
    }
}
