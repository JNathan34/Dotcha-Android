package uk.plexpoint.dotcha

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import com.meta.wearable.dat.camera.photo.types.PhotoResolution
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

/** Only the debug source set and tests supply an implementation. */
interface Simulation {
    fun dots(): List<Dot>
    fun shot(): Shot
    fun media(): VoiceMedia
    val signal: Signaling
    val photos: Photos
}

class Dotcha(val app: DotchaApp) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val storage = Storage(app)
    internal val pictures = DotPictures(app, scope)
    private var pictureOrigin: Sheet? = null
    var options by mutableStateOf(storage.readOptions())
        private set
    var page by mutableStateOf(Page.Home)
    private var activeSheet by mutableStateOf<Sheet?>(null)
    var sheet: Sheet?
        get() = activeSheet
        set(value) {
            if ((activeSheet == Sheet.Picture) != (value == Sheet.Picture)) pictures.resetEditor()
            activeSheet = value
        }
    var dialog by mutableStateOf<Dialog?>(null)
    var notice by mutableStateOf<String?>(null)
    var problem by mutableStateOf<String?>(null)
    var visible by mutableStateOf(false)
        private set
    var dot by mutableStateOf<Dot?>(null)
        private set
    var dots by mutableStateOf<List<Dot>>(emptyList())
        private set
    var restoring by mutableStateOf(false)
        private set
    var loading by mutableStateOf(false)
        private set
    var time by mutableLongStateOf(nowMs())
        private set
    private var shortcut: String? = null
    private var shortcutEnd = 0L
    private var activity: MainActivity? = null
    private var started = false
    private var accountJob: Job? = null
    private var accountEpoch = 0
    private var resumeJob: Job? = null
    private var permissionJob: Job? = null
    private var ticker: Job? = null
    private var standbyJob: Job? = null
    private var requestedRegistration = false
    private var hadRegistration = false
    var service: CallService? = null
    var serviceRequested = false
        private set
    val serviceActive get() = service != null && serviceRequested
    private var suppressService = false

    val browser: DotBrowser = DotBrowser(app) { pageLost() }
    val metrics = Metrics(app)
    val audio: AudioRoutes = AudioRoutes(app, scope) { scope.launch { call.end("Call ended because another app is using audio.") } }
    val glasses: MetaGlasses = MetaGlasses(app, scope, { glassesChanged() }, ::report, ::registrationFailed)
    var registrationIssue by mutableStateOf<String?>(null)
        private set
    internal val clips = ClipRecorder(app, scope) { uri ->
        notice = tr(if (uri != null) "Video saved to Gallery." else "Couldn’t save video. Check storage and try again.")
        if (uri != null) galleryRevision++
        remote.reconcile()
    }
    val camera: MetaCamera = MetaCamera(app, scope, glasses, { vision.shutter() }, { cameraFailed(it) },
        clips::offer, clips::stop)
    val reminders = StandbyNotice(app, storage)
    val remote: Remote = Remote(this)
    val vision: VisualQuestions = VisualQuestions(this)
    val call: DotCall = DotCall(this)

    var simulation by mutableStateOf<Simulation?>(null)
        private set
    val simulated get() = simulation != null
    val registered get() = simulated || glasses.registered
    val cameraReady get() = simulated && mockReady || camera.phase == CameraPhase.Ready
    val cameraMode get() = options.mode
    val standalone get() = page == Page.Camera || page == Page.SavedPhoto && reviewOrigin == Page.Camera
    var galleryRevision by mutableIntStateOf(0)
        private set
    var galleryItem by mutableStateOf<GalleryItem?>(null)
        private set
    var takingPhoto by mutableStateOf(false)
        private set
    var shutterPreview by mutableStateOf<Bitmap?>(null)
        private set
    var rotating by mutableStateOf(false)
        private set
    var videoPermissionPending by mutableStateOf(false)
        private set
    private var videoPermission: Job? = null
    private var cameraEpoch = 0L
    var mockReady by mutableStateOf(false)
        private set
    var mockFrame by mutableStateOf<Shot?>(null)
        private set
    var latest by mutableStateOf<Shot?>(null)
        private set
    var saving by mutableStateOf(false)
        private set
    var saved by mutableStateOf(false)
        private set
    var cameraPending by mutableStateOf(false)
        private set
    private var cameraJob: Job? = null
    private var reviewOrigin = Page.Home
    val glassesText get() = if (simulated) tr("Simulated glasses") else glasses.status()

    fun attach(view: MainActivity) {
        activity = view
        browser.bind(view)
    }

    fun detach(view: MainActivity) {
        if (activity === view) {
            activity = null
            browser.bind(null)
        }
    }

    fun foreground(view: MainActivity) {
        attach(view)
        visible = true
        reminders.dismiss()
        suppressService = false
        if (!simulated) glasses.start()
        glasses.refreshPermission()
        metrics.refresh()
        call.foreground()
        startTicker()
        if (!started) {
            started = true
            app.shortcuts()
            if (storage.selection != null && dot == null && !simulated && !restoring) restore()
        }
    }

    fun resumed() {
        if (!visible) return
        resumeJob?.cancel()
        resumeJob = scope.launch {
            delay(200)
            if (!visible) return@launch
            if (!simulated && glasses.hasBluetooth) glasses.start()
            if (!audio.permitted && remote.grant != null) remote.forgetGrant()
            if (!restoring) runShortcut()
            registrationCompleted()
            remote.reconcile()
        }
    }

    fun background() {
        audio.stopPreview()
        visible = false
        resumeJob?.cancel()
        vision.background()
        call.background()
        if (standalone) stopCamera()
        if (!call.busy && !serviceRequested) ticker?.cancel()
    }

    fun taskRemoved() {
        // Swiping the activity away is distinct from Stop in Android's Active apps.
        // The application owns the WebView, call and media session. Keep the service
        // that was started while visible, including while waiting for Bluetooth.
        // Never replay a launcher shortcut when the next activity attaches.
        shortcut = null
        shortcutEnd = 0L
        if (!visible) {
            sheet = null
            dialog = null
        }
    }

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (isActive) {
                time = nowMs()
                if (!call.busy) remote.reconcile()
                if (!visible && !call.busy && !serviceRequested) break
                delay(if (visible) 500L else if (remote.armed) 3000L else 1800L)
            }
        }
    }

    fun startService() {
        if (simulated || serviceRequested || !visible || !audio.permitted || suppressService) return
        serviceRequested = true
        try { app.startForegroundService(Intent(app, CallService::class.java)) }
        catch (_: Exception) { serviceError() }
    }

    internal val continuousStandby get() = !simulated && options.remote && options.autoConnect &&
        options.continuous && options.minutes == 0 && audio.permitted && glasses.canKeepStandby &&
        !browser.needsLogin && storage.selection != null

    /** Only a null intent delivered by Android to the existing sticky service
     * can take this path. Never issue a background startForegroundService call. */
    internal fun resumeStandbyService(promote: () -> Unit): Boolean {
        if (started || visible || serviceRequested || service == null || call.busy || restoring ||
            !continuousStandby || storage.knownPair == null) return false
        serviceRequested = true
        try {
            // Promote before touching WebView or the wearable SDK. Revalidate
            // the account and the same pair. Never restore a call or a gesture.
            promote()
            restore()
            if (serviceRequested) {
                glasses.start()
                startTicker()
            }
        } catch (_: Exception) {
            serviceError()
        }
        return serviceRequested
    }

    fun stopService() {
        if (!serviceRequested) return
        serviceRequested = false
        app.stopService(Intent(app, CallService::class.java))
    }

    fun serviceError() {
        if (!serviceRequested) return
        suppressService = true
        serviceRequested = false
        if (call.busy) call.end("Couldn’t set up call audio.")
        else {
            if (!visible && options.remote && storage.knownPair != null) reminders.show()
            notice = tr("Open Dotcha to restart glasses standby.")
        }
    }

    fun refreshNotification() {
        runCatching { service?.refresh() }.onFailure { serviceError() }
    }

    fun edit(changes: Options) {
        val previous = options
        options = changes.normalized()
        if (!simulated) storage.writeOptions(options)
        if (!options.keep && previous.keep || !options.prepare && camera.prepared) vision.closePreview()
        if (previous.button != options.button) vision.syncButton()
        if (previous.minutes != options.minutes && options.remote) remote.startTimer()
    }

    fun report(message: String) { problem = message }

    fun useSimulation(value: Simulation?) {
        if (!BuildConfig.DEBUG || call.busy || standalone || dot != null || loading || restoring) return
        remote.deactivate(false)
        camera.releaseAll()
        call.forgetChecks()
        latest = null
        browser.close()
        simulation = value
        options = if (value == null) storage.readOptions() else Options()
        notice = null
        problem = null
        sheet = null
        page = Page.Home
    }

    fun queueShortcut(action: String) {
        if (call.busy || standalone || simulated) return
        shortcut = action
        shortcutEnd = nowMs() + 30000
        if (visible && !restoring) resumed()
    }

    private fun runShortcut() {
        val action = shortcut ?: return
        if (!visible || restoring) return
        shortcut = null
        if (nowMs() >= shortcutEnd || call.busy || standalone || loading || page == Page.Login) return
        if (dot == null) {
            if (action == "recover") remote.event("Shortcut", "Check your Dot connection.")
            notice = tr("Sign in to ChatGPT and load your Dot first.")
            return
        }
        if (action == "call") dial(Trigger.Shortcut) else remote.shortcut()
    }

    fun openLogin() {
        if (call.busy || loading || standalone || restoring) return
        call.forgetChecks()
        notice = null
        sheet = null
        dialog = null
        remote.deactivate(false)
        dot = null
        dots = emptyList()
        page = Page.Login
        if (!simulated) {
            storage.signInOpened = true
            browser.open()
        }
    }

    fun loadDots() {
        if (loading || call.busy || restoring || !visible) return
        val epoch = ++accountEpoch
        accountJob?.cancel()
        accountJob = scope.launch {
            loading = true
            browser.issue = null
            try {
                val found = simulation?.dots() ?: browser.list()
                if (epoch != accountEpoch) return@launch
                dots = found
                if (found.size == 1) select(found.first()) else page = Page.Choose
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) { browser.issue = tr((e as? Failure)?.reason ?: "Couldn’t load your Dot.") }
            finally { if (epoch == accountEpoch) loading = false }
        }
    }

    fun select(selected: Dot, restoringSaved: Boolean = false) {
        if (!selected.valid() || call.busy || !dots.contains(selected)) return
        if (!simulated && !selected.same(storage.selection)) {
            remote.forgetGrant()
            storage.knownPair = null
            storage.standbyUntil = 0
        }
        browser.locked = true
        browser.needsLogin = false
        browser.issue = null
        dot = selected
        if (!simulated) storage.selection = selected
        call.checkPrevious()
        notice = null
        page = Page.Home
        if (!restoringSaved && options.remote) {
            remote.startTimer()
            if (!simulated) ensureRemotePermissions()
        }
        remote.reconcile()
    }

    private fun restore() {
        val saved = storage.selection ?: return
        val epoch = ++accountEpoch
        accountJob = scope.launch {
            restoring = true
            // Reserve standby while we are still visible. The signed-in page
            // may take longer to restore than the user keeps the Activity open.
            remote.reconcile()
            storage.signInOpened = true
            browser.open(LoginPolicy.Entry.Restore)
            try {
                if (!browser.waitForPage()) throw Failure("Sign in to ChatGPT and load your Dot.")
                val list = browser.list()
                if (epoch != accountEpoch) return@launch
                val matched = list.firstOrNull { saved.same(it) } ?: throw Failure("Previous Dot not found. Check your account.")
                dots = list
                select(matched, true)
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) {
                browser.needsLogin = true
                notice = browser.issue ?: tr((e as? Failure)?.reason ?: "Couldn’t load your Dot.")
                if (!visible && options.remote && storage.knownPair != null) reminders.show()
            } finally {
                if (epoch == accountEpoch) {
                    restoring = false
                    remote.reconcile()
                    runShortcut()
                }
            }
        }
    }

    fun cancelLogin() {
        accountEpoch++
        accountJob?.cancel()
        loading = false
        restoring = false
        shortcut = null
        if (dot == null) browser.close() else browser.locked = true
        page = Page.Home
        remote.reconcile()
    }

    fun chooseOther() {
        if (call.busy) return
        if (dots.size > 1) {
            page = Page.Choose
            remote.deactivate(false)
        } else openLogin()
    }

    fun disconnect() {
        if (call.busy) return
        call.forgetChecks()
        dialog = null
        sheet = null
        accountEpoch++
        accountJob?.cancel()
        permissionJob?.cancel()
        standbyJob?.cancel()
        remote.deactivate(false)
        remote.forgetGrant()
        dot = null
        dots = emptyList()
        notice = null
        problem = null
        page = Page.Home
        if (simulated) return
        scope.launch {
            loading = true
            try {
                try { storage.forget() } catch (_: Exception) { problem = tr("Couldn’t delete pending call IDs on this device.") }
                try {
                    browser.forget()
                    storage.signInOpened = false
                } catch (c: CancellationException) { throw c }
                catch (_: Exception) {
                    storage.signInOpened = true
                    problem = tr("Couldn’t confirm sign-out. Reopen Dotcha and try Disconnect again.")
                }
            } finally { loading = false }
        }
    }

    private fun pageLost() {
        call.forgetChecks()
        if (!visible && options.remote && storage.knownPair != null && !simulated) reminders.show()
        if (call.busy) call.end("Reopen ChatGPT.")
        remote.deactivate(false)
        notice = tr("Reopen ChatGPT.")
        if (!visible || call.busy || dot == null || page == Page.Login || storage.selection == null) return
        dot = null
        page = Page.Home
        restore()
    }

    fun ensureRemotePermissions() {
        if (simulated || dot == null || !options.remote || standbyJob?.isActive == true) return
        val view = activity ?: return
        val requestedDot = dot ?: return
        standbyJob = scope.launch {
            delay(350L)
            if (!visible || !options.remote || call.busy || !requestedDot.same(dot) || permissionJob?.isActive == true) return@launch
            if (!glasses.hasBluetooth && !view.ask(Manifest.permission.BLUETOOTH_CONNECT)) return@launch
            glasses.start()
            if (!glasses.registered || !requestedDot.same(dot) || !options.remote || call.busy || permissionJob?.isActive == true) return@launch
            if (!audio.permitted && !view.ask(Manifest.permission.RECORD_AUDIO)) {
                remote.forgetGrant()
                notice = tr("Microphone access needed")
                return@launch
            }
            if (visible && options.remote) view.ask(Manifest.permission.POST_NOTIFICATIONS)
            remote.reconcile()
        }
    }

    fun dial(trigger: Trigger = Trigger.App, required: Binding? = null) {
        val selected = dot ?: return
        if (call.busy || loading || restoring || standalone || cameraPending || glasses.registering || clips.busy ||
            permissionJob?.isActive == true || (!visible && trigger != Trigger.Remote)) return
        if (browser.needsLogin) { if (visible) openLogin(); return }
        if (trigger == Trigger.Remote && (!remote.armed || required == null || !serviceActive || !audio.permitted)) return
        dialog = null
        sheet = null
        notice = null
        problem = null
        if (simulated) { call.start(selected, trigger, required); return }
        permissionJob = scope.launch {
            if (!audio.permitted && (trigger == Trigger.Remote || activity?.ask(Manifest.permission.RECORD_AUDIO) != true)) {
                if (visible) dialog = Dialog.Permission
                remote.forgetGrant()
                return@launch
            }
            if (trigger != Trigger.Remote && visible) activity?.ask(Manifest.permission.POST_NOTIFICATIONS)
            if (!selected.same(dot) || call.busy || standalone || (!visible && trigger != Trigger.Remote)) return@launch
            if (trigger != Trigger.Remote) startService()
            if (!serviceRequested) { problem = tr("Couldn’t set up call audio."); return@launch }
            call.start(selected, trigger, required)
        }
    }

    private fun glassesChanged() {
        if (simulated) return
        if (glasses.registered) hadRegistration = true
        if (hadRegistration && glasses.registration == com.meta.wearable.dat.core.types.RegistrationState.AVAILABLE) {
            // A confirmed unregistration invalidates approvals. Transient offline states do not.
            hadRegistration = false
            remote.forgetGrant()
            storage.knownPair = null
            latest = null
        }
        if (call.busy) call.validate()
        if (standalone && !cameraPending && !camera.matchesSelection()) stopCamera()
        registrationCompleted()
        remote.reconcile()
    }

    private fun registrationCompleted() {
        if (glasses.registered) {
            registrationIssue = null
            if (dialog == Dialog.Register) dialog = null
        }
        if (!requestedRegistration || !visible || !glasses.registered) return
        requestedRegistration = false
        if (dot != null && options.remote && !call.busy) ensureRemotePermissions()
    }

    internal fun registrationFailed(message: String) {
        requestedRegistration = false
        registrationIssue = message
        // A late error from Meta AI must not cover another provider's sign-in page.
        if (page == Page.Home && sheet == null && dialog == null && !call.busy && !simulated && !registered) {
            dialog = Dialog.Register
        }
    }

    fun requestRegistration() {
        if (registered || glasses.registering || call.busy || standalone || cameraPending) return
        if (BuildConfig.META_DEVELOPMENT) dialog = Dialog.Register else register()
    }

    fun register(remove: Boolean = false) {
        if (call.busy || standalone || cameraPending) return
        val view = activity ?: return
        registrationIssue = null
        cameraJob = scope.launch {
            cameraPending = true
            try {
                if (!view.ask(Manifest.permission.BLUETOOTH_CONNECT)) { dialog = Dialog.Permission; return@launch }
                glasses.start()
                if (remove) {
                    remote.deactivate(true)
                    latest = null
                }
                requestedRegistration = !remove
                if (remove || !glasses.registered) glasses.register(view, remove)
                registrationCompleted()
            } finally { cameraPending = false }
        }
    }

    suspend fun cameraAccess(): Boolean {
        if (simulated) return true
        val device = glasses.info.id
        if (glasses.checkCamera()) return true
        val view = activity ?: return false
        if (!visible) return false
        val allowed = withTimeoutOrNull(85000) { view.askCamera() } ?: false
        if (!glasses.registered || device != glasses.info.id || !glasses.info.available)
            throw Failure("Glasses changed. Sending stopped.")
        glasses.allowed = allowed
        if (!allowed) return false
        // Android delivers an external permission result just before the activity resumes.
        return withTimeoutOrNull(2000) {
            while (!visible) delay(50)
            glasses.registered && glasses.hasBluetooth && device == glasses.info.id && glasses.info.available
        } == true
    }

    fun connectCamera() {
        if (call.busy || cameraPending || loading || restoring || clips.busy) return
        if (!registered) { requestRegistration(); return }
        cameraJob?.cancel()
        cameraJob = scope.launch {
            cameraPending = true
            notice = null
            remote.reconcile()
            try {
                if (!cameraAccess()) throw Failure("Allow glasses camera access in Meta AI.")
                if (!visible) return@launch
                page = Page.Camera
                cameraEpoch++
                cameraPending = false
                val simulation = simulation
                if (simulation != null) {
                    mockFrame = simulation.shot()
                    mockReady = true
                } else camera.open(cameraMode, true, glasses.info.id, options = options)
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) { cameraFailed(tr((e as? Failure)?.reason ?: "Reconnect the camera.")) }
            finally {
                cameraPending = false
                remote.reconcile()
            }
        }
    }

    fun changeCameraOptions(next: Options) {
        if (clips.busy || videoPermissionPending || takingPhoto || rotating || cameraPending) return
        val reconnect = next.videoSize != options.videoSize || next.frameRate != options.frameRate
        edit(next)
        if (reconnect && page == Page.Camera && cameraMode == CaptureMode.Preview) resumePreview()
    }

    private fun resumePreview() {
        if (simulated || page != Page.Camera || !visible) return
        val device = glasses.info.id
        cameraJob?.cancel()
        camera.releaseAll()
        cameraJob = scope.launch {
            try { camera.open(cameraMode, true, device, options = options) }
            catch (c: CancellationException) { throw c }
            catch (e: Exception) { cameraFailed(tr((e as? Failure)?.reason ?: "Reconnect the camera.")) }
        }
    }

    fun toggleRecording() {
        if (clips.busy) { clips.stop(); return }
        if (page != Page.Camera || !visible || !cameraReady || cameraMode != CaptureMode.Preview ||
            takingPhoto || videoPermissionPending || simulated || call.busy) return
        val token = cameraEpoch
        val device = glasses.info.id
        videoPermission = scope.launch {
            videoPermissionPending = true
            try {
                if (options.sound && !audio.permitted && activity?.ask(Manifest.permission.RECORD_AUDIO) != true) {
                    notice = tr("Allow microphone access or turn off Record sound.")
                    return@launch
                }
                if (cameraEpoch != token || !visible || page != Page.Camera || !cameraReady ||
                    !camera.matchesSelection() || device != glasses.info.id || !registered || call.busy) return@launch
                val (w, h) = camera.frameSize ?: return@launch
                notice = null
                clips.start(w, h, options)
            } finally { videoPermissionPending = false }
        }
    }

    fun takeLocalPhoto() {
        if (page != Page.Camera || !cameraReady || cameraJob?.isActive == true || clips.busy ||
            videoPermissionPending || takingPhoto || !visible) return
        val device = glasses.info.id
        val size = options.still
        val full = size != StillSize.Snapshot || cameraMode == CaptureMode.Full
        val start = nowMs()
        val reference = camera.frame
        cameraJob = scope.launch {
            takingPhoto = true
            notice = null
            try {
                val shot = simulation?.shot() ?: run {
                    if (full && cameraMode == CaptureMode.Preview) {
                        // DAT's stream and high-resolution Photo are mutually exclusive.
                        // Freeze the last preview while the still is being transferred.
                        shutterPreview = reference
                        camera.releasePreview()
                        camera.open(CaptureMode.Full, true, device, options = options)
                    }
                    val resolution = when (size) {
                        StillSize.Medium -> PhotoResolution.MEDIUM
                        StillSize.Large -> PhotoResolution.LARGE
                        else -> PhotoResolution.FULL
                    }
                    camera.capture(device, resolution, reference).copy(elapsed = nowMs() - start)
                }
                if (!visible || page != Page.Camera) return@launch
                latest = shot
                saved = false
                if (full && !simulated) camera.releasePreview()
                metrics.capture(CameraMetric(if (full) CaptureMode.Full else cameraMode, shot.elapsed, network(), shot.original.size))
                reviewLatest()
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) {
                metrics.capture(CameraMetric(cameraMode, null, network(), 0))
                cameraFailed(tr((e as? Failure)?.reason ?: "Capture failed. Check that you’re wearing the glasses."))
            } finally {
                shutterPreview = null
                takingPhoto = false
            }
        }
    }

    fun reviewLatest() {
        if (latest == null || call.busy || page == Page.SavedPhoto || clips.busy) return
        reviewOrigin = page
        page = Page.SavedPhoto
    }

    fun rotateLatest() {
        val shot = latest ?: return
        if (rotating || saving || saved || page != Page.SavedPhoto) return
        rotating = true
        scope.launch {
            try {
                val next = withContext(Dispatchers.Default) { Imaging.rotate(shot) }
                if (latest === shot) latest = next
            } catch (c: CancellationException) { throw c }
            catch (_: Exception) { report(tr("Couldn’t open the photo. Take another one.")) }
            finally { rotating = false }
        }
    }

    fun gallery(item: GalleryItem? = null) {
        if (clips.busy || call.busy || cameraPending || takingPhoto || videoPermissionPending) return
        if (standalone) stopCamera()
        galleryItem = item
        page = Page.Gallery
    }

    fun savePhoto() {
        val shot = latest ?: return
        if (saving || saved || rotating) return
        saving = true
        scope.launch {
            try {
                Imaging.save(app, shot)
                galleryRevision++
                if (latest === shot) saved = true
            } catch (_: Exception) { report(tr("Couldn’t save. Check available storage.")) }
            finally { saving = false }
        }
    }

    private fun cameraFailed(message: String) {
        if (call.busy) vision.failed(message) else {
            if (standalone || cameraPending) stopCamera()
            report(message)
        }
    }

    fun stopCamera() {
        cameraEpoch++
        videoPermission?.cancel()
        videoPermissionPending = false
        clips.stop()
        cameraJob?.cancel()
        takingPhoto = false
        shutterPreview = null
        cameraPending = false
        camera.releaseAll()
        mockFrame = null
        mockReady = false
        page = Page.Home
        remote.reconcile()
    }

    fun openPicture() {
        if (call.busy || standalone || cameraPending || page != Page.Home) return
        pictureOrigin = sheet
        sheet = Sheet.Picture
    }

    internal fun savePicture(value: DotPicture, pin: Boolean) {
        if (sheet != Sheet.Picture || call.busy) return
        pictures.save(value) {
            if (sheet == Sheet.Picture) back()
            if (!simulated) {
                val launcher = PetLauncher(app)
                val changed = launcher.apply(value)
                val shortcut = if (pin || launcher.pinned()) {
                    val image = PetIcon.bitmap(app, value, pictures.sheet, 288, adaptive = true)
                    launcher.syncShortcut(image, pin && visible)
                } else true
                if (!changed) report(tr("Picture saved. Android couldn’t change the app icon."))
                else if (!shortcut) report(tr("Picture saved. Android couldn’t update the shortcut."))
                refreshNotification()
            }
        }
    }

    fun back() {
        when {
            problem != null -> problem = null
            dialog != null -> dialog = null
            sheet == Sheet.Picture -> sheet = pictureOrigin
            sheet == Sheet.Guide || sheet == Sheet.Tones || sheet == Sheet.Recovery || sheet == Sheet.Updates -> sheet = Sheet.Settings
            sheet != null -> sheet = null
            page == Page.Login -> {
                val view = browser.web
                if (view != null && view.canGoBack() && !loading) view.goBack() else cancelLogin()
            }
            page == Page.Choose -> cancelLogin()
            page == Page.Options -> page = Page.Home
            page == Page.Camera -> stopCamera()
            page == Page.SavedPhoto -> {
                page = reviewOrigin
                if (page == Page.Camera && camera.phase == CameraPhase.Idle) resumePreview()
            }
            page == Page.Gallery -> if (galleryItem != null) galleryItem = null else page = Page.Home
            page == Page.Call -> activity?.moveTaskToBack(true)
            restoring -> cancelLogin()
        }
    }

    internal fun confirmUpdate(action: Intent): Boolean {
        val view = activity ?: return false
        if (!safeToUpdate(true) || view.isFinishing || view.isDestroyed) return false
        return runCatching { view.startActivity(action) }.isSuccess
    }

    fun openSettings() {
        activity?.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, ("package:" + app.packageName).toUri()))
    }

    fun openStandbyNotification() {
        val view = activity ?: return
        runCatching { view.startActivity(CallChannels.settings(app)) }
            .recoverCatching { view.startActivity(CallChannels.settings(app, appOnly = true)) }
            .onFailure { openSettings() }
    }

    fun openAppLanguage() {
        runCatching {
            activity?.startActivity(Intent(Settings.ACTION_APP_LOCALE_SETTINGS, ("package:" + app.packageName).toUri()))
        }.onFailure { openSettings() }
    }

    fun updateWebView() {
        val provider = runCatching { android.webkit.WebView.getCurrentWebViewPackage()?.packageName }
            .getOrNull() ?: "com.google.android.webview"
        val store = "https://play.google.com/store/apps/details?id=" + android.net.Uri.encode(provider)
        runCatching { activity?.startActivity(Intent(Intent.ACTION_VIEW, store.toUri())) }
            .onFailure { report(tr("Update Android System WebView to sign in securely.")) }
    }

    fun openMeta() {
        val launch = app.packageManager.getLaunchIntentForPackage("com.facebook.stella")
        val store = Intent(Intent.ACTION_VIEW, "https://play.google.com/store/apps/details?id=com.facebook.stella".toUri())
        runCatching { activity?.startActivity(launch ?: store) }
            .onFailure { report(tr("Install Meta AI and connect your glasses first.")) }
    }

    fun openMetaGuide(signUp: Boolean = false) {
        val guide = if (signUp) "https://wearables.developer.meta.com/signup/landing/".toUri()
            else "https://wearables.developer.meta.com/docs/develop/".toUri()
        runCatching { activity?.startActivity(Intent(Intent.ACTION_VIEW, guide)) }.onFailure { openMeta() }
    }

    fun network(): String {
        val manager = app.getSystemService(ConnectivityManager::class.java)
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return tr("No network")
        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> tr("Cellular")
            else -> tr("Other")
        }
    }
}
