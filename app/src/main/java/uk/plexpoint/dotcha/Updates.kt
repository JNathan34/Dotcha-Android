package uk.plexpoint.dotcha

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.storage.StorageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

internal enum class UpdatePhase {
    Setup, Idle, Checking, Downloading, Current, Ready, Staging, Installing, Approval,
    Access, Invalid, Offline, Full, Failed, KeyError, Deferred
}

internal fun Dotcha.safeToUpdate(manual: Boolean): Boolean =
    !call.busy && !standalone && !cameraPending && !saving && !loading && !restoring &&
        !glasses.registering && camera.phase == CameraPhase.Idle && vision.photo == null &&
        page == Page.Home && (if (manual) visible && sheet == Sheet.Updates
                              else !visible && !serviceRequested && !remote.armed && service == null)

/** The UI, scheduler and installer share one operation. Only verification and network I/O run off main. */
internal class Updates(
    private val app: DotchaApp,
    private val feed: UpdateFeed = GithubReleases(),
    private val access: UpdateAccess = AndroidUpdateAccess(app),
    private val installer: UpdateInstaller = AndroidUpdateInstaller(app),
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val isRelease: Boolean = !BuildConfig.DEBUG,
    private val unmetered: () -> Boolean = { app.unmeteredInternet() },
    private val safe: (Boolean) -> Boolean = { manual -> app.runningModel?.safeToUpdate(manual) ?: !manual },
    private val now: () -> Long = System::currentTimeMillis
) {
    private val prefs = app.getSharedPreferences("dotcha-updates", Context.MODE_PRIVATE)
    private val candidate = File(app.noBackupFilesDir, "release.apk")
    private val partial = File(app.noBackupFilesDir, "release.part.apk")
    private var operation: Job? = null
    private var userRequestedInstall = false
    private var session = prefs.getInt("session", -1)
    var enabled by mutableStateOf(prefs.getBoolean("automatic", true))
        private set
    var connected by mutableStateOf(access.connected)
        private set
    var allowed by mutableStateOf(installer.permitted())
        private set
    var lastChecked by mutableLongStateOf(prefs.getLong("checked", 0L))
        private set
    var progress by mutableIntStateOf(0)
        private set
    var pending by mutableStateOf(restored())
        private set
    var scheduled by mutableStateOf(true)
        private set
    var phase by mutableStateOf(idlePhase())
        private set
    val busy get() = phase in setOf(UpdatePhase.Checking, UpdatePhase.Downloading, UpdatePhase.Staging, UpdatePhase.Installing)
    private val available get() = isRelease && connected && enabled && !prefs.getBoolean("accessLost", false)

    init {
        partial.delete()
        if (pending == null) {
            clearDownload()
        } else if (session >= 0) {
            // If the process was killed after commit, never enter a repeated automatic install loop.
            phase = UpdatePhase.Approval
        }
    }

    private fun restored(): ReleaseApk? = runCatching {
        val apk = ReleaseApk.decode(prefs.getString("candidate", null) ?: return null)
        apk.takeIf { isRelease && it.newerThan(BuildConfig.VERSION_NAME) &&
            candidate.isFile && candidate.length() == it.size }
    }.getOrNull()

    private fun idlePhase(): UpdatePhase = when {
        prefs.getBoolean("accessLost", false) -> UpdatePhase.Access
        pending != null -> if (prefs.getString("hold", null) == pending?.sha256) UpdatePhase.Approval else UpdatePhase.Ready
        !connected -> UpdatePhase.Setup
        lastChecked > 0 && prefs.getInt("checkedBuild", 0) == BuildConfig.VERSION_CODE -> UpdatePhase.Current
        else -> UpdatePhase.Idle
    }

    private fun schedule() {
        scheduled = app.scheduleUpdates(available)
    }

    private fun requestIdleTime() {
        val apk = pending ?: return
        if (available && allowed && session < 0 && prefs.getString("hold", null) != apk.sha256)
            app.idleUpdate()
    }

    fun foreground() {
        if (!isRelease) return
        allowed = installer.permitted()
        if (session >= 0 && now() - prefs.getLong("started", 0L) !in 0..600_000L) {
            stopSession()
            phase = idlePhase()
        }
        if (connected) schedule()
        requestIdleTime()
        automaticCheck()
    }

    fun replaced() {
        if (pending == null) clearDownload()
        phase = idlePhase()
        schedule()
    }

    fun automaticCheck(idle: Boolean = false): Job? {
        if (!available || busy || !unmetered()) return null
        if (idle) {
            val apk = pending ?: return null
            if (!safe(false) || session >= 0 || !installer.permitted() || prefs.getString("hold", null) == apk.sha256)
                return null
            // Check GitHub again before staging. A release may have been withdrawn while we waited.
            return check(automatic = true)
        }
        val last = prefs.getLong("attempt", 0L)
        if (last > 0 && now() - last in 0 until (if (phase == UpdatePhase.Offline) 30 * 60_000L else UPDATE_INTERVAL)) return null
        return check(automatic = true)
    }

    fun automatic(value: Boolean) {
        if (!isRelease || enabled == value || phase == UpdatePhase.Installing) return
        enabled = value
        prefs.edit { putBoolean("automatic", value) }
        if (!enabled) operation?.cancel()
        schedule()
        if (enabled) {
            requestIdleTime()
            automaticCheck()
        }
    }

    fun forget() {
        if (phase == UpdatePhase.Installing) return
        operation?.cancel()
        connected = false
        access.forget()
        stopSession()
        clearDownload()
        lastChecked = 0
        prefs.edit { remove("checked"); remove("checkedBuild"); remove("attempt"); remove("accessLost") }
        phase = UpdatePhase.Setup
        schedule()
    }

    private fun stopSession() {
        if (session >= 0) installer.abandon(session)
        session = -1
        userRequestedInstall = false
        prefs.edit { remove("session"); remove("started") }
    }

    private fun clearDownload() {
        pending = null
        candidate.delete()
        prefs.edit { remove("candidate"); remove("hold") }
        app.updateNotice(null)
    }

    fun connect(value: String): Job? {
        val token = value.trim()
        if (!isFineGrained(token)) { phase = UpdatePhase.Access; return null }
        return check(replacement = token)
    }

    fun checkNow(): Job? = check()

    private fun check(automatic: Boolean = false, replacement: String? = null): Job? {
        if (!isRelease || busy || operation?.isCompleted == false || (automatic && !available)) return null
        phase = UpdatePhase.Checking
        progress = 0
        prefs.edit { putLong("attempt", now()) }
        return run {
            val (token, latest) = withContext(Dispatchers.IO) {
                val token = replacement ?: access.read()
                token to feed.latest(token)
            }
            if (replacement != null) {
                try {
                    // Only persist access after the private release endpoint actually accepts it.
                    access.save(token)
                } catch (_: Exception) {
                    phase = UpdatePhase.KeyError
                    return@run
                }
                connected = true
            }
            prefs.edit { remove("accessLost") }
            schedule()
            if (!latest.newerThan(BuildConfig.VERSION_NAME)) {
                stopSession()
                clearDownload()
                checked()
                phase = UpdatePhase.Current
                return@run
            }
            if (latest != pending || !candidate.isFile) {
                stopSession()
                clearDownload()
                phase = UpdatePhase.Downloading
                withContext(Dispatchers.IO) {
                    try {
                        val storage = app.getSystemService(StorageManager::class.java)
                        val allocatable = runCatching {
                            storage.getAllocatableBytes(storage.getUuidForPath(app.noBackupFilesDir))
                        }.getOrDefault(0L)
                        if (maxOf(allocatable, app.noBackupFilesDir.usableSpace) < 2 * latest.size + 16 * 1024 * 1024)
                            throw UpdateStorageFull()
                        feed.download(latest, token, partial) {
                            if (automatic && !unmetered()) throw java.io.IOException()
                            progress = it
                        }
                        currentCoroutineContext().ensureActive()
                        installer.validate(partial, latest)
                    } catch (e: Exception) {
                        partial.delete()
                        throw e
                    }
                }
                currentCoroutineContext().ensureActive()
                Files.move(partial.toPath(), candidate.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                pending = latest
                prefs.edit { putString("candidate", latest.encode()) }
            }
            checked()
            allowed = installer.permitted()
            if (automatic && available && allowed && safe(false) && session < 0 && prefs.getString("hold", null) != latest.sha256) {
                install(latest, false)
            } else {
                phase = idlePhase()
                requestIdleTime()
                remind(latest)
            }
        }
    }

    private fun checked() {
        lastChecked = now()
        prefs.edit {
            putLong("checked", lastChecked)
            putInt("checkedBuild", BuildConfig.VERSION_CODE)
        }
    }

    private fun remind(apk: ReleaseApk) {
        app.updateNotice(tr("Dotcha %@ is ready. Open App updates to install it.", apk.version))
    }

    fun installNow(): Job? {
        val apk = pending ?: return null
        if (!isRelease || busy || operation?.isCompleted == false) return null
        stopSession()
        return run { install(apk, true) }
    }

    private suspend fun install(apk: ReleaseApk, manual: Boolean) {
        allowed = installer.permitted()
        if (!allowed || !safe(manual)) {
            phase = if (allowed) UpdatePhase.Deferred else UpdatePhase.Ready
            remind(apk)
            return
        }
        phase = UpdatePhase.Staging
        var id = -1
        var submitted = false
        try {
            withContext(Dispatchers.IO) { id = installer.stage(candidate, apk) }
            currentCoroutineContext().ensureActive()
            // A call, camera session or manual opt-out can start while a large APK is being copied.
            if (!safe(manual) || (!manual && !available) || !installer.permitted() || pending != apk) {
                phase = UpdatePhase.Deferred
                remind(apk)
                return
            }
            session = id
            userRequestedInstall = manual
            prefs.edit(commit = true) { putInt("session", id); putLong("started", now()); putString("hold", apk.sha256) }
            phase = UpdatePhase.Installing
            app.updateNotice(null)
            installer.commit(id)
            submitted = true
        } finally {
            if (!submitted && id >= 0) {
                if (session == id) stopSession() else installer.abandon(id)
            }
        }
    }

    fun result(id: Int, status: Int, action: Intent?) {
        if (id < 0 || id != session) return
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (userRequestedInstall && safe(true) && action != null &&
                app.runningModel?.confirmUpdate(action) == true) return
            // Do not launch UI from the background. A later tap starts a fresh verified session.
            stopSession()
            phase = UpdatePhase.Approval
            pending?.let(::remind)
            return
        }
        session = -1
        userRequestedInstall = false
        prefs.edit { remove("session"); remove("started") }
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                clearDownload()
                phase = UpdatePhase.Current
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> phase = UpdatePhase.Approval
            PackageInstaller.STATUS_FAILURE_STORAGE -> phase = UpdatePhase.Full
            else -> phase = UpdatePhase.Failed
        }
    }

    private fun run(block: suspend () -> Unit): Job = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            phase = idlePhase()
            throw e
        } catch (_: AccessRequired) {
            phase = UpdatePhase.Access
            if (connected) {
                prefs.edit { putBoolean("accessLost", true) }
                schedule()
                app.updateNotice(tr("Reconnect GitHub to resume automatic updates."))
            }
        } catch (_: InvalidRelease) {
            clearDownload()
            phase = UpdatePhase.Invalid
        } catch (_: UpdateStorageFull) {
            phase = UpdatePhase.Full
        } catch (_: Exception) {
            phase = if (phase == UpdatePhase.Staging || phase == UpdatePhase.Installing)
                UpdatePhase.Failed else UpdatePhase.Offline
        } finally {
            partial.delete()
        }
    }.also { operation = it }
}
