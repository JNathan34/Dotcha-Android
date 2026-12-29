package uk.plexpoint.dotcha

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

internal const val RELEASE_PAGE = "https://github.com/JNathan34/Dotcha-Android/releases/latest"
internal const val TOKEN_PAGE = "https://github.com/settings/personal-access-tokens/new" +
    "?name=Dotcha+updates&target_name=JNathan34&description=Read+Dotcha-Android+releases&contents=read"
internal const val RELEASES_API = "https://api.github.com/repos/JNathan34/Dotcha-Android/releases"
private const val MAX_APK = 256L * 1024 * 1024
private const val MAX_JSON = 512 * 1024

internal class AccessRequired : IOException()
internal class InvalidRelease : IOException()
internal class UpdateStorageFull : IOException()

internal fun isFineGrained(value: String) =
    value.matches(Regex("github_pat_[A-Za-z0-9_]{40,180}"))

/** We only consume stable x.y.z builds. GitHub tag order and timestamps cannot authorize a downgrade. */
internal data class ReleaseApk(val version: String, val id: Long, val size: Long, val sha256: String) {
    val apiUrl get() = "$RELEASES_API/assets/$id"
    val name get() = "Dotcha-$version-S24-Ultra.apk"

    init {
        if (parseVersion(version) == null || id <= 0 || size !in 1..MAX_APK ||
            !sha256.matches(Regex("[a-f0-9]{64}"))) throw InvalidRelease()
    }

    fun newerThan(installed: String): Boolean {
        val current = parseVersion(installed) ?: return false
        val next = parseVersion(version) ?: return false
        for (index in current.indices) {
            if (next[index] != current[index]) return next[index] > current[index]
        }
        return false
    }

    fun encode(): String = JSONObject().put("version", version).put("id", id)
        .put("size", size).put("sha256", sha256).toString()

    companion object {
        private fun parseVersion(text: String): List<Int>? {
            val parts = text.split('.')
            if (parts.size != 3 || parts.any { !it.matches(Regex("0|[1-9][0-9]{0,8}")) }) return null
            return parts.map(String::toInt)
        }
        fun decode(text: String): ReleaseApk = JSONObject(text).let {
            ReleaseApk(it.getString("version"), it.getLong("id"), it.getLong("size"), it.getString("sha256"))
        }
        fun parse(text: String): ReleaseApk {
            try {
                val release = JSONObject(text)
                if (release.getBoolean("draft") || release.getBoolean("prerelease")) throw InvalidRelease()
                val tag = release.getString("tag_name")
                val version = tag.removePrefix("v")
                if (!tag.startsWith('v') || parseVersion(version) == null) throw InvalidRelease()
                val assets = release.getJSONArray("assets")
                val apk = (0 until assets.length()).map(assets::getJSONObject)
                    .singleOrNull { it.optString("name") == "Dotcha-$version-S24-Ultra.apk" } ?: throw InvalidRelease()
                val digest = apk.getString("digest")
                if (apk.optString("state") != "uploaded" || !digest.startsWith("sha256:")) throw InvalidRelease()
                return ReleaseApk(version, apk.getLong("id"), apk.getLong("size"), digest.removePrefix("sha256:"))
            } catch (_: org.json.JSONException) { throw InvalidRelease() }
        }
    }
}

internal interface UpdateFeed {
    fun latest(token: String): ReleaseApk
    suspend fun download(apk: ReleaseApk, token: String, target: File, onProgress: (Int) -> Unit)
}

/** Direct GitHub REST requests only. No server-provided metadata URL ever receives credentials. */
internal class GithubReleases(
    private val connect: (URI) -> HttpsURLConnection = { it.toURL().openConnection() as HttpsURLConnection }
) : UpdateFeed {
    private fun open(uri: URI, token: String?, binary: Boolean): HttpsURLConnection {
        if (uri.scheme != "https" || uri.userInfo != null || uri.port != -1 || uri.fragment != null ||
            (if (token != null) uri.host != "api.github.com"
             else uri.host !in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com"))) {
            throw InvalidRelease()
        }
        return connect(uri).apply {
            instanceFollowRedirects = false
            useCaches = false
            connectTimeout = 15_000
            readTimeout = 30_000
            setRequestProperty("User-Agent", "Dotcha-Android")
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Accept", if (binary) "application/octet-stream" else "application/vnd.github+json")
            if (token != null) {
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            }
        }
    }

    private fun response(http: HttpsURLConnection): Int = when (val code = http.responseCode) {
        200, 302 -> code
        401, 404 -> throw AccessRequired()
        403 -> if (http.getHeaderField("X-RateLimit-Remaining") == "0" || http.getHeaderField("Retry-After") != null)
            throw IOException() else throw AccessRequired()
        else -> throw IOException()
    }

    override fun latest(token: String): ReleaseApk {
        val http = open(URI("$RELEASES_API/latest"), token, false)
        try {
            if (response(http) != 200 || http.contentLengthLong > MAX_JSON) throw InvalidRelease()
            val text = http.inputStream.use { input ->
                val bytes = ByteArray(MAX_JSON + 1)
                var used = 0
                while (used <= MAX_JSON) {
                    val n = input.read(bytes, used, bytes.size - used)
                    if (n < 0) break
                    used += n
                }
                if (used > MAX_JSON) throw InvalidRelease()
                bytes.decodeToString(0, used)
            }
            return ReleaseApk.parse(text)
        } finally { http.disconnect() }
    }

    override suspend fun download(apk: ReleaseApk, token: String, target: File, onProgress: (Int) -> Unit) {
        var http = open(URI(apk.apiUrl), token, true)
        try {
            if (response(http) == 302) {
                val location = http.getHeaderField("Location") ?: throw InvalidRelease()
                http.disconnect()
                // The short-lived asset URL carries its own access. Never forward a GitHub token.
                http = open(URI(location), null, true)
                if (response(http) != 200) throw InvalidRelease()
            }
            if (http.contentLengthLong >= 0 && http.contentLengthLong != apk.size) throw InvalidRelease()
            http.inputStream.use { copyVerified(it, apk, target, onProgress) }
        } finally { http.disconnect() }
    }
}

/** Hash and bound every stream, including chunked responses. A partial file is never a candidate. */
internal suspend fun copyVerified(input: InputStream, apk: ReleaseApk, target: File, onProgress: (Int) -> Unit) {
    var complete = false
    try {
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        var progress = -1
        val context = currentCoroutineContext()
        target.outputStream().buffered().use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                context.ensureActive()
                val count = input.read(buffer)
                if (count < 0) break
                bytes += count
                if (bytes > apk.size) throw InvalidRelease()
                digest.update(buffer, 0, count)
                output.write(buffer, 0, count)
                val percent = (bytes * 100 / apk.size).toInt()
                if (progress != percent) { progress = percent; onProgress(percent) }
            }
        }
        context.ensureActive()
        if (bytes != apk.size || digest.digest().toHexString() != apk.sha256) throw InvalidRelease()
        complete = true
    } finally {
        if (!complete) target.delete()
    }
}
