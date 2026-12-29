package uk.plexpoint.dotcha

import android.Manifest
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.net.toUri
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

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
    var options by mutableStateOf(storage.readOptions())
        private set
    var page by mutableStateOf(Page.Home)
    var sheet by mutableStateOf<Sheet?>(null)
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
    val audio: AudioRoutes = AudioRoutes(app) { scope.launch { call.end("Call ended because another app is using audio.") } }
    val glasses: MetaGlasses = MetaGlasses(app, scope, { glassesChanged() }, ::report, ::registrationFailed)
    var registrationIssue by mutableStateOf<String?>(null)
        private set
    val camera: MetaCamera = MetaCamera(app, scope, glasses, { vision.shutter() }, { cameraFailed(it) })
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
    val standalone get() = page == Page.Camera || page == Page.SavedPhoto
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
            if (storage.selection != null && dot == null && !simulated) restore()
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
        visible = false
        resumeJob?.cancel()
        vision.background()
        call.background()
        if (standalone && !cameraPending) stopCamera()
        if (!call.busy && !serviceRequested) ticker?.cancel()
    }

    fun taskRemoved() {
        if (!simulated && remote.armed && options.remote) reminders.show(ended = true)
        shortcut = null
        suppressService = true
        remote.deactivate(false)
        if (call.busy) call.end("System ended call")
        stopService()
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
            if (!visible && options.remote && storage.knownPair != null) reminders.show(ended = false)
            notice = tr("Keep the app in the background to call from your glasses while your phone is locked.")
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
        if (!visible && options.remote && storage.knownPair != null && !simulated) reminders.show(ended = false)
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
        if (call.busy || loading || restoring || standalone || cameraPending || glasses.registering ||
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
        if (standalone && !cameraPending && (!glasses.info.available || !glasses.registered)) stopCamera()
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
        if (call.busy || cameraPending || loading || restoring) return
        if (!registered) { requestRegistration(); return }
        cameraJob?.cancel()
        cameraJob = scope.launch {
            cameraPending = true
            notice = null
            remote.deactivate(false)
            try {
                if (!cameraAccess()) throw Failure("Allow glasses camera access in Meta AI.")
                if (!visible) return@launch
                page = Page.Camera
                cameraPending = false
                val simulation = simulation
                if (simulation != null) {
                    mockFrame = simulation.shot()
                    mockReady = true
                } else camera.open(cameraMode, true, glasses.info.id)
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) { cameraFailed(tr((e as? Failure)?.reason ?: "Reconnect the camera.")) }
            finally { cameraPending = false }
        }
    }

    fun takeLocalPhoto() {
        if (page != Page.Camera || !cameraReady || cameraJob?.isActive == true) return
        cameraJob = scope.launch {
            try {
                val shot = simulation?.shot() ?: camera.capture(glasses.info.id)
                if (!visible || page != Page.Camera) return@launch
                latest = shot
                saved = false
                metrics.capture(CameraMetric(cameraMode, shot.elapsed, network(), shot.original.size))
                reviewLatest()
            } catch (c: CancellationException) { throw c }
            catch (e: Exception) {
                metrics.capture(CameraMetric(cameraMode, null, network(), 0))
                cameraFailed(tr((e as? Failure)?.reason ?: "Capture failed. Check that you’re wearing the glasses."))
            }
        }
    }

    fun reviewLatest() {
        if (latest == null || call.busy || page == Page.SavedPhoto) return
        reviewOrigin = page
        page = Page.SavedPhoto
    }

    fun savePhoto() {
        val shot = latest ?: return
        if (saving || saved) return
        saving = true
        scope.launch {
            try {
                Imaging.save(app, shot)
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
        cameraJob?.cancel()
        cameraPending = false
        camera.releaseAll()
        mockFrame = null
        mockReady = false
        page = Page.Home
        remote.reconcile()
    }

    fun back() {
        when {
            problem != null -> problem = null
            dialog != null -> dialog = null
            sheet == Sheet.Guide || sheet == Sheet.Tones || sheet == Sheet.Recovery || sheet == Sheet.Updates -> sheet = Sheet.Settings
            sheet != null -> sheet = null
            page == Page.Login -> {
                val view = browser.web
                if (view != null && view.canGoBack() && !loading) view.goBack() else cancelLogin()
            }
            page == Page.Choose -> cancelLogin()
            page == Page.Options -> page = Page.Home
            page == Page.Camera -> stopCamera()
            page == Page.SavedPhoto -> page = reviewOrigin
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
