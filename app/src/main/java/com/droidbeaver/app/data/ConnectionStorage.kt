package com.droidbeaver.app.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.provider.Settings
import com.droidbeaver.app.engine.DemoDatabaseSeeder
import com.droidbeaver.app.engine.KnownHostStore
import com.droidbeaver.app.model.AccentPreset
import com.droidbeaver.app.model.AppLanguage
import com.droidbeaver.app.model.AppSettings
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.DeleteConfirmMode
import com.droidbeaver.app.model.EnvironmentTag
import com.droidbeaver.app.model.KnownHostEntry
import com.droidbeaver.app.model.LiquidGlassStyle
import com.droidbeaver.app.model.LiquidMotionPreset
import com.droidbeaver.app.model.QueryHistoryItem
import com.droidbeaver.app.model.RowDensity
import com.droidbeaver.app.model.SavedFilterPreset
import com.droidbeaver.app.model.SavedScript
import com.droidbeaver.app.model.SearchOperator
import com.droidbeaver.app.model.SslMode
import com.droidbeaver.app.model.ThemeMode
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

class ConnectionStorage(private val context: Context) : KnownHostStore {

    private val prefs = context.getSharedPreferences("droidbeaver_prefs", Context.MODE_PRIVATE)
    private val historyLock = Any()
    private val secretBlobLock = Any()
    private val undecryptableSecretBlobs = mutableMapOf<String, String>()

    fun hasUndecryptableSecret(connectionId: String, field: String? = null): Boolean =
        synchronized(secretBlobLock) {
            if (field != null) {
                undecryptableSecretBlobs.containsKey("$connectionId:$field")
            } else {
                undecryptableSecretBlobs.keys.any { it.startsWith("$connectionId:") }
            }
        }

    fun clearPreservedSecret(connectionId: String, field: String) {
        synchronized(secretBlobLock) {
            undecryptableSecretBlobs.remove("$connectionId:$field")
        }
    }

    private fun encodeSecret(connectionId: String, field: String, plainValue: String): String {
        if (plainValue.isNotEmpty()) {
            if (connectionId.isNotBlank()) {
                synchronized(secretBlobLock) {
                    undecryptableSecretBlobs.remove("$connectionId:$field")
                }
            }
            return SecureVault.encrypt(plainValue)
        }
        if (connectionId.isNotBlank()) {
            val preserved = synchronized(secretBlobLock) {
                undecryptableSecretBlobs["$connectionId:$field"]
            }
            if (!preserved.isNullOrEmpty()) return preserved
        }
        return ""
    }

    private fun decodeSecret(
        connectionId: String,
        field: String,
        rawValue: String,
        freshUndecryptable: MutableMap<String, String>
    ): Pair<String, Boolean> {
        return when (val outcome = SecureVault.decryptDetailed(rawValue)) {
            is SecureVault.DecryptOutcome.Plaintext -> outcome.value to false
            is SecureVault.DecryptOutcome.LegacyPlaintext -> outcome.value to outcome.value.isNotEmpty()
            SecureVault.DecryptOutcome.Failed -> {
                if (connectionId.isNotBlank() && SecureVault.isEncryptedBlob(rawValue)) {
                    freshUndecryptable["$connectionId:$field"] = rawValue
                }
                "" to false
            }
        }
    }

    fun loadConnections(): List<ConnectionConfig> {
        val initialized = prefs.getBoolean(KEY_INITIALIZED, false)
        val raw = prefs.getString(KEY_CONNECTIONS, null)
        val (list, needsEncryptionMigration) = if (raw.isNullOrBlank()) {
            synchronized(secretBlobLock) { undecryptableSecretBlobs.clear() }
            mutableListOf<ConnectionConfig>() to false
        } else {
            parseConnectionsWithMigrationCheck(raw)
        }

        if (!initialized && list.isEmpty()) {
            val demoFile = DemoDatabaseSeeder.ensureDemoDatabase(context)
            list.add(
                ConnectionConfig(
                    name = "Demo Shop (SQLite)",
                    type = DatabaseType.SQLITE,
                    filePath = demoFile.absolutePath,
                    envTag = EnvironmentTag.LOCAL
                )
            )
            saveConnections(list)
            prefs.edit().putBoolean(KEY_INITIALIZED, true).apply()
        } else if (needsEncryptionMigration) {
            runCatching { saveConnections(list) }
        }
        return list
    }

    fun saveConnections(connections: List<ConnectionConfig>) {
        val activeIds = connections.mapNotNullTo(mutableSetOf()) { it.id.takeIf(String::isNotBlank) }
        val arr = JSONArray()
        connections.forEach { c ->
            val effectiveSsl = c.effectiveSslMode()
            arr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("name", c.name)
                    put("type", c.type.name)
                    put("host", c.host)
                    put("port", c.port)
                    put("database", c.database)
                    put("username", c.username)
                    put("password", encodeSecret(c.id, "password", c.password))
                    put("filePath", c.filePath)
                    put("useSsl", effectiveSsl != SslMode.DISABLE)
                    put("sslMode", effectiveSsl.name)
                    put("readOnly", c.readOnly)
                    put("envTag", c.envTag.name)
                    put("useSsh", c.useSsh)
                    put("sshHost", c.sshHost)
                    put("sshPort", c.sshPort)
                    put("sshUsername", c.sshUsername)
                    put("sshPassword", encodeSecret(c.id, "sshPassword", c.sshPassword))
                    put("sshPrivateKey", encodeSecret(c.id, "sshPrivateKey", c.sshPrivateKey))
                    put("createdAt", c.createdAt)
                }
            )
        }
        synchronized(secretBlobLock) {
            undecryptableSecretBlobs.keys.removeAll { key ->
                key.substringBeforeLast(':') !in activeIds
            }
        }
        prefs.edit().putString(KEY_CONNECTIONS, arr.toString()).apply()
    }

    private fun parseConnectionsWithMigrationCheck(raw: String): Pair<MutableList<ConnectionConfig>, Boolean> {
        val out = mutableListOf<ConnectionConfig>()
        val freshUndecryptable = mutableMapOf<String, String>()
        var hasUnencryptedSecret = false
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return out to false
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id")
            val type = runCatching { DatabaseType.valueOf(obj.optString("type", "SQLITE")) }
                .getOrDefault(DatabaseType.SQLITE)
            val rawPassword = obj.optString("password", "")
            val rawSshPassword = obj.optString("sshPassword", "")
            val rawSshPrivateKey = obj.optString("sshPrivateKey", "")
            val (password, pwLegacy) = decodeSecret(id, "password", rawPassword, freshUndecryptable)
            val (sshPassword, sshPwLegacy) = decodeSecret(id, "sshPassword", rawSshPassword, freshUndecryptable)
            val (sshPrivateKey, sshKeyLegacy) = decodeSecret(id, "sshPrivateKey", rawSshPrivateKey, freshUndecryptable)
            if (pwLegacy || sshPwLegacy || sshKeyLegacy) {
                hasUnencryptedSecret = true
            }
            val legacyUseSsl = obj.optBoolean("useSsl", false)
            val rawSslMode = obj.optString("sslMode", "")
            val sslMode = if (rawSslMode.isNotBlank()) {
                runCatching { SslMode.valueOf(rawSslMode) }
                    .getOrDefault(if (legacyUseSsl) SslMode.VERIFY_FULL else SslMode.DISABLE)
            } else {
                if (legacyUseSsl) SslMode.VERIFY_FULL else SslMode.DISABLE
            }
            out.add(
                ConnectionConfig(
                    id = id,
                    name = obj.optString("name", "Без названия"),
                    type = type,
                    host = obj.optString("host", "10.0.2.2"),
                    port = obj.optInt("port", type.defaultPort),
                    database = obj.optString("database", ""),
                    username = obj.optString("username", ""),
                    password = password,
                    filePath = obj.optString("filePath", ""),
                    useSsl = sslMode != SslMode.DISABLE,
                    sslMode = sslMode,
                    readOnly = obj.optBoolean("readOnly", false),
                    envTag = runCatching { EnvironmentTag.valueOf(obj.optString("envTag", "NONE")) }
                        .getOrDefault(EnvironmentTag.NONE),
                    useSsh = obj.optBoolean("useSsh", false),
                    sshHost = obj.optString("sshHost", ""),
                    sshPort = obj.optInt("sshPort", 22),
                    sshUsername = obj.optString("sshUsername", ""),
                    sshPassword = sshPassword,
                    sshPrivateKey = sshPrivateKey,
                    createdAt = obj.optLong("createdAt", System.currentTimeMillis())
                )
            )
        }
        synchronized(secretBlobLock) {
            undecryptableSecretBlobs.clear()
            undecryptableSecretBlobs.putAll(freshUndecryptable)
        }
        return out to hasUnencryptedSecret
    }

    fun loadHistory(): List<QueryHistoryItem> {
        val raw = prefs.getString(KEY_HISTORY, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        val json = SecureVault.decrypt(raw)
        if (!SecureVault.isEncrypted(raw) && json.isNotBlank()) {
            runCatching { prefs.edit().putString(KEY_HISTORY, SecureVault.encrypt(json)).apply() }
        }
        val out = mutableListOf<QueryHistoryItem>()
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return out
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

    fun addHistoryItem(item: QueryHistoryItem, limit: Int = 100): List<QueryHistoryItem> = synchronized(historyLock) {
        val updated = (listOf(item) + loadHistory()).take(limit.coerceIn(10, 500))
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
        prefs.edit().putString(KEY_HISTORY, SecureVault.encrypt(arr.toString())).apply()
        updated
    }

    fun clearHistory() = synchronized(historyLock) {
        prefs.edit().remove(KEY_HISTORY).apply()
    }

    fun loadSavedScripts(): List<SavedScript> {
        val raw = prefs.getString(KEY_SCRIPTS, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        val json = SecureVault.decrypt(raw)
        if (!SecureVault.isEncrypted(raw) && json.isNotBlank()) {
            runCatching { prefs.edit().putString(KEY_SCRIPTS, SecureVault.encrypt(json)).apply() }
        }
        val out = mutableListOf<SavedScript>()
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return out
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
        prefs.edit().putString(KEY_SCRIPTS, SecureVault.encrypt(arr.toString())).apply()
    }

    fun loadFilterPresets(): List<SavedFilterPreset> {
        val raw = prefs.getString(KEY_FILTER_PRESETS, null) ?: return emptyList()
        if (raw.isBlank()) return emptyList()
        val json = when (val outcome = SecureVault.decryptDetailed(raw)) {
            is SecureVault.DecryptOutcome.Plaintext -> outcome.value
            is SecureVault.DecryptOutcome.LegacyPlaintext -> {
                if (outcome.value.isNotBlank()) {
                    runCatching { prefs.edit().putString(KEY_FILTER_PRESETS, SecureVault.encrypt(outcome.value)).apply() }
                }
                outcome.value
            }
            SecureVault.DecryptOutcome.Failed -> return emptyList()
        }
        val out = mutableListOf<SavedFilterPreset>()
        val arr = runCatching { JSONArray(json) }.getOrNull() ?: return out
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val colsArr = o.optJSONArray("searchColumns") ?: JSONArray()
            val cols = (0 until colsArr.length()).mapNotNull { colsArr.optString(it).takeIf { s -> s.isNotBlank() } }
            out.add(
                SavedFilterPreset(
                    id = o.optString("id"),
                    tableName = o.optString("tableName", ""),
                    title = o.optString("title", "Пресет"),
                    searchText = o.optString("searchText", ""),
                    searchColumns = cols,
                    searchOperator = runCatching { SearchOperator.valueOf(o.optString("searchOperator", "CONTAINS")) }
                        .getOrDefault(SearchOperator.CONTAINS),
                    filterWhere = o.optString("filterWhere", "")
                )
            )
        }
        return out
    }

    fun saveFilterPresets(presets: List<SavedFilterPreset>) {
        val arr = JSONArray()
        presets.forEach { p ->
            arr.put(
                JSONObject().apply {
                    put("id", p.id)
                    put("tableName", p.tableName)
                    put("title", p.title)
                    put("searchText", p.searchText)
                    put("searchColumns", JSONArray(p.searchColumns))
                    put("searchOperator", p.searchOperator.name)
                    put("filterWhere", p.filterWhere)
                }
            )
        }
        prefs.edit().putString(KEY_FILTER_PRESETS, SecureVault.encrypt(arr.toString())).apply()
    }

    fun hasPin(): Boolean {
        val stored = prefs.getString(KEY_PIN_CODE, "").orEmpty()
        if (stored.isBlank()) return false
        if (PinSecurityHelper.isPinHash(stored)) return true
        val legacyPlain = SecureVault.decrypt(stored)
        if (legacyPlain.isEmpty()) return false
        val chars = legacyPlain.toCharArray()
        try {
            savePinHash(chars)
        } finally {
            chars.fill('\u0000')
        }
        return true
    }

    fun savePinHash(pin: CharArray) {
        if (pin.isEmpty()) {
            clearPin()
            return
        }
        val hash = PinSecurityHelper.hashPin(pin)
        prefs.edit().putString(KEY_PIN_CODE, hash).commit()
        resetPinFailures()
    }

    fun clearPin() {
        prefs.edit().remove(KEY_PIN_CODE).commit()
        resetPinFailures()
    }

    fun verifyPin(pin: CharArray): Boolean {
        val stored = prefs.getString(KEY_PIN_CODE, "").orEmpty()
        if (stored.isBlank()) return false
        if (PinSecurityHelper.isPinHash(stored)) {
            return PinSecurityHelper.verifyPinHash(pin, stored)
        }
        val legacyPlain = SecureVault.decrypt(stored)
        if (legacyPlain.isEmpty()) return false
        val legacyChars = legacyPlain.toCharArray()
        val migratedHash = try {
            PinSecurityHelper.hashPin(legacyChars)
        } finally {
            legacyChars.fill('\u0000')
        }
        prefs.edit().putString(KEY_PIN_CODE, migratedHash).commit()
        return PinSecurityHelper.verifyPinHash(pin, migratedHash)
    }

    private fun readBootCount(): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    private fun clearLockoutWindow() {
        prefs.edit()
            .remove(KEY_PIN_LOCKOUT_SET_ELAPSED)
            .remove(KEY_PIN_LOCKOUT_UNTIL_ELAPSED)
            .remove(KEY_PIN_LOCKOUT_UNTIL_WALL)
            .remove(KEY_PIN_LOCKOUT_DURATION_MS)
            .remove(KEY_PIN_LOCKOUT_BOOT_COUNT)
            .commit()
    }

    fun getPinFailedAttempts(): Int = prefs.getInt(KEY_PIN_FAILED_ATTEMPTS, 0).coerceAtLeast(0)

    fun getPinLockoutRemainingMs(
        nowElapsedMs: Long,
        nowWallMs: Long,
        currentBootCount: Int = readBootCount()
    ): Long {
        val durationMs = prefs.getLong(KEY_PIN_LOCKOUT_DURATION_MS, 0L)
        if (durationMs <= 0L) return 0L
        val savedBootCount = prefs.getInt(KEY_PIN_LOCKOUT_BOOT_COUNT, Int.MIN_VALUE)
        val untilElapsed = prefs.getLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED, 0L)
        val setElapsed = prefs.getLong(KEY_PIN_LOCKOUT_SET_ELAPSED, 0L)

        val bootChanged = (currentBootCount >= 0 && savedBootCount != Int.MIN_VALUE && savedBootCount != currentBootCount) ||
            nowElapsedMs < setElapsed
        if (bootChanged) {
            // Reboot detected while locked out: enforce a fresh monotonic lockout window on the new boot
            prefs.edit()
                .putLong(KEY_PIN_LOCKOUT_SET_ELAPSED, nowElapsedMs)
                .putLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED, nowElapsedMs + durationMs)
                .putLong(KEY_PIN_LOCKOUT_UNTIL_WALL, nowWallMs + durationMs)
                .putInt(KEY_PIN_LOCKOUT_BOOT_COUNT, currentBootCount)
                .commit()
            return durationMs
        }

        // Same boot: trust ONLY monotonic elapsedRealtime() so wall-clock rollback cannot freeze lockout
        val elapsedRemaining = (untilElapsed - nowElapsedMs).coerceIn(0L, durationMs)
        if (elapsedRemaining <= 0L) {
            clearLockoutWindow()
        }
        return elapsedRemaining
    }

    fun recordPinFailure(
        nowElapsedMs: Long,
        nowWallMs: Long,
        currentBootCount: Int = readBootCount()
    ): Long {
        val attempts = getPinFailedAttempts() + 1
        val lockoutMs = when {
            attempts < 5 -> 0L
            attempts <= 7 -> 30_000L
            attempts <= 9 -> 5 * 60_000L
            else -> 15 * 60_000L
        }
        val editor = prefs.edit().putInt(KEY_PIN_FAILED_ATTEMPTS, attempts)
        if (lockoutMs > 0L) {
            editor
                .putLong(KEY_PIN_LOCKOUT_SET_ELAPSED, nowElapsedMs)
                .putLong(KEY_PIN_LOCKOUT_UNTIL_ELAPSED, nowElapsedMs + lockoutMs)
                .putLong(KEY_PIN_LOCKOUT_UNTIL_WALL, nowWallMs + lockoutMs)
                .putLong(KEY_PIN_LOCKOUT_DURATION_MS, lockoutMs)
                .putInt(KEY_PIN_LOCKOUT_BOOT_COUNT, currentBootCount)
        }
        editor.commit()
        return lockoutMs
    }

    fun resetPinFailures() {
        prefs.edit()
            .remove(KEY_PIN_FAILED_ATTEMPTS)
            .remove(KEY_PIN_LOCKOUT_SET_ELAPSED)
            .remove(KEY_PIN_LOCKOUT_UNTIL_ELAPSED)
            .remove(KEY_PIN_LOCKOUT_UNTIL_WALL)
            .remove(KEY_PIN_LOCKOUT_DURATION_MS)
            .remove(KEY_PIN_LOCKOUT_BOOT_COUNT)
            .commit()
    }

    fun loadSettings(): AppSettings {
        val legacyDark = prefs.getBoolean("settings_dark_theme", true)
        val themeMode = runCatching {
            ThemeMode.valueOf(prefs.getString(KEY_THEME_MODE, if (legacyDark) "DARK" else "LIGHT") ?: "DARK")
        }.getOrDefault(ThemeMode.DARK)

        val pinPresent = hasPin()

        return AppSettings(
            themeMode = themeMode,
            accentPreset = runCatching {
                AccentPreset.valueOf(prefs.getString(KEY_ACCENT, "BLUE") ?: "BLUE")
            }.getOrDefault(AccentPreset.BLUE),
            language = runCatching {
                AppLanguage.valueOf(prefs.getString(KEY_LANGUAGE, "RU") ?: "RU")
            }.getOrDefault(AppLanguage.RU),
            tableFontSizeSp = prefs.getInt(KEY_TABLE_FONT, prefs.getInt("settings_font_size", 12)).coerceIn(10, 18),
            sqlFontSizeSp = prefs.getInt(KEY_SQL_FONT, 13).coerceIn(10, 20),
            rowDensity = runCatching {
                RowDensity.valueOf(prefs.getString(KEY_DENSITY, "NORMAL") ?: "NORMAL")
            }.getOrDefault(RowDensity.NORMAL),
            highRefreshRate = prefs.getBoolean(KEY_HIGH_REFRESH, true),
            defaultPageSize = prefs.getInt(KEY_DEFAULT_PAGE, 100),
            nullDisplayText = prefs.getString(KEY_NULL_TEXT, "NULL") ?: "NULL",
            deleteConfirmMode = runCatching {
                DeleteConfirmMode.valueOf(prefs.getString(KEY_DEL_CONFIRM, "TRIPLE") ?: "TRIPLE")
            }.getOrDefault(DeleteConfirmMode.TRIPLE),
            connectTimeoutSec = prefs.getInt(KEY_CONN_TIMEOUT, 10).coerceIn(3, 60),
            queryTimeoutSec = prefs.getInt(KEY_QUERY_TIMEOUT, 45).coerceIn(5, 300),
            sqlMaxRows = prefs.getInt(KEY_SQL_MAX_ROWS, 1000).coerceIn(100, 10000),
            sqlAutocomplete = prefs.getBoolean(KEY_SQL_AUTOCOMPLETE, true),
            historyLimit = prefs.getInt(KEY_HISTORY_LIMIT, 100).coerceIn(20, 500),
            lockEnabled = prefs.getBoolean(KEY_LOCK_ENABLED, false),
            autoLockSeconds = prefs.getInt(KEY_AUTO_LOCK_SEC, 60),
            autoCheckUpdates = prefs.getBoolean(KEY_AUTO_UPDATES, true),
            screenProtection = prefs.getBoolean(KEY_SCREEN_PROTECTION, false),
            hasPin = pinPresent,
            liquidGlassStyle = runCatching {
                LiquidGlassStyle.valueOf(prefs.getString(KEY_LIQUID_GLASS_STYLE, LiquidGlassStyle.FROSTED.name) ?: LiquidGlassStyle.FROSTED.name)
            }.getOrDefault(LiquidGlassStyle.FROSTED),
            liquidMotionPreset = runCatching {
                LiquidMotionPreset.valueOf(prefs.getString(KEY_LIQUID_MOTION_PRESET, LiquidMotionPreset.SMOOTH.name) ?: LiquidMotionPreset.SMOOTH.name)
            }.getOrDefault(LiquidMotionPreset.SMOOTH)
        )
    }

    fun saveSettings(s: AppSettings) {
        prefs.edit()
            .putString(KEY_THEME_MODE, s.themeMode.name)
            .putString(KEY_ACCENT, s.accentPreset.name)
            .putString(KEY_LANGUAGE, s.language.name)
            .putInt(KEY_TABLE_FONT, s.tableFontSizeSp)
            .putInt(KEY_SQL_FONT, s.sqlFontSizeSp)
            .putString(KEY_DENSITY, s.rowDensity.name)
            .putBoolean(KEY_HIGH_REFRESH, s.highRefreshRate)
            .putInt(KEY_DEFAULT_PAGE, s.defaultPageSize)
            .putString(KEY_NULL_TEXT, s.nullDisplayText)
            .putString(KEY_DEL_CONFIRM, s.deleteConfirmMode.name)
            .putInt(KEY_CONN_TIMEOUT, s.connectTimeoutSec)
            .putInt(KEY_QUERY_TIMEOUT, s.queryTimeoutSec)
            .putInt(KEY_SQL_MAX_ROWS, s.sqlMaxRows)
            .putBoolean(KEY_SQL_AUTOCOMPLETE, s.sqlAutocomplete)
            .putInt(KEY_HISTORY_LIMIT, s.historyLimit)
            .putBoolean(KEY_LOCK_ENABLED, s.lockEnabled)
            .putInt(KEY_AUTO_LOCK_SEC, s.autoLockSeconds)
            .putBoolean(KEY_AUTO_UPDATES, s.autoCheckUpdates)
            .putBoolean(KEY_SCREEN_PROTECTION, s.screenProtection)
            .putString(KEY_LIQUID_GLASS_STYLE, s.liquidGlassStyle.name)
            .putString(KEY_LIQUID_MOTION_PRESET, s.liquidMotionPreset.name)
            .apply()
    }

    override fun getKnownHostFingerprint(host: String, port: Int): String? {
        val normHost = host.trim().lowercase()
        return getAllKnownHosts()
            .firstOrNull { it.host.equals(normHost, ignoreCase = true) && it.port == port }
            ?.fingerprint
    }

    override fun saveKnownHostFingerprint(host: String, port: Int, keyType: String, sha256: String) {
        val normHost = host.trim().lowercase()
        val updated = getAllKnownHosts()
            .filterNot { it.host.equals(normHost, ignoreCase = true) && it.port == port }
            .toMutableList()
        updated.add(
            KnownHostEntry(
                host = normHost,
                port = port,
                keyType = keyType,
                fingerprint = sha256,
                addedAt = System.currentTimeMillis()
            )
        )
        saveKnownHosts(updated)
    }

    override fun removeKnownHostFingerprint(host: String, port: Int) {
        val normHost = host.trim().lowercase()
        val updated = getAllKnownHosts()
            .filterNot { it.host.equals(normHost, ignoreCase = true) && it.port == port }
        saveKnownHosts(updated)
    }

    override fun getAllKnownHosts(): List<KnownHostEntry> {
        val raw = prefs.getString(KEY_KNOWN_HOSTS, null) ?: return emptyList()
        val out = mutableListOf<KnownHostEntry>()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return out
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val host = o.optString("host", "").trim()
            val fp = o.optString("fingerprint", "").trim()
            if (host.isEmpty() || fp.isEmpty()) continue
            out.add(
                KnownHostEntry(
                    host = host,
                    port = o.optInt("port", 22),
                    keyType = o.optString("keyType", "unknown"),
                    fingerprint = fp,
                    addedAt = o.optLong("addedAt", 0L)
                )
            )
        }
        return out
    }

    private fun saveKnownHosts(entries: List<KnownHostEntry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(
                JSONObject().apply {
                    put("host", e.host)
                    put("port", e.port)
                    put("keyType", e.keyType)
                    put("fingerprint", e.fingerprint)
                    put("addedAt", e.addedAt)
                }
            )
        }
        prefs.edit().putString(KEY_KNOWN_HOSTS, arr.toString()).apply()
    }

    fun getLastInstalledReleaseTag(): String = prefs.getString(KEY_LAST_RELEASE_TAG, "") ?: ""
    fun setLastInstalledReleaseTag(tag: String) {
        prefs.edit().putString(KEY_LAST_RELEASE_TAG, tag).apply()
    }

    private fun truncateUtf8Bytes(fileName: String, maxBytes: Int): String {
        if (fileName.toByteArray(Charsets.UTF_8).size <= maxBytes) return fileName
        val dotIdx = fileName.lastIndexOf('.')
        val ext = if (dotIdx > 0 && fileName.length - dotIdx <= 16) fileName.substring(dotIdx) else ""
        val extBytes = ext.toByteArray(Charsets.UTF_8).size
        val base = if (ext.isNotEmpty()) fileName.substring(0, dotIdx) else fileName
        val budget = (maxBytes - extBytes).coerceAtLeast(1)
        val sb = StringBuilder()
        var used = 0
        var i = 0
        while (i < base.length) {
            val cp = base.codePointAt(i)
            val charStr = String(Character.toChars(cp))
            val charBytes = charStr.toByteArray(Charsets.UTF_8).size
            if (used + charBytes > budget) break
            sb.append(charStr)
            used += charBytes
            i += Character.charCount(cp)
        }
        val truncatedBase = sb.toString().ifBlank { "db" }
        return (truncatedBase + ext).let {
            if (it.toByteArray(Charsets.UTF_8).size <= maxBytes) it else "imported.db"
        }
    }

    private fun resolveUniqueFile(dir: File, fileName: String): File {
        val candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val dotIdx = fileName.lastIndexOf('.')
        val base = if (dotIdx > 0) fileName.substring(0, dotIdx) else fileName
        val ext = if (dotIdx > 0) fileName.substring(dotIdx) else ""
        var counter = 2
        while (true) {
            val next = File(dir, "${base}_${counter}$ext")
            if (!next.exists()) return next
            counter++
        }
    }

    fun importSqliteFromUri(uri: Uri): Result<File> = runCatching {
        val dbDir = File(context.filesDir, "databases")
        if (!dbDir.exists()) dbDir.mkdirs()

        var displayName = "imported_${System.currentTimeMillis()}.db"
        var reportedSize = -1L
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (cursor.moveToFirst()) {
                if (nameIdx >= 0) {
                    val found = cursor.getString(nameIdx)
                    if (!found.isNullOrBlank()) displayName = found
                }
                if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                    reportedSize = cursor.getLong(sizeIdx)
                }
            }
        }
        if (reportedSize > MAX_SQLITE_IMPORT_BYTES) {
            throw IllegalArgumentException("Файл SQLite превышает максимальный размер 250 МБ")
        }

        val rawBaseName = displayName
            .substringAfterLast('/')
            .substringAfterLast('\\')
            .replace(Regex("[/\\\\\\u0000-\\u001F]"), "_")
            .takeIf { it.isNotBlank() && it != "." && it != ".." }
            ?: "imported_${System.currentTimeMillis()}.db"
        val safeName = truncateUtf8Bytes(rawBaseName, MAX_SQLITE_FILENAME_BYTES)

        val target = resolveUniqueFile(dbDir, safeName)
        require(target.canonicalFile.parentFile == dbDir.canonicalFile) {
            "Некорректное имя файла базы данных"
        }

        val tempFile = File(dbDir, ".${target.name}.${System.nanoTime()}.tmp")
        var targetCreated = false
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                // Validate 16-byte SQLite 3 magic header BEFORE writing the rest of the file
                val expectedHeader = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
                val header = ByteArray(16)
                var headerRead = 0
                while (headerRead < 16) {
                    val r = input.read(header, headerRead, 16 - headerRead)
                    if (r == -1) break
                    headerRead += r
                }
                if (headerRead < 16 || !header.contentEquals(expectedHeader)) {
                    throw IllegalArgumentException("Выбранный файл не является корректной базой данных SQLite 3")
                }

                tempFile.outputStream().use { output ->
                    output.write(header, 0, headerRead)
                    var totalBytes = headerRead.toLong()
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buf)
                        if (read < 0) break
                        if (read == 0) continue
                        totalBytes += read
                        if (totalBytes > MAX_SQLITE_IMPORT_BYTES) {
                            throw IllegalArgumentException("Файл SQLite превышает максимальный размер 250 МБ")
                        }
                        output.write(buf, 0, read)
                    }
                }
            } ?: error("Не удалось открыть выбранный файл")

            if (!tempFile.renameTo(target)) {
                targetCreated = true
                tempFile.copyTo(target, overwrite = false)
                tempFile.delete()
            } else {
                targetCreated = true
            }
            target
        } catch (e: Exception) {
            runCatching { tempFile.delete() }
            if (targetCreated) {
                runCatching { target.delete() }
            }
            throw e
        }
    }

    companion object {
        private const val MAX_SQLITE_IMPORT_BYTES = 250L * 1024L * 1024L
        private const val MAX_SQLITE_FILENAME_BYTES = 180

        private const val KEY_INITIALIZED = "initialized_demo"
        private const val KEY_CONNECTIONS = "connections_json"
        private const val KEY_HISTORY = "history_json"
        private const val KEY_SCRIPTS = "saved_scripts_json"
        private const val KEY_FILTER_PRESETS = "filter_presets_json"
        private const val KEY_KNOWN_HOSTS = "ssh_known_hosts_json"
        private const val KEY_THEME_MODE = "settings_theme_mode"
        private const val KEY_ACCENT = "settings_accent"
        private const val KEY_LANGUAGE = "settings_lang"
        private const val KEY_TABLE_FONT = "settings_table_font"
        private const val KEY_SQL_FONT = "settings_sql_font"
        private const val KEY_DENSITY = "settings_density"
        private const val KEY_HIGH_REFRESH = "settings_high_refresh"
        private const val KEY_DEFAULT_PAGE = "settings_default_page"
        private const val KEY_NULL_TEXT = "settings_null_text"
        private const val KEY_DEL_CONFIRM = "settings_del_confirm"
        private const val KEY_CONN_TIMEOUT = "settings_conn_timeout"
        private const val KEY_QUERY_TIMEOUT = "settings_query_timeout"
        private const val KEY_SQL_MAX_ROWS = "settings_sql_max_rows"
        private const val KEY_SQL_AUTOCOMPLETE = "settings_sql_autocomplete"
        private const val KEY_HISTORY_LIMIT = "settings_history_limit"
        private const val KEY_LOCK_ENABLED = "settings_lock_enabled"
        private const val KEY_PIN_CODE = "settings_pin_code"
        private const val KEY_PIN_FAILED_ATTEMPTS = "pin_failed_attempts"
        private const val KEY_PIN_LOCKOUT_SET_ELAPSED = "pin_lockout_set_elapsed"
        private const val KEY_PIN_LOCKOUT_UNTIL_ELAPSED = "pin_lockout_until_elapsed"
        private const val KEY_PIN_LOCKOUT_UNTIL_WALL = "pin_lockout_until_wall"
        private const val KEY_PIN_LOCKOUT_DURATION_MS = "pin_lockout_duration_ms"
        private const val KEY_PIN_LOCKOUT_BOOT_COUNT = "pin_lockout_boot_count"
        private const val KEY_AUTO_LOCK_SEC = "settings_auto_lock_sec"
        private const val KEY_AUTO_UPDATES = "settings_auto_updates"
        private const val KEY_SCREEN_PROTECTION = "settings_screen_protection"
        private const val KEY_LAST_RELEASE_TAG = "last_release_tag"
        private const val KEY_LIQUID_GLASS_STYLE = "settings_liquid_glass_style"
        private const val KEY_LIQUID_MOTION_PRESET = "settings_liquid_motion_preset"
    }
}
