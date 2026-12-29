package uk.plexpoint.dotcha

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.security.MessageDigest

internal interface UpdateInstaller {
    fun permitted(): Boolean
    fun validate(file: File, apk: ReleaseApk)
    suspend fun stage(file: File, apk: ReleaseApk): Int
    fun commit(id: Int)
    fun abandon(id: Int)
}

internal data class AppIdentity(val name: String, val version: String, val code: Long,
                                val signer: String, val debuggable: Boolean) {
    fun accepts(other: AppIdentity, apk: ReleaseApk): Boolean =
        !debuggable && !other.debuggable && name == "uk.plexpoint.dotcha" && other.name == name &&
            other.version == apk.version && apk.newerThan(version) && other.code > code &&
            signer.isNotBlank() && other.signer == signer
}

internal class AndroidUpdateInstaller(private val context: Context) : UpdateInstaller {
    private val packages get() = context.packageManager
    private val installer get() = packages.packageInstaller
    override fun permitted() = runCatching { packages.canRequestPackageInstalls() }.getOrDefault(false)

    private fun PackageInfo.identity(): AppIdentity {
        val signer = signingInfo?.apkContentsSigners?.singleOrNull() ?: throw InvalidRelease()
        val info = applicationInfo ?: throw InvalidRelease()
        return AppIdentity(packageName, versionName ?: throw InvalidRelease(), longVersionCode,
            MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).toHexString(),
            (info.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
    }

    override fun validate(file: File, apk: ReleaseApk) {
        if (!file.isFile || file.length() != apk.size || BuildConfig.DEBUG) throw InvalidRelease()
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        val installed = packages.getPackageInfo(context.packageName, flags).identity()
        val candidate = packages.getPackageArchiveInfo(file.absolutePath, flags)?.identity() ?: throw InvalidRelease()
        if (!installed.accepts(candidate, apk)) throw InvalidRelease()
    }

    override suspend fun stage(file: File, apk: ReleaseApk): Int {
        validate(file, apk)
        if (!permitted()) throw SecurityException()
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.size)
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        var complete = false
        try {
            val task = currentCoroutineContext()
            val digest = MessageDigest.getInstance("SHA-256")
            installer.openSession(id).use { session ->
                session.openWrite("base.apk", 0, apk.size).use { output ->
                    file.inputStream().use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var size = 0L
                        while (true) {
                            task.ensureActive()
                            val n = input.read(buffer)
                            if (n < 0) break
                            size += n
                            if (size > apk.size) throw InvalidRelease()
                            digest.update(buffer, 0, n)
                            output.write(buffer, 0, n)
                        }
                        if (size != apk.size || digest.digest().toHexString() != apk.sha256) throw InvalidRelease()
                    }
                    session.fsync(output)
                }
            }
            complete = true
            return id
        } finally { if (!complete) abandon(id) }
    }

    override fun commit(id: Int) {
        // Android 15+ needs a mutable result receiver. Bind it to one private component and one session.
        val callback = Intent(context, UpdateResult::class.java).setAction(context.packageName + ".update.$id")
        val result = PendingIntent.getBroadcast(context, id, callback,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        installer.openSession(id).use { it.commit(result.intentSender) }
    }

    override fun abandon(id: Int) { runCatching { installer.abandonSession(id) } }
}

class UpdateResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
        if (id < 0 || intent.action != context.packageName + ".update.$id") return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val action = if (status == PackageInstaller.STATUS_PENDING_USER_ACTION)
            intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) else null
        (context.applicationContext as DotchaApp).updates.result(id, status, action)
    }
}

class UpdateReplaced : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            (context.applicationContext as DotchaApp).updates.replaced()
        }
    }
}
