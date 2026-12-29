package uk.plexpoint.dotcha

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** One immutable destination and operation ID per request. Upload and message each run at
 * most once. A failed receipt is never treated as permission to send again. */
class PhotoDelivery(
    private val transport: Photos, private val destination: Dot,
    val id: String = UUID.randomUUID().toString()
) {
    var submitted = false
        private set
    private var started = false
    private var cancelled = false
    suspend fun deliver(
        jpeg: ByteArray, question: String, expires: Long?,
        allowed: () -> Boolean, uploaded: (Uploaded) -> Unit
    ): Receipt {
        check(!started)
        started = true
        val text = question.trim()
        if (text.isEmpty() || text.length > 2000) throw Failure("Enter a question to send with the photo.")
        if (jpeg.size !in 3..4500000 || jpeg[0] != (-1).toByte() || jpeg[1] != 0xd8.toByte() || jpeg[2] != (-1).toByte())
            throw Failure("Couldn’t convert the photo to JPEG.")
        fun validate() {
            if (!allowed() || cancelled) throw Failure("Glasses changed. Sending stopped.")
            if (expires != null && System.currentTimeMillis() >= expires) throw Failure("Transfer timed out. Unlock and retry.")
        }
        currentCoroutineContext().ensureActive()
        validate()
        val file = transport.upload(destination, id, jpeg, expires)
        currentCoroutineContext().ensureActive()
        validate()
        if (!validId(file.room) || !validId(file.file)) throw webFailure("format", 0)
        uploaded(file)
        currentCoroutineContext().ensureActive()
        validate()
        submitted = true
        val receipt = try {
            transport.send(destination, id, file, text, expires)
        } catch (c: CancellationException) { throw c }
        catch (e: Failure) { throw e }
        catch (_: Exception) { throw Uncertain() }
        if (receipt.room != file.room || !validId(receipt.id)) throw Uncertain()
        return receipt
    }
    fun cancel() {
        if (cancelled) return
        cancelled = true
        transport.cancelPhoto(id)
    }
}

class VisualQuestions(private val model: Dotcha) {
    private val camera get() = model.camera
    private val metrics get() = model.metrics
    private val call get() = model.call
    private val speech = LocalSpeech(model.app, model.scope)
    private var gate = CommandGate(Commands(Language.tag))
    private var dot: Dot? = null
    private var transport: Photos? = null
    private var job: Job? = null
    private var warmup: Job? = null
    private var rearm: Job? = null
    private var timer: Job? = null
    private var delivery: PhotoDelivery? = null
    private var epoch = 0L
    private var binding: Binding? = null
    private var captureId: String? = null
    private var started = 0L
    private var size = UploadSize.Standard
    private var voiceImmediate = false
    private var byVoice = false
    private var recovering = false
    private var oneShotUntil = 0L
    private var metricActive = false
    private var unconfirmedPost = false
    val receiptUncertain get() = unconfirmedPost || (phase == PhotoPhase.Post && delivery?.submitted == true)
    var handsFree by mutableStateOf(false)
        private set
    var listening by mutableStateOf(false)
        private set
    var phase by mutableStateOf(PhotoPhase.Idle)
        private set
    var detail by mutableStateOf("")
        private set
    var photo by mutableStateOf<Shot?>(null)
        private set
    var question by mutableStateOf("")
    var receipt by mutableStateOf<Receipt?>(null)
        private set
    var reply by mutableStateOf<Reply?>(null)
        private set
    var acceptedAt by mutableStateOf<Long?>(null)
        private set
    var count by mutableIntStateOf(0)
        private set
    var lastVerified by mutableStateOf<Boolean?>(null)
        private set
    var arming by mutableStateOf(false)
        private set
    private val sim get() = model.simulated
    val ready get() = phase == PhotoPhase.Idle || phase == PhotoPhase.Error || phase == PhotoPhase.Received
    val canCapture get() = call.live && model.registered && !model.browser.needsLogin && ready && !arming
    val canSend get() = phase == PhotoPhase.Review && photo != null && question.trim().length in 1..2000 &&
        call.live && !model.browser.needsLogin && model.visible
    val pendingQuestion get() = handsFree && phase == PhotoPhase.Confirm
    private fun valid() = dot?.same(model.dot) == true && call.live && !model.browser.needsLogin &&
        (!handsFree || (binding != null && binding == call.route && call.canListen)) &&
        (captureId == null || sim || (model.glasses.info.id == captureId && model.glasses.info.available))

    fun resetReceiptWarning() { unconfirmedPost = false }

    fun feed(pcm: ByteArray, rate: Int) = speech.feed(pcm, rate)

    fun begin(selected: Dot, service: Photos) {
        end()
        dot = selected
        unconfirmedPost = false
        transport = service
        gate = CommandGate(Commands(Language.tag))
        count = 0
        lastVerified = null
        metrics.commands.clear()
    }

    fun end() {
        handsFree = false
        recovering = false
        binding = null
        dot = null
        transport = null
        cancelRequest()
        closePreview()
        camera.releaseAll()
        model.audio.silence()
    }

    fun background() {
        if (!handsFree && phase in listOf(PhotoPhase.Listening, PhotoPhase.Confirm, PhotoPhase.Capture, PhotoPhase.Review)) {
            cancelRequest("You left the app. The photo and question weren’t sent.")
        }
    }

    fun validate() {
        if (recovering || dot == null) return
        if (handsFree && model.glasses.allowed == false) {
            model.remote.forgetGrant()
            stopHandsFree("Allow glasses camera access in Meta AI.")
        } else if (handsFree && !valid()) stopHandsFree("Glasses changed. Hands-free is off.", false)
        else if (captureId != null && !valid() && phase !in listOf(PhotoPhase.Received, PhotoPhase.Waiting))
            cancelRequest("Glasses changed. Sending stopped.")
    }

    fun interrupt() {
        recovering = handsFree
        cancelRequest("Connection interrupted. Try again.")
        closePreview()
        camera.releaseAll()
    }

    fun recovered() {
        if (!recovering) return
        recovering = false
        if (handsFree && valid()) arm(true) else stopHandsFree("Check the glasses connection after recovery.", false)
    }

    fun muted() {
        if (handsFree || arming) stopHandsFree("Muting turned off hands-free.")
        else if (byVoice && phase !in listOf(PhotoPhase.Received, PhotoPhase.Waiting)) cancelRequest("Muting canceled the voice request.")
    }

    fun closePreview() {
        warmup?.cancel()
        warmup = null
        if (phase != PhotoPhase.Capture && (camera.prepared || camera.until != null || camera.phase != CameraPhase.Idle))
            camera.releasePreview()
    }

    fun syncButton() {
        if (handsFree && model.options.button && listening && valid() && !sim) {
            camera.enableButton(binding?.device ?: return)
        } else if (!handsFree || !model.options.button) camera.disableButton()
    }

    fun shutter(): Boolean {
        if (!handsFree || !model.options.button || !listening || !valid() || !ready || sim ||
            camera.shutter != Shutter.Ready) return false
        metrics.note("Glasses button · One photo requested")
        capture(defaultQuestion(), true)
        return true
    }

    private fun defaultQuestion() = tr("Briefly describe what you see in this photo in English.")

    private fun cue(cue: Cue) { if (!sim) model.audio.cue(cue, model.options) }

    fun enableHandsFree(automatic: Boolean = false) {
        if (!call.canListen || !ready || handsFree || arming || model.browser.needsLogin) return
        val pair = call.route ?: return
        cancelRequest()
        arming = true
        val token = epoch
        job = model.scope.launch {
            try {
                val permission = if (automatic) model.glasses.allowed == true else model.cameraAccess()
                if (token != epoch || !call.canListen || call.route != pair) return@launch
                if (!permission) throw Failure("Allow glasses camera access on the camera screen before calling.")
                binding = pair
                handsFree = true
                metrics.mode("Hands-free call")
                if (automatic) metrics.current = metrics.current?.copy(automatic = true)
                arm(true, initial = true)
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) { failed(tr((e as? Failure)?.reason ?: "Check the glasses connection.")) }
            finally { if (epoch == token) arming = false }
        }
    }

    fun stopHandsFree(message: String = "Hands-free turned off.", revoke: Boolean = true) {
        if (!handsFree && !arming) return
        if (revoke && call.source == Trigger.Remote) model.remote.forgetGrant()
        handsFree = false
        recovering = false
        binding = null
        cancelRequest(message)
        closePreview()
        camera.releaseAll()
        if (call.busy) metrics.mode("Voice call")
        cue(Cue.Stop)
        model.refreshNotification()
    }

    private fun stopListener() {
        rearm?.cancel()
        rearm = null
        listening = false
        speech.stop()
    }

    private fun arm(announce: Boolean = false, initial: Boolean = false) {
        if (!handsFree || !valid() || recovering || phase !in listOf(PhotoPhase.Idle, PhotoPhase.Confirm)) return
        val token = epoch
        speech.start(onReady = {
            if (token != epoch || !handsFree || !valid()) return@start
            listening = true
            if (announce) {
                metrics.note("Hands-free listening started")
                cue(Cue.Ready)
            }
            if (phase == PhotoPhase.Confirm) cue(Cue.Confirm)
            if (initial && model.options.prepare && model.options.quick && model.options.keep) prepare()
            syncButton()
            model.refreshNotification()
        }, onPhrase = { text ->
            if (token == epoch && handsFree && valid()) {
                listening = false
                handle(text)
            }
        }, onFailure = { error ->
            if (token == epoch) {
                metrics.note("Speech recognition stopped")
                stopHandsFree(error, false)
            }
        })
    }

    private fun prepare() {
        val pair = binding ?: return
        if (warmup?.isActive == true) return
        warmup = model.scope.launch {
            try {
                camera.open(CaptureMode.Preview, false, pair.device, prewarm = true)
                if (!handsFree || !valid() || model.options.prepare.not()) camera.releasePreview()
                model.refreshNotification()
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) {
                camera.releasePreview()
                detail = tr("Preparation timed out. Check your glasses and try again.")
            }
        }
    }

    private fun restart(delayMs: Long = 120) {
        if (!handsFree || recovering) return
        val token = epoch
        rearm?.cancel()
        rearm = model.scope.launch {
            delay(delayMs)
            if (token == epoch) arm()
        }
    }

    private fun handle(text: String) {
        val decision = gate.accept(text, nowMs(), dot?.name, handsFree)
        when (decision) {
            is Decision.Stop -> if (handsFree) stopHandsFree() else cancelRequest()
            is Decision.Capture -> {
                metrics.note("Command recognized · Photo requested")
                val prompt = if (Commands(Language.tag).isShortcut(decision.prompt)) defaultQuestion() else decision.prompt
                capture(prompt, handsFree || voiceImmediate)
            }
            is Decision.Ask -> {
                metrics.note("Awaiting confirmation")
                phase = PhotoPhase.Confirm
                timer?.cancel()
                if (handsFree) restart(0) else question = text
                val token = epoch
                timer = model.scope.launch {
                    delay(10000)
                    if (token == epoch && phase == PhotoPhase.Confirm) cancel("Confirmation timed out. No photo taken.")
                }
            }
            is Decision.Canceled -> cancel("Capture canceled. No photo sent.")
            is Decision.Nothing -> {
                metrics.note(if (text.isBlank()) "No final phrase · Listening again" else "Speech recognized · No camera command")
                if (handsFree) restart() else cancelRequest("No clear command. No photo taken.")
            }
        }
    }

    fun voiceOnce(immediate: Boolean) {
        if (handsFree || !call.live || call.muted || !canCapture || sim) return
        cancelRequest()
        byVoice = true
        phase = PhotoPhase.Listening
        voiceImmediate = immediate
        val token = epoch
        speech.start(onReady = {
            if (token == epoch) {
                listening = true
                oneShotUntil = nowMs() + 7000L
                timer = model.scope.launch {
                    delay(7000L)
                    if (token == epoch && phase == PhotoPhase.Listening) cancelRequest("Voice request timed out.")
                }
            }
        }, onPhrase = { text ->
            if (token == epoch && phase == PhotoPhase.Listening && model.visible && !call.muted) {
                listening = false
                if (nowMs() >= oneShotUntil) cancelRequest("Voice request timed out.") else handle(text)
            }
        }, onFailure = { if (token == epoch) cancelRequest(it) })
    }

    fun confirmOnce() {
        if (!handsFree && phase == PhotoPhase.Confirm && nowMs() < (gate.deadline ?: 0L) && !call.muted)
            capture(question, false)
    }

    /** Granting access is its own gesture. Returning from Meta AI never trips the shutter. */
    fun requestAccess() {
        if (!canCapture || !model.visible || handsFree || sim) return
        cancelRequest()
        val token = epoch
        arming = true
        job = model.scope.launch {
            try {
                val granted = model.cameraAccess()
                if (!granted && token == epoch) detail = tr("Allow glasses camera access in Meta AI.")
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) {
                if (token == epoch) detail = tr((e as? Failure)?.reason ?: "Check the glasses connection.")
            } finally {
                if (token == epoch) arming = false
            }
        }
    }

    fun manual() {
        if (canCapture && model.visible && !handsFree) capture(if (sim) tr("What colors are in this photo?") else defaultQuestion(), false)
    }

    private fun capture(prompt: String, immediate: Boolean) {
        if (!call.live || transport == null || (!handsFree && !model.visible) || !valid()) return
        if (!sim && !model.glasses.info.available) { detail = tr("Put on the glasses and check Bluetooth and Wi-Fi."); return }
        stopListener()
        gate.reset()
        timer?.cancel()
        timer = null
        job?.cancel()
        val token = ++epoch
        val auto = handsFree
        started = nowMs()
        val mode = if (auto && model.options.quick) CaptureMode.Preview else CaptureMode.Full
        size = if (auto) model.options.size else UploadSize.Standard
        val device = binding?.device ?: model.glasses.info.id
        captureId = device
        metricActive = auto
        if (auto) {
            metrics.photo(PhotoMetric(started, mode = mode, size = size, background = !model.visible, reused = camera.held))
            cue(Cue.Capture)
            timer = model.scope.launch {
                delay(30000)
                if (epoch == token && metricActive) cancel("Transfer timed out. Unlock and retry.")
            }
        }
        detail = ""
        phase = PhotoPhase.Capture
        question = prompt
        photo = null
        receipt = null
        reply = null
        acceptedAt = null
        job = model.scope.launch {
            try {
                val simulated = model.simulation
                val shot = if (simulated != null) simulated.shot() else {
                    if (!auto && model.glasses.allowed != true) throw Failure("Allow glasses camera access on the camera screen before calling.")
                    warmup?.join()
                    if (token != epoch || !valid()) throw Failure("Glasses changed. Sending stopped.")
                    camera.open(mode, false, device)
                    if (token != epoch || !valid()) throw Failure("Glasses changed. Sending stopped.")
                    if (auto) metrics.updatePhoto {
                        it.copy(shutter = nowMs() - started, first = camera.firstFrameAt?.let { at -> (at - started).coerceAtLeast(0) })
                    }
                    val result = camera.capture(device)
                    if (auto && mode == CaptureMode.Preview && model.options.keep && model.options.quick) camera.hold(false)
                    else camera.releasePreview()
                    result
                }
                if (token != epoch || !valid()) throw Failure("Glasses changed. Sending stopped.")
                if (auto) {
                    metrics.note("Photo received from glasses")
                    metrics.updatePhoto { it.copy(arrival = nowMs() - started, held = camera.held) }
                }
                if (shot.simulated && !sim) throw Failure("Test photos aren’t sent automatically.")
                if (immediate && !shot.simulated) {
                    deliver(shot, prompt, token, auto)
                } else {
                    photo = shot
                    phase = PhotoPhase.Review
                }
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) { if (token == epoch) failure(e) }
        }
    }

    fun send() {
        if (!canSend) return
        val shot = photo ?: return
        val prompt = question.trim()
        val token = epoch
        photo = null
        question = ""
        phase = PhotoPhase.Prepare
        job = model.scope.launch {
            try { deliver(shot, prompt, token, false) }
            catch (c: CancellationException) { throw c }
            catch (e: Exception) { if (token == epoch) failure(e) }
        }
    }

    private suspend fun deliver(shot: Shot, prompt: String, token: Long, auto: Boolean) {
        val destination = dot ?: throw Failure("Load your Dot")
        val service = transport ?: throw Failure("Reopen ChatGPT.")
        val operation = PhotoDelivery(service, destination)
        delivery = operation
        phase = PhotoPhase.Prepare
        question = ""
        val jpeg = Imaging.jpeg(shot, size)
        if (token != epoch || !valid()) throw Failure("Glasses changed. Sending stopped.")
        if (auto) metrics.updatePhoto { it.copy(prepared = nowMs() - started, bytes = jpeg.size) }
        if (!sim && !camera.held) camera.awaitClose()
        if (token != epoch || !valid()) throw Failure("Glasses changed. Sending stopped.")
        val expiry = if (auto) System.currentTimeMillis() + (30000 - (nowMs() - started)) else null
        if (auto) metrics.updatePhoto { it.copy(uploadStart = nowMs() - started) }
        phase = PhotoPhase.Upload
        val accepted = operation.deliver(jpeg, prompt, expiry, { token == epoch && valid() }) {
            if (auto) metrics.updatePhoto { row -> row.copy(uploaded = nowMs() - started, upload = it.timing) }
            phase = PhotoPhase.Post
        }
        if (token != epoch) return
        val elapsed = nowMs() - started
        acceptedAt = elapsed
        lastVerified = accepted.verified
        captureId = null
        if (auto) {
            metrics.updatePhoto { it.copy(accepted = elapsed, post = accepted.timing,
                status = if (accepted.verified) "Attachment verified" else "Accepted") }
            metricActive = false
            count++
            timer?.cancel()
            delivery = null
            metrics.note("Dot message accepted")
            cue(Cue.Sent)
            phase = PhotoPhase.Idle
            restart(900)
            return
        }
        receipt = accepted
        phase = PhotoPhase.Waiting
        for (index in 0 until 10) {
            delay(if (index == 0) 1000L else 3000L)
            if (epoch != token || !model.call.live) return
            val answer = try { service.reply(destination, operation.id, accepted) }
            catch (c: CancellationException) { throw c }
            catch (_: Exception) { break }
            if (answer != null) {
                reply = answer
                break
            }
        }
        if (epoch == token) {
            detail = if (reply == null) tr("No new text found. Listen for the voice reply.") else ""
            phase = PhotoPhase.Received
            delivery = null
        }
    }

    fun finishWaiting() {
        if (phase != PhotoPhase.Waiting) return
        epoch++
        delivery?.cancel()
        delivery = null
        job?.cancel()
        phase = PhotoPhase.Received
        detail = tr("No new text found. Listen for the voice reply.")
    }

    fun cancel(message: String = "") {
        cancelRequest(message)
        if (handsFree) restart()
    }

    private fun cancelRequest(message: String = "") {
        epoch++
        val unknown = phase == PhotoPhase.Post && delivery?.submitted == true
        if (unknown) unconfirmedPost = true
        if (metricActive) {
            metrics.updatePhoto { it.copy(status = if (unknown) "Receipt unknown" else "Stopped") }
            metricActive = false
        }
        gate.reset()
        stopListener()
        timer?.cancel()
        timer = null
        delivery?.cancel()
        delivery = null
        job?.cancel()
        job = null
        arming = false
        if (phase == PhotoPhase.Capture) {
            warmup?.cancel()
            camera.releasePreview()
        }
        byVoice = false
        captureId = null
        question = ""
        photo = null
        receipt = null
        reply = null
        acceptedAt = null
        phase = PhotoPhase.Idle
        detail = if (unknown) tr("Receipt unknown. Check the Dot chat before sending again.") else tr(message)
    }

    fun failed(message: String) {
        if (!call.busy) return
        if (metricActive) {
            val unknown = phase == PhotoPhase.Post && delivery?.submitted == true
            metrics.updatePhoto { it.copy(status = if (unknown) "Receipt unknown" else "Failed") }
            metricActive = false
        }
        cancelRequest(message)
        if (handsFree && valid()) {
            cue(Cue.Stop)
            restart(900)
        } else if (handsFree) stopHandsFree(message, false)
        else phase = PhotoPhase.Error
    }

    private fun failure(e: Exception) {
        val failure = e as? Failure
        if (failure != null && failure !is Uncertain && failure.kind != "network" && phase == PhotoPhase.Post) {
            delivery?.cancel()
            delivery = null
        }
        failed(tr(failure?.reason ?: "Photo and question not sent."))
    }
}
