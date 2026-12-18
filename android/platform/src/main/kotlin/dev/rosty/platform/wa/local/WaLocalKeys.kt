package dev.rosty.platform.wa.local

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.rosty.core.log.RostyLog
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The key that seals the on-device people link (`wa-local.bin`, AD-WA13). Its own key, not the WhatsApp vault's: the
 * background people sync must open the link while the vault is locked.
 */
interface WaLocalKeySource {
    /** The 32-byte key as base64, made first when there is none; null when the Keystore refuses. */
    fun keyB64(): String?

    /** Drops the key (unlink): the sealed file it opened is useless from then on. */
    fun forget()
}

/**
 * [WaLocalKeySource] in [dir] (`noBackupFilesDir`): a random 32-byte key, wrapped with an AES-256-GCM Keystore key
 * (`rosty.wa.local`, non-exportable, no user authentication, so a background worker can use it) and written as
 * `wa-local-key.bin` (12-byte IV, then the ciphertext). Never logs the key.
 */
class AndroidWaLocalKeys(
    private val dir: File,
) : WaLocalKeySource {
    private val file get() = File(dir, FILE)

    @Synchronized
    override fun keyB64(): String? =
        try {
            val raw = read() ?: create()
            Base64.getEncoder().encodeToString(raw).also { raw.fill(0) }
        } catch (e: GeneralSecurityException) {
            RostyLog.w(TAG, "no local link key (${e.javaClass.simpleName})")
            null
        } catch (e: IOException) {
            RostyLog.w(TAG, "no local link key (${e.javaClass.simpleName})")
            null
        } catch (e: RuntimeException) {
            RostyLog.w(TAG, "no local link key (${e.javaClass.simpleName})")
            null
        }

    @Synchronized
    override fun forget() {
        file.delete()
        try {
            keyStore().deleteEntry(ALIAS)
        } catch (e: GeneralSecurityException) {
            RostyLog.w(TAG, "local link key not deleted (${e.javaClass.simpleName})")
        } catch (e: RuntimeException) {
            RostyLog.w(TAG, "local link key not deleted (${e.javaClass.simpleName})")
        }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }

    /** The stored key, or null when there is none (or its wrapping key is gone, which makes it useless anyway). */
    private fun read(): ByteArray? {
        val sealed = file.takeIf { it.isFile }?.readBytes() ?: return null
        val wrap = keyStore().getKey(ALIAS, null) as? SecretKey ?: return null
        if (sealed.size <= IV_BYTES) return null
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, wrap, GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES))
        return cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES).takeIf { it.size == KEY_BYTES }
    }

    private fun create(): ByteArray {
        val wrap = wrappingKey()
        val raw = ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, wrap)
        val sealed = cipher.iv + cipher.doFinal(raw)
        dir.mkdirs()
        val tmp = File(dir, "$FILE.tmp")
        tmp.writeBytes(sealed)
        if (!tmp.renameTo(file)) throw IOException("rename failed")
        return raw
    }

    private fun wrappingKey(): SecretKey {
        (keyStore().getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec
                .Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BYTES * 8)
                .build(),
        )
        return generator.generateKey()
    }

    companion object {
        const val FILE = "wa-local-key.bin"
        private const val TAG = "wa_local"
        private const val ALIAS = "rosty.wa.local"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BYTES = 32
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
    }
}
