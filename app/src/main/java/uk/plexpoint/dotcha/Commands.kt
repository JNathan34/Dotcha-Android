package uk.plexpoint.dotcha

import java.text.Normalizer
import java.util.Locale

enum class Command { Capture, Ask, Confirm, Stop, Ignore }
data class Phrases(val capture: String, val ask: String, val confirm: String, val stop: String) {
    val hints get() = arrayListOf(capture, ask, confirm, stop)
}

class Commands(languageTag: String) {
    private val locale = Locale.forLanguageTag(languageTag)
    private val language = locale.language
    val english get() = language == "en"
    val phrases = when (language) {
        "ko" -> Phrases("안경으로 확인해 줘", "이거 뭐야", "찍어 줘", "핸즈프리 꺼 줘")
        "ja" -> Phrases("メガネで確認して", "これは何", "写真を撮って", "ハンズフリーをオフにして")
        "zh" -> Phrases("用眼镜看一下", "这是什么", "拍照", "关闭免提")
        "es" -> Phrases("Mira con mis gafas", "Qué es esto", "Haz una foto", "Desactiva el manos libres")
        else -> Phrases("Check with my glasses", "What is this", "Take a photo", "Turn off hands-free")
    }

    private fun normalize(raw: String): String {
        val words = Normalizer.normalize(raw, Normalizer.Form.NFKC).trim { it.isWhitespace() || it in ".?!。？！¿¡" }
            .lowercase(locale).replace('’', '\'')
        return if (language == "ja" || language == "zh") words.filterNot { it.isWhitespace() }
            .replace("眼鏡", "メガネ").replace("めがね", "メガネ")
        else words.replace(Regex("\\s+"), " ")
    }

    /** Only a complete final utterance is eligible. A confirmation on its own cannot take a picture. */
    fun classify(text: String, name: String? = null, handsFree: Boolean = true): Command {
        if (language == "ko") return Korean.classify(text, name, handsFree)
        val said = normalize(text)
        return when {
            said == normalize(phrases.stop) || language == "en" && said == "turn off hands free" -> Command.Stop
            said == normalize(phrases.confirm) || english && said == "take a picture" -> Command.Confirm
            said == normalize(phrases.capture) || isShortcut(said) -> Command.Capture
            english && said in visualQuestions -> Command.Ask
            said == normalize(phrases.ask) || language == "en" && said == "what's this" ||
                language == "es" && said == "que es esto" || language == "ja" && said == "これはなに" -> Command.Ask
            else -> Command.Ignore
        }
    }

    fun isShortcut(raw: String) = english && normalize(raw) in shortRequests

    private companion object {
        val shortRequests = setOf("capture", "capture a photo")
        // These ask for confirmation. Never search a sentence for a trigger word.
        val visualQuestions = setOf(
            "what am i looking at", "what am i looking at right now",
            "tell me what i'm looking at", "can you see what i'm looking at",
            "what's in front of me", "what is in front of me", "what can you see"
        )
    }
}

sealed interface Decision {
    data object Nothing : Decision
    data object Stop : Decision
    data object Canceled : Decision
    data object Ask : Decision
    data class Capture(val prompt: String) : Decision
}

/** A confirmation is valid for exactly one subsequent utterance and only in this live session. */
class CommandGate(private val commands: Commands) {
    var deadline: Long? = null
        private set
    private var pending: String? = null
    fun reset() { pending = null; deadline = null }

    fun accept(text: String, time: Long, name: String?, handsFree: Boolean): Decision {
        val previous = pending
        val canConfirm = time < (deadline ?: 0)
        reset()
        val kind = commands.classify(text, name, handsFree)
        return when {
            kind == Command.Stop -> Decision.Stop
            kind == Command.Capture && previous != null && commands.isShortcut(text) ->
                if (canConfirm) Decision.Capture(previous) else Decision.Canceled
            kind == Command.Capture -> Decision.Capture(text.trim())
            kind == Command.Confirm && canConfirm && previous != null -> Decision.Capture(previous)
            previous != null -> Decision.Canceled
            kind == Command.Ask -> {
                deadline = time + 10_000
                pending = text.trim()
                Decision.Ask
            }
            else -> Decision.Nothing
        }
    }
}

class ShutterGate {
    private var last: Long? = null
    /** Drain events even when busy. A duplicate must never become a second instruction. */
    fun accept(timestamp: Long, shortPress: Boolean, active: Boolean, ready: Boolean): Boolean {
        if (!shortPress || timestamp < 0L) return false
        // The SDK can replay a timestamp on reattachment. Consume even a press that
        // arrived while the input was paused. Zero means the SDK supplied no time.
        if (timestamp > 0L) {
            if (timestamp <= (last ?: -1L)) return false
            last = timestamp
        }
        return active && ready
    }
    fun clear() { last = null }
}
