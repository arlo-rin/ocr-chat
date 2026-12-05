package app.sidereply.data

import android.util.Base64 as AndroidBase64
import java.io.File
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts the API key with an AES key that lives in the app's private files.
 *
 * Android Keystore was the previous store. On many devices that key becomes unreadable
 * after a lock, reboot, or OEM keystore reset. The old code then generated a replacement
 * key under the same alias, so the saved ciphertext could no longer be decrypted and the
 * API key looked like it had been deleted.
 */
internal class SecretStore(private val keyFile: File) {

    @Synchronized
    fun encrypt(plainText: String): String = ApiKeyCipher.encrypt(loadOrCreateKey(), plainText)

    @Synchronized
    fun decrypt(encoded: String): String? {
        val key = readKey() ?: return null
        return ApiKeyCipher.decrypt(key, encoded)
    }

    private fun loadOrCreateKey(): ByteArray {
        readKey()?.let { return it }
        val key = ByteArray(ApiKeyCipher.KEY_BYTES)
        SecureRandom().nextBytes(key)
        keyFile.parentFile?.mkdirs()
        val tmp = File(keyFile.parentFile, "${keyFile.name}.tmp")
        tmp.writeBytes(key)
        if (keyFile.isFile) {
            tmp.delete()
            return readKey() ?: key
        }
        if (!tmp.renameTo(keyFile)) {
            keyFile.writeBytes(key)
            tmp.delete()
        }
        return readKey() ?: key
    }

    private fun readKey(): ByteArray? {
        if (!keyFile.isFile) return null
        val bytes = keyFile.readBytes()
        if (bytes.size != ApiKeyCipher.KEY_BYTES) return null
        return bytes
    }
}

internal object ApiKeyCipher {
    const val KEY_BYTES = 32
    private const val PREFIX = "v2:"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    fun encrypt(key: ByteArray, plainText: String): String {
        require(key.size == KEY_BYTES)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"))
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val packed = cipher.iv + encrypted
        return PREFIX + java.util.Base64.getEncoder().encodeToString(packed)
    }

    fun decrypt(key: ByteArray, encoded: String): String? {
        if (key.size != KEY_BYTES || !encoded.startsWith(PREFIX)) return null
        return try {
            val packed = java.util.Base64.getDecoder().decode(encoded.removePrefix(PREFIX))
            if (packed.size <= IV_BYTES) return null
            val iv = packed.copyOfRange(0, IV_BYTES)
            val cipherText = packed.copyOfRange(IV_BYTES, packed.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(
                Cipher.DECRYPT_MODE,
                SecretKeySpec(key, "AES"),
                GCMParameterSpec(TAG_BITS, iv),
            )
            String(cipher.doFinal(cipherText), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Reads ciphertext written by the old Keystore implementation. Never creates a key:
 * generating one here is what made previously saved keys permanently unreadable.
 */
internal object LegacyKeystore {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "side_reply_api_key_v1"
    private const val PREFIX = "v1:"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128

    fun decrypt(encoded: String): String? {
        if (!encoded.startsWith(PREFIX)) return null
        return try {
            val key = existingKey() ?: return null
            val packed = AndroidBase64.decode(encoded.removePrefix(PREFIX), AndroidBase64.NO_WRAP)
            if (packed.size <= IV_BYTES) return null
            val iv = packed.copyOfRange(0, IV_BYTES)
            val cipherText = packed.copyOfRange(IV_BYTES, packed.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            String(cipher.doFinal(cipherText), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun existingKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        if (!keyStore.containsAlias(KEY_ALIAS)) return null
        return keyStore.getKey(KEY_ALIAS, null) as? SecretKey
    }
}
