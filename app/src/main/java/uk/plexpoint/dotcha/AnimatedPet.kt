package uk.plexpoint.dotcha

import android.animation.ValueAnimator
import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay

internal val LocalPetSheet = compositionLocalOf<Bitmap?> { null }
internal val LocalPetMotion = compositionLocalOf { false }

@Composable
internal fun AnimatedPet(picture: DotPicture, modifier: Modifier, motion: Boolean, voice: Float, greeting: Int) {
    val sheet = LocalPetSheet.current
    val moving = motion && picture.animate && LocalPetMotion.current && ValueAnimator.areAnimatorsEnabled()
    val painter = remember(picture) { if (picture.layered) PetPainter(picture) else null }
    var elapsed by remember(picture.petId, picture.shape, greeting) { mutableLongStateOf(0L) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, moving, picture.petId, picture.shape, greeting) {
        elapsed = 0L
        if (!moving) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val origin = nowMs() - elapsed
            while (true) {
                delay(if (picture.petId != null || picture.shape.pixel) 70L else 40L)
                elapsed = nowMs() - origin
            }
        }
    }
    Canvas(modifier) {
        val time = if (moving) elapsed else 0L
        val wave = if (greeting > 0 && moving && time < 1100) time / 1100f else 0f
        drawIntoCanvas {
            val output = it.nativeCanvas
            if (sheet != null && picture.petId != null) {
                val move = when {
                    wave > 0f -> PetMove.Wave
                    moving && voice > .05f -> PetMove.Work
                    else -> picture.move
                }
                drawPetFrame(output, sheet, move, time, size.minDimension)
            } else painter?.draw(output, size.minDimension, time / 1000f, voice, wave, moving)
        }
    }
}
