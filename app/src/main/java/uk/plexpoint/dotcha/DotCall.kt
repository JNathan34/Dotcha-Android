package uk.plexpoint.dotcha

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class DotCall(private val model: Dotcha) {
    var phase by mutableStateOf(CallPhase.Idle)
        private set
    val busy get() = phase != CallPhase.Idle
    val live get() = phase == CallPhase.Live
    val canMute get() = live || phase == CallPhase.Recovering && !muted
    var callToken: String = ""
        private set
    var since by mutableStateOf<Long?>(null)
        private set
    var muted by mutableStateOf(false)
        private set
    var voice by mutableFloatStateOf(0f)
        private set
    var mic by mutableFloatStateOf(0f)
        private set
    var sendingAudio by mutableStateOf(false)
        private set
    var source by mutableStateOf(Trigger.App)
        private set
    var serverStatus by mutableStateOf("")
        private set
    private var epoch = 0
    private var required: Binding? = null
    private var job: Job? = null
    private var media: VoiceMedia? = null
    private var samplePending = false
    private var activity = ActivityLevel()
    private var detector = OutputDetector()
    private var lastBluetooth: String? = null
    private var switchingUntil = 0L
    private val audio get() = model.audio
    private val metrics get() = model.metrics
    val route get() = audio.binding(model.glasses.info, audio.route, model.storage.knownPair)
    val canListen get() = live && !muted && !model.simulated && route != null && model.glasses.registered &&
        model.glasses.hasBluetooth && audio.permitted && !audio.systemMuted
    val expression get() = when {
        phase == CallPhase.Recovering -> "Reconnecting"
        sendingAudio -> "Speaking"
        muted -> "Mic off"
        else -> "Listening"
    }

    private fun step(next: CallPhase) {
        if (phase == CallPhase.Ending && next != CallPhase.Idle) return
        phase = next
        model.refreshNotification()
    }

    fun start(dot: Dot, trigger: Trigger, requested: Binding?) {
        if (busy) return
        val token = ++epoch
        required = requested
        callToken = java.util.UUID.randomUUID().toString()
        source = trigger
        voice = 0f
        mic = 0f
        muted = false
        sendingAudio = false
        since = null
        serverStatus = ""
        samplePending = false
        lastBluetooth = null
        switchingUntil = 0L
        detector = OutputDetector()
        activity = ActivityLevel()
        val started = nowMs()
        model.vision.resetReceiptWarning()
        metrics.current = CallMetric(trigger, started, background = !model.visible)
        model.page = Page.Call
        step(CallPhase.Cleanup)
        model.remote.beginCall()
        val demo = model.simulation
        val journal = if (demo == null) model.storage.journal else object : CallJournal {
            private var rows = emptyList<PendingCall>()
            override fun read() = rows
            override fun write(calls: List<PendingCall>) { rows = calls }
        }
        val handshake = Handshake(dot, demo?.signal ?: model.browser, journal, ::step, { serverStatus = it })
        job = model.scope.launch {
            try {
                if (demo == null) {
                    val active = withTimeoutOrNull(4500L) {
                        while (!model.serviceActive && model.serviceRequested) delay(50L)
                        model.serviceActive
                    }
                    if (active != true) throw Failure("Couldn’t set up call audio.")
                }
                handshake.cleanup()
                step(CallPhase.Audio)
                if (demo == null) audio.begin(model.glasses.info, required, model.storage.knownPair)
                currentCoroutineContext().ensureActive()
                metrics.current = metrics.current?.copy(audioReady = nowMs() - started)
                val peer = demo?.media() ?: VoicePeer(model.app, model.vision::feed, {
                    val timestamp = nowMs()
                    model.scope.launch {
                        if (epoch == token && live && timestamp >= (since ?: Long.MAX_VALUE)) {
                            metrics.audio(timestamp)
                            activity.observe(VoiceLevels(.061, 0.0), timestamp)
                            updateExpression()
                        }
                    }
                }, {
                    model.scope.launch { if (epoch == token && busy) end("Couldn’t set up call audio.") }
                })
                media = peer
                handshake.connect(peer)
                currentCoroutineContext().ensureActive()
                if (demo == null) {
                    audio.refresh()
                    if (required != null && route != required) throw Failure("Audio didn’t switch to the glasses.")
                    if (!audio.permitted) throw Failure("Check microphone access.")
                    muted = audio.systemMuted
                    lastBluetooth = audio.route?.takeIf { it.bluetooth }?.let { it.address.ifBlank { it.name } }
                }
                val connected = nowMs()
                since = connected
                metrics.current = metrics.current?.copy(connected = connected - started, bluetooth = audio.route?.bluetooth == true)
                step(CallPhase.Live)
                peer.live(muted)
                model.vision.begin(dot, demo?.photos ?: model.browser)
                metrics.mode("Voice call")
                var lostAt: Long? = null
                var checkAuto = RemotePolicy.mayAutoStart(model.remote.grant, requested, dot, trigger, muted, canListen)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    if (peer.failed) throw Failure("Audio disconnected.")
                    val time = nowMs()
                    if (demo == null) {
                        audio.refresh()
                        validate()
                        currentCoroutineContext().ensureActive()
                        if (audio.systemMuted && !muted) applyMute(true)
                    }
                    if (lostAt != null && time - lostAt >= 8000L)
                        throw Failure("Recovery timed out. Check your network and call again.")
                    if (!peer.connected) {
                        if (lostAt == null) {
                            lostAt = time
                            step(CallPhase.Recovering)
                            peer.mute(true)
                            sendingAudio = false
                            samplePending = false
                            model.vision.interrupt()
                        }
                        delay(200)
                        continue
                    }
                    if (lostAt != null) {
                        lostAt = null
                        step(CallPhase.Live)
                        metrics.current = metrics.current?.let { it.copy(recoveries = it.recoveries + 1) }
                        peer.mute(muted)
                        model.vision.recovered()
                    }
                    if (checkAuto && time - connected >= 600) {
                        checkAuto = false
                        if (required == route && canListen && model.glasses.allowed == true &&
                            RemotePolicy.mayAutoStart(model.remote.grant, required, dot, trigger, muted, canListen)) {
                            model.vision.enableHandsFree(true)
                        }
                    }
                    if (!samplePending && (model.visible || time - connected < 15000 ||
                            metrics.photos.firstOrNull()?.let { time - it.start < 60000 } == true)) {
                        samplePending = true
                        peer.sample { levels ->
                            model.scope.launch {
                                if (token != epoch || !live) return@launch
                                samplePending = false
                                val observed = nowMs()
                                if (detector.observe(levels.incoming)) metrics.audio(observed, true)
                                if (model.visible) {
                                    activity.observe(levels, observed)
                                    updateExpression()
                                }
                            }
                        }
                    }
                    updateExpression()
                    delay(if (model.visible) 180L else 320L)
                }
            } catch (c: CancellationException) { throw c }
            catch (error: Exception) {
                model.notice = tr((error as? Failure)?.reason ?: "Something went wrong. Try again.")
            } catch (_: LinkageError) {
                model.notice = tr("Couldn’t prepare voice connection.")
            } finally {
                withContext(NonCancellable) {
                    step(CallPhase.Ending)
                    closeLocal()
                    val clean = runCatching { handshake.finish() }.getOrDefault(false)
                    metrics.endCall(clean)
                    metrics.mode(null)
                    model.sheet = null
                    model.dialog = null
                    since = null
                    required = null
                    step(CallPhase.Idle)
                    model.page = if (model.browser.needsLogin) Page.Home else Page.Options
                    val notices = listOfNotNull(
                        model.notice?.takeIf { it.isNotBlank() },
                        if (model.vision.receiptUncertain) tr("Receipt unknown. Check the Dot chat before sending again.") else null,
                        if (!clean) tr("Hangup unconfirmed. Will retry cleanup before calling.") else null
                    )
                    model.notice = notices.distinct().joinToString("\n").ifBlank { null }
                    if (model.browser.needsLogin) {
                        model.remote.deactivate(false)
                    } else {
                        model.remote.afterCall(source)
                    }
                    if (!model.options.remote || !model.glasses.registered || model.simulated) model.stopService()
                }
            }
        }
    }

    private fun updateExpression() {
        sendingAudio = live && activity.speaking(nowMs())
        voice = if (sendingAudio) activity.voice else 0f
        mic = if (!muted && live && !sendingAudio) activity.mic else 0f
    }

    fun validate() {
        if (!busy || phase == CallPhase.Ending || model.simulated) return
        if (!audio.permitted) {
            model.remote.forgetGrant()
            end("Check microphone access.")
            return
        }
        if (required != null && (!model.glasses.info.available || model.glasses.info.id != required?.device ||
                !model.glasses.registered || !model.glasses.hasBluetooth)) {
            model.remote.forgetGrant()
            end("Call ended because the Bluetooth connection changed.")
            return
        }
        if (!live && phase != CallPhase.Recovering) return
        val current = audio.route?.takeIf { it.bluetooth }?.let { it.address.ifBlank { it.name } }
        if (required != null && route != required ||
            lastBluetooth != null && lastBluetooth != current && nowMs() > switchingUntil) {
            if (required != null) model.remote.forgetGrant()
            end("Call ended because the audio device disconnected.")
            return
        }
        if (nowMs() >= switchingUntil) lastBluetooth = current
        model.vision.validate()
    }

    fun foreground() {
        if (live && !model.simulated) audio.refresh()
        validate()
    }
    fun background() {
        if (busy) metrics.current = metrics.current?.copy(background = true)
    }

    fun selectRoute(route: Route) {
        if (!live || required != null) return
        model.vision.stopHandsFree()
        if (audio.select(route.id)) {
            lastBluetooth = null
            switchingUntil = nowMs() + 2000L
        } else model.report(tr("Audio didn’t switch to the glasses."))
    }
    val canSelectRoute get() = live && required == null

    fun toggleMute() {
        if (!canMute) return
        if (muted && !model.simulated && audio.systemMuted) {
            model.report(tr("Check microphone access."))
            return
        }
        applyMute(!muted)
    }

    private fun applyMute(value: Boolean) {
        muted = value
        media?.mute(value)
        if (value) {
            mic = 0f
            if (source == Trigger.Remote) model.remote.forgetGrant()
            model.vision.muted()
        }
        model.refreshNotification()
    }

    private fun closeLocal() {
        model.vision.end()
        val peer = media
        media = null
        runCatching { peer?.close() }
        audio.end()
    }

    fun end(reason: String? = null) {
        if (!busy || phase == CallPhase.Ending) return
        if (reason != null) model.notice = tr(reason)
        step(CallPhase.Ending)
        closeLocal()
        job?.cancel()
    }
}
