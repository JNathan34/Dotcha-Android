package uk.plexpoint.dotcha

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.selectors.AutoDeviceSelector
import com.meta.wearable.dat.core.types.DatError
import com.meta.wearable.dat.core.types.DatResult
import com.meta.wearable.dat.core.types.Device
import com.meta.wearable.dat.core.types.DeviceCompatibility
import com.meta.wearable.dat.core.types.DeviceIdentifier
import com.meta.wearable.dat.core.types.DonState
import com.meta.wearable.dat.core.types.HingeState
import com.meta.wearable.dat.core.types.LinkState
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import com.meta.wearable.dat.core.types.RegistrationError
import com.meta.wearable.dat.core.types.RegistrationState
import com.meta.wearable.dat.core.types.WearablesError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal fun <T, E : DatError> DatResult<T, E>.requireData(context: Context): T =
    fold({ it }, { error, _ -> throw Failure(error.getLocalizedDescription(context)) })

data class GlassesInfo(
    val id: String = "", val name: String = "", val linked: Boolean = false, val worn: Boolean? = null,
    val battery: Int? = null, val updateRequired: Boolean = false
) {
    val available get() = id.isNotEmpty() && linked && worn != false && !updateRequired
}

class MetaGlasses(
    private val app: Context,
    private val scope: CoroutineScope,
    private val changed: () -> Unit,
    private val report: (String) -> Unit,
    private val registrationFailed: (String) -> Unit = report
) {
    var initialized by mutableStateOf(false)
        private set
    var registration by mutableStateOf(RegistrationState.UNAVAILABLE)
        private set
    val registered get() = registration == RegistrationState.REGISTERED
    // UNAVAILABLE is also emitted during temporary loss of the Meta AI link.
    val canKeepStandby get() = hasBluetooth && (registered || registration == RegistrationState.UNAVAILABLE)
    // The SDK reports the type of a successful registration, not the position
    // of the toggle inside Meta AI before the app has been approved.
    val developerMode: Boolean? get() = if (registered) Wearables.isDevMode else null
    val registering get() = registration == RegistrationState.REGISTERING || registration == RegistrationState.UNREGISTERING
    var info by mutableStateOf(GlassesInfo())
        private set
    var allowed by mutableStateOf<Boolean?>(null)
    var device: DeviceIdentifier? = null
        private set
    private var permissionQuery: Job? = null
    private var registrationTimeout: Job? = null
    private var removing = false
    val hasBluetooth get() = app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun start() {
        if (initialized || !hasBluetooth) return
        try {
            Wearables.initialize(app).onFailure { error, _ ->
                if (error != WearablesError.ALREADY_INITIALIZED) throw Failure(error.getLocalizedDescription(app))
            }
            initialized = true
        } catch (error: Exception) {
            report((error as? Failure)?.reason ?: tr("Check the Meta SDK settings. %@", ""))
            return
        } catch (_: LinkageError) {
            report(tr("Check the Meta SDK settings. %@", ""))
            return
        }
        val selector = AutoDeviceSelector()
        scope.launch {
            Wearables.registrationState.collect {
                registration = it
                if (!registering && (registered != removing)) registrationTimeout?.cancel()
                if (registered) refreshPermission() else allowed = null
                changed()
            }
        }
        scope.launch {
            Wearables.registrationErrorStream.collect {
                registrationTimeout?.cancel()
                when {
                    it == RegistrationError.META_AI_NOT_INSTALLED ->
                        report(tr("Install Meta AI and connect your glasses first."))
                    it == RegistrationError.ALREADY_REGISTERED && registered -> Unit
                    it == RegistrationError.ALREADY_UNREGISTERED && !registered -> Unit
                    removing || !BuildConfig.META_DEVELOPMENT -> report(tr("Meta AI couldn’t complete the request. Try again."))
                    else -> registrationFailed(it.getLocalizedDescription(app))
                }
            }
        }
        scope.launch {
            combine(selector.activeDeviceFlow(), Wearables.devices, Wearables.registrationState) { active, devices, state ->
                if (state == RegistrationState.REGISTERED) active ?: devices.singleOrNull() else null
            }.distinctUntilChanged().collectLatest { id ->
                device = id
                setDevice(id, null)
                if (id != null) {
                    // The device list can arrive before its metadata on reconnect.
                    // collectLatest cancels this wait if the selection changes.
                    var metadata = Wearables.devicesMetadata[id]
                    var retry = 150L
                    while (metadata == null) {
                        delay(retry)
                        retry = (retry * 2).coerceAtMost(5000L)
                        metadata = Wearables.devicesMetadata[id]
                    }
                    metadata.collect { setDevice(id, it) }
                }
            }
        }
    }

    private fun setDevice(id: DeviceIdentifier?, data: Device?) {
        val wearing = when {
            data?.donState == DonState.DOFFED || data?.hingeState == HingeState.CLOSED -> false
            data?.donState == DonState.DONNED -> true
            else -> null
        }
        val updated = GlassesInfo(
            id?.identifier.orEmpty(), data?.name.orEmpty(), data?.linkState == LinkState.CONNECTED,
            wearing, data?.batteryLevel?.takeIf { it in 0..100 },
            data?.compatibility == DeviceCompatibility.DEVICE_UPDATE_REQUIRED
        )
        if (updated != info) {
            val newConnection = updated.available && (!info.available || info.id != updated.id)
            if (updated.id != info.id || !updated.available) {
                permissionQuery?.cancel()
                allowed = null
            }
            info = updated
            if (newConnection) refreshPermission()
            changed()
        }
    }

    fun register(activity: Activity, remove: Boolean = false) {
        start()
        if (!initialized || registering) return
        if (app.packageManager.getLaunchIntentForPackage("com.facebook.stella") == null &&
            app.packageManager.getLaunchIntentForPackage("com.facebook.stella_debug") == null) {
            report(tr("Install Meta AI and connect your glasses first."))
            return
        }
        try {
            registrationTimeout?.cancel()
            removing = remove
            registrationTimeout = scope.launch {
                delay(90000)
                if (registered == remove) {
                    if (remove || !BuildConfig.META_DEVELOPMENT) report(tr("Meta AI couldn’t complete the request. Try again."))
                    else registrationFailed(tr("Meta AI hasn’t confirmed the connection."))
                }
            }
            if (remove) Wearables.startUnregistration(activity) else Wearables.startRegistration(activity)
        } catch (_: Exception) {
            registrationTimeout?.cancel()
            if (remove || !BuildConfig.META_DEVELOPMENT) report(tr("Meta AI couldn’t complete the request. Try again."))
            else registrationFailed(tr("Meta AI couldn’t complete the request. Try again."))
        }
    }

    fun refreshPermission() {
        if (!registered || !hasBluetooth || !info.available || permissionQuery?.isActive == true) return
        permissionQuery = scope.launch {
            try { checkCamera() } catch (c: CancellationException) { throw c } catch (_: Exception) { allowed = null }
        }
    }

    suspend fun checkCamera(): Boolean {
        if (!registered || !hasBluetooth) throw Failure("Register glasses first")
        if (!info.available) throw Failure("Put on the glasses and check Bluetooth and Wi-Fi.")
        val selected = info.id
        val value = withTimeoutOrNull(12000) {
            Wearables.checkPermissionStatus(Permission.CAMERA).requireData(app) == PermissionStatus.Granted
        } ?: throw Failure("Camera permission timed out. Try again.")
        if (!registered || info.id != selected || !info.available) throw Failure("Glasses changed. Sending stopped.")
        allowed = value
        return value
    }

    fun status(): String = when {
        registering -> tr("Registering")
        !registered -> tr("Register in Meta AI")
        info.updateRequired -> tr("Update the glasses firmware and Meta AI, then reconnect.")
        info.worn == false -> tr("Unfold the glasses and put them on.")
        !info.linked -> tr("Waiting for glasses")
        else -> listOfNotNull(info.name.ifBlank { tr("Connected") }, info.battery?.let { "$it%" }).joinToString(" · ")
    }
}
