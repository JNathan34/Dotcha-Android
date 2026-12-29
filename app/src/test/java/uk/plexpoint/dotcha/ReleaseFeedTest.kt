package uk.plexpoint.dotcha

import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.security.cert.Certificate
import javax.crypto.KeyGenerator
import javax.net.ssl.HttpsURLConnection

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ReleaseFeedTest {
    private val data = ByteArray(110_012) { (it % 101).toByte() }
    private val expected = ReleaseApk("1.10.0", 433, data.size.toLong(),
        MessageDigest.getInstance("SHA-256").digest(data).toHexString())
    private val file get() = File(ApplicationProvider.getApplicationContext<DotchaApp>().cacheDir, "check.part.apk")
    private fun json(): JSONObject {
        val asset = JSONObject().put("id", expected.id).put("name", expected.name)
            .put("state", "uploaded").put("size", expected.size).put("digest", "sha256:" + expected.sha256)
            .put("url", "https://untrusted.invalid/other").put("browser_download_url", "https://untrusted.invalid/other")
        return JSONObject().put("tag_name", "v1.10.0").put("draft", false).put("prerelease", false)
            .put("assets", JSONArray().put(JSONObject().put("name", "source.zip")).put(asset))
    }

    @Test fun stableReleaseIsSelectedByExactNameAndNumericVersion() {
        val item = ReleaseApk.parse(json().toString())
        assertEquals(expected, item)
        assertEquals(expected, ReleaseApk.decode(item.encode()))
        assertEquals("https://api.github.com/repos/JNathan34/Dotcha-Android/releases/assets/433", item.apiUrl)
        for (v in listOf("1.9.99", "0.11.1", "1.0.1")) assertTrue(item.newerThan(v))
        for (v in listOf("1.10.0", "1.10.1", "2.0.0", "1.2", "1.2.0-rc", "")) assertFalse(item.newerThan(v))
    }

    @Test fun skipsDraftPreviewDuplicateAndMalformedReleases() {
        fun reject(json: JSONObject) { assertThrows(InvalidRelease::class.java) { ReleaseApk.parse(json.toString()) } }
        reject(json().put("draft", true))
        reject(json().put("prerelease", true))
        for (bad in listOf("", "1.10.0", "latest", "v1.10.0-beta", "v1.10.00", "v9999999999999.0.0"))
            reject(json().put("tag_name", bad))
        for ((field, bad) in listOf("id" to 0, "name" to "another.apk", "state" to "open",
                "size" to 0, "size" to 300_000_000, "digest" to "md5:bad", "digest" to "sha256:abc")) {
            val doc = json()
            doc.getJSONArray("assets").getJSONObject(1).put(field, bad)
            reject(doc)
        }
        val twice = json()
        val assets = twice.getJSONArray("assets")
        assets.put(assets.getJSONObject(1))
        reject(twice)
        reject(JSONObject())
    }

    @Test fun onlyNewerNonDebugBuildsWithTheSameIdentityCanPass() {
        val installed = AppIdentity("uk.plexpoint.dotcha", "1.0.1", 52, "one", false)
        val next = installed.copy(version = expected.version, code = 53)
        assertTrue(installed.accepts(next, expected))
        for (bad in listOf(next.copy(code = 51), next.copy(code = 52), next.copy(signer = "two"),
                next.copy(debuggable = true), next.copy(version = "1.1.0"), next.copy(name = "other")))
            assertFalse(installed.accepts(bad, expected))
        assertFalse(installed.copy(debuggable = true).accepts(next, expected))
        assertFalse(installed.copy(name = "other").accepts(next.copy(name = "other"), expected))
    }

    @Test fun streamIsBoundedAndCancelledOrCorruptDataIsDiscarded() {
        val progress = mutableListOf<Int>()
        runBlocking { copyVerified(data.inputStream(), expected, file) { progress += it } }
        assertArrayEquals(data, file.readBytes())
        assertEquals(100, progress.last())
        for (invalid in listOf(data.dropLast(1).toByteArray(), data + 0.toByte(), data.reversedArray())) {
            assertThrows(InvalidRelease::class.java) {
                runBlocking { copyVerified(invalid.inputStream(), expected, file) {} }
            }
            assertFalse(file.exists())
        }
        assertThrows(CancellationException::class.java) {
            runBlocking { copyVerified(data.inputStream(), expected, file) { throw CancellationException() } }
        }
        assertFalse(file.exists())
    }

    private class Http(uri: URI, private val code: Int, private val payload: ByteArray = byteArrayOf(),
                       private val location: String? = null) : HttpsURLConnection(URL(uri.toString())) {
        var closed = false
        override fun getResponseCode() = code
        override fun getContentLengthLong() = payload.size.toLong()
        override fun getInputStream() = payload.inputStream()
        override fun getHeaderField(name: String?) = if (name == "Location") location else null
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
        override fun getCipherSuite() = ""
        override fun usingProxy() = false
        override fun disconnect() { closed = true }
        override fun connect() {}
    }

    @Test fun authorizationStaysOnGithubAndTheCdnReceivesOnlyTheSignedUrl() {
        val requests = mutableListOf<Http>()
        val cdn = "https://release-assets.githubusercontent.com/release/test?example=1"
        val feed = GithubReleases { uri ->
            when (uri.toString()) {
                "$RELEASES_API/latest" -> Http(uri, 200, json().toString().encodeToByteArray())
                expected.apiUrl -> Http(uri, 302, location = cdn)
                cdn -> Http(uri, 200, data)
                else -> error("Unexpected connection")
            }.also { requests += it }
        }
        val apk = feed.latest("fixture")
        runBlocking { feed.download(apk, "fixture", file) {} }
        assertEquals(3, requests.size)
        for (http in requests.take(2)) assertEquals("Bearer fixture", http.getRequestProperty("Authorization"))
        assertNull(requests.last().getRequestProperty("Authorization"))
        assertTrue(requests.all { it.closed && !it.instanceFollowRedirects && !it.useCaches })
        assertArrayEquals(data, file.readBytes())
    }

    @Test fun directAssetResponsesWorkAndBadRedirectsNeverConnect() {
        val direct = GithubReleases { Http(it, 200, data) }
        runBlocking { direct.download(expected, "fixture", file) {} }
        assertArrayEquals(data, file.readBytes())
        for (bad in listOf("http://release-assets.githubusercontent.com/not-https", "https://api.github.com/foo",
            "https://release-assets.githubusercontent.com.invalid/foo", "https://other@objects.githubusercontent.com/x",
            "https://objects.githubusercontent.com:444/x", "//example.invalid/relative")) {
            var connections = 0
            val feed = GithubReleases { connections++; Http(it, 302, location = bad) }
            assertThrows(InvalidRelease::class.java) { runBlocking { feed.download(expected, "fixture", file) {} } }
            assertEquals(1, connections)
        }
    }

    @Test fun privateOrUnavailableFeedDoesNotPretendTheAppIsCurrent() {
        for (code in listOf(401, 403, 404)) {
            assertThrows(AccessRequired::class.java) { GithubReleases { Http(it, code) }.latest("fixture") }
        }
        for (code in listOf(429, 502)) {
            assertThrows(IOException::class.java) { GithubReleases { Http(it, code) }.latest("fixture") }
        }
        assertThrows(InvalidRelease::class.java) { GithubReleases { Http(it, 200, ByteArray(525000)) }.latest("") }
    }

    @Test fun updateAccessIsEncryptedAndRejectsInvalidOrChangedValues() {
        val secret = "github_pat_" + "x".repeat(70)
        for (bad in listOf("credential", "github_pat_", "ghp_" + "x".repeat(70), secret + "\n", secret + "/"))
            assertFalse(isFineGrained(bad))
        assertTrue(isFineGrained(secret))
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val first = sealAccess(secret, key)
        val second = sealAccess(secret, key)
        assertFalse(first.contentEquals(second))
        assertFalse(first.decodeToString().contains(secret))
        assertEquals(secret, openAccess(first, key))
        first[20] = (first[20] + 1).toByte()
        assertThrows(Exception::class.java) { openAccess(first, key) }
    }
}
