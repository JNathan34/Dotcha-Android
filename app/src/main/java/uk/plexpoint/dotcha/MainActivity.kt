package uk.plexpoint.dotcha

import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.meta.wearable.dat.core.Wearables
import com.meta.wearable.dat.core.types.Permission
import com.meta.wearable.dat.core.types.PermissionStatus
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.resume

class DotchaApp : Application() {
    private val activeModel = lazy { Dotcha(this) }
    val model by activeModel
    internal val runningModel get() = if (activeModel.isInitialized()) activeModel.value else null
    internal val updates by lazy { Updates(this) }
    override fun onCreate() {
        super.onCreate()
        Language.load(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Language.load(this)
    }

    fun shortcuts() {
        runCatching {
            val manager = getSystemService(ShortcutManager::class.java)
            if (manager.isRateLimitingActive) return
            fun shortcut(id: String, label: Int) = ShortcutInfo.Builder(this, id)
                .setShortLabel(getString(label))
                .setIcon(Icon.createWithResource(this, R.mipmap.ic_launcher))
                .setIntent(Intent(this, ShortcutActivity::class.java).setAction(id))
                .build()
            manager.dynamicShortcuts = listOf(shortcut("call", R.string.call_shortcut), shortcut("recover", R.string.remote_shortcut))
        }
    }
}

/** Only internal pending intents and the OS shortcut launcher can enter this unexported activity.
 * The exported activity never dials based on a URI, an intent extra or ordinary relaunch. */
class ShortcutActivity : android.app.Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            val model = (application as DotchaApp).model
            val action = intent.action
            if (action == "call" || action == "recover") {
                runCatching { getSystemService(ShortcutManager::class.java).reportShortcutUsed(action) }
                model.queueShortcut(action)
            }
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        finish()
    }
}

// .MainActivity remains the launcher's default alias for phones upgrading
// from 1.0.5. Use the concrete class for every internal, always-on intent.
typealias MainActivity = DotchaActivity

class DotchaActivity : ComponentActivity() {
    val model get() = (application as DotchaApp).model
    private val permissions = Mutex()
    private var androidResult: CancellableContinuation<Boolean>? = null
    private var cameraResult: CancellableContinuation<Boolean>? = null
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val continuation = androidResult
        androidResult = null
        if (continuation?.isActive == true) continuation.resume(result.isNotEmpty() && result.values.all { it })
    }
    private val cameraLauncher = registerForActivityResult(Wearables.RequestPermissionContract()) { result ->
        val continuation = cameraResult
        cameraResult = null
        if (continuation?.isActive == true) continuation.resume(result.getOrNull() == PermissionStatus.Granted)
    }

    suspend fun ask(vararg access: String): Boolean = permissions.withLock {
        val missing = access.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) return@withLock true
        if (!model.visible || isFinishing || isDestroyed) return@withLock false
        suspendCancellableCoroutine { next ->
            androidResult = next
            next.invokeOnCancellation { if (androidResult === next) androidResult = null }
            try { permissionLauncher.launch(missing.toTypedArray()) }
            catch (_: Exception) { androidResult = null; next.resume(false) }
        }
    }

    suspend fun askCamera() = permissions.withLock {
        if (!model.visible || isFinishing || isDestroyed) return@withLock false
        suspendCancellableCoroutine { next ->
            cameraResult = next
            next.invokeOnCancellation { if (cameraResult === next) cameraResult = null }
            try { cameraLauncher.launch(Permission.CAMERA) }
            catch (_: Exception) { cameraResult = null; next.resume(false) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        model.attach(this)
        if (savedInstanceState == null) openUpdateNotice(intent)
        setContent { DotchaRoot(model) }
    }

    override fun onStart() {
        super.onStart()
        model.foreground(this)
        (application as DotchaApp).updates.foreground()
    }
    override fun onResume() {
        super.onResume()
        model.resumed()
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Registration results are delivered by DAT's own service and StateFlows.
        if (intent.data?.scheme == "dotglasses") model.glasses.refreshPermission()
        openUpdateNotice(intent)
    }

    private fun openUpdateNotice(intent: Intent) {
        if (!BuildConfig.DEBUG && intent.action == OPEN_UPDATES && model.page == Page.Home && !model.call.busy) {
            model.sheet = Sheet.Updates
        }
    }
    override fun onStop() {
        if (!isChangingConfigurations) model.background()
        super.onStop()
    }
    override fun onDestroy() {
        androidResult?.cancel()
        cameraResult?.cancel()
        model.detach(this)
        super.onDestroy()
    }
}
