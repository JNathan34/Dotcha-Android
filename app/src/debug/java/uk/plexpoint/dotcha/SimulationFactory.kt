package uk.plexpoint.dotcha

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.core.graphics.createBitmap
import androidx.core.graphics.toColorInt

/** Offline demo. Compiled only in debug. No network, hardware, audio or real IDs. */
fun simulationForDebug(): Simulation = object : Simulation {
    override fun dots() = listOf(Dot("demo", "one", "DEMO01", tr("Luna")), Dot("demo", "two", "DEMO02", "Sky"))
    override fun shot(): Shot {
        val image = createBitmap(900, 1200)
        val canvas = Canvas(image)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        listOf("#6257F4", "#058CFA", "#00C7CE", "#00C3A8", "#FFD400", "#FF9230").forEachIndexed { i, color ->
            paint.color = color.toColorInt()
            canvas.drawRect(i * 150f, 0f, (i + 1) * 150f, 1200f, paint)
        }
        paint.color = Color.argb(198, 0, 0, 0)
        canvas.drawCircle(450f, 600f, 296f, paint)
        paint.color = Color.WHITE
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 70f
        paint.isFakeBoldText = true
        canvas.drawText("Dotcha", 450f, 580f, paint)
        paint.textSize = 41f
        canvas.drawText(tr("Test photo"), 450f, 660f, paint)
        return Imaging.fromBitmap(image, nowMs(), true).copy(elapsed = 450)
    }
    override fun media() = object : VoiceMedia {
        override val connected = true
        override val failed = false
        override suspend fun offer() = "v=0\r\nm=audio 9\r\n"
        override suspend fun accept(answer: String) = Unit
        override fun live(muted: Boolean) = Unit
        override fun mute(value: Boolean) = Unit
        override fun sample(complete: (VoiceLevels) -> Unit) = complete(VoiceLevels())
        override fun close() = Unit
    }
    override val signal = object : Signaling {
        override suspend fun create(dot: Dot, sdp: String) = Answer("rtc_demo", sdp)
        override suspend fun attach(dot: Dot, id: String) = Unit
        override suspend fun stop(dot: Dot, id: String) = Unit
    }
    override val photos = object : Photos {
        override suspend fun upload(dot: Dot, operation: String, jpeg: ByteArray, expires: Long?) =
            Uploaded("room", "file", null)
        override suspend fun send(dot: Dot, operation: String, photo: Uploaded, prompt: String, expires: Long?) =
            Receipt(photo.room, "message", true, null)
        override suspend fun reply(dot: Dot, operation: String, receipt: Receipt) = Reply(tr("Test send confirmed."), true)
        override fun cancelPhoto(operation: String) = Unit
    }
}
