package com.droidbeaver.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.droidbeaver.app.engine.DemoDatabaseSeeder
import com.droidbeaver.app.model.AppSettings
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.QueryHistoryItem
import com.droidbeaver.app.model.SavedScript
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class ConnectionStorage(private val context: Context) {

    private val prefs = context.getSharedPreferences("droidbeaver_prefs", Context.MODE_PRIVATE)

    fun loadConnections(): List<ConnectionConfig> {
        val initialized = prefs.getBoolean(KEY_INITIALIZED, false)
        val raw = prefs.getString(KEY_CONNECTIONS, null)
        val list = if (raw.isNullOrBlank()) mutableListOf() else parseConnections(raw).toMutableList()

        if (!initialized && list.isEmpty()) {
            val demoFile = DemoDatabaseSeeder.ensureDemoDatabase(context)
            list.add(
                ConnectionConfig(
                    name = "Demo Shop (SQLite)",
                    type = DatabaseType.SQLITE,
                    filePath = demoFile.absolutePath
                )
            )
            saveConnections(list)
            prefs.edit().putBoolean(KEY_INITIALIZED, true).apply()
        } else if (raw != null && !raw.contains("ENC_V1:") && list.any { it.password.isNotEmpty() }) {
            // Auto-migrate legacy plaintext passwords into Android Keystore AES-256-GCM
            saveConnections(list)
        }
        return list
    }

    fun saveConnections(connections: List<ConnectionConfig>) {
        val arr = JSONArray()
        connections.forEach { c ->
            arr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("name", c.name)
                    put("type", c.type.name)
                    put("host", c.host)
                    put("port", c.port)
                    put("database", c.database)
                    put("username", c.username)
                    put("password", SecureVault.encrypt(c.password))
                    put("filePath", c.filePath)
                    put("useSsl", c.useSsl)
                    put("readOnly", c.readOnly)
                    put("envTag", c.envTag.name)
                    put("useSsh", c.useSsh)
                    put("sshHost", c.sshHost)
                    put("sshPort", c.sshPort)
                    put("sshUsername", c.sshUsername)
                    put("sshPassword", SecureVault.encrypt(c.sshPassword))
                    put("sshPrivateKey", SecureVault.encrypt(c.sshPrivateKey))
                    put("createdAt", c.createdAt)
                }
            )
        }
        prefs.edit().putString(KEY_CONNECTIONS, arr.toString()).apply()
    }

    private fun parseConnections(raw: String): List<ConnectionConfig> {
        val out = mutableListOf<ConnectionConfig>()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return out
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val type = runCatching { DatabaseType.valueOf(obj.optString("type", "SQLITE")) }
                .getOrDefault(DatabaseType.SQLITE)
            out.add(
                ConnectionConfig(
                    id = obj.optString("id"),
                    name = obj.optString("name", "Без названия"),
                    type = type,
                    host = obj.optString("host", "10.0.2.2"),
                    port = obj.optInt("port", type.defaultPort),
                    database = obj.optString("database", ""),
                    username = obj.optString("username", ""),
                    password = SecureVault.decrypt(obj.optString("password", "")),
                    filePath = obj.optString("filePath", ""),
                    useSsl = obj.optBoolean("useSsl", false),
                    readOnly = obj.optBoolean("readOnly", false),
                    envTag = runCatching {
                        com.droidbeaver.app.model.EnvironmentTag.valueOf(obj.optString("envTag", "NONE"))
                    }.getOrDefault(com.droidbeaver.app.model.EnvironmentTag.NONE),
                    useSsh = obj.optBoolean("useSsh", false),
                    sshHost = obj.optString("sshHost", ""),
                    sshPort = obj.optInt("sshPort", 22),
                    sshUsername = obj.optString("sshUsername", ""),
                    sshPassword = SecureVault.decrypt(obj.optString("sshPassword", "")),
                    sshPrivateKey = SecureVault.decrypt(obj.optString("sshPrivateKey", "")),
                    createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                )
            )
        }
        return out
    }

    fun loadHistory(): List<QueryHistoryItem> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        val out = mutableListOf<QueryHistoryItem>()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return out
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            out.add(
                QueryHistoryItem(
                    id = obj.optString("id"),
                    connectionId = obj.optString("connectionId"),
                    sql = obj.optString("sql"),
                    timestamp = obj.optLong("timestamp"),
                    executionTimeMs = obj.optLong("executionTimeMs"),
                    success = obj.optBoolean("success", true),
                    summary = obj.optString("summary", "")
                )
            )
        }
        return out
    }

    fun addHistoryItem(item: QueryHistoryItem): List<QueryHistoryItem> {
        val updated = (listOf(item) + loadHistory()).take(80)
        val arr = JSONArray()
        updated.forEach { h ->
            arr.put(
                JSONObject().apply {
                    put("id", h.id)
                    put("connectionId", h.connectionId)
                    put("sql", h.sql)
                    put("timestamp", h.timestamp)
                    put("executionTimeMs", h.executionTimeMs)
                    put("success", h.success)
                    put("summary", h.summary)
                }
            )
        }
        prefs.edit().putString(KEY_HISTORY, arr.toString()).apply()
        return updated
    }

    fun loadSavedScripts(): List<SavedScript> {
        val raw = prefs.getString(KEY_SCRIPTS, null) ?: return emptyList()
        val out = mutableListOf<SavedScript>()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return out
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            out.add(
                SavedScript(
                    id = obj.optString("id"),
                    title = obj.optString("title", "Скрипт"),
                    sql = obj.optString("sql", ""),
                    updatedAt = obj.optLong("updatedAt", System.currentTimeMillis())
                )
            )
        }
        return out
    }

    fun saveScripts(scripts: List<SavedScript>) {
        val arr = JSONArray()
        scripts.forEach { s ->
            arr.put(
                JSONObject().apply {
                    put("id", s.id)
                    put("title", s.title)
                    put("sql", s.sql)
                    put("updatedAt", s.updatedAt)
                }
            )
        }
        prefs.edit().putString(KEY_SCRIPTS, arr.toString()).apply()
    }

    fun loadSettings(): AppSettings {
        return AppSettings(
            darkTheme = prefs.getBoolean(KEY_DARK_THEME, true),
            fontSizeSp = prefs.getInt(KEY_FONT_SIZE, 12).coerceIn(10, 18),
            lockEnabled = prefs.getBoolean(KEY_LOCK_ENABLED, false),
            pinCode = SecureVault.decrypt(prefs.getString(KEY_PIN_CODE, "") ?: "")
        )
    }

    fun saveSettings(settings: AppSettings) {
        prefs.edit()
            .putBoolean(KEY_DARK_THEME, settings.darkTheme)
            .putInt(KEY_FONT_SIZE, settings.fontSizeSp)
            .putBoolean(KEY_LOCK_ENABLED, settings.lockEnabled)
            .putString(KEY_PIN_CODE, SecureVault.encrypt(settings.pinCode))
            .apply()
    }

    fun importSqliteFromUri(uri: Uri): Result<File> = runCatching {
        val dbDir = File(context.filesDir, "databases")
        if (!dbDir.exists()) dbDir.mkdirs()

        var displayName = "imported_${System.currentTimeMillis()}.db"
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                val found = cursor.getString(idx)
                if (!found.isNullOrBlank()) displayName = found
            }
        }

        val target = File(dbDir, displayName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: error("Не удалось открыть выбранный файл")

        target
    }

    companion object {
        private const val KEY_INITIALIZED = "initialized_demo"
        private const val KEY_CONNECTIONS = "connections_json"
        private const val KEY_HISTORY = "history_json"
        private const val KEY_SCRIPTS = "saved_scripts_json"
        private const val KEY_DARK_THEME = "settings_dark_theme"
        private const val KEY_FONT_SIZE = "settings_font_size"
        private const val KEY_LOCK_ENABLED = "settings_lock_enabled"
        private const val KEY_PIN_CODE = "settings_pin_code"
    }
}
