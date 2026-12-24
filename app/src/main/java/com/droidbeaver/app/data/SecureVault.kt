package com.droidbeaver.app.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec

object SecureVault {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ALIAS = "droidbeaver_master_aes_key_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val PREFIX = "ENC_V1:"

    @Volatile
    var keyResetDetected: Boolean = false
        private set

    fun clearKeyResetFlag() {
        keyResetDetected = false
    }

    fun isEncrypted(value: String): Boolean = value.startsWith(PREFIX)

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    fun encrypt(plainText: String): String {
        if (plainText.isEmpty()) return ""
        if (plainText.startsWith(PREFIX)) return plainText
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val combined = ByteArray(iv.size + encrypted.size)
            System.arraycopy(iv, 0, combined, 0, iv.size)
            System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
            PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
        } catch (e: Exception) {
            throw IllegalStateException("Android Keystore encryption failed; refusing to store plaintext secret", e)
        }
    }

    fun decrypt(stored: String): String {
        if (stored.isEmpty()) return ""
        if (!stored.startsWith(PREFIX)) return stored // Seamless migration from legacy plaintext
        return try {
            val raw = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            if (raw.size <= 12) return ""
            val iv = raw.copyOfRange(0, 12)
            val ciphertext = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (e: AEADBadTagException) {
            keyResetDetected = true
            ""
        } catch (e: UnrecoverableKeyException) {
            keyResetDetected = true
            ""
        } catch (e: KeyPermanentlyInvalidatedException) {
            keyResetDetected = true
            ""
        } catch (e: InvalidKeyException) {
            keyResetDetected = true
            ""
        } catch (_: Exception) {
            ""
        }
    }
}

object PinSecurityHelper {
    private const val HASH_PREFIX = "PBKDF2_V1:"
    private const val PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256"
    private const val PBKDF2_ITERATIONS = 210_000
    private const val SALT_BYTES = 16
    private const val KEY_BYTES = 32
    private const val KEY_BITS = KEY_BYTES * 8

    private val URI_CREDENTIALS_REGEX = Regex(
        """(://)([^\s/@:]+):([^\s/@]+)@"""
    )
    private val SECRET_KV_REGEX = Regex(
        """(?i)\b(password|passwd|pwd|secret|token|passphrase|api[_-]?key|access[_-]?token)\s*([=:])\s*(?:"[^"]*"|'[^']*'|[^\s&;,)\]}]+)"""
    )
    private val ANDROID_APP_FILES_PATH_REGEX = Regex(
        """/data/(?:user/\d+|data)/[^/\s]+/files/[^\s"'`,;)\]}]*"""
    )

    fun isPinHash(value: String): Boolean = value.startsWith(HASH_PREFIX)

    fun hashPin(pin: CharArray): String {
        val pinCopy = pin.copyOf()
        val salt = ByteArray(SALT_BYTES)
        SecureRandom().nextBytes(salt)
        val spec = PBEKeySpec(pinCopy, salt, PBKDF2_ITERATIONS, KEY_BITS)
        var derived: ByteArray? = null
        return try {
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            derived = factory.generateSecret(spec).encoded
            val encoder = java.util.Base64.getEncoder()
            "$HASH_PREFIX${encoder.encodeToString(salt)}:${encoder.encodeToString(derived)}"
        } finally {
            pinCopy.fill('\u0000')
            spec.clearPassword()
            derived?.fill(0)
            salt.fill(0)
        }
    }

    fun verifyPinHash(pin: CharArray, storedHash: String): Boolean {
        if (!isPinHash(storedHash)) return false
        val parts = storedHash.removePrefix(HASH_PREFIX).split(':')
        if (parts.size != 2) return false
        val pinCopy = pin.copyOf()
        var salt: ByteArray? = null
        var expected: ByteArray? = null
        var computed: ByteArray? = null
        var spec: PBEKeySpec? = null
        return try {
            val decoder = java.util.Base64.getDecoder()
            salt = decoder.decode(parts[0])
            expected = decoder.decode(parts[1])
            if (salt.size != SALT_BYTES || expected.size != KEY_BYTES) return false
            spec = PBEKeySpec(pinCopy, salt, PBKDF2_ITERATIONS, KEY_BITS)
            val factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM)
            computed = factory.generateSecret(spec).encoded
            MessageDigest.isEqual(computed, expected)
        } catch (_: Exception) {
            false
        } finally {
            pinCopy.fill('\u0000')
            spec?.clearPassword()
            computed?.fill(0)
            expected?.fill(0)
            salt?.fill(0)
        }
    }

    fun redactSecrets(text: String): String {
        if (text.isEmpty()) return text
        var out = URI_CREDENTIALS_REGEX.replace(text) { m ->
            "${m.groupValues[1]}***:***@"
        }
        out = SECRET_KV_REGEX.replace(out) { m ->
            "${m.groupValues[1]}${m.groupValues[2]}***"
        }
        out = ANDROID_APP_FILES_PATH_REGEX.replace(out, "<app-files>")
        return out
    }
}
