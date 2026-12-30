package uk.plexpoint.dotcha

import android.graphics.Bitmap
import android.media.SoundPool
import android.os.Looper
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-rGB-w412dp-h892dp-420dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class ScreensTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val model get() = ui.activity.model
    private fun tap(tag: String) = ui.onNodeWithTag(tag).assertIsDisplayed().performClick()
    private fun simulate() {
        ui.runOnIdle { model.useSimulation(simulationForDebug()) }
        ui.waitForIdle()
    }
    private fun signedIn() {
        simulate()
        tap("dotVoice")
        tap("loadDot")
        tap("dot0")
        ui.onNodeWithText("Call Luna").assertIsDisplayed()
    }
    private fun advance(ms: Long) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        ui.waitForIdle()
    }

    @Test fun swipingAwayDuringACallKeepsAudioButDiscardsAnUnsentReview() {
        signedIn()
        tap("dotVoice")
        tap("takePhoto")
        assertNotNull(model.vision.photo)
        val token = model.call.callToken
        ui.runOnIdle {
            model.background()
            model.taskRemoved()
            assertNull(model.vision.photo)
            assertTrue(model.vision.question.isEmpty())
            assertTrue(model.call.live)
            assertEquals(token, model.call.callToken)
            model.foreground(ui.activity)
            assertTrue(model.call.live)
        }
        tap("hangup")
        assertFalse(model.call.busy)
        assertTrue(model.remote.armed)
    }

    @Test fun notificationRowOpensOnlyTheAndroidStandbyChannel() {
        shadowOf(model.app).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
        signedIn()
        tap("preferences")
        ui.onNodeWithTag("standbyNotifications").performScrollTo().performClick()
        val action = shadowOf(model.app).nextStartedActivity
        assertEquals(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, action.action)
        assertEquals(CallChannels.standby, action.getStringExtra(android.provider.Settings.EXTRA_CHANNEL_ID))
        assertEquals(model.app.packageName, action.getStringExtra(android.provider.Settings.EXTRA_APP_PACKAGE))
        assertTrue(model.options.remote)
    }

    @Test fun flingingSettingsStopsAtTheSameFooterAndKeepsRoundSwitches() {
        signedIn()
        tap("preferences")
        val list = ui.onNodeWithTag("sheetScroll")
        val header = ui.onNodeWithTag("sheetHeader")
        val version = ui.onNodeWithTag("settingsVersion")
        val top = header.fetchSemanticsNode().boundsInRoot
        val thumb = ui.onAllNodesWithTag("switchThumb", useUnmergedTree = true)
            .filterToOne(hasAnyAncestor(hasTestTag("quick")))
        ui.onNodeWithTag("quick").performScrollTo().assertIsOff()
        val left = thumb.fetchSemanticsNode().boundsInRoot
        assertEquals(left.width, left.height, 1f)
        tap("quick")
        ui.onNodeWithTag("quick").assertIsOn()
        val right = thumb.fetchSemanticsNode().boundsInRoot
        assertEquals(left.width, right.width, 1f)
        assertTrue(right.left > left.left)
        version.performScrollTo()
        list.performTouchInput { swipeUp() }
        ui.waitForIdle()
        val bottom = version.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        repeat(5) {
            list.performTouchInput { swipeUp() }
            advance(520)
            assertEquals(top, header.fetchSemanticsNode().boundsInRoot)
            assertEquals(bottom, version.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
        }
        ui.onNodeWithTag("showTips").performScrollTo().assertIsOn().performClick().assertIsOff()
        ui.onNodeWithText("Done").performClick()
        tap("callOptions")
        ui.onNodeWithText("Once ready, Dotcha", substring = true).assertDoesNotExist()
    }

    private fun checkBottom(tag: String, footer: String? = null, header: String? = null) {
        val list = ui.onNodeWithTag(tag)
        val axis = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        if (footer != null) ui.onNodeWithTag(footer).performScrollTo()
        repeat(3) { if (axis.value() < axis.maxValue()) list.performTouchInput { swipeUp() } }
        ui.waitForIdle()
        assertEquals("Bottom of $tag", axis.maxValue(), axis.value(), 1f)
        val start = list.fetchSemanticsNode().boundsInRoot
        val last = footer?.let { ui.onNodeWithTag(it).assertIsDisplayed() }
        val first = header?.let { ui.onNodeWithTag(it).assertIsDisplayed() }
        val bottom = last?.fetchSemanticsNode()?.boundsInRoot
        val top = first?.fetchSemanticsNode()?.boundsInRoot
        val end = axis.maxValue()
        repeat(2) {
            ui.mainClock.autoAdvance = false
            try {
                list.performTouchInput { swipeUp(durationMillis = 150) }
                repeat(8) {
                    ui.mainClock.advanceTimeByFrame()
                    assertEquals(start, list.fetchSemanticsNode().boundsInRoot)
                    assertEquals(bottom, last?.fetchSemanticsNode()?.boundsInRoot)
                    assertEquals(top, first?.fetchSemanticsNode()?.boundsInRoot)
                    assertEquals(end, axis.value(), 1f)
                    assertEquals(end, axis.maxValue(), 1f)
                }
            } finally { ui.mainClock.autoAdvance = true }
            advance(500)
            assertEquals(bottom, last?.fetchSemanticsNode()?.boundsInRoot)
            assertEquals(end, axis.value(), 1f)
        }
    }

    @Test @Config(qualifiers = "en-rGB-w360dp-h640dp-320dpi")
    fun panelsKeepTheirHeadersAndFootersStationaryThroughoutFlingAndSettle() {
        signedIn()
        ui.runOnIdle { repeat(12) { model.remote.event("Audio changed", "Waiting for glasses audio") } }
        for (panel in listOf(Sheet.Settings, Sheet.Tones, Sheet.Guide, Sheet.Stats, Sheet.Connection, Sheet.Recovery)) {
            ui.runOnIdle { model.sheet = panel }
            ui.onNodeWithTag("sheet" + panel.name).assertIsDisplayed()
            checkBottom("sheetScroll", "sheetEnd", "sheetHeader")
        }
        ui.onNodeWithTag("sheetHeader").performTouchInput {
            swipe(center, center.copy(y = center.y + 240f))
        }
        ui.waitForIdle()
        assertNull(model.sheet)
        tap("callOptions")
        checkBottom("optionsScroll")
        tap("dial")
        ui.onNodeWithText("Call diagnostics").performScrollTo().performClick()
        checkBottom("callScroll")
        tap("hangup")
    }

    private fun openSoundPreviews() {
        signedIn()
        val cues = ReflectionHelpers.getField<CuePool>(model.audio, "mediaCues")
        val player = shadowOf(ReflectionHelpers.getField<SoundPool>(cues, "pool"))
        ui.runOnIdle { Cue.entries.forEach { player.notifyResourceLoaded(it.resource, true) } }
        tap("preferences")
        ui.onNodeWithTag("previewSounds").performScrollTo().performClick()
    }

    @Test fun soundPreviewsRespondOnlyToTheirOwnPlayPauseAndResumeButtons() {
        openSoundPreviews()
        val row = ui.onNodeWithTag("soundRowConnecting")
        val button = ui.onNodeWithTag("soundConnecting")
        val top = row.fetchSemanticsNode().boundsInRoot
        val area = button.assertHasClickAction().assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
            .assertContentDescriptionEquals("Play Connecting").fetchSemanticsNode().boundsInRoot
        assertEquals(top.right, area.right, 1f)
        assertEquals(top.center.y, area.center.y, 1f)
        row.assertHasNoClickAction().performTouchInput { click(center) }
        ui.runOnIdle { assertNull(model.audio.previewCue) }
        button.performTouchInput { click(center) }
        button.assertContentDescriptionEquals("Pause Connecting")
        assertEquals(Cue.Connecting, model.audio.previewCue)
        capture("47-sound-playing")
        button.performTouchInput { click(center) }
        button.assertContentDescriptionEquals("Resume Connecting")
        advance(7500)
        assertTrue(model.audio.previewPaused)
        capture("48-sound-paused")
        button.performTouchInput { click(center) }
        button.assertContentDescriptionEquals("Pause Connecting")
        advance(7000)
        button.assertContentDescriptionEquals("Play Connecting")
        assertNull(model.audio.previewCue)
        button.performClick()
        ui.onNodeWithTag("soundRemote").performTouchInput { click(center) }
        button.assertContentDescriptionEquals("Play Connecting")
        ui.onNodeWithTag("soundRemote").assertContentDescriptionEquals("Pause Remote standby")
        advance(750)
        assertNull(model.audio.previewCue)
        button.performClick()
        ui.onNodeWithText("Done").performClick()
        ui.runOnIdle { assertNull(model.audio.previewCue) }
    }

    @Test @Config(qualifiers = "en-rGB-w360dp-h780dp-night-420dpi")
    fun soundPreviewsStayAlignedOnANarrowDarkScreen() {
        openSoundPreviews()
        for (cue in Cue.entries) {
            val control = ui.onNodeWithTag("sound" + cue.name).performScrollTo()
                .assertIsDisplayed().assertWidthIsEqualTo(48.dp).assertHeightIsEqualTo(48.dp)
            val row = ui.onNodeWithTag("soundRow" + cue.name).assertHasNoClickAction()
            assertEquals(row.fetchSemanticsNode().boundsInRoot.right, control.fetchSemanticsNode().boundsInRoot.right, 1f)
        }
        ui.onNodeWithTag("soundConnecting").performScrollTo().performClick()
        capture("49-sound-dark")
        ui.onNodeWithContentDescription("Close").performClick()
        ui.runOnIdle { assertNull(model.audio.previewCue) }
    }

    @Test fun soundPreviewsReturnToTheSamePlaceAndKeepStandbyAndTipsIndependent() {
        signedIn()
        tap("preferences")
        val enabled = ui.onNodeWithTag("callSounds").performScrollTo()
        enabled.assertIsOn().performClick().assertIsOff()
        ui.onNodeWithTag("quietStandby").performScrollTo().assertIsOff().performClick().assertIsOn()
        ui.onNodeWithTag("effectVolume").performScrollTo()
        ui.onNodeWithText("High").performClick()
        val preview = ui.onNodeWithTag("previewSounds").performScrollTo()
        val position = preview.fetchSemanticsNode().boundsInRoot
        capture("43-sound-settings")
        preview.performClick()
        capture("44-sound-preview")
        for (cue in Cue.entries) ui.onNodeWithTag("sound" + cue.name).performScrollTo().performClick()
        ui.onNodeWithContentDescription("Close").performClick()
        assertEquals(position, preview.assertIsDisplayed().fetchSemanticsNode().boundsInRoot)
        assertFalse(model.options.callSounds)
        assertTrue(model.options.quiet)
        assertEquals(2, model.options.volume)
        ui.onNodeWithTag("showTips").performScrollTo().assertIsOn().performClick()
        assertTrue(model.options.hints)
        assertTrue(model.options.sound)
    }

    @Test fun continuousStandbyCanBeChangedWithoutStartingACallOrUsingAGesture() {
        signedIn()
        tap("callOptions")
        ui.onNodeWithTag("continuous").assertIsOn().performClick().assertIsOff()
        ui.onNodeWithContentDescription("Close").performClick()
        ui.onNodeWithText("One call").assertIsDisplayed()
        assertTrue(model.remote.armed)
        assertFalse(model.call.busy)
        tap("callOptions")
        ui.onNodeWithTag("continuous").performClick().assertIsOn()
        assertTrue(model.remote.armed && model.options.continuous)
        assertFalse(model.call.busy)
    }
    private fun capture(name: String) {
        ui.waitForIdle()
        val bitmap = ui.onRoot().captureToImage().asAndroidBitmap()
        val output = File("build/screens/$name.png")
        output.parentFile?.mkdirs()
        output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        assertTrue(bitmap.width > 300 && bitmap.height > 500)
    }

    @Test fun oneTapCutsAudioAndSecondDialJoinsOnlyThePreviousHangup() {
        val base = simulationForDebug()
        val server = kotlinx.coroutines.CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        var number = 0
        val scenario = object : Simulation by base {
            override fun media(): VoiceMedia {
                val n = ++number
                return object : VoiceMedia by base.media() {
                    override fun live(muted: Boolean) { events += "live $n" }
                    override fun mute(value: Boolean) { if (value) events += "mute $n" }
                    override fun close() { events += "close $n" }
                }
            }
            override val signal = object : Signaling by base.signal {
                override suspend fun create(dot: Dot, sdp: String): Answer {
                    events += "create $number"
                    return Answer("rtc_$number", sdp)
                }
                override suspend fun stop(dot: Dot, id: String) {
                    events += "stop $id"
                    if (id == "rtc_1") server.await()
                }
            }
        }
        ui.runOnIdle { model.useSimulation(scenario) }
        tap("dotVoice")
        tap("loadDot")
        tap("dot0")
        tap("dotVoice")
        assertTrue(model.call.live)
        ui.runOnIdle { model.remote.handle(RemoteKey.Play) }
        ui.waitForIdle()
        assertFalse(model.call.busy)
        assertTrue(model.remote.armed)
        assertTrue(model.metrics.calls.single().finishing)
        assertEquals(listOf("create 1", "live 1", "mute 1", "close 1", "stop rtc_1"), events)
        ui.runOnIdle { model.dial() }
        ui.waitForIdle()
        assertEquals(CallPhase.Cleanup, model.call.phase)
        assertEquals(1, events.count { it.startsWith("create") })
        ui.runOnIdle { server.complete(Unit) }
        ui.waitUntil(5000) { model.call.live }
        assertEquals(Page.Call, model.page)
        assertEquals(listOf("create 2", "live 2"), events.takeLast(2))
        assertEquals(1, events.count { it == "stop rtc_1" })
        assertTrue(model.metrics.calls.single().clean)
        assertNull(model.notice)
        advance(400)
        ui.runOnIdle { model.remote.handle(RemoteKey.Next) }
        ui.waitForIdle()
        assertFalse(model.call.busy)
        assertEquals(listOf("mute 2", "close 2", "stop rtc_2"), events.takeLast(3))
        assertTrue(model.metrics.calls.all { it.clean })
        assertEquals(2, number)
    }

    @Test fun hangupDuringAQuestionPreservesBothWarnings() {
        val base = simulationForDebug()
        val scenario = object : Simulation by base {
            override val photos = object : Photos by base.photos {
                override suspend fun send(dot: Dot, operation: String, photo: Uploaded, prompt: String, expires: Long?): Receipt {
                    kotlinx.coroutines.awaitCancellation()
                }
            }
            override val signal = object : Signaling by base.signal {
                override suspend fun stop(dot: Dot, id: String) { throw StopConflict() }
            }
        }
        ui.runOnIdle { model.useSimulation(scenario) }
        tap("dotVoice")
        tap("loadDot")
        tap("dot0")
        tap("dotVoice")
        tap("takePhoto")
        tap("sendPhoto")
        ui.waitUntil(10000) { model.vision.phase == PhotoPhase.Post }
        tap("hangup")
        ui.runOnIdle {
            assertTrue(model.notice.orEmpty().contains("Receipt unknown"))
            assertTrue(model.notice.orEmpty().contains("Hangup unconfirmed"))
            assertFalse(model.call.busy)
            assertNull(model.vision.photo)
            assertTrue(model.vision.question.isEmpty())
        }
    }

    @Test fun acceptOneReceiptWithoutSuggestingThePhotoShouldBeRetried() {
        signedIn()
        tap("dotVoice")
        tap("takePhoto")
        ui.onNodeWithTag("question").performTextReplacement(" ")
        ui.onNodeWithTag("sendPhoto").assertIsNotEnabled()
        ui.onNodeWithTag("question").performTextReplacement("Q".repeat(2001))
        ui.onNodeWithTag("sendPhoto").assertIsNotEnabled()
        ui.onNodeWithTag("question").performTextReplacement("What can you see?")
        ui.onNodeWithTag("sendPhoto").performClick()
        ui.waitUntil(timeoutMillis = 10000) { model.vision.phase == PhotoPhase.Waiting }
        tap("hangup")
        assertFalse(model.notice.orEmpty().contains("Receipt unknown"))
        assertNull(model.vision.receipt)
        assertTrue(model.metrics.calls.first().clean)
    }

    @Test fun aNetworkInterruptionDiscardsReviewAndRespectsMute() {
        val base = simulationForDebug()
        var network = true
        var muted = false
        var connections = 0
        val peer = object : VoiceMedia by base.media() {
            override val connected get() = network
            override fun mute(value: Boolean) { muted = value }
        }
        val scenario = object : Simulation by base {
            override fun media(): VoiceMedia { connections++; return peer }
        }
        ui.runOnIdle { model.useSimulation(scenario) }
        tap("dotVoice")
        tap("loadDot")
        tap("dot1")
        tap("dotVoice")
        tap("takePhoto")
        network = false
        advance(400)
        assertEquals(CallPhase.Recovering, model.call.phase)
        assertTrue(muted)
        assertNull(model.vision.photo)
        assertTrue(model.vision.question.isBlank())
        tap("mute")
        assertTrue(model.call.muted)
        ui.onNodeWithTag("mute").assertIsNotEnabled()
        network = true
        advance(400)
        assertTrue(model.call.live)
        assertTrue(muted && model.call.muted)
        assertEquals(1, model.metrics.current?.recoveries)
        assertEquals(1, connections)
        tap("mute")
        assertFalse(model.call.muted)
        tap("hangup")
    }

    @Test fun highResolutionHasNoPreviewAndCanBeStopped() {
        simulate()
        tap("captureMode")
        ui.onNodeWithText("Photo only").performClick()
        tap("start")
        assertEquals(CaptureMode.Full, model.cameraMode)
        ui.onNodeWithText("Get one photo from the glasses without a preview.").assertIsDisplayed()
        ui.onNodeWithContentDescription("Glasses preview").assertDoesNotExist()
        capture("16-high-resolution")
        tap("shutter")
        assertTrue(model.latest?.simulated == true && !model.saved)
        ui.onNodeWithContentDescription("Close").performClick()
        tap("stopCamera")
        assertFalse(model.cameraReady)
    }

    @Test fun callDiagnosticsAndBatteryScreensDoNotPreventHangup() {
        signedIn()
        tap("dotVoice")
        ui.onNodeWithText("Call diagnostics").performClick()
        advance(250)
        ui.onNodeWithText("Voice command diagnostics").performScrollTo().assertIsDisplayed()
        capture("17-call-details")
        ui.onNodeWithTag("speed").performScrollTo().performClick()
        ui.onNodeWithTag("sheetStats").assertIsDisplayed()
        capture("18-speed-battery")
        ui.onNodeWithText("Done").performClick()
        tap("hangup")
        ui.onNodeWithText("Recent calls").performScrollTo().performClick()
        ui.onNodeWithTag("sheetCalls").assertIsDisplayed()
        capture("19-history")
        ui.onNodeWithText("Done").performClick()
        assertFalse(model.call.busy)
    }

    @Test fun reselectAndDisconnectCannotStartAnotherCall() {
        signedIn()
        tap("homeRemote")
        assertFalse(model.remote.armed)
        tap("callOptions")
        tap("accountMenu")
        ui.onNodeWithText("My Dots").performClick()
        tap("dot1")
        ui.onNodeWithText("Call Sky").assertIsDisplayed()
        assertFalse(model.options.remote)
        tap("callOptions")
        tap("accountMenu")
        ui.onNodeWithText("Disconnect").performClick()
        ui.onAllNodesWithText("Disconnect").onLast().performClick()
        ui.onNodeWithText("Sign in to ChatGPT").assertIsDisplayed()
        assertNull(model.dot)
        assertFalse(model.call.busy)
    }

    @Test @Config(qualifiers = "ko-rKR-w360dp-h780dp-420dpi")
    fun koreanHome() {
        simulate()
        tap("dotVoice")
        tap("loadDot")
        tap("dot0")
        ui.onNodeWithTag("homeRemote").assertIsDisplayed()
        capture("20-korean")
        assertEquals("ko-KR", Language.tag)
    }

    @Test @Config(qualifiers = "ja-rJP-w384dp-h832dp-night-450dpi")
    fun japaneseOptions() {
        simulate()
        tap("dotVoice")
        tap("loadDot")
        tap("dot0")
        tap("callOptions")
        capture("21-japanese")
        ui.onNodeWithTag("dial").assertIsDisplayed()
        assertEquals("ja-JP", Language.tag)
    }

    @Test @Config(qualifiers = "zh-rCN-w384dp-h832dp-450dpi")
    fun chineseCall() {
        simulate()
        tap("dotVoice")
        tap("loadDot")
        tap("dot0")
        tap("dotVoice")
        capture("22-chinese")
        tap("hangup")
        assertEquals("zh-CN", Language.tag)
    }

    @Test @Config(qualifiers = "en-rGB-w320dp-h640dp-320dpi")
    fun narrowMode() {
        simulate()
        ui.onNodeWithTag("start").performScrollTo().assertIsDisplayed()
        tap("dotVoice")
        tap("loadDot")
        tap("dot0")
        capture("23-narrow")
        tap("dotVoice")
        ui.onNodeWithTag("takePhoto").performScrollTo().performClick()
        ui.onNodeWithTag("question").performScrollTo().performTextReplacement("Testing 320dp")
        ui.onNodeWithTag("sendPhoto").performScrollTo().assertIsDisplayed()
        capture("24-narrow-edit")
        tap("hangup")
    }

    @Test @Config(qualifiers = "en-rGB-w832dp-h384dp-land-420dpi")
    fun landscapeControlsStayReachable() {
        simulate()
        tap("dotVoice")
        tap("loadDot")
        ui.onNodeWithTag("dot0").performScrollTo().performClick()
        ui.onNodeWithTag("start").performScrollTo().assertIsDisplayed()
        capture("25-landscape")
        tap("dotVoice")
        ui.onNodeWithTag("takePhoto").performScrollTo().performClick()
        ui.onNodeWithTag("sendPhoto").performScrollTo().assertIsDisplayed()
        tap("hangup")
    }

    @Test fun registrationExplainsDeveloperModeBeforeLeavingDotcha() {
        tap("start")
        ui.onNodeWithText("Open Meta AI").assertIsDisplayed()
        ui.onNodeWithText("App version five times", substring = true).assertIsDisplayed()
        ui.onNodeWithText("DAT SDK", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Connect glasses").assertIsDisplayed()
        ui.onNodeWithText("one Developer Mode app", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Meta setup guide").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithTag("home").assertIsDisplayed()
        assertFalse(model.cameraPending || model.glasses.registering || model.call.busy)
        assertNull(model.latest)
    }

    @Test fun registrationFailureShowsHelpAndALateErrorNeverCoversChatGpt() {
        ui.runOnIdle { model.registrationFailed("Connection declined") }
        ui.onNodeWithText("Check Meta AI setup").assertIsDisplayed()
        ui.onNodeWithText("Connection declined").assertIsDisplayed()
        ui.onNodeWithText("Cancel").performClick()
        ui.runOnIdle {
            model.page = Page.Login
            model.registrationFailed("Confirmation timed out")
        }
        ui.onNodeWithTag("signInScreen").assertIsDisplayed()
        assertNull(model.problem)
        assertNull(model.dialog)
        assertNull(model.dot)
        tap("closeSignIn")
        tap("start")
        ui.onNodeWithText("Confirmation timed out").assertIsDisplayed()
    }

    @Test fun anOldNotificationCannotMuteOrHangUpTheNextCall() {
        signedIn()
        tap("dotVoice")
        val old = model.call.callToken
        tap("hangup")
        tap("dial")
        assertNotEquals(old, model.call.callToken)
        val controller = org.robolectric.Robolectric.buildService(CallService::class.java)
        try {
            ui.runOnIdle {
                val service = controller.create().get()
                fun event(action: String, token: String) {
                    val intent = android.content.Intent(action).apply { identifier = token }
                    service.onStartCommand(intent, 0, 1)
                }
                event("mute", old)
                event("end", old)
                assertTrue(model.call.live)
                assertFalse(model.call.muted)
                event("mute", model.call.callToken)
                assertTrue(model.call.muted)
                event("end", model.call.callToken)
            }
        } finally { controller.destroy() }
        ui.waitForIdle()
        assertFalse(model.call.busy)
        assertEquals(2, model.metrics.calls.size)
    }

    @Test fun relaunchFromPublicUriDoesNotTriggerDialOrRemoteAction() {
        signedIn()
        val original = model.dot
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW,
            android.net.Uri.parse("dotglasses://call")).apply { putExtra("action", "call") }
        ui.runOnIdle {
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
                .callActivityOnNewIntent(ui.activity, intent.setClass(ui.activity, MainActivity::class.java))
            model.resumed()
        }
        advance(1000)
        assertEquals(original, model.dot)
        assertFalse(model.call.busy)
        assertTrue(model.metrics.calls.isEmpty())
    }

    @Test fun cancelledSignInCanStillBeClearedWithoutSelectingADot() {
        ui.runOnIdle {
            // A previous launch opened sign-in, but no Dot was selected.
            model.storage.signInOpened = true
            assertNull(model.storage.selection)
            assertNull(model.dot)
        }
        tap("preferences")
        ui.onNodeWithText("Disconnect").performScrollTo().performClick()
        ui.onNodeWithText("Cancel").performClick()
        assertTrue(model.storage.signInOpened)
        ui.onNodeWithText("Done").performClick()
        assertFalse(model.call.busy)
    }

    @Test fun firstInstall() {
        ui.onNodeWithText("Register glasses in Meta AI").assertIsDisplayed()
        ui.onNodeWithText("Sign in to ChatGPT").assertIsDisplayed()
        ui.onNodeWithText("Call my Dot").assertIsDisplayed()
        assertFalse(model.call.busy)
        assertNull(model.latest)
        capture("01-first-install")
    }

    private fun pictureScreen(name: String) {
        ui.waitForIdle()
        val bitmap = ui.onNodeWithTag("pictureEditor").captureToImage().asAndroidBitmap()
        val output = File("build/screens/$name.png")
        output.parentFile?.mkdirs()
        output.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test fun petImportSelectMotionCancelRemovalThenConfirm() {
        signedIn()
        tap("avatar")
        ui.waitUntil(5000) { !model.pictures.busy }
        val uri = android.net.Uri.parse("content://uk.plexpoint.dotcha.test/atlas.png")
        val image = Bitmap.createBitmap(1536, 1872, Bitmap.Config.ARGB_8888)
        image.eraseColor(android.graphics.Color.BLUE)
        val bytes = java.io.ByteArrayOutputStream().also { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
        shadowOf(model.app.contentResolver).registerInputStream(uri, bytes.toByteArray().inputStream())
        val pet = kotlinx.coroutines.runBlocking { model.pictures.importPets(listOf(uri)).single() }
        ui.onNodeWithTag("imported" + pet.key).performScrollTo().performClick()
        tap("pictureTabMotion")
        ui.onNodeWithTag("moveJump").performScrollTo().performClick().assertIsSelected()
        ui.waitUntil(7000) { runCatching { ui.onNodeWithText("Save").assertIsEnabled() }.isSuccess }
        ui.onNodeWithText("Save").assertIsEnabled().performClick()
        ui.waitUntil(7000) { !model.pictures.busy && model.sheet == null }
        assertEquals(PetMove.Jump, model.pictures.current.move)
        assertEquals(pet.key, model.pictures.current.petId)
        assertNotNull(model.pictures.sheet)
        tap("avatar")
        ui.onNodeWithText("Remove from library").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Close").performClick()
        assertEquals(pet.key, model.pictures.current.petId)
        tap("avatar")
        ui.onNodeWithText("Remove from library").performScrollTo().performClick()
        ui.onNodeWithText("Save").performClick()
        ui.waitUntil(5000) { !model.pictures.busy && model.sheet == null }
        assertTrue(model.pictures.pets.isEmpty())
        assertNull(model.pictures.sheet)
        assertTrue(model.pictures.current.builtIn)
    }

    @Test @Config(qualifiers = "en-rGB-w375dp-h810dp-320dpi")
    fun petControlsRemainReachableAtDoubleFontSize() {
        val scale = org.robolectric.RuntimeEnvironment.getFontScale()
        try {
            org.robolectric.RuntimeEnvironment.setFontScale(2f)
            ui.activityRule.scenario.recreate()
            signedIn()
            ui.onNodeWithTag("avatar").performScrollTo().performClick()
            ui.waitUntil(5000) { !model.pictures.busy }
            ui.onNodeWithTag("shapeKitten").performScrollTo().performClick()
            ui.onNodeWithTag("pictureTabWear").performScrollTo().performClick()
            ui.onNodeWithTag("NeckwearScarf").performScrollTo().performClick()
            ui.onNodeWithTag("pictureTabIcon").performScrollTo().performClick()
            ui.onNodeWithTag("matchIcon").performScrollTo().performClick()
            ui.onNodeWithText("Save").assertIsDisplayed()
            pictureScreen("42-pet-large")
        } finally { org.robolectric.RuntimeEnvironment.setFontScale(scale) }
    }

    @Test fun petShapeColourExpressionLayersAndLauncherSaveTogether() {
        signedIn()
        tap("avatar")
        ui.waitUntil(5000) { !model.pictures.busy }
        tap("shapeCloud")
        tap("tintLilac")
        tap("pictureTabFace")
        tap("ExpressionSmile")
        tap("CheeksFreckles")
        tap("pictureTabWear")
        tap("EyewearRound")
        tap("HeadwearHeadphones")
        ui.onNodeWithTag("NeckwearBow").performScrollTo().performClick()
        advance(1300)
        pictureScreen("34-wear")
        tap("pictureTabIcon")
        ui.onNodeWithTag("matchIcon").assertIsOn().performClick().assertIsOff()
        tap("pictureTabPet")
        ui.onNodeWithTag("shapeCloud").assertIsSelected()
        ui.onNodeWithTag("tintLilac").assertIsSelected()
        pictureScreen("35-pet")
        tap("pictureTabFace")
        pictureScreen("36-face")
        tap("pictureTabIcon")
        tap("matchIcon")
        pictureScreen("37-icon")
        ui.onNodeWithText("Save").performClick()
        ui.waitUntil(5000) { !model.pictures.busy && model.sheet == null }
        val chosen = DotPicture(DotTint.Lilac, shape = PetShape.Cloud,
            style = PetStyle(Face.Smile, Frames.Round, Headwear.Headphones, Collar.Bow, Cheeks.Freckles))
        assertEquals(chosen, model.pictures.current)
        assertEquals(chosen, PictureFile(model.app).read())
        capture("38-pet-home")
        tap("dotVoice")
        assertTrue(model.call.live)
        capture("39-pet-call")
        tap("hangup")
    }

    @Test @Config(qualifiers = "en-rGB-w320dp-h640dp-night-320dpi")
    fun petNarrowDarkControlsScrollWhilePreviewRemainsFixedAndCancelDiscards() {
        signedIn()
        ui.onNodeWithTag("avatar").performScrollTo().performClick()
        ui.waitUntil(5000) { !model.pictures.busy }
        val before = ui.onNodeWithTag("petStage").getUnclippedBoundsInRoot()
        ui.onNodeWithTag("shapeMoth").performScrollTo().performClick()
        ui.onNodeWithTag("tintMint").performScrollTo().performClick()
        ui.onNodeWithTag("importPets").performScrollTo().assertIsDisplayed()
        ui.onNodeWithTag("animatePet").performScrollTo().assertIsOn().performClick().assertIsOff()
        assertEquals(before, ui.onNodeWithTag("petStage").getUnclippedBoundsInRoot())
        tap("pictureTabWear")
        ui.onNodeWithTag("HeadwearCrown").performScrollTo().performClick()
        pictureScreen("40-pet-narrow")
        ui.onNodeWithContentDescription("Close").performClick()
        assertEquals(DotPicture(), model.pictures.current)
    }

    @Test @Config(qualifiers = "en-rGB-w832dp-h384dp-land-420dpi")
    fun petLandscapePreviewStaysVisibleAndFaceCanUpgradeClassic() {
        signedIn()
        ui.onNodeWithTag("avatar").performScrollTo().performClick()
        ui.waitUntil(5000) { !model.pictures.busy }
        tap("pictureTabFace")
        ui.onNodeWithTag("ExpressionWink").performScrollTo().performClick()
        assertEquals(PetShape.Cloud, model.pictures.edit.selection.value.shape)
        tap("pictureTabWear")
        ui.onNodeWithTag("HeadwearBow").performScrollTo().performClick()
        ui.onNodeWithTag("petStage").assertIsDisplayed()
        ui.onNodeWithText("Save").assertIsDisplayed()
        pictureScreen("41-pet-wide")
        tap("shufflePet")
        assertTrue(model.pictures.edit.selection.value.layered)
    }

    @Test fun choosePictureFromHomeCancelFromSettingsThenRestoreTheOriginal() {
        signedIn()
        tap("avatar")
        ui.onNodeWithTag("pictureEditor").assertIsDisplayed()
        ui.waitUntil(5000) { !model.pictures.busy }
        ui.onNodeWithContentDescription("Sky").performClick()
        ui.onNodeWithContentDescription("Sky").assertIsSelected()
        val bitmap = ui.onNodeWithTag("pictureEditor").captureToImage().asAndroidBitmap()
        val file = File("build/screens/28-picture.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        ui.onNodeWithText("Save").performClick()
        ui.waitUntil(5000) { !model.pictures.busy && model.sheet == null }
        assertEquals(DotTint.Sky, model.pictures.current.tint)
        assertEquals(DotTint.Sky, PictureFile(model.app).read().tint)
        tap("preferences")
        tap("pictureSettings")
        ui.onNodeWithContentDescription("Peach").performClick()
        ui.onNodeWithContentDescription("Close").performClick()
        assertEquals(Sheet.Settings, model.sheet)
        assertEquals(DotTint.Sky, model.pictures.current.tint)
        tap("pictureSettings")
        ui.onNodeWithText("Restore original").performScrollTo().performClick()
        ui.onNodeWithText("Save").performClick()
        ui.waitUntil(5000) { model.sheet == Sheet.Settings }
        assertEquals(DotPicture(), PictureFile(model.app).read())
        assertTrue(model.remote.armed)
    }

    @Test fun customPictureAdjustmentSurvivesActivityRecreationAndCancelDoesNotKeepDraft() {
        signedIn()
        tap("avatar")
        ui.waitUntil(5000) { !model.pictures.busy }
        val photo = DotPicture(photo = simulationForDebug().shot().preview)
        ui.runOnIdle {
            model.pictures.edit.selection.value = photo
            model.pictures.edit.custom.value = photo
        }
        ui.onNodeWithContentDescription("Zoom in").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Move up").performScrollTo().performClick()
        val adjusted = model.pictures.edit.selection.value
        assertTrue(adjusted.crop.zoom > 1f && adjusted.crop.y != .5f)
        ui.activityRule.scenario.recreate()
        ui.waitForIdle()
        ui.onNodeWithTag("pictureCrop").assertIsDisplayed()
        assertEquals(adjusted, model.pictures.edit.selection.value)
        ui.onNodeWithContentDescription("Reset crop").performScrollTo().performClick()
        assertEquals(PictureCrop(), model.pictures.edit.selection.value.crop)
        ui.onNodeWithContentDescription("Close").performClick()
        assertNull(model.pictures.edit.custom.value)
        assertEquals(DotPicture(), model.pictures.current)
        assertNull(model.latest)
    }

    @Test fun signInSelectOptionsAndCall() {
        simulate()
        capture("02-sign-in")
        tap("dotVoice")
        tap("loadDot")
        capture("03-choose-dot")
        tap("dot0")
        capture("04-home")
        ui.onNodeWithText("Call options").assertIsDisplayed()
        assertFalse(model.call.busy)
        tap("callOptions")
        capture("05-ready")
        assertFalse(model.call.busy)
        tap("dial")
        tap("mute")
        assertTrue(model.call.muted)
        capture("06-call")
        tap("takePhoto")
        capture("07-review")
        ui.onNodeWithTag("question").performTextReplacement("What colour is the first stripe?")
        ui.onNodeWithTag("question").performImeAction()
        tap("sendPhoto")
        ui.waitUntil(timeoutMillis = 10000) { model.vision.phase != PhotoPhase.Prepare }
        assertEquals(PhotoPhase.Waiting, model.vision.phase)
        advance(1300)
        ui.onNodeWithText("Message accepted · Photo verified").assertIsDisplayed()
        capture("08-receipt")
        tap("hangup")
        ui.onNodeWithTag("options").assertIsDisplayed()
        assertEquals(1, model.metrics.calls.size)
        assertFalse(model.call.busy)
    }

    @Test fun videoSizeAndFrameRateHaveIndependentMenusAndKeepThePhotoPreference() {
        simulate()
        tap("preferences")
        ui.onNodeWithTag("frameRate").performScrollTo()
        ui.onNodeWithTag("previewSounds").performScrollTo()
        ui.onNodeWithTag("stillSize").performScrollTo()
        capture("45-camera-settings")
        tap("videoSize")
        ui.onNodeWithText("720 × 1280").assertIsDisplayed()
        ui.onNodeWithText("24 fps").assertDoesNotExist()
        ui.onNodeWithText("360 × 640").performClick()
        assertEquals(30, model.options.frameRate)
        tap("frameRate")
        ui.onNodeWithText("720 × 1280").assertDoesNotExist()
        ui.onNodeWithText("15 fps").performClick()
        assertEquals(VideoSize.Low, model.options.videoSize)
        assertEquals(StillSize.Full, model.options.still)
        ui.onNodeWithText("Done").performClick()
        tap("start")
        ui.onNodeWithText("360p").assertIsDisplayed()
        ui.onNodeWithText("15 fps").assertIsDisplayed()
        tap("videoSize")
        ui.onNodeWithText("720 × 1280").performClick()
        assertEquals(15, model.options.frameRate)
        assertEquals(VideoSize.High, model.options.videoSize)
    }

    @Test fun changeBothCameraQualitiesRotateAndReviewFromGalleryWithoutAHomeThumbnail() {
        simulate()
        assertEquals(VideoSize.High, model.options.videoSize)
        assertEquals(StillSize.Full, model.options.still)
        tap("preferences")
        ui.onNodeWithTag("videoSize").performScrollTo().performClick()
        ui.onNodeWithText("504 × 896").performClick()
        ui.onNodeWithText("Done").performClick()
        tap("start")
        ui.onNodeWithText("504p").assertIsDisplayed()
        ui.onNodeWithText("30 fps").assertIsDisplayed()
        tap("frameRate")
        ui.onNodeWithText("24 fps").performClick()
        tap("stillSize")
        ui.onNodeWithText("Quick shot").performClick()
        ui.onNodeWithTag("videoSound").assertIsOn().performClick().assertIsOff()
        ui.runOnIdle {
            assertEquals(VideoSize.Medium, model.options.videoSize)
            assertEquals(StillSize.Snapshot, model.options.still)
            assertEquals(24, model.options.frameRate)
            assertFalse(model.options.sound)
        }
        ui.onNodeWithTag("record").assertExists().assertIsNotEnabled()
        tap("shutter")
        val first = checkNotNull(model.latest)
        tap("rotatePhoto")
        ui.waitUntil(10000) { !model.rotating }
        assertEquals(first.width, model.latest?.height)
        assertEquals(first.height, model.latest?.width)
        ui.onNodeWithContentDescription("Close").performClick()
        tap("cameraGallery")
        ui.onNodeWithTag("galleryScreen").assertIsDisplayed()
        ui.onNodeWithTag("unsavedPhoto").assertIsDisplayed()
        ui.onNodeWithText("Videos").performClick()
        ui.onNodeWithTag("unsavedPhoto").assertDoesNotExist()
        ui.onNodeWithText("Photos").performClick()
        tap("unsavedPhoto")
        ui.onNodeWithTag("photoReview").assertIsDisplayed()
        ui.onNodeWithContentDescription("Close").performClick()
        ui.onNodeWithTag("galleryScreen").assertIsDisplayed()
        ui.onNodeWithContentDescription("Close").performClick()
        ui.onNodeWithTag("home").assertIsDisplayed()
        ui.onNodeWithContentDescription("Received photo").assertDoesNotExist()
        tap("gallery")
        ui.onNodeWithTag("unsavedPhoto").assertIsDisplayed()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Photos you save and videos you record in Dotcha appear here.").fetchSemanticsNodes().isNotEmpty() }
        capture("29-gallery")
    }

    @Test @Config(qualifiers = "en-rGB-w832dp-h384dp-land-420dpi")
    fun cameraLandscapeHasIndependentScrollableControls() {
        simulate()
        ui.onNodeWithTag("start").performScrollTo().performClick()
        ui.onNodeWithTag("finder").assertIsDisplayed()
        ui.onNodeWithTag("videoSize").performScrollTo().assertIsDisplayed()
        ui.onNodeWithTag("shutter").performScrollTo().assertIsDisplayed()
        capture("30-camera-landscape")
        tap("shutter")
        ui.onNodeWithTag("save").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "en-rGB-w320dp-h640dp-320dpi")
    fun narrowCameraPreservesAllControlsAndDoesNotOverlapButtons() {
        simulate()
        ui.onNodeWithTag("start").performScrollTo().performClick()
        ui.onNodeWithTag("stillSize").performScrollTo().assertIsDisplayed()
        val record = ui.onNodeWithTag("record").performScrollTo().assertIsDisplayed()
        val shutter = ui.onNodeWithTag("shutter").assertIsDisplayed()
        val mic = ui.onNodeWithTag("videoSound").assertIsDisplayed()
        assertTrue(mic.fetchSemanticsNode().boundsInRoot.right <= shutter.fetchSemanticsNode().boundsInRoot.left)
        assertTrue(shutter.fetchSemanticsNode().boundsInRoot.right <= record.fetchSemanticsNode().boundsInRoot.left)
        capture("31-camera-narrow")
    }

    @Test @Config(qualifiers = "en-rGB-w375dp-h810dp-320dpi")
    fun extraLargeTextAndDisabledAnimationsKeepControlsReachable() {
        val content = ui.activity.contentResolver
        val animations = android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
        val previous = android.provider.Settings.Global.getFloat(content, animations, 1f)
        val scale = org.robolectric.RuntimeEnvironment.getFontScale()
        try {
            android.provider.Settings.Global.putFloat(content, animations, 0f)
            org.robolectric.RuntimeEnvironment.setFontScale(2f)
            ui.activityRule.scenario.recreate()
            simulate()
            assertEquals(2f, ui.activity.resources.configuration.fontScale, .01f)
            ui.onNodeWithTag("preferences").performClick()
            ui.onNodeWithTag("showTips").performScrollTo().performClick().assertIsOff()
            ui.onNodeWithTag("settingsVersion").performScrollTo().assertIsDisplayed()
            ui.onNodeWithText("Done").performClick()
            ui.onNodeWithTag("start").performScrollTo().performClick()
            ui.onNodeWithTag("stillSize").performScrollTo().assertIsDisplayed()
            ui.onNodeWithTag("videoSize").performScrollTo().assertIsDisplayed()
            ui.onNodeWithTag("shutter").performScrollTo().assertIsDisplayed()
            capture("32-larger-text")
            tap("cameraGallery")
            tap("galleryFilter")
            ui.onNodeWithText("Videos").performClick()
            ui.onNodeWithText("Videos").assertIsDisplayed()
        } finally {
            org.robolectric.RuntimeEnvironment.setFontScale(scale)
            android.provider.Settings.Global.putFloat(content, animations, previous)
        }
    }

    @Test @Config(qualifiers = "en-rGB-sw720dp-w1200dp-h800dp-land-240dpi")
    fun largeLandscapeLimitsContentWidthAndKeepsPhotoEditorUsable() {
        signedIn()
        ui.onNodeWithTag("gallery").performScrollTo().assertIsDisplayed()
        ui.onNodeWithTag("avatar").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Graphite").performScrollTo().performClick()
        ui.onNodeWithText("Save").performClick()
        ui.waitUntil(5000) { model.sheet == null }
        ui.onNodeWithTag("start").performScrollTo().performClick()
        ui.onNodeWithTag("record").assertIsDisplayed()
        ui.onNodeWithTag("shutter").assertIsDisplayed()
        capture("33-wide-camera")
    }

    @Test fun standaloneCameraDoesNotRequireAccount() {
        simulate()
        tap("start")
        capture("09-camera")
        tap("shutter")
        capture("10-save")
        assertNotNull(model.latest)
        assertNull(model.dot)
        assertFalse(model.saved)
        ui.onNodeWithContentDescription("Close").performClick()
        tap("stopCamera")
        ui.onNodeWithTag("home").assertIsDisplayed()
    }

    @Test fun discardAndBackgroundClearReview() {
        signedIn()
        tap("dotVoice")
        tap("takePhoto")
        tap("discard")
        ui.runOnIdle {
            assertEquals(PhotoPhase.Idle, model.vision.phase)
            assertNull(model.vision.photo)
        }
        tap("takePhoto")
        ui.runOnIdle { model.background() }
        ui.runOnIdle {
            assertNull(model.vision.photo)
            assertTrue(model.vision.question.isBlank())
            assertNull(model.vision.receipt)
            assertTrue(model.call.live)
            model.foreground(ui.activity)
        }
        tap("hangup")
    }

    @Test fun settingsAndDiagnostics() {
        tap("preferences")
        ui.onNodeWithTag("sheetSettings").assertIsDisplayed()
        capture("11-settings")
        ui.onNodeWithTag("quick").performScrollTo().performClick()
        ui.onNodeWithTag("keep").performScrollTo().performClick()
        ui.onNodeWithTag("prepare").performScrollTo().performClick()
        assertTrue(model.options.prepare)
        ui.onNodeWithTag("quick").performScrollTo().performClick()
        assertFalse(model.options.keep)
        assertFalse(model.options.prepare)
        ui.onNodeWithText("Done").performClick()
        tap("diagnostics")
        capture("12-connection")
        ui.onNodeWithTag("sheetConnection").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "en-rGB-w384dp-h832dp-night-450dpi")
    fun darkMode() {
        signedIn()
        capture("13-dark")
    }

    @Test @Config(qualifiers = "es-w360dp-h780dp-420dpi")
    fun spanishHome() {
        simulate()
        capture("14-spanish")
        ui.onNodeWithTag("dotVoice").assertIsDisplayed()
        assertEquals("es-ES", Language.tag)
    }
}
