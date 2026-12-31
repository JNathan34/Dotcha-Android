package uk.plexpoint.dotcha

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PolicyTest {
    private val dot = Dot("space", "dot", "thread", "Luna")
    private val glasses = Binding("pair-1", "out-1")
    private val scope = glasses.scope(dot)

    @Test fun loginNavigatorOnlyAcceptsApprovedHttpsOrigins() {
        listOf("chatgpt.com", "auth.openai.com", "accounts.google.com", "login.microsoftonline.com",
            "account.apple.com", "appleid.apple.com").forEach {
            assertEquals(it, LoginPolicy.allowedHost("https://$it/?next=example.com"))
        }
        assertEquals("chatgpt.com", LoginPolicy.allowedHost("HTTPS://CHATGPT.COM:443/auth"))
        listOf(null, "", "http://chatgpt.com", "javascript:void(0)", "data:text/html,test", "intent://chatgpt.com",
            "file:///chatgpt.com", "https://chatgpt.com.example.org/", "https://notchatgpt.com",
            "https://login.example.org/chatgpt.com", "https://chatgpt.com@example.com",
            "https://user@chatgpt.com", "https://chatgpt.com:444", "https://example.org#chatgpt.com",
            "https://chatgpt.com\\@example.org", "https://accounts.google.com.attacker.test",
            "https://chatgpt.com%2f.example.org", "https://127.0.0.1/", "https://[::1]/", "dotglasses://call"
        ).forEach { assertNull(it, LoginPolicy.allowedHost(it)) }
    }

    @Test fun chatGptMayFinishOnANewPathButNeverOnAnotherHost() {
        val login = LoginPolicy.Entry.SignIn.url
        val home = LoginPolicy.Entry.Home.url
        assertEquals("https://chatgpt.com/auth/login_with?callback_path=%2F", login)
        assertEquals("https://chatgpt.com/", LoginPolicy.Entry.Restore.url)
        assertEquals("chatgpt.com", LoginPolicy.completedHost(home, login, 100))
        assertEquals("chatgpt.com", LoginPolicy.completedHost(login, login, 95))
        assertNull(LoginPolicy.completedHost(home, login, 75))
        assertNull(LoginPolicy.completedHost(home, "https://auth.openai.com/", 100))
        assertNull(LoginPolicy.completedHost("https://chatgpt.com.evil.test/", login, 100))
        assertNull(LoginPolicy.completedHost(null, login, 100))
        assertNull(LoginPolicy.completedHost(home, "http://chatgpt.com/", 100))
    }

    @Test fun aRedirectOrProviderCannotBeMistakenForTheChatWorkspace() {
        val stages = listOf(
            LoginPolicy.Entry.SignIn.url to LoginPolicy.Stage.Handoff,
            "https://auth.openai.com/log-in" to LoginPolicy.Stage.Account,
            "https://accounts.google.com/" to LoginPolicy.Stage.Account,
            "https://auth.openai.com/continue" to LoginPolicy.Stage.Account,
            "https://chatgpt.com/api/auth/callback/openai?state=fixture" to LoginPolicy.Stage.Handoff,
            "https://chatgpt.com/auth/login" to LoginPolicy.Stage.Handoff,
            "https://chatgpt.com/auth%2Flogin_with" to LoginPolicy.Stage.Handoff,
            "https://chatgpt.com/cdn-cgi/example" to LoginPolicy.Stage.Handoff,
            LoginPolicy.Entry.Home.url to LoginPolicy.Stage.Chat,
            "https://chatgpt.com/dots/sample?next=/auth/login" to LoginPolicy.Stage.Chat,
            "https://chatgpt.com:443/" to LoginPolicy.Stage.Chat,
            "https://chatgpt.com.example.org/" to LoginPolicy.Stage.Opening,
            "https://account@chatgpt.com/" to LoginPolicy.Stage.Opening,
            "http://chatgpt.com/" to LoginPolicy.Stage.Opening,
            "about:blank" to LoginPolicy.Stage.Opening,
            null to LoginPolicy.Stage.Opening
        )
        for ((url, expected) in stages) assertEquals(url, expected, LoginPolicy.stage(url))
    }

    @Test fun sessionKeysCannotEscapePathsOrChangeAccount() {
        assertTrue(dot.valid())
        assertTrue(dot.same(dot.copy(name = "Renamed")))
        assertFalse(dot.same(dot.copy(workspace = "other")))
        assertFalse(dot.same(dot.copy(id = "other")))
        assertFalse(dot.same(dot.copy(thread = "other")))
        assertFalse(dot.same(null))
        assertTrue(validId("local_123-abc.Z~"))
        listOf("", ".", "..", "../other", "/test", "\\t", "a%2Fb", "a b", "a:b", "a?x", "a\n", "a".repeat(201)).forEach {
            assertFalse(it, validId(it))
        }
        assertTrue(validCallId("rtc_A0-3_X"))
        listOf("rtc_", "", "one", "rtc_/", "rtc_x..", "rtc_12?x", "rtc_" + "0".repeat(151)).forEach {
            assertFalse(it, validCallId(it))
        }
    }

    @Test fun negotiateAudioAndEventsOnly() {
        val voice = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n"
        assertTrue(validSdp(voice))
        assertTrue(validSdp(voice + "m=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n"))
        assertFalse(validSdp("v=0\r\nm=video 9\r\n"))
        assertFalse(validSdp(voice + "m=video 9\r\n"))
        assertFalse(validSdp(voice + "m=audio 9\r\n"))
        assertFalse(validSdp("v=00\nm=audio 9\n"))
        assertFalse(validSdp(voice + "a".repeat(131072)))
        assertFalse(validSdp("\u0000$voice"))
    }

    @Test fun distinguishServerResultsWithoutRawHttpBody() {
        assertTrue(webFailure("uncertain", 0) is Uncertain)
        assertTrue(webFailure("stopConflict", 409) is StopConflict)
        assertFalse(webFailure("http", 409) is StopConflict)
        assertEquals("changed", webFailure("changed", 0).kind)
        assertEquals("login", webFailure("http", 401).kind)
        assertEquals(429, webFailure("http", 429).status)
        assertNotEquals(webFailure("unknownCall", 0).reason, webFailure("network", 0).reason)
    }

    @Test fun onlyAnArmedNextGestureCanStartACall() {
        var triggers = 0
        for (key in RemoteKey.entries) for (state in RemoteState.entries) for (valid in listOf(false, true))
            for (playing in listOf(false, true)) {
                val effect = RemotePolicy.effect(key, state, valid, playing)
                if (effect == RemoteEffect.Call) {
                    triggers++
                    assertEquals(RemoteState.Ready, state)
                    assertEquals(RemoteKey.Next, key)
                    assertTrue(valid && !playing)
                }
                if (state == RemoteState.Calling && key in setOf(RemoteKey.Next, RemoteKey.Stop, RemoteKey.Pause, RemoteKey.Toggle, RemoteKey.Play))
                    assertEquals(RemoteEffect.End, effect)
                if (state == RemoteState.Ready && (!valid || playing)) assertEquals(RemoteEffect.Recheck, effect)
                if (state == RemoteState.Ready && valid && !playing && key != RemoteKey.Next && key != RemoteKey.Previous)
                    assertEquals(RemoteEffect.Ignore, effect)
            }
        assertEquals(1, triggers)
        assertEquals(RemoteEffect.ChangeMode, RemotePolicy.effect(RemoteKey.Previous, RemoteState.Ready, true, false))
        assertEquals(RemoteEffect.Ignore, RemotePolicy.effect(RemoteKey.Play, RemoteState.Calling, false, false, live = false))
    }

    @Test fun redialRequiresANewNextCommandAndTheSameGlassesAndAccount() {
        val dot = Dot("space", "dot", "thread", "Name")
        val pair = Binding("pair", "audio")
        val device = GlassesInfo("pair", "name", linked = true, worn = true)
        val handoff = RemoteHandoff(dot, pair, 100L)
        assertTrue(handoff.valid(101L, dot, device, pair.key))
        for (key in RemoteKey.entries - RemoteKey.Next) assertFalse(handoff.request(key))
        assertFalse(handoff.queued)
        assertTrue(handoff.request(RemoteKey.Next))
        assertFalse(handoff.request(RemoteKey.Next))
        assertFalse(handoff.valid(4100L, dot, device, pair.key))
        assertFalse(handoff.valid(1L, dot, device, pair.key))
        assertFalse(handoff.valid(500L, dot.copy(thread = "other"), device, pair.key))
        assertFalse(handoff.valid(500L, dot, device.copy(worn = false), pair.key))
        assertFalse(handoff.valid(500L, dot, device.copy(id = "other"), pair.key))
        assertFalse(handoff.valid(500L, dot, device, null))
        assertFalse(handoff.valid(500L, dot, device, Binding("pair", "other").key))
    }

    @Test fun manualOffDisableAndOneCallSemantics() {
        assertTrue(RemotePolicy.afterCall(Trigger.Remote, Options()))
        assertTrue(RemotePolicy.afterCall(Trigger.Shortcut, Options()))
        assertFalse(RemotePolicy.afterCall(Trigger.Remote, Options(continuous = false)))
        assertTrue(RemotePolicy.afterCall(Trigger.App, Options(continuous = false)))
        for (trigger in Trigger.entries) assertFalse(RemotePolicy.afterCall(trigger, Options(remote = false)))
        assertFalse(RemotePolicy.expired(0, Long.MAX_VALUE))
        assertFalse(RemotePolicy.expired(123, 122))
        assertTrue(RemotePolicy.expired(123, 123))
    }

    @Test fun aDelayedPermissionResultCannotApproveAnotherPairOrOverrideRevocation() {
        val original = AutoRequest(dot, glasses, 1)
        assertTrue(original.matches(dot, glasses, 1))
        assertFalse(original.matches(null, glasses, 1))
        assertFalse(original.matches(dot.copy(thread = "new"), glasses, 1))
        assertFalse(original.matches(dot.copy(workspace = "work"), glasses, 1))
        assertFalse(original.matches(dot, glasses.copy(audio = "another"), 1))
        assertFalse(original.matches(dot, glasses.copy(device = "another"), 1))
        assertFalse(original.matches(dot, null, 1))
        assertFalse(original.matches(dot, glasses, 2))
    }

    @Test fun grantsMatchOneSpecificDotAccountThreadAndOutputOnly() {
        fun auto(g: String? = scope, pair: Binding? = glasses, d: Dot = dot, trigger: Trigger = Trigger.Remote,
                 muted: Boolean = false, active: Boolean = true) = RemotePolicy.mayAutoStart(g, pair, d, trigger, muted, active)
        assertTrue(auto())
        assertTrue(auto(d = dot.copy(name = "Sky")))
        assertFalse(auto(g = null))
        assertFalse(auto(pair = null))
        assertFalse(auto(pair = glasses.copy(device = "other")))
        assertFalse(auto(pair = glasses.copy(audio = "other")))
        assertFalse(auto(d = dot.copy(workspace = "other")))
        assertFalse(auto(d = dot.copy(id = "other")))
        assertFalse(auto(d = dot.copy(thread = "other")))
        assertFalse(auto(trigger = Trigger.App))
        assertFalse(auto(trigger = Trigger.Shortcut))
        assertFalse(auto(active = false))
        assertFalse(auto(muted = true))
        assertNotEquals(fingerprint("aa", "b"), fingerprint("a", "ab"))
        assertFalse(scope.contains("Luna"))
    }

    @Test fun glassesNameAndWearGuards() {
        assertTrue(namesMatch("Ray-Ban Meta 123", "Ray Ban Meta 123"))
        assertFalse(namesMatch("Ray-Ban Meta 123", "Ray-Ban Meta 234"))
        assertFalse(namesMatch("", ""))
        val ready = GlassesInfo("id", "name", true, true, 68)
        assertTrue(ready.available)
        assertTrue(ready.copy(worn = null).available)
        assertFalse(ready.copy(worn = false).available)
        assertFalse(ready.copy(updateRequired = true).available)
        assertFalse(ready.copy(linked = false).available)
        assertFalse(ready.copy(id = "").available)
    }

    @Test fun quickCaptureAndPreviewHaveSafeDefaults() {
        val defaults = Options()
        assertTrue(defaults.remote && defaults.continuous)
        assertFalse(defaults.prepare || defaults.keep || defaults.quick || defaults.button || defaults.hints)
        for (q in listOf(false, true)) for (k in listOf(false, true)) for (p in listOf(false, true)) {
            val actual = defaults.copy(quick = q, keep = k, prepare = p, button = true).normalized()
            assertEquals(q && k, actual.keep)
            assertEquals(q && k && p, actual.prepare)
            assertTrue(actual.button)
        }
        assertEquals(0, defaults.copy(minutes = 20).normalized().minutes)
        assertEquals(2, defaults.copy(volume = 3).normalized().volume)
        listOf(10, 30, 60).forEach { assertEquals(it, defaults.copy(minutes = it).normalized().minutes) }
    }

    @Test fun voiceLevelsDistinguishDotFromMicAndBridgeBriefGaps() {
        val level = ActivityLevel()
        level.observe(VoiceLevels(0.0, .5), 0)
        assertFalse(level.speaking(0))
        assertTrue(level.mic > 0)
        level.observe(VoiceLevels(.06, .002), 100)
        assertTrue(level.speaking(659))
        assertEquals(0f, level.mic)
        level.observe(VoiceLevels(Double.NaN, 2.0), 610)
        assertFalse(level.speaking(660))
        val first = AudioEnergy("rx", .005, .25)
        assertEquals(.2, AudioEnergy("rx", .015, .50).rms(first)!!, 0.000001)
        assertNull(first.rms(first))
        assertNull(first.rms(first.copy(id = "other")))
        assertNull(first.rms(null))
        assertNull(first.rms(first.copy(energy = .8, duration = .22)))
    }

    @Test fun voiceTimingNeedsAQuietBaselineAndTwoDistinctSamples() {
        val output = OutputDetector()
        repeat(4) { assertFalse(output.observe(.2)) }
        assertFalse(output.observe(.001))
        assertFalse(output.observe(.023))
        assertFalse(output.observe(Double.NaN))
        assertFalse(output.observe(.04))
        assertTrue(output.observe(.05))
        assertFalse(output.observe(.06))
        assertFalse(output.observe(.06))
    }

    @Test fun monoPcmConversionPreservesSignedSamplesAndFrameLength() {
        fun bytes(vararg values: Int) = ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            values.forEach { putShort(it.toShort()) }
        }.array()
        assertArrayEquals(bytes(-300, 300), to16k(bytes(-100, -300, -500, 500, 300, 100), 48000))
        assertArrayEquals(bytes(100, 100, -100, -100), to16k(bytes(100, -100), 8000))
        for (rate in listOf(8000, 16000, 24000, 44100, 48000, 96000))
            assertEquals(320, to16k(ByteArray(rate / 50), rate).size)
        assertEquals(0, to16k(byteArrayOf(1), 0).size)
        val samples = bytes(10, 40)
        val immutableCopy = to16k(samples, 16000)
        samples[0] = 0
        assertNotEquals(samples[0], immutableCopy[0])
    }

    @Test fun pcmConversionHandlesFractionalRatesAndIncompleteTrailingSamples() {
        val samples = shortArrayOf(-32768, 32767, -257, -1, 0, 256, 32767, 32767, -32768, -32768, 5, 6)
        val input = ByteBuffer.allocate(samples.size * 2 + 1).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { input.putShort(it) }
        input.put(42)
        val original = input.array().copyOf()
        for (rate in listOf(11025, 22050, 44100, 48000, 96000)) {
            val count = samples.size * 16000 / rate
            val expected = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) {
                val start = i * rate / 16000
                val end = maxOf(start + 1, (i + 1) * rate / 16000)
                expected.putShort(samples.slice(start until end).average().toInt().toShort())
            }
            assertArrayEquals("rate $rate", expected.array(), to16k(input.array(), rate))
            assertArrayEquals(original, input.array())
        }
    }

    @Test fun pcmConversionKeepsFrameIndicesInRangeForLongBuffers() {
        val input = ByteArray(3 * 48000 * 2) { if (it % 2 == 0) 0 else -128 }
        assertArrayEquals(input.copyOf(3 * 16000 * 2), to16k(input, 48000))
    }

    @Test fun imageSizingAndElapsedTimeBoundaries() {
        assertEquals(1600 to 1200, Imaging.targetSize(4000, 3000, UploadSize.Standard.edge))
        assertEquals(960 to 1280, Imaging.targetSize(3000, 4000, UploadSize.Economy.edge))
        assertEquals(18 to 18, Imaging.targetSize(18, 18, 1600))
        assertEquals(1600 to 1, Imaging.targetSize(10000, 1, 1600))
        assertThrows(IllegalArgumentException::class.java) { Imaging.targetSize(0, 1, 1600) }
        assertEquals("0:00", durationText(-1))
        assertEquals("1:00", durationText(60000))
        assertEquals("1:02:03", durationText(3723000))
    }
}
