package uk.plexpoint.dotcha

import android.content.Context
import org.json.JSONObject
import java.util.Locale

/** The iOS translation catalog uses '%@' for interpolated text. Never use a Dot's name,
 * received text, or any other network content as a translation key or format string. */
object Language {
    var locale: Locale = Locale.ENGLISH
        private set
    private var catalog: Map<String, String> = emptyMap()
    val tag: String get() = when (locale.language) {
        "ko" -> "ko-KR"
        "zh" -> "zh-CN"
        "ja" -> "ja-JP"
        "es" -> "es-ES"
        else -> if (locale.country == "GB") "en-GB" else "en-US"
    }

    fun load(context: Context) {
        val locales = context.resources.configuration.locales
        locale = (0 until locales.size()).map { locales[it] }
            .firstOrNull { it.language in listOf("en", "es", "ja", "ko", "zh") } ?: Locale.ENGLISH
        val language = if (locale.language == "zh") "zh-Hans" else locale.language
        catalog = buildMap {
            if (language != "en") {
                val json = context.assets.open("strings-$language.json").bufferedReader().use { JSONObject(it.readText()) }
                for (key in json.keys()) put(key, json.getString(key))
                val extras = context.assets.open("android-strings.json").bufferedReader().use { JSONObject(it.readText()) }
                for (key in extras.keys()) put(key, extras.getJSONObject(key).getString(language))
            }
        }
    }

    fun translate(text: String) = catalog[text] ?: text
}

fun tr(key: String, vararg values: Any): String {
    val format = Language.translate(key)
    if (values.isEmpty()) return format
    return String.format(Language.locale, format.replace("%@", "%s"), *values)
}

internal fun voiceExample() = if (Language.locale.language == "en")
    "“Capture” or “Check with my glasses”" else tr("“Check with my glasses”")
