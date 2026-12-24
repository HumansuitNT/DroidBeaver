package com.droidbeaver.app.data

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.EnvironmentTag
import com.droidbeaver.app.model.SavedScript
import com.droidbeaver.app.model.SslMode
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class BackupMergeSummary(
    val mergedConnections: List<ConnectionConfig>,
    val mergedScripts: List<SavedScript>,
    val connectionsAdded: Int,
    val connectionsSkipped: Int,
    val connectionsUpdated: Int = 0,
    val scriptsAdded: Int,
    val scriptsSkipped: Int,
    val scriptsUpdated: Int = 0
)

object BackupManager {

    private const val MAGIC_V1 = "DROIDBEAVER_BACKUP_V1:"
    private const val MAGIC_V2 = "DROIDBEAVER_BACKUP_V2:"
    private const val PBKDF2_ITERATIONS_V1 = 65_536
    private const val PBKDF2_ITERATIONS_V2 = 210_000
    private const val MAX_ENCRYPTED_BACKUP_CHARS = 10 * 1024 * 1024

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val chars = password.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, 256)
        var encoded: ByteArray? = null
        return try {
            encoded = factory.generateSecret(spec).encoded
            SecretKeySpec(encoded, "AES")
        } finally {
            chars.fill('\u0000')
            spec.clearPassword()
            encoded?.fill(0)
        }
    }

    internal fun sanitizeSqliteFilePath(rawPath: String, allowedDbDir: File? = null): String {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty() || trimmed.contains('\u0000')) return ""
        return runCatching {
            val canonical = File(trimmed).canonicalFile
            if (allowedDbDir != null) {
                val allowedCanonical = allowedDbDir.canonicalFile
                val allowedPrefix = allowedCanonical.path.trimEnd(File.separatorChar) + File.separatorChar
                if (canonical.path.startsWith(allowedPrefix)) canonical.path else ""
            } else {
                val normalized = canonical.path.replace('\\', '/')
                val parent = canonical.parentFile?.path?.replace('\\', '/').orEmpty()
                val isUnderAppDatabases = parent.endsWith("/files/databases") &&
                    !trimmed.contains("..") &&
                    normalized.startsWith("/")
                if (isUnderAppDatabases) canonical.path else ""
            }
        }.getOrDefault("")
    }

    fun encryptBackup(
        connections: List<ConnectionConfig>,
        scripts: List<SavedScript>,
        masterPassword: String
    ): String {
        require(masterPassword.length >= 8) { "Мастер-пароль должен быть не короче 8 символов" }
        val root = JSONObject().apply {
            put("connections", JSONArray().apply {
                connections.forEach { c ->
                    val effectiveSsl = c.effectiveSslMode()
                    put(
                        JSONObject().apply {
                            put("id", c.id)
                            put("name", c.name)
                            put("type", c.type.name)
                            put("host", c.host)
                            put("port", c.port)
                            put("database", c.database)
                            put("username", c.username)
                            put("password", c.password)
                            put("filePath", c.filePath)
                            put("useSsl", effectiveSsl != SslMode.DISABLE)
                            put("sslMode", effectiveSsl.name)
                            put("readOnly", c.readOnly)
                            put("envTag", c.envTag.name)
                            put("useSsh", c.useSsh)
                            put("sshHost", c.sshHost)
                            put("sshPort", c.sshPort)
                            put("sshUsername", c.sshUsername)
                            put("sshPassword", c.sshPassword)
                            put("sshPrivateKey", c.sshPrivateKey)
                        }
                    )
                }
            })
            put("scripts", JSONArray().apply {
                scripts.forEach { s ->
                    put(
                        JSONObject().apply {
                            put("id", s.id)
                            put("title", s.title)
                            put("sql", s.sql)
                            put("updatedAt", s.updatedAt)
                        }
                    )
                }
            })
        }

        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            deriveKey(masterPassword, salt, PBKDF2_ITERATIONS_V2),
            GCMParameterSpec(128, iv)
        )
        val encrypted = cipher.doFinal(root.toString().toByteArray(Charsets.UTF_8))

        val combined = ByteArray(salt.size + iv.size + encrypted.size)
        System.arraycopy(salt, 0, combined, 0, salt.size)
        System.arraycopy(iv, 0, combined, salt.size, iv.size)
        System.arraycopy(encrypted, 0, combined, salt.size + iv.size, encrypted.size)
        return MAGIC_V2 + java.util.Base64.getEncoder().encodeToString(combined)
    }

    fun decryptBackup(
        encryptedContent: String,
        masterPassword: String,
        context: Context? = null
    ): Result<Pair<List<ConnectionConfig>, List<SavedScript>>> = runCatching {
        require(encryptedContent.length <= MAX_ENCRYPTED_BACKUP_CHARS) {
            "Файл бэкапа превышает максимальный размер 10 МБ"
        }
        val trimmed = encryptedContent.trim().removePrefix("\uFEFF")
        val (payload, iterations) = when {
            trimmed.startsWith(MAGIC_V2) -> trimmed.removePrefix(MAGIC_V2) to PBKDF2_ITERATIONS_V2
            trimmed.startsWith(MAGIC_V1) -> trimmed.removePrefix(MAGIC_V1) to PBKDF2_ITERATIONS_V1
            else -> throw IllegalArgumentException("Неверный формат файла бэкапа DroidBeaver")
        }
        val raw = java.util.Base64.getMimeDecoder().decode(payload)
        require(raw.size > 28) { "Повреждённый файл бэкапа" }

        val salt = raw.copyOfRange(0, 16)
        val iv = raw.copyOfRange(16, 28)
        val ciphertext = raw.copyOfRange(28, raw.size)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            deriveKey(masterPassword, salt, iterations),
            GCMParameterSpec(128, iv)
        )
        val plain = try {
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (e: AEADBadTagException) {
            throw IllegalArgumentException("Неверный пароль / Wrong password", e)
        }
        val root = JSONObject(plain)
        val allowedSqliteDir = context?.let { File(it.filesDir, "databases") }

        val conns = mutableListOf<ConnectionConfig>()
        val cArr = root.optJSONArray("connections") ?: JSONArray()
        for (i in 0 until cArr.length()) {
            val o = cArr.optJSONObject(i) ?: continue
            val type = runCatching { DatabaseType.valueOf(o.optString("type", "SQLITE")) }.getOrDefault(DatabaseType.SQLITE)
            val legacyUseSsl = o.optBoolean("useSsl", false)
            val rawSslMode = o.optString("sslMode", "")
            val sslMode = if (rawSslMode.isNotBlank()) {
                runCatching { SslMode.valueOf(rawSslMode) }
                    .getOrDefault(if (legacyUseSsl) SslMode.VERIFY_FULL else SslMode.DISABLE)
            } else {
                if (legacyUseSsl) SslMode.VERIFY_FULL else SslMode.DISABLE
            }
            val safeFilePath = if (type == DatabaseType.SQLITE) {
                sanitizeSqliteFilePath(o.optString("filePath", ""), allowedSqliteDir)
            } else {
                ""
            }
            conns.add(
                ConnectionConfig(
                    id = o.optString("id"),
                    name = o.optString("name", "DB"),
                    type = type,
                    host = o.optString("host", "127.0.0.1"),
                    port = o.optInt("port", type.defaultPort),
                    database = o.optString("database", ""),
                    username = o.optString("username", ""),
                    password = o.optString("password", ""),
                    filePath = safeFilePath,
                    useSsl = sslMode != SslMode.DISABLE,
                    sslMode = sslMode,
                    readOnly = o.optBoolean("readOnly", false),
                    envTag = runCatching { EnvironmentTag.valueOf(o.optString("envTag", "NONE")) }.getOrDefault(EnvironmentTag.NONE),
                    useSsh = o.optBoolean("useSsh", false),
                    sshHost = o.optString("sshHost", ""),
                    sshPort = o.optInt("sshPort", 22),
                    sshUsername = o.optString("sshUsername", ""),
                    sshPassword = o.optString("sshPassword", ""),
                    sshPrivateKey = o.optString("sshPrivateKey", "")
                )
            )
        }

        val scripts = mutableListOf<SavedScript>()
        val sArr = root.optJSONArray("scripts") ?: JSONArray()
        for (i in 0 until sArr.length()) {
            val o = sArr.optJSONObject(i) ?: continue
            scripts.add(
                SavedScript(
                    id = o.optString("id"),
                    title = o.optString("title", "Script"),
                    sql = o.optString("sql", ""),
                    updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
                )
            )
        }
        conns to scripts
    }

    fun mergeBackup(
        existingConnections: List<ConnectionConfig>,
        existingScripts: List<SavedScript>,
        importedConnections: List<ConnectionConfig>,
        importedScripts: List<SavedScript>,
        overwriteExisting: Boolean = false
    ): BackupMergeSummary {
        val connMap = existingConnections.associateBy { it.id }.toMutableMap()
        var connsAdded = 0
        var connsSkipped = 0
        var connsUpdated = 0
        for (c in importedConnections) {
            if (c.id !in connMap) {
                connMap[c.id] = c
                connsAdded++
            } else if (overwriteExisting) {
                connMap[c.id] = c
                connsUpdated++
            } else {
                connsSkipped++
            }
        }

        val scriptMap = existingScripts.associateBy { it.id }.toMutableMap()
        var scriptsAdded = 0
        var scriptsSkipped = 0
        var scriptsUpdated = 0
        for (s in importedScripts) {
            if (s.id !in scriptMap) {
                scriptMap[s.id] = s
                scriptsAdded++
            } else if (overwriteExisting) {
                scriptMap[s.id] = s
                scriptsUpdated++
            } else {
                scriptsSkipped++
            }
        }

        return BackupMergeSummary(
            mergedConnections = connMap.values.toList(),
            mergedScripts = scriptMap.values.toList(),
            connectionsAdded = connsAdded,
            connectionsSkipped = connsSkipped,
            connectionsUpdated = connsUpdated,
            scriptsAdded = scriptsAdded,
            scriptsSkipped = scriptsSkipped,
            scriptsUpdated = scriptsUpdated
        )
    }

    fun cleanupOldBackupFiles(context: Context) {
        val dir = File(context.cacheDir, "exports")
        if (!dir.exists()) return
        dir.listFiles { f -> f.isFile && f.name.endsWith(".dbb", ignoreCase = true) }?.forEach { file ->
            runCatching { file.delete() }
        }
    }

    fun shareEncryptedBackup(context: Context, encryptedText: String): Result<Unit> = runCatching {
        val dir = File(context.cacheDir, "exports")
        if (!dir.exists()) dir.mkdirs()
        cleanupOldBackupFiles(context)
        val file = File(dir, "droidbeaver_backup_${System.currentTimeMillis()}.dbb")
        file.writeText(encryptedText, Charsets.UTF_8)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(Intent.createChooser(intent, "Сохранить зашифрованный бэкап").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}
