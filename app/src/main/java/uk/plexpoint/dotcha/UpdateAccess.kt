package uk.plexpoint.dotcha

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface UpdateAccess {
    val connected: Boolean
    fun read(): String
    fun save(value: String)
    fun forget()
}

/** Separate from ChatGPT. Only ciphertext lives in the app directory and it is never backed up. */
internal class AndroidUpdateAccess(context: Context) : UpdateAccess {
    private val file = AtomicFile(File(context.noBackupFilesDir, "release-access.bin"))
    private val alias = "dotcha.release.read.v1"
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(create: Boolean): SecretKey {
        (keyStore().getKey(alias, null) as? SecretKey)?.let { return it }
        if (!create) throw AccessRequired()
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(spec)
        }.generateKey()
    }
    override val connected get() = file.baseFile.isFile
    override fun read(): String {
        if (!connected) return ""
        return try {
            openAccess(file.readFully(), key(false))
        } catch (_: Exception) { throw AccessRequired() }
    }
    override fun save(value: String) {
        val encrypted = sealAccess(value, key(true))
        val stream = file.startWrite()
        try {
            stream.write(encrypted)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }
    override fun forget() {
        file.delete()
        runCatching { keyStore().deleteEntry(alias) }
    }
}

internal fun sealAccess(value: String, key: SecretKey): ByteArray {
    require(isFineGrained(value))
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, key)
    cipher.updateAAD(RELEASES_API.encodeToByteArray())
    require(cipher.iv.size == 12)
    val clear = value.encodeToByteArray()
    return try { cipher.iv + cipher.doFinal(clear) } finally { clear.fill(0) }
}

internal fun openAccess(bytes: ByteArray, key: SecretKey): String {
    require(bytes.size in 29..256)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
    cipher.updateAAD(RELEASES_API.encodeToByteArray())
    val clear = cipher.doFinal(bytes, 12, bytes.size - 12)
    return try { clear.decodeToString().also { require(isFineGrained(it)) } } finally { clear.fill(0) }
}
