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
    var backgroundFailure: String? = null
        private set
    private var epoch = 0
    private var required: Binding? = null
    private var job: Job? = null
    private var media: VoiceMedia? = null
    private var releasing: Job? = null
    private var localClosed = true
    private var phaseSince = 0L
    private var samplePending = false
    private var activity = ActivityLevel()
    private var detector = OutputDetector()
    private var lastBluetooth: String? = null
    private var switchingUntil = 0L
    private val previous = PreviousCalls(model.browser, model.storage.journal)
    private var offlineChecks: Pair<CallJournal, PreviousCalls>? = null
    internal val waitingForHangup get() = previous.active || offlineChecks?.second?.active == true
    internal fun forgetChecks() {
        previous.cancel()
        offlineChecks?.second?.cancel()
        offlineChecks = null
    }
    internal fun checkPrevious() {
        if (!busy && model.visible && !model.simulated && model.browser.locked && model.browser.canLoad &&
            !model.browser.needsLogin) model.dot?.let { previous.foreground(model.scope, it) }
    }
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
        val time = nowMs()
        val elapsed = time - phaseSince
        when (phase) {
            CallPhase.Create -> metrics.current = metrics.current?.copy(createTime = elapsed)
            CallPhase.Attach -> metrics.current = metrics.current?.copy(attachTime = elapsed)
            CallPhase.Negotiating -> metrics.current = metrics.current?.copy(routeTime = elapsed)
            else -> Unit
        }
        phaseSince = time
        phase = next
        if (next == CallPhase.Live) model.remote.live()
        // Cut audio before any binder work for a notification. The final
        // remote state supplies the next notification without an "Ending" flash.
        if (next != CallPhase.Ending && next != CallPhase.Idle) model.refreshNotification()
    }

    fun start(dot: Dot, trigger: Trigger, requested: Binding?) {
        if (busy) return
        val token = ++epoch
        required = requested
        localClosed = false
        callToken = java.util.UUID.randomUUID().toString()
        source = trigger
        voice = 0f
        mic = 0f
        muted = false
        sendingAudio = false
        since = null
        serverStatus = ""
        backgroundFailure = null
        samplePending = false
        lastBluetooth = null
        switchingUntil = 0L
        detector = OutputDetector()
        activity = ActivityLevel()
        val started = nowMs()
        model.vision.resetReceiptWarning()
        metrics.current = CallMetric(trigger, started, background = !model.visible)
        model.page = Page.Call
        if (!model.simulated) audio.startSounds(model.glasses.info, requested, model.options)
        step(CallPhase.Starting)
        model.remote.beginCall()
        val demo = model.simulation
        val (journal, checks) = if (demo == null) model.storage.journal to previous
        else offlineChecks ?: run {
            val local = object : CallJournal {
                private var rows = emptyList<PendingCall>()
                override fun read() = rows
                override fun write(calls: List<PendingCall>) { rows = calls }
            }
            (local to PreviousCalls(demo.signal, local)).also { offlineChecks = it }
        }
        val handshake = Handshake(dot, demo?.signal ?: model.browser, journal, ::step, { serverStatus = it })
        job = model.scope.launch {
            try {
                if (phase == CallPhase.Ending) throw CancellationException()
                if (demo == null) {
                    val active = withTimeoutOrNull(4500L) {
                        while (!model.serviceActive && model.serviceRequested) delay(50L)
                        model.serviceActive
                    }
                    if (active != true) throw Failure("Couldn’t set up call audio.")
                }
                step(CallPhase.Session)
                val peer = handshake.prepare(model.scope, audio = {
                    if (demo == null) {
                        releasing?.let { old ->
                            if (withTimeoutOrNull(3500L) { old.join(); true } != true)
                                throw Failure("Couldn’t set up call audio.")
                        }
                        releasing = null
                        audio.begin(model.glasses.info, requested, model.storage.knownPair)
                    }
                    metrics.current = metrics.current?.copy(audioReady = nowMs() - started)
                }, preflight = {
                    if (demo == null) {
                        checkCallChannel(model.browser::checkChannel) {
                            if (!model.visible) {
                                metrics.current = metrics.current?.copy(stalled = true)
                                step(CallPhase.Resume)
                            }
                        }
                        metrics.current = metrics.current?.copy(sessionReady = nowMs() - started)
                    }
                    currentCoroutineContext().ensureActive()
                    val cleanupStarted = nowMs()
                    try {
                        handshake.cleanup(checks)
                    } finally {
                        if (phase == CallPhase.Cleanup) {
                            metrics.current = metrics.current?.copy(cleanupTime = nowMs() - cleanupStarted)
                        }
                    }
                }, verifyRoute = {
                    if (demo == null) {
                        audio.refresh()
                        if (!audio.permitted) throw Failure("Check microphone access.")
                        if (requested != null && (route != requested || !model.glasses.registered ||
                                !model.glasses.hasBluetooth)) throw Failure("Audio didn’t switch to the glasses.")
                    }
                }) {
                    releasing?.join()
                    (demo?.media() ?: VoicePeer(model.app, model.vision::feed, {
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
                    })).also { media = it }
                }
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
                if (demo == null) audio.connected()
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
                            if (demo == null) audio.reconnecting()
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
                        if (demo == null) audio.connected()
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
                metrics.current = metrics.current?.copy(failedAt = phase)
                model.notice = tr((error as? Failure)?.reason ?: "Something went wrong. Try again.")
                if (!model.visible && since == null) backgroundFailure = model.notice
            } catch (_: LinkageError) {
                metrics.current = metrics.current?.copy(failedAt = phase)
                model.notice = tr("Couldn’t prepare voice connection.")
            } finally {
                withContext(NonCancellable) {
                    step(CallPhase.Ending)
                    closeLocal()
                    // Server confirmation belongs to this attempt. Releasing the
                    // remote, navigation and the microphone must not wait for it.
                    val background = handshake.finishLater(model.scope, checks)
                    val entry = metrics.endCall(background == null, background != null)
                    metrics.mode(null)
                    model.sheet = null
                    model.dialog = null
                    since = null
                    required = null
                    step(CallPhase.Idle)
                    model.page = if (model.browser.needsLogin) Page.Home else Page.Options
                    val notices = listOfNotNull(
                        model.notice?.takeIf { it.isNotBlank() },
                        if (model.vision.receiptUncertain) tr("Receipt unknown. Check the Dot chat before sending again.") else null
                    )
                    model.notice = notices.distinct().joinToString("\n").ifBlank { null }
                    if (background != null) model.scope.launch confirm@{
                        val result = background.await()
                        val confirmed = result.getOrNull()?.isEmpty() == true
                        metrics.confirmed(entry, confirmed)
                        model.refreshNotification()
                        if (epoch != token || busy || !dot.same(model.dot)) return@confirm
                        if (!confirmed) {
                            model.notice = listOfNotNull(model.notice,
                                tr("Hangup unconfirmed. Will retry cleanup before calling.")).distinct().joinToString("\n")
                        }
                        if (model.browser.needsLogin) model.remote.reconcile()
                    }
                    if (model.browser.needsLogin) {
                        model.remote.deactivate(false)
                    } else {
                        model.remote.afterCall(source)
                    }
                    if (!model.options.remote || !model.glasses.registered || model.simulated) model.stopService()
                    else model.refreshNotification()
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
        checkPrevious()
        if (phase == CallPhase.Resume) step(CallPhase.Session)
        if (backgroundFailure != null) {
            backgroundFailure = null
            model.refreshNotification()
        }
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
        if (localClosed) return
        localClosed = true
        val peer = media
        media = null
        sendingAudio = false
        mic = 0f
        voice = 0f
        if (peer is VoicePeer) releasing = peer.finish(model.scope)
        else {
            runCatching { peer?.mute(true) }
            runCatching { peer?.close() }
        }
        runCatching { model.vision.end() }
        if (!model.simulated) audio.end()
    }

    fun end(reason: String? = null) {
        if (!busy || phase == CallPhase.Ending) return
        if (reason != null) model.notice = tr(reason)
        step(CallPhase.Ending)
        closeLocal()
        job?.cancel()
    }
}
