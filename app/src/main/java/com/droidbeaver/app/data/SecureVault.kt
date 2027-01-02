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
    private const val IV_BYTES = 12
    private const val TAG_BYTES = 16
    private const val MIN_COMBINED_BYTES = IV_BYTES + TAG_BYTES

    private val keyLock = Any()

    sealed class DecryptOutcome {
        data class Plaintext(val value: String) : DecryptOutcome()
        data class LegacyPlaintext(val value: String) : DecryptOutcome()
        data object Failed : DecryptOutcome()
    }

    @Volatile
    var keyResetDetected: Boolean = false
        private set

    fun clearKeyResetFlag() {
        keyResetDetected = false
    }

    fun isEncryptedBlob(value: String): Boolean = value.startsWith(PREFIX)

    fun isEncrypted(value: String): Boolean = isEncryptedBlob(value)

    private fun handleCorruptKeyLocked(ks: KeyStore) {
        runCatching { ks.deleteEntry(KEY_ALIAS) }
        keyResetDetected = true
    }

    private fun deleteMasterKey() = synchronized(keyLock) {
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            ks.deleteEntry(KEY_ALIAS)
        }
        keyResetDetected = true
    }

    private fun generateNewKey(): SecretKey {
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

    private fun getOrCreateKey(allowReset: Boolean = true): SecretKey = synchronized(keyLock) {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = try {
            ks.getKey(KEY_ALIAS, null) as? SecretKey
        } catch (e: UnrecoverableKeyException) {
            handleCorruptKeyLocked(ks)
            if (!allowReset) throw e
            null
        } catch (e: KeyPermanentlyInvalidatedException) {
            handleCorruptKeyLocked(ks)
            if (!allowReset) throw e
            null
        } catch (e: InvalidKeyException) {
            handleCorruptKeyLocked(ks)
            if (!allowReset) throw e
            null
        }
        if (existing != null) return existing
        if (!allowReset) {
            throw UnrecoverableKeyException("Android Keystore master key is missing")
        }
        generateNewKey()
    }

    private fun encryptBytes(plainBytes: ByteArray, key: SecretKey): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
        require(iv.size == IV_BYTES) { "Unexpected GCM IV length: ${iv.size}" }
        val encrypted = cipher.doFinal(plainBytes)
        val combined = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, combined, 0, iv.size)
        System.arraycopy(encrypted, 0, combined, iv.size, encrypted.size)
        return PREFIX + Base64.encodeToString(combined, Base64.NO_WRAP)
    }

    fun encrypt(plainText: String): String {
        if (plainText.isEmpty()) return ""
        val plainBytes = plainText.toByteArray(Charsets.UTF_8)
        return try {
            try {
                encryptBytes(plainBytes, getOrCreateKey(allowReset = true))
            } catch (_: UnrecoverableKeyException) {
                deleteMasterKey()
                encryptBytes(plainBytes, getOrCreateKey(allowReset = true))
            } catch (_: KeyPermanentlyInvalidatedException) {
                deleteMasterKey()
                encryptBytes(plainBytes, getOrCreateKey(allowReset = true))
            } catch (_: InvalidKeyException) {
                deleteMasterKey()
                encryptBytes(plainBytes, getOrCreateKey(allowReset = true))
            }
        } catch (e: Exception) {
            throw IllegalStateException("Android Keystore encryption failed; refusing to store plaintext secret", e)
        } finally {
            plainBytes.fill(0)
        }
    }

    fun decryptDetailed(stored: String): DecryptOutcome {
        if (stored.isEmpty()) return DecryptOutcome.Plaintext("")
        if (!isEncryptedBlob(stored)) return DecryptOutcome.LegacyPlaintext(stored)
        return try {
            val raw = Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
            if (raw.size <= MIN_COMBINED_BYTES) return DecryptOutcome.Failed
            val iv = raw.copyOfRange(0, IV_BYTES)
            if (iv.size != IV_BYTES) return DecryptOutcome.Failed
            val ciphertext = raw.copyOfRange(IV_BYTES, raw.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(allowReset = false), GCMParameterSpec(128, iv))
            val plainBytes = cipher.doFinal(ciphertext)
            try {
                DecryptOutcome.Plaintext(String(plainBytes, Charsets.UTF_8))
            } finally {
                plainBytes.fill(0)
            }
        } catch (_: AEADBadTagException) {
            keyResetDetected = true
            DecryptOutcome.Failed
        } catch (_: UnrecoverableKeyException) {
            deleteMasterKey()
            DecryptOutcome.Failed
        } catch (_: KeyPermanentlyInvalidatedException) {
            deleteMasterKey()
            DecryptOutcome.Failed
        } catch (_: InvalidKeyException) {
            deleteMasterKey()
            DecryptOutcome.Failed
        } catch (_: Exception) {
            DecryptOutcome.Failed
        }
    }

    fun decrypt(stored: String): String {
        return when (val outcome = decryptDetailed(stored)) {
            is DecryptOutcome.Plaintext -> outcome.value
            is DecryptOutcome.LegacyPlaintext -> outcome.value
            DecryptOutcome.Failed -> ""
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

    private val PEM_PRIVATE_KEY_REGEX = Regex(
        """-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----"""
    )
    private val PEM_PRIVATE_KEY_TRUNCATED_REGEX = Regex(
        """-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*$"""
    )
    // Matches authority credentials up to the last '@' before path query/fragment/whitespace,
    // covering empty-user URIs (redis://:secret@host) and passwords containing '@' or '/'.
    private val URI_CREDENTIALS_REGEX = Regex(
        """(://)([^\s?#"'<>)\]}]*@)"""
    )
    private val AUTH_HEADER_REGEX = Regex(
        """(?i)\b(authorization)\s*:\s*(bearer|basic)\s+[^\s,;'"\])}]+"""
    )
    private val REDIS_AUTH_REGEX = Regex(
        """(?i)\b(AUTH)[ \t]+(?!(?:failed|required|error|method|mode|type|header|token)\b)(?:"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[^\s&;,)\]}]+)(?:[ \t]+(?:"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[^\s&;,)\]}]+))?"""
    )
    private val JSON_SECRET_REGEX = Regex(
        """(?i)"([a-z0-9_-]*(?:password|passwd|pwd|secret|token|passphrase|api[_-]?key|access[_-]?token|secret[_-]?key|private[_-]?key))"\s*:\s*(?:"(?:\\.|[^"\\])*"|[^,\s}\]]+)"""
    )
    private val SECRET_KV_REGEX = Regex(
        """(?i)\b([a-z0-9_-]*(?:password|passwd|pwd|secret|token|passphrase|api[_-]?key|access[_-]?token|secret[_-]?key|private[_-]?key))\s*([=:])\s*(?:"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|[^\s&;,)\]}]+)"""
    )
    private val ANDROID_APP_PATH_REGEX = Regex(
        """/data/(?:user/\d+|data)/[^/\s]+/(files|cache|databases|shared_prefs|no_backup)(?:/[^\s"'`,;)\]}]*)?"""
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
        var out = PEM_PRIVATE_KEY_REGEX.replace(text, "<redacted-private-key>")
        out = PEM_PRIVATE_KEY_TRUNCATED_REGEX.replace(out, "<redacted-private-key>")
        out = URI_CREDENTIALS_REGEX.replace(out) { m ->
            "${m.groupValues[1]}***:***@"
        }
        out = AUTH_HEADER_REGEX.replace(out) { m ->
            "${m.groupValues[1]}: ${m.groupValues[2]} ***"
        }
        out = REDIS_AUTH_REGEX.replace(out) { m ->
            "${m.groupValues[1]} ***"
        }
        out = JSON_SECRET_REGEX.replace(out) { m ->
            "\"${m.groupValues[1]}\": \"***\""
        }
        out = SECRET_KV_REGEX.replace(out) { m ->
            "${m.groupValues[1]}${m.groupValues[2]}***"
        }
        out = ANDROID_APP_PATH_REGEX.replace(out) { m ->
            when (m.groupValues[1]) {
                "files" -> "<app-files>"
                "cache" -> "<app-cache>"
                "databases" -> "<app-databases>"
                "shared_prefs" -> "<app-shared-prefs>"
                "no_backup" -> "<app-no-backup>"
                else -> "<app-internal>"
            }
        }
        return out
    }
}
