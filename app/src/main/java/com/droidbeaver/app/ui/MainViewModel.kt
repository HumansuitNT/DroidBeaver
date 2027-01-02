package com.droidbeaver.app.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.droidbeaver.app.BuildConfig
import com.droidbeaver.app.data.AppUpdater
import com.droidbeaver.app.data.BackupManager
import com.droidbeaver.app.data.ConnectionStorage
import com.droidbeaver.app.data.DataExporter
import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.data.ExportFormat
import com.droidbeaver.app.data.NetworkDiagnostics
import com.droidbeaver.app.data.PinSecurityHelper
import com.droidbeaver.app.data.SecureVault
import com.droidbeaver.app.data.SqlLexer
import com.droidbeaver.app.data.SqlResultFormatter
import java.io.ByteArrayOutputStream
import java.io.IOException
import com.droidbeaver.app.engine.DatabaseSession
import com.droidbeaver.app.engine.DemoDatabaseSeeder
import com.droidbeaver.app.engine.RedisDatabaseSession
import com.droidbeaver.app.engine.SessionFactory
import com.droidbeaver.app.engine.SshHostKeyException
import com.droidbeaver.app.model.AppLanguage
import com.droidbeaver.app.model.AppSettings
import com.droidbeaver.app.model.AppUpdateInfo
import com.droidbeaver.app.model.AuditActionType
import com.droidbeaver.app.model.AuditLogEntry
import com.droidbeaver.app.model.ColumnInfo
import com.droidbeaver.app.model.ColumnStats
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.ErRelation
import com.droidbeaver.app.model.ErTableNode
import com.droidbeaver.app.model.IndexInfo
import com.droidbeaver.app.model.KnownHostEntry
import com.droidbeaver.app.model.QueryHistoryItem
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.RedisKeyMeta
import com.droidbeaver.app.model.SavedFilterPreset
import com.droidbeaver.app.model.SavedScript
import com.droidbeaver.app.model.SchemaDiffResult
import com.droidbeaver.app.model.SearchOperator
import com.droidbeaver.app.model.ServerMonitorData
import com.droidbeaver.app.model.SqlExecutionLogEntry
import com.droidbeaver.app.model.TableInfo
import com.droidbeaver.app.model.TableUndoSafety
import com.droidbeaver.app.model.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID

enum class WorkspaceTab {
    NAVIGATOR, DATA, SQL, ER_DIAGRAM, MONITOR
}

enum class TableSubTab {
    DATA, STRUCTURE, DDL
}

data class SshHostKeyPrompt(
    val host: String,
    val port: Int,
    val keyType: String,
    val fingerprint: String,
    val expectedFingerprint: String? = null,
    val isMismatch: Boolean = false,
    val targetConfig: ConnectionConfig,
    val isTestOnly: Boolean = false
)

sealed class OpenWorkspaceTab {
    abstract val id: String
    abstract val title: String

    data class TableTab(
        override val id: String = UUID.randomUUID().toString(),
        val table: TableInfo,
        val subTab: TableSubTab = TableSubTab.DATA,
        val columns: List<ColumnInfo> = emptyList(),
        val indexes: List<IndexInfo> = emptyList(),
        val ddl: String = "",
        val undoSafety: TableUndoSafety? = null,
        val data: QueryResult? = null,
        val isLoading: Boolean = false,
        val error: String? = null,
        val pageOffset: Int = 0,
        val pageSize: Int = 100,
        val sortColumn: String? = null,
        val sortAscending: Boolean = true,
        val filterWhere: String = "",
        val searchText: String = "",
        // Empty set = search across ALL columns; non-empty = search ONLY these columns
        val searchColumns: Set<String> = emptySet(),
        val searchOperator: SearchOperator = SearchOperator.CONTAINS,
        // Freeze & Hide columns
        val freezeFirstColumn: Boolean = false,
        val hiddenColumns: Set<String> = emptySet(),
        // Live Auto-Refresh interval in seconds (0 = off, 5, 10, 30)
        val autoRefreshSec: Int = 0,
        // Multi-select
        val multiSelectMode: Boolean = false,
        val selectedRowIndices: Set<Int> = emptySet()
    ) : OpenWorkspaceTab() {
        override val title: String get() = table.name
    }

    data class SqlTab(
        override val id: String = UUID.randomUUID().toString(),
        override val title: String = "SQL",
        val sqlText: String = "",
        val results: List<QueryResult> = emptyList(),
        val selectedResultIndex: Int = 0,
        val executionLog: List<SqlExecutionLogEntry> = emptyList(),
        val showLogTab: Boolean = false,
        val resultRunCounter: Int = 0,
        val error: String? = null,
        val isRunning: Boolean = false
    ) : OpenWorkspaceTab() {
        val activeResult: QueryResult?
            get() = results.getOrNull(selectedResultIndex) ?: results.firstOrNull()
    }
}

data class AppUiState(
    val settings: AppSettings = AppSettings(),
    val showSettingsScreen: Boolean = false,
    val isAppLocked: Boolean = false,
    val pinFailedAttempts: Int = 0,
    val pinLockoutRemainingSec: Int = 0,
    val vaultKeyResetWarning: Boolean = false,
    val availableUpdate: AppUpdateInfo? = null,
    val updateDownloadProgress: Int? = null,
    val isCheckingUpdate: Boolean = false,
    val updateCheckMessage: String? = null,
    val updateCheckIsError: Boolean = false,
    val connections: List<ConnectionConfig> = emptyList(),
    val knownHosts: List<KnownHostEntry> = emptyList(),
    val pendingSshHostKeyPrompt: SshHostKeyPrompt? = null,
    val activeConnection: ConnectionConfig? = null,
    val isConnecting: Boolean = false,
    val connectionError: String? = null,
    val statusBanner: String? = null,
    val bannerUndoEntryId: String? = null,
    val importProgress: String? = null,

    // Workspace bottom section
    val currentTab: WorkspaceTab = WorkspaceTab.NAVIGATOR,

    // Multi-tab workspace
    val openTabs: List<OpenWorkspaceTab> = emptyList(),
    val activeTabId: String? = null,

    // Schema navigator
    val schemas: List<String> = emptyList(),
    val selectedSchema: String? = null,
    val tables: List<TableInfo> = emptyList(),
    val isLoadingSchema: Boolean = false,
    val tableSearchQuery: String = "",
    val allKnownColumns: List<String> = emptyList(),

    // History, Saved SQL scripts, Filter Presets, Audit/Undo Log
    val queryHistory: List<QueryHistoryItem> = emptyList(),
    val savedScripts: List<SavedScript> = emptyList(),
    val filterPresets: List<SavedFilterPreset> = emptyList(),
    val auditLog: List<AuditLogEntry> = emptyList(),

    // ER Diagram
    val erNodes: List<ErTableNode> = emptyList(),
    val erRelations: List<ErRelation> = emptyList(),
    val isLoadingEr: Boolean = false,

    // Server Monitor
    val serverMonitor: ServerMonitorData? = null,
    val isLoadingMonitor: Boolean = false,
    val monitorAutoRefreshSec: Int = 0
) {
    val isReadOnly: Boolean get() = activeConnection?.readOnly == true

    val activeTableTab: OpenWorkspaceTab.TableTab?
        get() = (openTabs.firstOrNull { it.id == activeTabId } as? OpenWorkspaceTab.TableTab)
            ?: openTabs.filterIsInstance<OpenWorkspaceTab.TableTab>().lastOrNull()

    val activeSqlTab: OpenWorkspaceTab.SqlTab?
        get() = (openTabs.firstOrNull { it.id == activeTabId } as? OpenWorkspaceTab.SqlTab)
            ?: openTabs.filterIsInstance<OpenWorkspaceTab.SqlTab>().lastOrNull()

    val hasUndoableAction: Boolean
        get() = auditLog.any { !it.reverted }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val storage = ConnectionStorage(application)
    private val storageMutex = Mutex()
    private var session: DatabaseSession? = null
    @Volatile
    private var sessionGeneration: Long = 0L
    private var sqlTabCounter = 1
    private val sqlJobs = mutableMapOf<String, Job>()
    private val sqlRunIds = mutableMapOf<String, String>()
    private val tableLoadJobs = mutableMapOf<String, Job>()
    private var schemaLoadJob: Job? = null
    private var erJob: Job? = null
    private var monitorJob: Job? = null
    private var testConnectionJob: Job? = null
    private var bannerDismissJob: Job? = null
    private val inFlightUndoIds = mutableSetOf<String>()
    private var lastDataTabId: String? = null
    private var lastSqlTabId: String? = null
    private var pendingTestCallback: ((Result<String>) -> Unit)? = null
    private var backgroundTimestamp: Long = 0L
    private var suppressAutoLockUntilMs: Long = 0L
    private var autoUpdateChecked = false

    private val startupPrefs = application.getSharedPreferences("droidbeaver_prefs", Context.MODE_PRIVATE)
    private val initialLockEnabled = startupPrefs.getBoolean("settings_lock_enabled", false)
    private val initialScreenProtection = startupPrefs.getBoolean("settings_screen_protection", false)

    private val _uiState = MutableStateFlow(
        AppUiState(
            settings = AppSettings(
                lockEnabled = initialLockEnabled,
                screenProtection = initialScreenProtection
            ),
            isAppLocked = initialLockEnabled
        )
    )
    val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            DataExporter.cleanupStaleCacheFiles(getApplication())
        }
        viewModelScope.launch(Dispatchers.IO) {
            val loadedSettings = refreshSavedData()
            if (BuildConfig.SELF_UPDATE_ENABLED &&
                loadedSettings != null &&
                loadedSettings.autoCheckUpdates &&
                !loadedSettings.lockEnabled &&
                !autoUpdateChecked
            ) {
                autoUpdateChecked = true
                withContext(Dispatchers.Main) {
                    checkForUpdates(manual = false)
                }
            }
        }
    }

    private fun isRu(): Boolean = _uiState.value.settings.language == AppLanguage.RU

    private fun redactErr(err: Throwable?, fallback: String): String =
        PinSecurityHelper.redactSecrets(err?.localizedMessage?.takeIf { it.isNotBlank() } ?: fallback)

    private fun persistAsync(block: () -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = storageMutex.withLock { runCatching(block) }
            res.onFailure { err ->
                val msg = redactErr(err, if (isRu()) "Ошибка сохранения" else "Save failed")
                withContext(Dispatchers.Main) { showBanner(msg) }
            }
        }
    }

    private fun cancelSessionJobs() {
        bannerDismissJob?.cancel()
        bannerDismissJob = null
        sqlJobs.values.forEach { it.cancel() }
        sqlJobs.clear()
        sqlRunIds.clear()
        tableLoadJobs.values.forEach { it.cancel() }
        tableLoadJobs.clear()
        schemaLoadJob?.cancel()
        schemaLoadJob = null
        erJob?.cancel()
        erJob = null
        monitorJob?.cancel()
        monitorJob = null
        testConnectionJob?.cancel()
        testConnectionJob = null
    }

    private fun maybeCheckUpdatesAfterUnlock() {
        if (!autoUpdateChecked && BuildConfig.SELF_UPDATE_ENABLED && _uiState.value.settings.autoCheckUpdates) {
            autoUpdateChecked = true
            checkForUpdates(manual = false)
        }
    }

    private fun remainingMsToSec(ms: Long): Int =
        if (ms <= 0L) 0 else ((ms + 999L) / 1000L).toInt()

    private suspend fun refreshSavedData(): AppSettings? = storageMutex.withLock {
        val loadedSettings = runCatching { storage.loadSettings() }.getOrNull()
        val loadedConns = runCatching { storage.loadConnections() }.getOrDefault(emptyList())
        val loadedHistory = runCatching { storage.loadHistory() }.getOrDefault(emptyList())
        val loadedScripts = runCatching { storage.loadSavedScripts() }.getOrDefault(emptyList())
        val loadedPresets = runCatching { storage.loadFilterPresets() }.getOrDefault(emptyList())
        val loadedHosts = runCatching { storage.getAllKnownHosts() }.getOrDefault(emptyList())
        val failedAttempts = runCatching { storage.getPinFailedAttempts() }.getOrDefault(0)
        val lockoutRemainingSec = remainingMsToSec(
            runCatching {
                storage.getPinLockoutRemainingMs(SystemClock.elapsedRealtime(), System.currentTimeMillis())
            }.getOrDefault(0L)
        )
        // Evaluate keyResetDetected only AFTER connections and vault-backed secrets are loaded
        val keyResetWarning = SecureVault.keyResetDetected
        _uiState.update { state ->
            val effectiveSettings = loadedSettings ?: state.settings
            state.copy(
                settings = effectiveSettings,
                isAppLocked = effectiveSettings.lockEnabled,
                pinFailedAttempts = failedAttempts,
                pinLockoutRemainingSec = lockoutRemainingSec,
                vaultKeyResetWarning = keyResetWarning,
                connections = loadedConns,
                knownHosts = loadedHosts,
                queryHistory = loadedHistory,
                savedScripts = loadedScripts,
                filterPresets = loadedPresets
            )
        }
        loadedSettings
    }

    fun dismissVaultKeyResetWarning() {
        SecureVault.clearKeyResetFlag()
        _uiState.update { it.copy(vaultKeyResetWarning = false) }
    }

    fun updateScreenProtection(enabled: Boolean) {
        updateSettings { it.copy(screenProtection = enabled) }
    }

    fun removeKnownHost(host: String, port: Int) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                storageMutex.withLock {
                    runCatching {
                        storage.removeKnownHostFingerprint(host, port)
                        storage.getAllKnownHosts()
                    }
                }
            }
            res.onSuccess { hosts ->
                _uiState.update { it.copy(knownHosts = hosts) }
                showBanner(if (isRu()) "SSH-хост $host:$port удалён" else "SSH host $host:$port removed")
            }.onFailure { err ->
                showBanner(redactErr(err, if (isRu()) "Ошибка удаления SSH-хоста" else "Failed to remove SSH host"))
            }
        }
    }

    /** Suppresses auto-lock for a single upcoming foreground transition (e.g., file picker / share sheet). */
    fun suppressNextAutoLockOnce() {
        suppressAutoLockUntilMs = SystemClock.elapsedRealtime() + 120_000L
    }

    fun onAppBackgrounded() {
        val state = _uiState.value
        if (state.settings.lockEnabled && !state.isAppLocked && backgroundTimestamp == 0L) {
            backgroundTimestamp = SystemClock.elapsedRealtime()
        }
    }

    fun onAppForegrounded() {
        val nowElapsed = SystemClock.elapsedRealtime()
        if (suppressAutoLockUntilMs > 0L) {
            val suppressed = nowElapsed <= suppressAutoLockUntilMs
            suppressAutoLockUntilMs = 0L
            if (suppressed) {
                backgroundTimestamp = 0L
                return
            }
        }
        val s = _uiState.value.settings
        if (s.lockEnabled && s.autoLockSeconds >= 0 && backgroundTimestamp > 0L) {
            val elapsedMs = nowElapsed - backgroundTimestamp
            if (elapsedMs < 0L || elapsedMs / 1000L >= s.autoLockSeconds) {
                backgroundTimestamp = 0L
                // Lock synchronously first so no unlocked frame renders while lockout counters load
                _uiState.update { it.copy(isAppLocked = true) }
                viewModelScope.launch {
                    val (failed, lockoutMs) = withContext(Dispatchers.IO) {
                        storageMutex.withLock {
                            runCatching {
                                storage.getPinFailedAttempts() to
                                    storage.getPinLockoutRemainingMs(SystemClock.elapsedRealtime(), System.currentTimeMillis())
                            }.getOrDefault(0 to 0L)
                        }
                    }
                    _uiState.update {
                        it.copy(
                            pinFailedAttempts = failed,
                            pinLockoutRemainingSec = remainingMsToSec(lockoutMs)
                        )
                    }
                }
                return
            }
        }
        backgroundTimestamp = 0L
    }

    fun onAppResumed() {
        onAppForegrounded()
    }

    fun openSettings() {
        _uiState.update { it.copy(showSettingsScreen = true) }
        viewModelScope.launch {
            val hosts = withContext(Dispatchers.IO) {
                storageMutex.withLock {
                    runCatching { storage.getAllKnownHosts() }.getOrNull()
                }
            }
            if (hosts != null) {
                _uiState.update { it.copy(knownHosts = hosts) }
            }
        }
    }

    fun closeSettings() {
        _uiState.update { it.copy(showSettingsScreen = false) }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = _uiState.updateAndGet { state ->
            state.copy(settings = transform(state.settings))
        }.settings
        session?.applyRuntimeSettings(next.connectTimeoutSec, next.queryTimeoutSec, next.sqlMaxRows)
        persistAsync { storage.saveSettings(next) }
    }

    private suspend fun persistSettings(transform: (AppSettings) -> AppSettings): AppSettings {
        val next = _uiState.updateAndGet { state ->
            state.copy(settings = transform(state.settings))
        }.settings
        session?.applyRuntimeSettings(next.connectTimeoutSec, next.queryTimeoutSec, next.sqlMaxRows)
        withContext(Dispatchers.IO) {
            storageMutex.withLock {
                runCatching { storage.saveSettings(next) }
            }
        }
        return next
    }

    fun clearQueryHistory() {
        _uiState.update { it.copy(queryHistory = emptyList()) }
        persistAsync { storage.clearHistory() }
        showBanner(if (isRu()) "История запросов очищена" else "Query history cleared")
    }

    fun exportEncryptedBackup(masterPassword: String) {
        viewModelScope.launch {
            val conns = _uiState.value.connections
            val scripts = _uiState.value.savedScripts
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val enc = BackupManager.encryptBackup(conns, scripts, masterPassword)
                    BackupManager.shareEncryptedBackup(getApplication(), enc).getOrThrow()
                }
            }
            if (res.isSuccess) {
                showBanner(if (isRu()) "Зашифрованный бэкап готов к сохранению" else "Encrypted backup ready to share")
            } else {
                val errMsg = redactErr(res.exceptionOrNull(), "")
                showBanner(if (isRu()) "Ошибка бэкапа: $errMsg" else "Backup error: $errMsg")
            }
        }
    }

    fun importEncryptedBackup(uri: Uri, masterPassword: String) {
        viewModelScope.launch {
            val contentRes = withContext(Dispatchers.IO) {
                readUriTextWithName(uri, maxBytes = 10L * 1024L * 1024L)
            }
            if (contentRes.isFailure) {
                val errMsg = redactErr(contentRes.exceptionOrNull(), "")
                showBanner(
                    if (isRu()) "Не удалось прочитать файл бэкапа${if (errMsg.isNotBlank()) ": $errMsg" else ""}"
                    else "Failed to read backup file${if (errMsg.isNotBlank()) ": $errMsg" else ""}"
                )
                return@launch
            }
            val dec = withContext(Dispatchers.Default) {
                BackupManager.decryptBackup(contentRes.getOrThrow().second, masterPassword, getApplication())
            }
            dec.onSuccess { (conns, scripts) ->
                val summary = withContext(Dispatchers.Default) {
                    BackupManager.mergeBackup(
                        existingConnections = _uiState.value.connections,
                        existingScripts = _uiState.value.savedScripts,
                        importedConnections = conns,
                        importedScripts = scripts,
                        overwriteExisting = false
                    )
                }
                val saveRes = withContext(Dispatchers.IO) {
                    storageMutex.withLock {
                        runCatching {
                            storage.saveConnections(summary.mergedConnections)
                            storage.saveScripts(summary.mergedScripts)
                        }
                    }
                }
                saveRes.onSuccess {
                    val bannerMsg = if (isRu()) {
                        "Бэкап: +${summary.connectionsAdded} подкл. (пропущено ${summary.connectionsSkipped}), +${summary.scriptsAdded} скриптов (пропущено ${summary.scriptsSkipped})"
                    } else {
                        "Backup: +${summary.connectionsAdded} connections (skipped ${summary.connectionsSkipped}), +${summary.scriptsAdded} scripts (skipped ${summary.scriptsSkipped})"
                    }
                    _uiState.update {
                        it.copy(
                            connections = summary.mergedConnections,
                            savedScripts = summary.mergedScripts
                        )
                    }
                    showBanner(bannerMsg)
                }.onFailure { err ->
                    val errMsg = redactErr(err, if (isRu()) "Ошибка сохранения" else "Save failed")
                    showBanner(if (isRu()) "Ошибка сохранения бэкапа: $errMsg" else "Backup save error: $errMsg")
                }
            }.onFailure { err ->
                val errMsg = redactErr(err, "")
                showBanner(
                    if (isRu()) "Неверный мастер-пароль или файл: $errMsg"
                    else "Invalid master password or file: $errMsg"
                )
            }
        }
    }

    fun checkForUpdates(manual: Boolean = false) {
        if (!BuildConfig.SELF_UPDATE_ENABLED) return
        viewModelScope.launch {
            val installedVer = AppUpdater.getInstalledVersionName(getApplication())
            val networkIssue = NetworkDiagnostics.checkInternetForUpdates(getApplication(), isRu())
            if (networkIssue != null) {
                if (manual) {
                    _uiState.update {
                        it.copy(
                            isCheckingUpdate = false,
                            updateCheckMessage = "✕ ${PinSecurityHelper.redactSecrets(networkIssue)}",
                            updateCheckIsError = true
                        )
                    }
                }
                return@launch
            }
            if (manual) {
                _uiState.update {
                    it.copy(
                        isCheckingUpdate = true,
                        updateCheckMessage = if (isRu()) "Проверка обновлений на GitHub..." else "Checking GitHub Releases...",
                        updateCheckIsError = false
                    )
                }
            }
            val lastTag = withContext(Dispatchers.IO) {
                storageMutex.withLock {
                    runCatching { storage.getLastInstalledReleaseTag() }.getOrDefault("")
                }
            }
            val res = AppUpdater.checkForUpdate(getApplication(), lastTag)
            res.onSuccess { info ->
                val msg = when {
                    info != null -> if (isRu()) "⬆ Найдено обновление: ${info.tagName}" else "⬆ Update available: ${info.tagName}"
                    manual -> if (isRu()) "✓ Обновлений не найдено (у вас последняя версия v$installedVer)" else "✓ Up to date (v$installedVer)"
                    else -> _uiState.value.updateCheckMessage
                }
                _uiState.update {
                    it.copy(
                        isCheckingUpdate = false,
                        availableUpdate = info,
                        updateCheckMessage = msg,
                        updateCheckIsError = false
                    )
                }
            }.onFailure { err ->
                val friendlyErr = PinSecurityHelper.redactSecrets(
                    NetworkDiagnostics.describeError(
                        context = getApplication(),
                        error = err,
                        host = "github.com",
                        port = 443,
                        isRu = isRu()
                    )
                )
                _uiState.update {
                    it.copy(
                        isCheckingUpdate = false,
                        updateCheckMessage = if (manual) {
                            if (isRu()) "✕ Ошибка проверки: $friendlyErr"
                            else "✕ Check failed: $friendlyErr"
                        } else it.updateCheckMessage,
                        updateCheckIsError = manual
                    )
                }
            }
        }
    }

    fun dismissUpdate() {
        _uiState.update { it.copy(availableUpdate = null) }
    }

    fun installAvailableUpdate() {
        if (!BuildConfig.SELF_UPDATE_ENABLED) return
        if (_uiState.value.updateDownloadProgress != null) return
        val info = _uiState.value.availableUpdate ?: return
        val networkIssue = NetworkDiagnostics.checkInternetForUpdates(getApplication(), isRu())
        if (networkIssue != null) {
            val safeIssue = PinSecurityHelper.redactSecrets(networkIssue)
            showBanner(
                if (isRu()) "Невозможно скачать обновление: $safeIssue"
                else "Cannot download update: $safeIssue"
            )
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(updateDownloadProgress = -1) }
            val res = AppUpdater.downloadAndInstallApk(
                context = getApplication(),
                downloadUrl = info.apkDownloadUrl,
                sha256DownloadUrl = info.sha256DownloadUrl
            ) { pct ->
                _uiState.update { it.copy(updateDownloadProgress = pct) }
            }
            if (res.isSuccess) {
                // Do NOT mark as installed yet — user may cancel Android installer or exit app.
                // AppUpdater compares directly against the real installed versionName/build.
                _uiState.update { it.copy(updateDownloadProgress = null) }
            } else {
                _uiState.update { it.copy(updateDownloadProgress = null) }
                val friendlyErr = PinSecurityHelper.redactSecrets(
                    NetworkDiagnostics.describeError(
                        context = getApplication(),
                        error = res.exceptionOrNull(),
                        host = "github.com",
                        port = 443,
                        isRu = isRu()
                    )
                )
                showBanner(
                    if (isRu()) "Ошибка загрузки обновления: $friendlyErr"
                    else "Update download failed: $friendlyErr"
                )
            }
        }
    }

    fun unlockApp() {
        backgroundTimestamp = 0L
        _uiState.update {
            it.copy(
                isAppLocked = false,
                pinFailedAttempts = 0,
                pinLockoutRemainingSec = 0
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            storageMutex.withLock {
                runCatching { storage.resetPinFailures() }
            }
        }
        maybeCheckUpdatesAfterUnlock()
    }

    suspend fun verifyPinAttempt(pin: CharArray): Boolean {
        val result = withContext(Dispatchers.IO) {
            storageMutex.withLock {
                val nowElapsed = SystemClock.elapsedRealtime()
                val nowWall = System.currentTimeMillis()
                val remainingMs = runCatching {
                    storage.getPinLockoutRemainingMs(nowElapsed, nowWall)
                }.getOrDefault(0L)
                if (remainingMs > 0L) {
                    val attempts = runCatching { storage.getPinFailedAttempts() }.getOrDefault(0)
                    return@withLock Triple(false, attempts, remainingMs)
                }
                val ok = runCatching { storage.verifyPin(pin) }.getOrDefault(false)
                if (ok) {
                    runCatching { storage.resetPinFailures() }
                    Triple(true, 0, 0L)
                } else {
                    val lockoutMs = runCatching { storage.recordPinFailure(nowElapsed, nowWall) }.getOrDefault(0L)
                    val effectiveRemainingMs = maxOf(
                        lockoutMs,
                        runCatching { storage.getPinLockoutRemainingMs(nowElapsed, nowWall) }.getOrDefault(0L)
                    )
                    val attempts = runCatching { storage.getPinFailedAttempts() }.getOrDefault(0)
                    Triple(false, attempts, effectiveRemainingMs)
                }
            }
        }
        val (ok, attempts, remainingMs) = result
        if (ok) {
            backgroundTimestamp = 0L
            _uiState.update {
                it.copy(
                    isAppLocked = false,
                    pinFailedAttempts = 0,
                    pinLockoutRemainingSec = 0
                )
            }
            maybeCheckUpdatesAfterUnlock()
        } else {
            _uiState.update {
                it.copy(
                    pinFailedAttempts = attempts,
                    pinLockoutRemainingSec = remainingMsToSec(remainingMs)
                )
            }
        }
        return ok
    }

    fun refreshPinLockoutRemaining() {
        viewModelScope.launch {
            val (attempts, remainingMs) = withContext(Dispatchers.IO) {
                storageMutex.withLock {
                    runCatching {
                        val ms = storage.getPinLockoutRemainingMs(
                            SystemClock.elapsedRealtime(),
                            System.currentTimeMillis()
                        )
                        storage.getPinFailedAttempts() to ms
                    }.getOrDefault(0 to 0L)
                }
            }
            _uiState.update {
                it.copy(
                    pinFailedAttempts = attempts,
                    pinLockoutRemainingSec = remainingMsToSec(remainingMs)
                )
            }
        }
    }

    suspend fun updatePinSecure(
        currentPin: CharArray?,
        newPin: CharArray?,
        enableLock: Boolean? = null
    ): Result<Unit> {
        val opResult = withContext(Dispatchers.IO) {
            storageMutex.withLock {
                val hasExistingPin = runCatching { storage.hasPin() }.getOrDefault(false)
                val requiresCurrentAuth = hasExistingPin && (newPin != null || enableLock == false)
                if (requiresCurrentAuth) {
                    val nowElapsed = SystemClock.elapsedRealtime()
                    val nowWall = System.currentTimeMillis()
                    val remainingMs = runCatching {
                        storage.getPinLockoutRemainingMs(nowElapsed, nowWall)
                    }.getOrDefault(0L)
                    if (remainingMs > 0L) {
                        val sec = remainingMsToSec(remainingMs)
                        val attempts = runCatching { storage.getPinFailedAttempts() }.getOrDefault(0)
                        _uiState.update {
                            it.copy(
                                pinFailedAttempts = attempts,
                                pinLockoutRemainingSec = sec
                            )
                        }
                        return@withLock Result.failure(
                            SecurityException(
                                if (isRu()) "Слишком много попыток. Подождите ${sec}с"
                                else "Too many attempts. Wait ${sec}s"
                            )
                        )
                    }
                    val verified = currentPin != null &&
                        currentPin.isNotEmpty() &&
                        runCatching { storage.verifyPin(currentPin) }.getOrDefault(false)
                    if (!verified) {
                        val lockoutMs = runCatching { storage.recordPinFailure(nowElapsed, nowWall) }.getOrDefault(0L)
                        val effectiveRemainingMs = maxOf(
                            lockoutMs,
                            runCatching { storage.getPinLockoutRemainingMs(nowElapsed, nowWall) }.getOrDefault(0L)
                        )
                        val attempts = runCatching { storage.getPinFailedAttempts() }.getOrDefault(0)
                        _uiState.update {
                            it.copy(
                                pinFailedAttempts = attempts,
                                pinLockoutRemainingSec = remainingMsToSec(effectiveRemainingMs)
                            )
                        }
                        return@withLock Result.failure(
                            SecurityException(if (isRu()) "Неверный текущий PIN-код" else "Invalid current PIN")
                        )
                    }
                    runCatching { storage.resetPinFailures() }
                }

                if (newPin != null) {
                    if (newPin.isEmpty()) {
                        runCatching { storage.clearPin() }.getOrElse { return@withLock Result.failure(it) }
                    } else {
                        if (newPin.size !in 6..8 || !newPin.all { it in '0'..'9' }) {
                            return@withLock Result.failure(
                                IllegalArgumentException(
                                    if (isRu()) "PIN-код должен содержать от 6 до 8 цифр"
                                    else "PIN must be 6 to 8 digits"
                                )
                            )
                        }
                        runCatching { storage.savePinHash(newPin) }.getOrElse { return@withLock Result.failure(it) }
                    }
                }

                val updatedHasPin = runCatching { storage.hasPin() }.getOrDefault(false)
                Result.success(updatedHasPin)
            }
        }
        val updatedHasPin = opResult.getOrElse { return Result.failure(it) }
        val targetLockEnabled = enableLock ?: _uiState.value.settings.lockEnabled
        persistSettings { it.copy(lockEnabled = targetLockEnabled, hasPin = updatedHasPin) }
        _uiState.update { it.copy(pinFailedAttempts = 0, pinLockoutRemainingSec = 0) }
        showBanner(
            when {
                newPin != null && newPin.isEmpty() ->
                    if (isRu()) "Резервный PIN-код удалён" else "Backup PIN removed"
                newPin != null ->
                    if (isRu()) "PIN-код сохранён (PBKDF2)" else "PIN saved (PBKDF2)"
                targetLockEnabled ->
                    if (isRu()) "Защита при входе включена" else "App lock enabled"
                else ->
                    if (isRu()) "Защита при входе отключена" else "App lock disabled"
            }
        )
        return Result.success(Unit)
    }

    suspend fun toggleAppLock(
        enabled: Boolean,
        currentPin: CharArray? = null,
        biometricsAvailable: Boolean = true
    ): Result<Unit> {
        val hasPin = withContext(Dispatchers.IO) {
            storageMutex.withLock { runCatching { storage.hasPin() }.getOrDefault(false) }
        }
        if (!enabled && hasPin) {
            return updatePinSecure(currentPin = currentPin, newPin = null, enableLock = false)
        }
        if (enabled && !hasPin && !biometricsAvailable) {
            return Result.failure(
                IllegalStateException(
                    if (isRu()) "Сначала задайте PIN (от 6 цифр) или настройте биометрию"
                    else "Set a PIN (6+ digits) or configure biometrics first"
                )
            )
        }
        persistSettings { it.copy(lockEnabled = enabled, hasPin = hasPin) }
        showBanner(
            if (enabled) (if (isRu()) "Защита при входе включена" else "App lock enabled")
            else (if (isRu()) "Защита при входе отключена" else "App lock disabled")
        )
        return Result.success(Unit)
    }

    fun toggleDarkTheme() {
        updateSettings {
            val nextMode = if (it.themeMode == ThemeMode.DARK) ThemeMode.LIGHT else ThemeMode.DARK
            it.copy(themeMode = nextMode)
        }
    }

    fun setFontSize(sp: Int) {
        updateSettings { it.copy(tableFontSizeSp = sp.coerceIn(10, 18), sqlFontSizeSp = sp.coerceIn(10, 20)) }
    }

    fun clearBanner() {
        bannerDismissJob?.cancel()
        bannerDismissJob = null
        _uiState.update { it.copy(statusBanner = null, bannerUndoEntryId = null) }
    }

    fun clearConnectionError() {
        _uiState.update { it.copy(connectionError = null) }
    }

    fun showBanner(msg: String, undoEntryId: String? = null) {
        val safeMsg = PinSecurityHelper.redactSecrets(msg)
        bannerDismissJob?.cancel()
        _uiState.update { it.copy(statusBanner = safeMsg, bannerUndoEntryId = undoEntryId) }
        bannerDismissJob = viewModelScope.launch {
            kotlinx.coroutines.delay(3500L)
            _uiState.update { state ->
                if (state.statusBanner == safeMsg) state.copy(statusBanner = null, bannerUndoEntryId = null) else state
            }
        }
    }

    fun saveConnection(config: ConnectionConfig) {
        val current = _uiState.value.connections.toMutableList()
        val idx = current.indexOfFirst { it.id == config.id }
        if (idx >= 0) current[idx] = config else current.add(0, config)
        _uiState.update { it.copy(connections = current) }
        persistAsync { storage.saveConnections(current) }
        showBanner(if (isRu()) "Подключение «${config.name}» сохранено" else "Connection '${config.name}' saved")
    }

    fun deleteConnection(id: String) {
        if (_uiState.value.activeConnection?.id == id) disconnect()
        val updated = _uiState.value.connections.filterNot { it.id == id }
        _uiState.update { it.copy(connections = updated) }
        persistAsync { storage.saveConnections(updated) }
        showBanner(if (isRu()) "Подключение удалено" else "Connection deleted")
    }

    private fun findSshHostKeyException(ex: Throwable?): SshHostKeyException? {
        var cur: Throwable? = ex
        while (cur != null) {
            if (cur is SshHostKeyException) return cur
            cur = cur.cause
        }
        return null
    }

    private fun toSshPrompt(
        sshEx: SshHostKeyException,
        config: ConnectionConfig,
        isTestOnly: Boolean
    ): SshHostKeyPrompt = when (sshEx) {
        is SshHostKeyException.UnknownHost -> SshHostKeyPrompt(
            host = sshEx.host,
            port = sshEx.port,
            keyType = sshEx.keyType,
            fingerprint = sshEx.fingerprint,
            expectedFingerprint = null,
            isMismatch = false,
            targetConfig = config,
            isTestOnly = isTestOnly
        )
        is SshHostKeyException.KeyMismatch -> SshHostKeyPrompt(
            host = sshEx.host,
            port = sshEx.port,
            keyType = sshEx.keyType,
            fingerprint = sshEx.actualFingerprint,
            expectedFingerprint = sshEx.expectedFingerprint,
            isMismatch = true,
            targetConfig = config,
            isTestOnly = isTestOnly
        )
    }

    fun acceptSshHostKey() {
        val prompt = _uiState.value.pendingSshHostKeyPrompt ?: return
        val savedCallback = pendingTestCallback
        pendingTestCallback = null
        _uiState.update { it.copy(pendingSshHostKeyPrompt = null) }
        viewModelScope.launch {
            val saveRes = withContext(Dispatchers.IO) {
                storageMutex.withLock {
                    runCatching {
                        storage.saveKnownHostFingerprint(prompt.host, prompt.port, prompt.keyType, prompt.fingerprint)
                        storage.getAllKnownHosts()
                    }
                }
            }
            saveRes.onSuccess { hosts ->
                _uiState.update { it.copy(knownHosts = hosts) }
                if (prompt.isTestOnly) {
                    if (savedCallback != null) {
                        testConnection(prompt.targetConfig, savedCallback)
                    }
                } else {
                    connect(prompt.targetConfig)
                }
            }.onFailure { err ->
                val safeErr = redactErr(err, if (isRu()) "Не удалось сохранить ключ SSH-хоста" else "Failed to save SSH host key")
                showBanner(safeErr)
                savedCallback?.invoke(Result.failure(Exception(safeErr)))
            }
        }
    }

    fun dismissSshHostKeyPrompt() {
        val savedCallback = pendingTestCallback
        pendingTestCallback = null
        _uiState.update { it.copy(pendingSshHostKeyPrompt = null, isConnecting = false) }
        savedCallback?.invoke(
            Result.failure(
                SecurityException(if (isRu()) "Ключ SSH-хоста отклонён пользователем" else "SSH host key rejected by user")
            )
        )
    }

    fun testConnection(config: ConnectionConfig, onResult: (Result<String>) -> Unit) {
        testConnectionJob?.cancel()
        lateinit var job: Job
        job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val networkIssue = NetworkDiagnostics.checkConnectionConfig(getApplication(), config, isRu())
                if (networkIssue != null) {
                    onResult(Result.failure(Exception(PinSecurityHelper.redactSecrets(networkIssue))))
                    return@launch
                }
                val s = _uiState.value.settings
                val tempSession = SessionFactory.create(config, knownHostStore = storage).also {
                    it.applyRuntimeSettings(s.connectTimeoutSec, s.queryTimeoutSec, s.sqlMaxRows)
                }
                val res = tempSession.testConnection()
                val sshEx = findSshHostKeyException(res.exceptionOrNull())
                if (sshEx != null) {
                    pendingTestCallback = onResult
                    _uiState.update { it.copy(pendingSshHostKeyPrompt = toSshPrompt(sshEx, config, isTestOnly = true)) }
                } else {
                    val safeRes = if (res.isFailure) {
                        val friendly = PinSecurityHelper.redactSecrets(
                            NetworkDiagnostics.describeConnectionError(
                                context = getApplication(),
                                config = config,
                                error = res.exceptionOrNull(),
                                isRu = isRu()
                            )
                        )
                        Result.failure(Exception(friendly))
                    } else {
                        res
                    }
                    onResult(safeRes)
                }
            } finally {
                if (testConnectionJob === job) {
                    testConnectionJob = null
                }
            }
        }
        testConnectionJob = job
        job.start()
    }

    fun importSqliteFile(uri: Uri, onImported: (Result<String>) -> Unit) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                storage.importSqliteFromUri(uri).map { it.absolutePath }
            }
            onImported(res)
        }
    }

    fun createNewSqliteFile(name: String): String =
        DemoDatabaseSeeder.createEmptyDatabase(getApplication(), name).absolutePath

    fun createDemoSqliteFile(): String =
        DemoDatabaseSeeder.ensureDemoDatabase(getApplication()).absolutePath

    private fun AppUiState.withClearedSession(): AppUiState = copy(
        activeConnection = null,
        pendingSshHostKeyPrompt = null,
        schemas = emptyList(),
        selectedSchema = null,
        tables = emptyList(),
        isLoadingSchema = false,
        tableSearchQuery = "",
        allKnownColumns = emptyList(),
        openTabs = emptyList(),
        activeTabId = null,
        auditLog = emptyList(),
        erNodes = emptyList(),
        erRelations = emptyList(),
        isLoadingEr = false,
        serverMonitor = null,
        isLoadingMonitor = false,
        monitorAutoRefreshSec = 0,
        statusBanner = null,
        bannerUndoEntryId = null,
        importProgress = null
    )

    fun connect(config: ConnectionConfig) {
        val gen = ++sessionGeneration
        cancelSessionJobs()
        pendingTestCallback = null
        synchronized(inFlightUndoIds) { inFlightUndoIds.clear() }
        lastDataTabId = null
        lastSqlTabId = null
        viewModelScope.launch {
            val prevSession = session
            session = null
            if (prevSession != null) {
                withContext(Dispatchers.IO) { runCatching { prevSession.disconnect() } }
            }
            if (gen != sessionGeneration) return@launch
            val networkIssue = NetworkDiagnostics.checkConnectionConfig(getApplication(), config, isRu())
            if (networkIssue != null) {
                _uiState.update {
                    it.withClearedSession().copy(
                        isConnecting = false,
                        connectionError = PinSecurityHelper.redactSecrets(networkIssue)
                    )
                }
                return@launch
            }
            _uiState.update {
                it.withClearedSession().copy(
                    isConnecting = true,
                    connectionError = null
                )
            }
            val newSession = SessionFactory.create(config, knownHostStore = storage).also {
                val s = _uiState.value.settings
                it.applyRuntimeSettings(s.connectTimeoutSec, s.queryTimeoutSec, s.sqlMaxRows)
            }
            val result = newSession.connect()
            if (gen != sessionGeneration) {
                withContext(Dispatchers.IO) { runCatching { newSession.disconnect() } }
                return@launch
            }
            if (result.isSuccess) {
                session = newSession
                sqlTabCounter = 1
                val defaultSql = when (config.type) {
                    DatabaseType.SQLITE -> "SELECT name, type FROM sqlite_master WHERE type IN ('table','view') ORDER BY name;"
                    DatabaseType.POSTGRESQL -> "SELECT version();"
                    DatabaseType.MYSQL, DatabaseType.MARIADB -> "SELECT VERSION();"
                    DatabaseType.MSSQL -> "SELECT @@VERSION;"
                    DatabaseType.REDIS -> "INFO server"
                }
                val initialSqlTab = OpenWorkspaceTab.SqlTab(title = "SQL 1", sqlText = defaultSql)
                lastSqlTabId = initialSqlTab.id
                lastDataTabId = null
                _uiState.update {
                    it.withClearedSession().copy(
                        activeConnection = config,
                        isConnecting = false,
                        currentTab = WorkspaceTab.NAVIGATOR,
                        openTabs = listOf(initialSqlTab),
                        activeTabId = initialSqlTab.id
                    )
                }
                loadSchemasAndTables()
            } else {
                val ex = result.exceptionOrNull()
                val sshEx = findSshHostKeyException(ex)
                if (sshEx != null) {
                    _uiState.update {
                        it.withClearedSession().copy(
                            isConnecting = false,
                            pendingSshHostKeyPrompt = toSshPrompt(sshEx, config, isTestOnly = false)
                        )
                    }
                    return@launch
                }
                val detailed = PinSecurityHelper.redactSecrets(
                    NetworkDiagnostics.describeConnectionError(
                        context = getApplication(),
                        config = config,
                        error = ex,
                        isRu = isRu()
                    )
                )
                _uiState.update {
                    it.withClearedSession().copy(
                        isConnecting = false,
                        connectionError = detailed
                    )
                }
            }
        }
    }

    fun disconnect() {
        sessionGeneration++
        cancelSessionJobs()
        pendingTestCallback = null
        synchronized(inFlightUndoIds) { inFlightUndoIds.clear() }
        lastDataTabId = null
        lastSqlTabId = null
        val closingSession = session
        session = null
        viewModelScope.launch(Dispatchers.IO) {
            if (closingSession != null) {
                runCatching { closingSession.disconnect() }
            }
            DataExporter.cleanupStaleCacheFiles(getApplication())
        }
        _uiState.update {
            it.withClearedSession().copy(
                isConnecting = false
            )
        }
    }

    fun selectWorkspaceSection(section: WorkspaceTab) {
        val state = _uiState.value
        when (section) {
            WorkspaceTab.DATA -> {
                val targetId = lastDataTabId?.takeIf { id -> state.openTabs.any { it.id == id && it is OpenWorkspaceTab.TableTab } }
                    ?: state.openTabs.filterIsInstance<OpenWorkspaceTab.TableTab>().lastOrNull()?.id
                if (targetId != null) lastDataTabId = targetId
                _uiState.update { it.copy(currentTab = section, activeTabId = targetId ?: it.activeTabId) }
            }
            WorkspaceTab.SQL -> {
                val targetId = lastSqlTabId?.takeIf { id -> state.openTabs.any { it.id == id && it is OpenWorkspaceTab.SqlTab } }
                    ?: state.openTabs.filterIsInstance<OpenWorkspaceTab.SqlTab>().lastOrNull()?.id
                if (targetId != null) {
                    lastSqlTabId = targetId
                    _uiState.update { it.copy(currentTab = section, activeTabId = targetId) }
                } else {
                    addNewSqlTab()
                }
            }
            WorkspaceTab.ER_DIAGRAM -> {
                if (state.erNodes.isEmpty()) loadErDiagram()
                _uiState.update { it.copy(currentTab = section) }
            }
            WorkspaceTab.MONITOR -> {
                loadServerMonitor()
                _uiState.update { it.copy(currentTab = section) }
            }
            else -> _uiState.update { it.copy(currentTab = section) }
        }
    }

    fun selectOpenTab(tabId: String) {
        val tab = _uiState.value.openTabs.firstOrNull { it.id == tabId } ?: return
        val targetSection = when (tab) {
            is OpenWorkspaceTab.TableTab -> {
                lastDataTabId = tabId
                WorkspaceTab.DATA
            }
            is OpenWorkspaceTab.SqlTab -> {
                lastSqlTabId = tabId
                WorkspaceTab.SQL
            }
        }
        _uiState.update { it.copy(activeTabId = tabId, currentTab = targetSection) }
    }

    fun closeOpenTab(tabId: String) {
        session?.cancelCurrentQuery(tabId)
        sqlJobs.remove(tabId)?.cancel()
        sqlRunIds.remove(tabId)
        tableLoadJobs.remove(tabId)?.cancel()
        val state = _uiState.value
        val closingActive = state.activeTabId == tabId
        val remaining = state.openTabs.filterNot { it.id == tabId }
        if (lastDataTabId == tabId) {
            lastDataTabId = remaining.filterIsInstance<OpenWorkspaceTab.TableTab>().lastOrNull()?.id
        }
        if (lastSqlTabId == tabId) {
            lastSqlTabId = remaining.filterIsInstance<OpenWorkspaceTab.SqlTab>().lastOrNull()?.id
        }
        val newActive = if (closingActive) remaining.lastOrNull()?.id else state.activeTabId
        val nextSection = if (!closingActive) {
            state.currentTab
        } else {
            when (remaining.firstOrNull { it.id == newActive }) {
                is OpenWorkspaceTab.TableTab -> {
                    lastDataTabId = newActive
                    WorkspaceTab.DATA
                }
                is OpenWorkspaceTab.SqlTab -> {
                    lastSqlTabId = newActive
                    if (state.currentTab == WorkspaceTab.DATA) WorkspaceTab.NAVIGATOR else state.currentTab
                }
                null -> WorkspaceTab.NAVIGATOR
            }
        }
        _uiState.update { it.copy(openTabs = remaining, activeTabId = newActive, currentTab = nextSection) }
    }

    fun addNewSqlTab(initialSql: String = "") {
        sqlTabCounter += 1
        val newTab = OpenWorkspaceTab.SqlTab(title = "SQL $sqlTabCounter", sqlText = initialSql)
        lastSqlTabId = newTab.id
        _uiState.update {
            it.copy(openTabs = it.openTabs + newTab, activeTabId = newTab.id, currentTab = WorkspaceTab.SQL)
        }
    }

    fun updateTableSearch(query: String) {
        _uiState.update { it.copy(tableSearchQuery = query) }
    }

    fun loadSchemasAndTables() {
        val activeSession = session ?: return
        val gen = sessionGeneration
        schemaLoadJob?.cancel()
        lateinit var job: Job
        job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                _uiState.update { it.copy(isLoadingSchema = true, connectionError = null) }
                val schemasRes = activeSession.getSchemas()
                if (gen != sessionGeneration) return@launch
                val schemas = schemasRes.getOrElse { emptyList() }
                val chosenSchema = _uiState.value.selectedSchema?.takeIf { it in schemas } ?: schemas.firstOrNull()
                val tablesRes = activeSession.getTables(chosenSchema)
                if (gen != sessionGeneration) return@launch
                val rawErr = schemasRes.exceptionOrNull() ?: tablesRes.exceptionOrNull()
                val formattedErr = rawErr?.let { err ->
                    NetworkDiagnostics.describeIfNetworkError(
                        context = getApplication(),
                        config = _uiState.value.activeConnection,
                        error = err,
                        isRu = isRu()
                    )?.let { PinSecurityHelper.redactSecrets(it) }
                        ?: redactErr(err, if (isRu()) "Ошибка загрузки схемы" else "Schema load error")
                }
                _uiState.update {
                    it.copy(
                        schemas = schemas,
                        selectedSchema = chosenSchema,
                        tables = tablesRes.getOrElse { emptyList() },
                        isLoadingSchema = false,
                        connectionError = formattedErr
                    )
                }
            } finally {
                if (schemaLoadJob === job) {
                    schemaLoadJob = null
                }
            }
        }
        schemaLoadJob = job
        job.start()
    }

    fun selectSchema(schema: String) {
        val activeSession = session ?: return
        val gen = sessionGeneration
        schemaLoadJob?.cancel()
        lateinit var job: Job
        job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                _uiState.update {
                    it.copy(
                        selectedSchema = schema,
                        isLoadingSchema = true,
                        connectionError = null,
                        erNodes = emptyList(),
                        erRelations = emptyList()
                    )
                }
                val tablesRes = activeSession.getTables(schema)
                if (gen != sessionGeneration) return@launch
                val formattedErr = tablesRes.exceptionOrNull()?.let { err ->
                    NetworkDiagnostics.describeIfNetworkError(
                        context = getApplication(),
                        config = _uiState.value.activeConnection,
                        error = err,
                        isRu = isRu()
                    )?.let { PinSecurityHelper.redactSecrets(it) }
                        ?: redactErr(err, if (isRu()) "Ошибка загрузки таблиц" else "Tables load error")
                }
                _uiState.update {
                    it.copy(
                        tables = tablesRes.getOrElse { emptyList() },
                        isLoadingSchema = false,
                        connectionError = formattedErr
                    )
                }
            } finally {
                if (schemaLoadJob === job) {
                    schemaLoadJob = null
                }
            }
        }
        schemaLoadJob = job
        job.start()
    }

    fun openTable(table: TableInfo, subTab: TableSubTab = TableSubTab.DATA) {
        val existing = _uiState.value.openTabs
            .filterIsInstance<OpenWorkspaceTab.TableTab>()
            .firstOrNull { it.table.name == table.name && it.table.schema == table.schema }

        if (existing != null) {
            lastDataTabId = existing.id
            updateTableTab(existing.id) { it.copy(subTab = subTab) }
            _uiState.update { it.copy(activeTabId = existing.id, currentTab = WorkspaceTab.DATA) }
            if (existing.data == null) loadTableTabAll(existing.id)
            return
        }

        val newTab = OpenWorkspaceTab.TableTab(
            table = table,
            subTab = subTab,
            pageSize = _uiState.value.settings.defaultPageSize
        )
        lastDataTabId = newTab.id
        _uiState.update {
            it.copy(openTabs = it.openTabs + newTab, activeTabId = newTab.id, currentTab = WorkspaceTab.DATA)
        }
        loadTableTabAll(newTab.id)
    }

    fun openTableInSql(table: TableInfo) {
        val dbType = _uiState.value.activeConnection?.type ?: DatabaseType.SQLITE
        if (dbType == DatabaseType.REDIS) {
            openTable(table, TableSubTab.DATA)
            return
        }
        val query = buildSelectPreviewSql(dbType, table.schema, table.name, limit = 100)
        addNewSqlTab(query)
        executeSql(query)
    }

    private fun updateTableTab(tabId: String, transform: (OpenWorkspaceTab.TableTab) -> OpenWorkspaceTab.TableTab) {
        _uiState.update { state ->
            state.copy(
                openTabs = state.openTabs.map { tab ->
                    if (tab.id == tabId && tab is OpenWorkspaceTab.TableTab) transform(tab) else tab
                }
            )
        }
    }

    private fun updateSqlTab(tabId: String, transform: (OpenWorkspaceTab.SqlTab) -> OpenWorkspaceTab.SqlTab) {
        _uiState.update { state ->
            state.copy(
                openTabs = state.openTabs.map { tab ->
                    if (tab.id == tabId && tab is OpenWorkspaceTab.SqlTab) transform(tab) else tab
                }
            )
        }
    }

    fun selectTableSubTab(subTab: TableSubTab) {
        val tabId = _uiState.value.activeTableTab?.id ?: return
        updateTableTab(tabId) { it.copy(subTab = subTab) }
    }

    fun reloadActiveTable() {
        val tabId = _uiState.value.activeTableTab?.id ?: return
        loadTableTabAll(tabId)
    }

    private fun resolveSearchColumns(tab: OpenWorkspaceTab.TableTab, cols: List<ColumnInfo>): List<String> {
        if (tab.searchColumns.isNotEmpty()) {
            return tab.searchColumns.toList()
        }
        return cols
            .filterNot { it.dataType.contains("BLOB", ignoreCase = true) || it.dataType.contains("BINARY", ignoreCase = true) }
            .map { it.name }
            .ifEmpty { tab.data?.columns.orEmpty() }
    }

    private fun loadTableTabAll(tabId: String) {
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tab = _uiState.value.openTabs.firstOrNull { it.id == tabId } as? OpenWorkspaceTab.TableTab ?: return
        tableLoadJobs.remove(tabId)?.cancel()
        lateinit var job: Job
        job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                updateTableTab(tabId) { it.copy(isLoading = true, error = null, selectedRowIndices = emptySet()) }
                val cols = activeSession.getTableColumns(tab.table.schema, tab.table.name).getOrElse { emptyList() }
                if (gen != sessionGeneration) return@launch
                val idxs = activeSession.getTableIndexes(tab.table.schema, tab.table.name).getOrElse { emptyList() }
                val ddlFallback = if (isRu()) "-- DDL недоступен" else "-- DDL unavailable"
                val ddl = activeSession.getTableDdl(tab.table.schema, tab.table.name).getOrElse { ddlFallback }
                val safety = activeSession.getTableUndoSafety(tab.table.schema, tab.table.name).getOrNull()
                if (gen != sessionGeneration) return@launch

                if (cols.isNotEmpty()) {
                    _uiState.update { s ->
                        s.copy(allKnownColumns = (s.allKnownColumns + cols.map { it.name }).distinct())
                    }
                }

                val currentTab = _uiState.value.openTabs.firstOrNull { it.id == tabId } as? OpenWorkspaceTab.TableTab ?: tab
                val searchableCols = resolveSearchColumns(currentTab, cols)
                val dataRes = activeSession.getTableData(
                    schema = currentTab.table.schema,
                    table = currentTab.table.name,
                    limit = currentTab.pageSize,
                    offset = currentTab.pageOffset,
                    orderBy = currentTab.sortColumn,
                    ascending = currentTab.sortAscending,
                    filterWhere = currentTab.filterWhere.ifBlank { null },
                    searchQuery = currentTab.searchText.ifBlank { null },
                    searchColumns = searchableCols,
                    searchOperator = currentTab.searchOperator
                )
                if (gen != sessionGeneration) return@launch
                val formattedErr = dataRes.exceptionOrNull()?.let { err ->
                    NetworkDiagnostics.describeIfNetworkError(
                        context = getApplication(),
                        config = _uiState.value.activeConnection,
                        error = err,
                        isRu = isRu()
                    )?.let { PinSecurityHelper.redactSecrets(it) }
                        ?: redactErr(err, if (isRu()) "Ошибка загрузки данных" else "Data load error")
                }
                updateTableTab(tabId) {
                    it.copy(
                        columns = cols,
                        indexes = idxs,
                        ddl = ddl,
                        undoSafety = safety,
                        data = dataRes.getOrNull() ?: it.data,
                        error = formattedErr,
                        isLoading = false
                    )
                }
            } finally {
                if (tableLoadJobs[tabId] === job) {
                    tableLoadJobs.remove(tabId)
                }
            }
        }
        tableLoadJobs[tabId] = job
        job.start()
    }

    private fun loadTableTabDataOnly(tabId: String) {
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tab = _uiState.value.openTabs.firstOrNull { it.id == tabId } as? OpenWorkspaceTab.TableTab ?: return
        tableLoadJobs.remove(tabId)?.cancel()
        lateinit var job: Job
        job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                updateTableTab(tabId) { it.copy(isLoading = true, error = null, selectedRowIndices = emptySet()) }
                val searchableCols = resolveSearchColumns(tab, tab.columns)
                val dataRes = activeSession.getTableData(
                    schema = tab.table.schema,
                    table = tab.table.name,
                    limit = tab.pageSize,
                    offset = tab.pageOffset,
                    orderBy = tab.sortColumn,
                    ascending = tab.sortAscending,
                    filterWhere = tab.filterWhere.ifBlank { null },
                    searchQuery = tab.searchText.ifBlank { null },
                    searchColumns = searchableCols,
                    searchOperator = tab.searchOperator
                )
                if (gen != sessionGeneration) return@launch
                val formattedErr = dataRes.exceptionOrNull()?.let { err ->
                    NetworkDiagnostics.describeIfNetworkError(
                        context = getApplication(),
                        config = _uiState.value.activeConnection,
                        error = err,
                        isRu = isRu()
                    )?.let { PinSecurityHelper.redactSecrets(it) }
                        ?: redactErr(err, if (isRu()) "Ошибка загрузки данных" else "Data load error")
                }
                updateTableTab(tabId) {
                    it.copy(
                        data = dataRes.getOrNull() ?: it.data,
                        error = formattedErr,
                        isLoading = false
                    )
                }
            } finally {
                if (tableLoadJobs[tabId] === job) {
                    tableLoadJobs.remove(tabId)
                }
            }
        }
        tableLoadJobs[tabId] = job
        job.start()
    }

    fun toggleSort(columnName: String) {
        val tab = _uiState.value.activeTableTab ?: return
        val ascending = if (tab.sortColumn == columnName) !tab.sortAscending else true
        updateTableTab(tab.id) { it.copy(sortColumn = columnName, sortAscending = ascending, pageOffset = 0) }
        loadTableTabDataOnly(tab.id)
    }

    fun applyFilter(whereClause: String) {
        val tab = _uiState.value.activeTableTab ?: return
        updateTableTab(tab.id) { it.copy(filterWhere = whereClause, pageOffset = 0) }
        loadTableTabDataOnly(tab.id)
    }

    fun applyTableSearch(query: String) {
        val tab = _uiState.value.activeTableTab ?: return
        updateTableTab(tab.id) { it.copy(searchText = query, pageOffset = 0) }
        loadTableTabDataOnly(tab.id)
    }

    fun setSearchColumns(selectedCols: Set<String>) {
        val tab = _uiState.value.activeTableTab ?: return
        updateTableTab(tab.id) { it.copy(searchColumns = selectedCols, pageOffset = 0) }
        if (tab.searchText.isNotBlank()) {
            loadTableTabDataOnly(tab.id)
        }
    }

    fun setSearchOperator(operator: SearchOperator) {
        val tab = _uiState.value.activeTableTab ?: return
        updateTableTab(tab.id) { it.copy(searchOperator = operator, pageOffset = 0) }
        if (tab.searchText.isNotBlank()) {
            loadTableTabDataOnly(tab.id)
        }
    }

    fun toggleFreezeFirstColumn() {
        val tab = _uiState.value.activeTableTab ?: return
        updateTableTab(tab.id) { it.copy(freezeFirstColumn = !it.freezeFirstColumn) }
    }

    fun setHiddenColumns(hidden: Set<String>) {
        val tab = _uiState.value.activeTableTab ?: return
        updateTableTab(tab.id) { it.copy(hiddenColumns = hidden) }
    }

    fun setTableAutoRefresh(seconds: Int) {
        val tab = _uiState.value.activeTableTab ?: return
        updateTableTab(tab.id) { it.copy(autoRefreshSec = seconds) }
    }

    fun setMonitorAutoRefresh(seconds: Int) {
        _uiState.update { it.copy(monitorAutoRefreshSec = seconds) }
    }

    fun silentRefreshActiveTable() {
        val tab = _uiState.value.activeTableTab ?: return
        if (!tab.isLoading) loadTableTabDataOnly(tab.id)
    }

    // 1-Tap Foreign Key Jump (e.g. foreignKeyRef = "schema.products(id)" or "products(id)", value = "6")
    fun jumpToForeignKey(foreignKeyRef: String, value: String) {
        val rawTarget = foreignKeyRef.substringBefore("(").trim()
        val refColName = foreignKeyRef.substringAfter("(", "").substringBefore(")").trim().trim('"', '`', '[', ']')
        if (rawTarget.isBlank() || refColName.isBlank()) return

        val refSchema: String?
        val refTableName: String
        if (rawTarget.contains('.')) {
            refSchema = rawTarget.substringBeforeLast('.').trim().trim('"', '`', '[', ']').ifBlank { null }
            refTableName = rawTarget.substringAfterLast('.').trim().trim('"', '`', '[', ']')
        } else {
            refSchema = _uiState.value.selectedSchema
            refTableName = rawTarget.trim('"', '`', '[', ']')
        }

        val matchedTable = _uiState.value.tables.firstOrNull {
            it.name.equals(refTableName, ignoreCase = true) &&
                (refSchema == null || it.schema == refSchema)
        } ?: TableInfo(schema = refSchema, name = refTableName)

        val existing = _uiState.value.openTabs
            .filterIsInstance<OpenWorkspaceTab.TableTab>()
            .firstOrNull {
                it.table.name.equals(matchedTable.name, ignoreCase = true) &&
                    it.table.schema == matchedTable.schema
            }

        val targetTabId = if (existing != null) {
            lastDataTabId = existing.id
            updateTableTab(existing.id) {
                it.copy(
                    subTab = TableSubTab.DATA,
                    searchText = value,
                    searchColumns = setOf(refColName),
                    searchOperator = SearchOperator.EQUALS,
                    filterWhere = "",
                    pageOffset = 0
                )
            }
            _uiState.update { it.copy(activeTabId = existing.id, currentTab = WorkspaceTab.DATA) }
            existing.id
        } else {
            val newTab = OpenWorkspaceTab.TableTab(
                table = matchedTable,
                subTab = TableSubTab.DATA,
                pageSize = _uiState.value.settings.defaultPageSize,
                searchText = value,
                searchColumns = setOf(refColName),
                searchOperator = SearchOperator.EQUALS
            )
            lastDataTabId = newTab.id
            _uiState.update {
                it.copy(openTabs = it.openTabs + newTab, activeTabId = newTab.id, currentTab = WorkspaceTab.DATA)
            }
            newTab.id
        }
        loadTableTabAll(targetTabId)
        val displayTarget = if (!matchedTable.schema.isNullOrBlank()) "${matchedTable.schema}.${matchedTable.name}" else matchedTable.name
        showBanner(
            if (isRu()) "Переход по FK → $displayTarget($refColName = $value)"
            else "FK jump → $displayTarget($refColName = $value)"
        )
    }

    // Filter Presets
    fun saveCurrentFilterPreset(title: String) {
        val tab = _uiState.value.activeTableTab ?: return
        val fallbackTitle = if (isRu()) "Пресет" else "Preset"
        val preset = SavedFilterPreset(
            tableName = tab.table.name,
            title = title.ifBlank { tab.searchText.ifBlank { tab.filterWhere.ifBlank { fallbackTitle } } },
            searchText = tab.searchText,
            searchColumns = tab.searchColumns.toList(),
            searchOperator = tab.searchOperator,
            filterWhere = tab.filterWhere
        )
        val updated = listOf(preset) + _uiState.value.filterPresets
        _uiState.update { it.copy(filterPresets = updated) }
        persistAsync { storage.saveFilterPresets(updated) }
        showBanner(if (isRu()) "Пресет «${preset.title}» сохранён" else "Preset '${preset.title}' saved")
    }

    fun applyFilterPreset(preset: SavedFilterPreset) {
        val tab = _uiState.value.activeTableTab ?: return
        updateTableTab(tab.id) {
            it.copy(
                searchText = preset.searchText,
                searchColumns = preset.searchColumns.toSet(),
                searchOperator = preset.searchOperator,
                filterWhere = preset.filterWhere,
                pageOffset = 0
            )
        }
        loadTableTabDataOnly(tab.id)
    }

    fun deleteFilterPreset(presetId: String) {
        val updated = _uiState.value.filterPresets.filterNot { it.id == presetId }
        _uiState.update { it.copy(filterPresets = updated) }
        persistAsync { storage.saveFilterPresets(updated) }
    }

    // GUI ALTER TABLE (Add / Rename / Drop Column)
    private fun quoteIdent(ident: String): String {
        return when (_uiState.value.activeConnection?.type) {
            DatabaseType.MYSQL, DatabaseType.MARIADB -> "`${ident.replace("`", "``")}`"
            DatabaseType.MSSQL -> "[${ident.replace("]", "]]")}]"
            else -> "\"${ident.replace("\"", "\"\"")}\""
        }
    }

    private fun qualifiedActiveTable(tab: OpenWorkspaceTab.TableTab): String {
        val type = _uiState.value.activeConnection?.type
        val schema = tab.table.schema
        return if (!schema.isNullOrBlank() && type != DatabaseType.SQLITE) {
            "${quoteIdent(schema)}.${quoteIdent(tab.table.name)}"
        } else {
            quoteIdent(tab.table.name)
        }
    }

    fun alterAddColumn(name: String, dataType: String, notNull: Boolean, defaultValue: String) {
        if (_uiState.value.isReadOnly) {
            showBanner(
                if (isRu()) "Режим «Только чтение» — изменение структуры заблокировано"
                else "Read-only mode — schema modification blocked"
            )
            return
        }
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tab = _uiState.value.activeTableTab ?: return
        val dbType = _uiState.value.activeConnection?.type ?: DatabaseType.SQLITE
        val sql = runCatching {
            buildAlterAddColumnSql(
                dbType = dbType,
                schema = tab.table.schema,
                tableName = tab.table.name,
                columnName = name,
                dataType = dataType,
                notNull = notNull,
                defaultValue = defaultValue
            )
        }.getOrElse { err ->
            val msg = redactErr(
                err,
                if (isRu()) "Некорректные параметры колонки" else "Invalid column parameters"
            )
            updateTableTab(tab.id) { it.copy(error = msg) }
            showBanner(msg)
            return
        }
        viewModelScope.launch {
            val res = activeSession.executeQuery(sql)
            if (gen != sessionGeneration) return@launch
            if (res.isSuccess) {
                _uiState.update { it.copy(erNodes = emptyList(), erRelations = emptyList()) }
                showBanner(
                    if (isRu()) "Колонка «${name.trim()}» добавлена"
                    else "Column '${name.trim()}' added"
                )
                loadTableTabAll(tab.id)
            } else {
                val safeErr = redactErr(
                    res.exceptionOrNull(),
                    if (isRu()) "Ошибка ALTER TABLE" else "ALTER TABLE error"
                )
                updateTableTab(tab.id) { it.copy(error = safeErr) }
            }
        }
    }

    fun alterRenameColumn(oldName: String, newName: String) {
        if (_uiState.value.isReadOnly) {
            showBanner(
                if (isRu()) "Режим «Только чтение» — изменение структуры заблокировано"
                else "Read-only mode — schema modification blocked"
            )
            return
        }
        val trimmedNew = newName.trim()
        if (trimmedNew.isEmpty()) return
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tab = _uiState.value.activeTableTab ?: return
        val dbType = _uiState.value.activeConnection?.type ?: DatabaseType.SQLITE
        val sql = buildRenameColumnSql(dbType, tab.table.schema, tab.table.name, oldName, trimmedNew)
        viewModelScope.launch {
            val res = activeSession.executeQuery(sql)
            if (gen != sessionGeneration) return@launch
            if (res.isSuccess) {
                _uiState.update { state ->
                    state.copy(
                        erNodes = emptyList(),
                        erRelations = emptyList(),
                        allKnownColumns = (state.allKnownColumns + trimmedNew).distinct(),
                        openTabs = state.openTabs.map { openTab ->
                            if (openTab is OpenWorkspaceTab.TableTab &&
                                openTab.table.name == tab.table.name &&
                                openTab.table.schema == tab.table.schema
                            ) {
                                openTab.copy(
                                    sortColumn = if (openTab.sortColumn == oldName) trimmedNew else openTab.sortColumn,
                                    searchColumns = if (oldName in openTab.searchColumns) {
                                        (openTab.searchColumns - oldName) + trimmedNew
                                    } else {
                                        openTab.searchColumns
                                    },
                                    hiddenColumns = if (oldName in openTab.hiddenColumns) {
                                        (openTab.hiddenColumns - oldName) + trimmedNew
                                    } else {
                                        openTab.hiddenColumns
                                    }
                                )
                            } else {
                                openTab
                            }
                        }
                    )
                }
                showBanner(
                    if (isRu()) "Колонка переименована: $oldName → $trimmedNew"
                    else "Column renamed: $oldName → $trimmedNew"
                )
                loadTableTabAll(tab.id)
            } else {
                updateTableTab(tab.id) {
                    it.copy(
                        error = redactErr(
                            res.exceptionOrNull(),
                            if (isRu()) "Ошибка переименования" else "Rename error"
                        )
                    )
                }
            }
        }
    }

    fun alterDropColumn(colName: String) {
        if (_uiState.value.isReadOnly) {
            showBanner(
                if (isRu()) "Режим «Только чтение» — удаление колонки заблокировано"
                else "Read-only mode — drop column blocked"
            )
            return
        }
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tab = _uiState.value.activeTableTab ?: return
        val sql = "ALTER TABLE ${qualifiedActiveTable(tab)} DROP COLUMN ${quoteIdent(colName)};"
        viewModelScope.launch {
            val res = activeSession.executeQuery(sql)
            if (gen != sessionGeneration) return@launch
            if (res.isSuccess) {
                _uiState.update { state ->
                    state.copy(
                        erNodes = emptyList(),
                        erRelations = emptyList(),
                        openTabs = state.openTabs.map { openTab ->
                            if (openTab is OpenWorkspaceTab.TableTab &&
                                openTab.table.name == tab.table.name &&
                                openTab.table.schema == tab.table.schema
                            ) {
                                openTab.copy(
                                    sortColumn = if (openTab.sortColumn == colName) null else openTab.sortColumn,
                                    searchColumns = openTab.searchColumns - colName,
                                    hiddenColumns = openTab.hiddenColumns - colName
                                )
                            } else {
                                openTab
                            }
                        }
                    )
                }
                showBanner(
                    if (isRu()) "Колонка «$colName» удалена"
                    else "Column '$colName' dropped"
                )
                loadTableTabAll(tab.id)
            } else {
                updateTableTab(tab.id) {
                    it.copy(
                        error = redactErr(
                            res.exceptionOrNull(),
                            if (isRu()) "Ошибка удаления колонки" else "Drop column error"
                        )
                    )
                }
            }
        }
    }

    fun loadServerMonitor() {
        val activeSession = session ?: return
        val gen = sessionGeneration
        monitorJob?.cancel()
        lateinit var job: Job
        job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                _uiState.update { it.copy(isLoadingMonitor = true) }
                val res = activeSession.getServerMonitorData()
                if (gen != sessionGeneration) return@launch
                _uiState.update {
                    it.copy(
                        serverMonitor = res.getOrNull() ?: it.serverMonitor,
                        isLoadingMonitor = false
                    )
                }
                res.exceptionOrNull()?.let { err ->
                    showBanner(
                        redactErr(err, if (isRu()) "Ошибка монитора сервера" else "Server monitor error")
                    )
                }
            } finally {
                if (monitorJob === job) {
                    monitorJob = null
                }
            }
        }
        monitorJob = job
        job.start()
    }

    fun killServerProcess(processId: String) {
        if (_uiState.value.isReadOnly) {
            showBanner(
                if (isRu()) "Режим «Только чтение» — KILL заблокирован"
                else "Read-only mode — KILL blocked"
            )
            return
        }
        val activeSession = session ?: return
        val gen = sessionGeneration
        viewModelScope.launch {
            val res = activeSession.killProcess(processId)
            if (gen != sessionGeneration) return@launch
            if (res.isSuccess) {
                showBanner(
                    if (isRu()) "Процесс #$processId завершён (KILL)"
                    else "Process #$processId terminated (KILL)"
                )
                loadServerMonitor()
            } else {
                val safeErr = redactErr(res.exceptionOrNull(), if (isRu()) "Ошибка KILL" else "KILL error")
                showBanner(if (isRu()) "Ошибка KILL: $safeErr" else "KILL error: $safeErr")
            }
        }
    }

    fun computeSchemaDiff(
        sourceTable: TableInfo,
        targetTable: TableInfo,
        onResult: (Result<SchemaDiffResult>) -> Unit
    ) {
        val activeSession = session ?: return
        val gen = sessionGeneration
        val dbType = _uiState.value.activeConnection?.type ?: DatabaseType.SQLITE
        val addKeyword = if (dbType == DatabaseType.MSSQL) "ADD" else "ADD COLUMN"
        viewModelScope.launch {
            val res = runCatching {
                val srcCols = activeSession.getTableColumns(sourceTable.schema, sourceTable.name).getOrThrow()
                val tgtCols = activeSession.getTableColumns(targetTable.schema, targetTable.name).getOrThrow()
                val srcMap = srcCols.associateBy { it.name.lowercase(Locale.ROOT) }
                val tgtMap = tgtCols.associateBy { it.name.lowercase(Locale.ROOT) }

                val missingInTarget = srcCols.filter { it.name.lowercase(Locale.ROOT) !in tgtMap }
                val extraInTarget = tgtCols.filter { it.name.lowercase(Locale.ROOT) !in srcMap }
                val mismatches = mutableListOf<Triple<String, String, String>>()
                fun columnSignature(col: ColumnInfo): String {
                    val t = col.typeDetails.ifBlank { col.dataType }
                    val nn = if (col.nullable) "NULL" else "NOT NULL"
                    val pk = if (col.isPrimaryKey) " PK" else ""
                    val def = if (!col.defaultValue.isNullOrBlank()) " DEFAULT ${col.defaultValue}" else ""
                    return "$t $nn$pk$def"
                }
                srcCols.forEach { sc ->
                    val tc = tgtMap[sc.name.lowercase(Locale.ROOT)]
                    if (tc != null) {
                        val sType = sc.typeDetails.ifBlank { sc.dataType }
                        val tType = tc.typeDetails.ifBlank { tc.dataType }
                        val typeDiff = !sType.equals(tType, ignoreCase = true)
                        val nullDiff = sc.nullable != tc.nullable
                        val defDiff = (sc.defaultValue?.trim() ?: "") != (tc.defaultValue?.trim() ?: "")
                        val pkDiff = sc.isPrimaryKey != tc.isPrimaryKey
                        if (typeDiff || nullDiff || defDiff || pkDiff) {
                            mismatches.add(Triple(sc.name, columnSignature(sc), columnSignature(tc)))
                        }
                    }
                }

                val tblIdent = qualifyTableName(dbType, targetTable.schema, targetTable.name)
                val statements = mutableListOf<String>()
                missingInTarget.forEach { col ->
                    val rawType = col.typeDetails.ifBlank { col.dataType }.trim()
                    val qCol = quoteSqlIdentifier(col.name, dbType)
                    val nn = if (!col.nullable) " NOT NULL" else ""
                    val rawDef = col.defaultValue?.trim().orEmpty()
                    val def = when {
                        rawDef.isEmpty() -> ""
                        DataImporter.isSafeServerDefaultExpr(rawDef, dbType) -> " DEFAULT $rawDef"
                        else -> " /* unsafe DEFAULT omitted */"
                    }
                    if (DataImporter.isValidSqlColumnType(rawType)) {
                        statements.add("ALTER TABLE $tblIdent $addKeyword $qCol $rawType$nn$def;")
                    } else {
                        statements.add("-- Небезопасный тип колонки $qCol пропущен: ${DataImporter.sanitizeSqlComment(rawType)}")
                    }
                }
                mismatches.forEach { (colName, srcSig, _) ->
                    val qCol = quoteSqlIdentifier(colName, dbType)
                    val safeSig = DataImporter.sanitizeSqlComment(srcSig)
                    val sc = srcMap[colName.lowercase(Locale.ROOT)]
                    val rawSrcType = (sc?.let { it.typeDetails.ifBlank { it.dataType } } ?: srcSig).trim()
                    if (!DataImporter.isValidSqlColumnType(rawSrcType)) {
                        statements.add("-- Небезопасный тип колонки $qCol пропущен: ${DataImporter.sanitizeSqlComment(rawSrcType)}")
                    } else {
                        val srcNull = if (sc != null && !sc.nullable) " NOT NULL" else " NULL"
                        val rawSrcDef = sc?.defaultValue?.trim().orEmpty()
                        val srcDef = when {
                            rawSrcDef.isEmpty() -> ""
                            DataImporter.isSafeServerDefaultExpr(rawSrcDef, dbType) -> " DEFAULT $rawSrcDef"
                            else -> " /* unsafe DEFAULT omitted */"
                        }
                        val stmt = when (dbType) {
                            DatabaseType.POSTGRESQL -> "ALTER TABLE $tblIdent ALTER COLUMN $qCol TYPE $rawSrcType; -- $safeSig"
                            DatabaseType.MYSQL, DatabaseType.MARIADB -> "ALTER TABLE $tblIdent MODIFY COLUMN $qCol $rawSrcType$srcNull$srcDef;"
                            DatabaseType.MSSQL -> "ALTER TABLE $tblIdent ALTER COLUMN $qCol $rawSrcType$srcNull; -- $safeSig"
                            else -> "-- Измените колонку $qCol: $safeSig"
                        }
                        statements.add(stmt)
                    }
                }
                extraInTarget.forEach { col ->
                    val qCol = quoteSqlIdentifier(col.name, dbType)
                    val safeType = DataImporter.sanitizeSqlComment(col.typeDetails.ifBlank { col.dataType })
                    statements.add("-- Лишняя колонка в целевой таблице $tblIdent: $qCol ($safeType) — при необходимости: ALTER TABLE $tblIdent DROP COLUMN $qCol;")
                }
                val alterSql = if (missingInTarget.isEmpty() && extraInTarget.isEmpty() && mismatches.isEmpty()) {
                    "-- Структуры таблиц идентичны!"
                } else {
                    statements.joinToString("\n")
                }
                SchemaDiffResult(
                    sourceTable = sourceTable.name,
                    targetTable = targetTable.name,
                    missingInTarget = missingInTarget,
                    extraInTarget = extraInTarget,
                    typeMismatches = mismatches,
                    alterSql = alterSql
                )
            }
            if (gen != sessionGeneration) return@launch
            onResult(res)
        }
    }

    fun setPageSize(newSize: Int) {
        val tab = _uiState.value.activeTableTab ?: return
        updateTableTab(tab.id) { it.copy(pageSize = newSize, pageOffset = 0) }
        loadTableTabDataOnly(tab.id)
    }

    fun nextPage() {
        val tab = _uiState.value.activeTableTab ?: return
        if (tab.isLoading) return
        val rowCount = tab.data?.rows?.size ?: 0
        if (rowCount < tab.pageSize) return
        val total = tab.data?.totalCount
        if (total != null && tab.pageOffset + tab.pageSize >= total) return
        updateTableTab(tab.id) { it.copy(pageOffset = it.pageOffset + it.pageSize) }
        loadTableTabDataOnly(tab.id)
    }

    fun prevPage() {
        val tab = _uiState.value.activeTableTab ?: return
        if (tab.pageOffset <= 0) return
        updateTableTab(tab.id) { it.copy(pageOffset = (it.pageOffset - it.pageSize).coerceAtLeast(0)) }
        loadTableTabDataOnly(tab.id)
    }

    // Multi-Select actions
    fun toggleMultiSelectMode() {
        val tab = _uiState.value.activeTableTab ?: return
        updateTableTab(tab.id) {
            it.copy(multiSelectMode = !it.multiSelectMode, selectedRowIndices = emptySet())
        }
    }

    fun toggleRowSelection(rowIndex: Int) {
        val tab = _uiState.value.activeTableTab ?: return
        updateTableTab(tab.id) {
            val next = if (rowIndex in it.selectedRowIndices) it.selectedRowIndices - rowIndex else it.selectedRowIndices + rowIndex
            it.copy(selectedRowIndices = next)
        }
    }

    fun selectAllVisibleRows() {
        val tab = _uiState.value.activeTableTab ?: return
        val count = tab.data?.rows?.size ?: 0
        updateTableTab(tab.id) {
            val all = (0 until count).toSet()
            it.copy(selectedRowIndices = if (it.selectedRowIndices.size == count) emptySet() else all)
        }
    }

    fun exportSelectedRows(format: ExportFormat) {
        val tab = _uiState.value.activeTableTab ?: return
        val data = tab.data ?: return
        val picked = tab.selectedRowIndices.sorted().mapNotNull { data.rows.getOrNull(it) }
        if (picked.isEmpty()) return
        val subset = data.copy(rows = picked, affectedRows = picked.size)
        val dbType = _uiState.value.activeConnection?.type ?: DatabaseType.MYSQL
        val tableName = tab.table.name
        val fileNamePrefix = "${tableName}_selected"
        viewModelScope.launch {
            val res = runCatching {
                val content = withContext(Dispatchers.Default) {
                    DataExporter.formatResult(subset, tableName, format, dbType)
                }
                withContext(Dispatchers.IO) {
                    DataExporter.shareExport(getApplication(), tableName, content, format, fileNamePrefix).getOrThrow()
                }
            }
            res.onFailure {
                val safeErr = redactErr(it, if (isRu()) "Ошибка экспорта" else "Export error")
                showBanner(if (isRu()) "Ошибка экспорта: $safeErr" else "Export error: $safeErr")
            }
        }
    }

    fun exportAllTableRows(format: ExportFormat) {
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tab = _uiState.value.activeTableTab ?: return
        val dbType = _uiState.value.activeConnection?.type ?: DatabaseType.MYSQL
        val tableName = tab.table.name
        val searchableCols = resolveSearchColumns(tab, tab.columns)
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    importProgress = if (isRu()) "Экспорт всех строк $tableName..." else "Exporting all rows of $tableName..."
                )
            }
            val maxExportRows = 50_000
            val res = runCatching {
                val allRows = mutableListOf<List<String?>>()
                var columns: List<String> = tab.data?.columns.orEmpty()
                var columnTypes: List<String> = tab.data?.columnTypes.orEmpty()
                var binaryColumnIndices: Set<Int> = tab.data?.binaryColumnIndices.orEmpty()
                val batchSize = 500
                var offset = 0
                var truncatedAtCap = false

                while (allRows.size < maxExportRows) {
                    if (gen != sessionGeneration || !coroutineContext.isActive) return@launch
                    val page = withContext(Dispatchers.IO) {
                        activeSession.getTableData(
                            schema = tab.table.schema,
                            table = tableName,
                            limit = batchSize,
                            offset = offset,
                            orderBy = tab.sortColumn,
                            ascending = tab.sortAscending,
                            filterWhere = tab.filterWhere.ifBlank { null },
                            searchQuery = tab.searchText.ifBlank { null },
                            searchColumns = searchableCols,
                            searchOperator = tab.searchOperator
                        ).getOrThrow()
                    }
                    if (gen != sessionGeneration || !coroutineContext.isActive) return@launch
                    if (columns.isEmpty() && page.columns.isNotEmpty()) {
                        columns = page.columns
                        columnTypes = page.columnTypes
                    }
                    binaryColumnIndices = binaryColumnIndices + page.binaryColumnIndices
                    if (page.rows.isEmpty()) break
                    val remaining = maxExportRows - allRows.size
                    if (page.rows.size > remaining) {
                        allRows.addAll(page.rows.take(remaining))
                        truncatedAtCap = true
                        break
                    }
                    allRows.addAll(page.rows)
                    offset += page.rows.size
                    _uiState.update {
                        it.copy(
                            importProgress = if (isRu()) "Загружено для экспорта: ${allRows.size}..." else "Loaded for export: ${allRows.size}..."
                        )
                    }
                    if (page.rows.size < batchSize) break
                    if (allRows.size >= maxExportRows) {
                        val knownTotal = page.totalCount
                        if (knownTotal == null || knownTotal > allRows.size) {
                            truncatedAtCap = true
                        }
                        break
                    }
                }
                if (gen != sessionGeneration) return@launch

                val combined = QueryResult(
                    columns = columns,
                    columnTypes = columnTypes,
                    rows = allRows,
                    affectedRows = allRows.size,
                    binaryColumnIndices = binaryColumnIndices
                )
                val content = withContext(Dispatchers.Default) {
                    DataExporter.formatResult(combined, tableName, format, dbType)
                }
                if (gen != sessionGeneration) return@launch
                withContext(Dispatchers.IO) {
                    DataExporter.shareExport(
                        context = getApplication(),
                        tableName = tableName,
                        content = content,
                        format = format,
                        fileNamePrefix = "${tableName}_all"
                    ).getOrThrow()
                }
                allRows.size to truncatedAtCap
            }
            if (gen != sessionGeneration) return@launch
            _uiState.update { it.copy(importProgress = null) }
            res.onSuccess { (count, truncated) ->
                val bannerMsg = if (truncated) {
                    if (isRu()) "Экспортировано строк: $count (достигнут лимит $maxExportRows — экспорт усечён)"
                    else "Exported rows: $count (reached $maxExportRows row limit — export truncated)"
                } else {
                    if (isRu()) "Экспортировано строк: $count"
                    else "Exported rows: $count"
                }
                showBanner(bannerMsg)
            }.onFailure { err ->
                val safeErr = redactErr(err, if (isRu()) "Ошибка экспорта" else "Export error")
                showBanner(if (isRu()) "Ошибка экспорта: $safeErr" else "Export error: $safeErr")
            }
        }
    }

    fun deleteSelectedRows() {
        if (_uiState.value.isReadOnly) {
            showBanner(if (isRu()) "Режим «Только чтение» — удаление заблокировано" else "Read-only mode — delete blocked")
            return
        }
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tab = _uiState.value.activeTableTab ?: return
        val data = tab.data ?: return
        val indices = tab.selectedRowIndices.sortedDescending()
        if (indices.isEmpty()) return

        viewModelScope.launch {
            var deleted = 0
            var notFoundCount = 0
            val errorMessages = mutableListOf<String>()
            var lastEntryId: String? = null
            for (rowIdx in indices) {
                if (gen != sessionGeneration) return@launch
                val row = data.rows.getOrNull(rowIdx) ?: continue
                val pkValues = extractRowKey(tab.columns, data.columns, row)
                if (pkValues.any { (col, valStr) ->
                        val cIdx = data.columns.indexOf(col)
                        isBlobPlaceholder(valStr) && (cIdx < 0 || data.rowBinaryValues.getOrNull(rowIdx)?.containsKey(cIdx) != true)
                    }
                ) {
                    errorMessages.add(
                        if (isRu()) "Строка #${rowIdx + 1}: PK содержит BLOB без исходных байтов"
                        else "Row #${rowIdx + 1}: PK contains BLOB without raw bytes"
                    )
                    continue
                }
                val fullRowMap = linkedMapOf<String, String?>()
                val binMap = captureRowBinaryValues(data, rowIdx)
                data.columns.forEachIndexed { cIdx, col -> fullRowMap[col] = row.getOrNull(cIdx) }
                val redisMeta = if (activeSession is RedisDatabaseSession) {
                    activeSession.inspectKeyMeta(
                        schema = tab.table.schema,
                        key = tab.table.name,
                        pkValues = pkValues,
                        fullRow = fullRowMap
                    ) ?: buildRedisDeleteMeta(activeSession, tab, fullRowMap)
                } else {
                    buildRedisDeleteMeta(activeSession, tab, fullRowMap)
                }
                if (redisMeta?.keyType == "string" && fullRowMap.containsKey("value") && fullRowMap["value"] == null) {
                    fullRowMap["value"] = ""
                }
                if (gen != sessionGeneration) return@launch
                val res = activeSession.deleteRow(tab.table.schema, tab.table.name, pkValues)
                if (gen != sessionGeneration) return@launch
                if (res.isSuccess) {
                    val affected = res.getOrDefault(0)
                    if (affected > 0) {
                        deleted += affected
                        val pkSummary = pkValues.entries.joinToString { "${it.key}=${it.value}" }
                        val entry = AuditLogEntry(
                            schema = tab.table.schema,
                            tableName = tab.table.name,
                            action = AuditActionType.DELETE,
                            summary = if (isRu()) "Удалена строка из ${tab.table.name} ($pkSummary)"
                            else "Deleted row from ${tab.table.name} ($pkSummary)",
                            pkValues = pkValues,
                            oldRowValues = fullRowMap,
                            redisKeyMeta = redisMeta,
                            oldBinaryValues = binMap
                        )
                        recordAudit(entry)
                        lastEntryId = entry.id
                    } else {
                        notFoundCount++
                    }
                } else {
                    errorMessages.add(
                        redactErr(res.exceptionOrNull(), if (isRu()) "Ошибка удаления" else "Delete error")
                    )
                }
            }
            if (gen != sessionGeneration) return@launch
            updateTableTab(tab.id) { it.copy(selectedRowIndices = emptySet(), multiSelectMode = false) }
            val parts = mutableListOf<String>()
            if (isRu()) {
                if (deleted > 0) parts.add("Удалено строк: $deleted")
                if (notFoundCount > 0) parts.add("не найдено: $notFoundCount")
                if (errorMessages.isNotEmpty()) parts.add("ошибок: ${errorMessages.size} (${errorMessages.first()})")
                val msg = if (parts.isEmpty()) "Строка не найдена (уже изменена или удалена)" else parts.joinToString(", ")
                showBanner(msg, undoEntryId = if (deleted == 1 && errorMessages.isEmpty()) lastEntryId else null)
            } else {
                if (deleted > 0) parts.add("Deleted rows: $deleted")
                if (notFoundCount > 0) parts.add("not found: $notFoundCount")
                if (errorMessages.isNotEmpty()) parts.add("errors: ${errorMessages.size} (${errorMessages.first()})")
                val msg = if (parts.isEmpty()) "Row not found (already modified or deleted)" else parts.joinToString(", ")
                showBanner(msg, undoEntryId = if (deleted == 1 && errorMessages.isEmpty()) lastEntryId else null)
            }
            loadTableTabDataOnly(tab.id)
            loadSchemasAndTables()
        }
    }

    // Column Statistics
    fun loadColumnStats(columnName: String, onResult: (Result<ColumnStats>) -> Unit) {
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tab = _uiState.value.activeTableTab ?: return
        viewModelScope.launch {
            val res = activeSession.getColumnStats(tab.table.schema, tab.table.name, columnName)
            if (gen != sessionGeneration) return@launch
            onResult(res)
        }
    }

    // CRUD + Audit/Undo
    private fun recordAudit(entry: AuditLogEntry) {
        val maxTotalBinBytes = 4L * 1024L * 1024L
        _uiState.update { state ->
            val combined = (listOf(entry) + state.auditLog).take(100)
            var usedBinBytes = 0L
            val trimmed = combined.map { e ->
                if (e.oldBinaryValues.isEmpty()) {
                    e
                } else {
                    val entryBytes = e.oldBinaryValues.values.sumOf { it?.size?.toLong() ?: 0L }
                    if (usedBinBytes + entryBytes <= maxTotalBinBytes) {
                        usedBinBytes += entryBytes
                        e
                    } else {
                        e.copy(oldBinaryValues = emptyMap())
                    }
                }
            }
            state.copy(auditLog = trimmed)
        }
    }

    private fun isRedisStringTab(tab: OpenWorkspaceTab.TableTab, pkValues: Map<String, String?>): Boolean {
        if (_uiState.value.activeConnection?.type != DatabaseType.REDIS) return false
        val colType = tab.columns.firstOrNull { it.name == "type" }?.defaultValue
        if (colType != null) return colType.equals("string", ignoreCase = true)
        return pkValues.containsKey("key") &&
            !pkValues.containsKey("field") &&
            !pkValues.containsKey("member") &&
            !pkValues.containsKey("index")
    }

    private fun captureRowBinaryValues(data: QueryResult, rowIndex: Int): Map<String, ByteArray?> {
        val rawMap = data.rowBinaryValues.getOrNull(rowIndex) ?: return emptyMap()
        if (rawMap.isEmpty()) return emptyMap()
        val result = linkedMapOf<String, ByteArray?>()
        rawMap.forEach { (colIdx, bytes) ->
            val colName = data.columns.getOrNull(colIdx) ?: return@forEach
            result[colName] = bytes
        }
        return result
    }

    private fun buildRedisDeleteMeta(
        activeSession: DatabaseSession,
        tab: OpenWorkspaceTab.TableTab,
        fullRowMap: Map<String, String?>
    ): RedisKeyMeta? {
        if (_uiState.value.activeConnection?.type != DatabaseType.REDIS) return null
        val key = fullRowMap["key"] ?: fullRowMap["__redis_key"] ?: tab.table.name
        val keyType = (fullRowMap["__redis_type"] ?: fullRowMap["type"] ?: tab.columns.firstOrNull { it.name == "type" }?.defaultValue ?: "string")
            .lowercase(Locale.ROOT)
        val member = fullRowMap["__redis_member"] ?: fullRowMap["field"] ?: fullRowMap["member"]
        val score = (fullRowMap["__redis_score"] ?: fullRowMap["score"])?.toDoubleOrNull()
        val pttlMs = (fullRowMap["__redis_pttl_ms"] ?: fullRowMap["pttl"])?.toLongOrNull() ?: -1L
        val dbIndex = fullRowMap["__redis_db"]?.toIntOrNull()
            ?: tab.table.schema?.removePrefix("db")?.toIntOrNull()
            ?: activeSession.currentDbIndex
        return RedisKeyMeta(
            dbIndex = dbIndex,
            key = key,
            keyType = keyType,
            member = member,
            score = score,
            pttlMs = pttlMs
        )
    }

    private fun isBinaryColumn(tab: OpenWorkspaceTab.TableTab, colName: String, colIndex: Int? = null): Boolean {
        val binIndices = tab.data?.binaryColumnIndices.orEmpty()
        val resolvedIdx = colIndex ?: tab.data?.columns?.indexOfFirst { it == colName }
        if (resolvedIdx != null && resolvedIdx >= 0 && resolvedIdx in binIndices) return true
        val dataType = tab.columns.firstOrNull { it.name == colName }?.dataType.orEmpty()
        return dataType.contains("BLOB", ignoreCase = true) ||
            dataType.contains("BINARY", ignoreCase = true) ||
            dataType.contains("BYTEA", ignoreCase = true) ||
            dataType.contains("IMAGE", ignoreCase = true)
    }

    fun snapshotRow(tab: OpenWorkspaceTab.TableTab, rowIndex: Int): Pair<Map<String, String?>, Map<String, String?>>? {
        val data = tab.data ?: return null
        val row = data.rows.getOrNull(rowIndex) ?: return null
        val pkValues = extractRowKey(tab.columns, data.columns, row)
        val fullRowMap = linkedMapOf<String, String?>()
        data.columns.forEachIndexed { idx, col -> fullRowMap[col] = row.getOrNull(idx) }
        return pkValues to fullRowMap
    }

    fun updateCell(rowIndex: Int, colIndex: Int, newValue: String?) {
        val tab = _uiState.value.activeTableTab ?: return
        val data = tab.data ?: return
        val row = data.rows.getOrNull(rowIndex) ?: return
        val targetCol = data.columns.getOrNull(colIndex) ?: return
        val oldValue = row.getOrNull(colIndex)
        val pkValues = extractRowKey(tab.columns, data.columns, row)
        if (pkValues.any { (col, valStr) ->
                val cIdx = data.columns.indexOf(col)
                isBlobPlaceholder(valStr) && (cIdx < 0 || data.rowBinaryValues.getOrNull(rowIndex)?.containsKey(cIdx) != true)
            }
        ) {
            showBanner(
                if (isRu()) "Редактирование заблокировано: PK содержит BLOB без исходных байтов"
                else "Edit blocked: PK contains BLOB without raw bytes"
            )
            return
        }
        val oldBin = data.rowBinaryValues.getOrNull(rowIndex)?.get(colIndex)
        val isBin = isBinaryColumn(tab, targetCol, colIndex)
        updateCell(
            tabId = tab.id,
            primaryKeys = pkValues,
            columnName = targetCol,
            oldValue = oldValue,
            newValue = newValue,
            isBinaryCol = isBin,
            oldBinaryValue = oldBin
        )
    }

    fun updateCell(
        tabId: String,
        primaryKeys: Map<String, String?>,
        columnName: String,
        oldValue: String?,
        newValue: String?,
        isBinaryCol: Boolean = false,
        oldBinaryValue: ByteArray? = null
    ) {
        if (_uiState.value.isReadOnly) {
            showBanner(if (isRu()) "Режим «Только чтение» — изменение заблокировано" else "Read-only mode — edit blocked")
            return
        }
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tab = _uiState.value.openTabs.firstOrNull { it.id == tabId } as? OpenWorkspaceTab.TableTab ?: return
        if (oldValue == newValue) {
            showBanner(if (isRu()) "Нет изменений" else "No changes")
            return
        }
        val binary = isBinaryCol || isBinaryColumn(tab, columnName)
        if (isBlobPlaceholder(newValue) || (binary && isBlobPlaceholder(oldValue) && newValue != null)) {
            showBanner(
                if (isRu()) "Перезапись двоичного/BLOB поля текстовой заглушкой заблокирована"
                else "Overwriting binary/BLOB column with placeholder text is blocked"
            )
            return
        }

        viewModelScope.launch {
            val res = activeSession.updateCell(tab.table.schema, tab.table.name, primaryKeys, columnName, newValue)
            if (gen != sessionGeneration) return@launch
            if (res.isSuccess) {
                val affected = res.getOrDefault(0)
                if (affected == 0) {
                    showBanner(
                        if (isRu()) "Строка не найдена (уже изменена или удалена)"
                        else "Row not found (already modified or deleted)"
                    )
                    loadTableTabDataOnly(tab.id)
                    return@launch
                }
                val isRedisStr = isRedisStringTab(tab, primaryKeys) && columnName == "value"
                val normOld = if (isRedisStr && oldValue == null) "" else oldValue
                val normNew = if (isRedisStr && newValue == null) "" else newValue
                val updatedPk = primaryKeys.toMutableMap().apply {
                    if (containsKey(columnName)) put(columnName, normNew)
                }
                val oldBinMap = if (oldBinaryValue != null) mapOf(columnName to oldBinaryValue) else emptyMap()
                val redisMeta = if (isRedisStr) buildRedisDeleteMeta(activeSession, tab, updatedPk) else null
                val entry = AuditLogEntry(
                    schema = tab.table.schema,
                    tableName = tab.table.name,
                    action = AuditActionType.UPDATE,
                    summary = "${tab.table.name}.$columnName: ${normOld ?: "NULL"} → ${normNew ?: "NULL"}",
                    pkValues = updatedPk,
                    oldRowValues = mapOf(columnName to normOld),
                    newValues = mapOf(columnName to normNew),
                    redisKeyMeta = redisMeta,
                    oldBinaryValues = oldBinMap
                )
                recordAudit(entry)
                showBanner(if (isRu()) "Обновлено" else "Updated", undoEntryId = entry.id)
                loadTableTabDataOnly(tab.id)
            } else {
                updateTableTab(tab.id) {
                    it.copy(
                        error = redactErr(
                            res.exceptionOrNull(),
                            if (isRu()) "Ошибка обновления" else "Update error"
                        )
                    )
                }
            }
        }
    }

    fun updateRowMultipleColumns(rowIndex: Int, updatedValues: Map<String, String?>) {
        val tab = _uiState.value.activeTableTab ?: return
        val data = tab.data ?: return
        val (pkValues, originalRowValues) = snapshotRow(tab, rowIndex) ?: return
        if (pkValues.any { (col, valStr) ->
                val cIdx = data.columns.indexOf(col)
                isBlobPlaceholder(valStr) && (cIdx < 0 || data.rowBinaryValues.getOrNull(rowIndex)?.containsKey(cIdx) != true)
            }
        ) {
            showBanner(
                if (isRu()) "Редактирование заблокировано: PK содержит BLOB без исходных байтов"
                else "Edit blocked: PK contains BLOB without raw bytes"
            )
            return
        }
        val binMap = captureRowBinaryValues(data, rowIndex)
        updateRowMultipleColumns(
            tabId = tab.id,
            primaryKeys = pkValues,
            originalRowValues = originalRowValues,
            updatedValues = updatedValues,
            originalBinaryValues = binMap
        )
    }

    fun updateRowMultipleColumns(
        tabId: String,
        primaryKeys: Map<String, String?>,
        originalRowValues: Map<String, String?>,
        updatedValues: Map<String, String?>,
        originalBinaryValues: Map<String, ByteArray?> = emptyMap()
    ) {
        if (_uiState.value.isReadOnly) {
            showBanner(if (isRu()) "Режим «Только чтение» — изменение заблокировано" else "Read-only mode — edit blocked")
            return
        }
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tab = _uiState.value.openTabs.firstOrNull { it.id == tabId } as? OpenWorkspaceTab.TableTab ?: return

        val oldChanged = linkedMapOf<String, String?>()
        val newChanged = linkedMapOf<String, String?>()
        val oldBinChanged = linkedMapOf<String, ByteArray?>()
        val isRedisStr = isRedisStringTab(tab, primaryKeys)
        updatedValues.forEach { (col, newVal) ->
            val oldVal = originalRowValues[col]
            if (oldVal != newVal) {
                val binary = isBinaryColumn(tab, col)
                if (isBlobPlaceholder(newVal) || (binary && isBlobPlaceholder(oldVal) && newVal != null)) {
                    showBanner(
                        if (isRu()) "Поле «$col»: перезапись двоичных/BLOB данных текстом заблокирована"
                        else "Column '$col': overwriting binary/BLOB data with text is blocked"
                    )
                    return
                }
                val normOld = if (isRedisStr && col == "value" && oldVal == null) "" else oldVal
                val normNew = if (isRedisStr && col == "value" && newVal == null) "" else newVal
                oldChanged[col] = normOld
                newChanged[col] = normNew
                if (originalBinaryValues.containsKey(col)) {
                    oldBinChanged[col] = originalBinaryValues[col]
                }
            }
        }
        if (newChanged.isEmpty()) {
            showBanner(if (isRu()) "Нет изменений" else "No changes")
            return
        }

        viewModelScope.launch {
            val res = activeSession.updateRow(tab.table.schema, tab.table.name, primaryKeys, newChanged)
            if (gen != sessionGeneration) return@launch
            if (res.isSuccess) {
                val affected = res.getOrDefault(0)
                if (affected == 0) {
                    showBanner(
                        if (isRu()) "Строка не найдена (уже изменена или удалена)"
                        else "Row not found (already modified or deleted)"
                    )
                    loadTableTabDataOnly(tab.id)
                    return@launch
                }
                val updatedPk = primaryKeys.toMutableMap().apply {
                    newChanged.forEach { (col, newVal) ->
                        if (containsKey(col)) put(col, newVal)
                    }
                }
                val redisMeta = if (isRedisStr) buildRedisDeleteMeta(activeSession, tab, updatedPk) else null
                val entry = AuditLogEntry(
                    schema = tab.table.schema,
                    tableName = tab.table.name,
                    action = AuditActionType.UPDATE,
                    summary = if (isRu()) "Изменено ${oldChanged.size} полей в ${tab.table.name}"
                    else "Updated ${oldChanged.size} fields in ${tab.table.name}",
                    pkValues = updatedPk,
                    oldRowValues = oldChanged,
                    newValues = newChanged,
                    redisKeyMeta = redisMeta,
                    oldBinaryValues = oldBinChanged
                )
                recordAudit(entry)
                showBanner(
                    if (isRu()) "Сохранено изменений: ${oldChanged.size}" else "Saved changes: ${oldChanged.size}",
                    undoEntryId = entry.id
                )
                loadTableTabDataOnly(tab.id)
            } else {
                updateTableTab(tab.id) {
                    it.copy(
                        error = redactErr(
                            res.exceptionOrNull(),
                            if (isRu()) "Ошибка обновления" else "Update error"
                        )
                    )
                }
            }
        }
    }

    fun insertRow(values: Map<String, String?>) {
        if (_uiState.value.isReadOnly) {
            showBanner(if (isRu()) "Режим «Только чтение» — вставка заблокирована" else "Read-only mode — insert blocked")
            return
        }
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tab = _uiState.value.activeTableTab ?: return
        if (values.values.any { isBlobPlaceholder(it) }) {
            showBanner(
                if (isRu()) "Вставка текстовой заглушки <BLOB ...> заблокирована"
                else "Inserting <BLOB ...> placeholder text is blocked"
            )
            return
        }
        viewModelScope.launch {
            val res = activeSession.insertRowReturningKeys(tab.table.schema, tab.table.name, values)
            if (gen != sessionGeneration) return@launch
            if (res.isSuccess) {
                val insertRes = res.getOrThrow()
                if (insertRes.affectedRows == 0) {
                    showBanner(
                        if (isRu()) "Строка не добавлена (пропущена триггером или ограничением)"
                        else "Row not inserted (skipped by trigger or constraint)"
                    )
                    loadTableTabDataOnly(tab.id)
                    return@launch
                }
                val pkColNames = tab.columns.filter { it.isPrimaryKey }.map { it.name }
                val verifiedPk = linkedMapOf<String, String?>()
                insertRes.generatedKeys.forEach { (k, v) ->
                    if (v != null) verifiedPk[k] = v
                }
                pkColNames.forEach { pkCol ->
                    val alreadyPresent = verifiedPk.containsKey(pkCol)
                    if (!alreadyPresent) {
                        val provided = values.entries.firstOrNull { it.key == pkCol }
                        if (provided != null && provided.value != null) {
                            verifiedPk[pkCol] = provided.value
                        }
                    }
                }
                val isRedis = _uiState.value.activeConnection?.type == DatabaseType.REDIS
                val isRedisListAppend = isRedis && insertRes.redisKeyMeta?.keyType == "list"
                val hasFullVerifiedPk = when {
                    isRedisListAppend -> false
                    isRedis -> insertRes.redisKeyMeta != null
                    pkColNames.isNotEmpty() -> pkColNames.all { pk -> verifiedPk.containsKey(pk) }
                    else -> verifiedPk.isNotEmpty()
                }
                val entryId = if (hasFullVerifiedPk && (verifiedPk.isNotEmpty() || insertRes.redisKeyMeta != null)) {
                    val normNewValues = if (isRedis && insertRes.redisKeyMeta?.keyType == "string" && values.containsKey("value") && values["value"] == null) {
                        values.toMutableMap().apply { put("value", "") }
                    } else {
                        values
                    }
                    val entry = AuditLogEntry(
                        schema = tab.table.schema,
                        tableName = tab.table.name,
                        action = AuditActionType.INSERT,
                        summary = if (isRu()) "Добавлена строка в ${tab.table.name}"
                        else "Inserted row into ${tab.table.name}",
                        pkValues = verifiedPk,
                        newValues = normNewValues,
                        redisKeyMeta = insertRes.redisKeyMeta
                    )
                    recordAudit(entry)
                    entry.id
                } else {
                    null
                }
                val insertBanner = if (isRedisListAppend) {
                    if (isRu()) "Элемент добавлен в List (откат RPUSH не поддерживается)"
                    else "Element appended to List (RPUSH undo is not supported)"
                } else {
                    if (isRu()) "Строка добавлена" else "Row inserted"
                }
                showBanner(insertBanner, undoEntryId = entryId)
                loadTableTabDataOnly(tab.id)
                loadSchemasAndTables()
            } else {
                updateTableTab(tab.id) {
                    it.copy(
                        error = redactErr(
                            res.exceptionOrNull(),
                            if (isRu()) "Ошибка вставки" else "Insert error"
                        )
                    )
                }
            }
        }
    }

    fun deleteRow(rowIndex: Int) {
        val activeSession = session ?: return
        val tab = _uiState.value.activeTableTab ?: return
        val data = tab.data ?: return
        val (pkValues, fullRowMap) = snapshotRow(tab, rowIndex) ?: return
        if (pkValues.any { (col, valStr) ->
                val cIdx = data.columns.indexOf(col)
                isBlobPlaceholder(valStr) && (cIdx < 0 || data.rowBinaryValues.getOrNull(rowIndex)?.containsKey(cIdx) != true)
            }
        ) {
            showBanner(
                if (isRu()) "Удаление заблокировано: PK содержит BLOB без исходных байтов"
                else "Delete blocked: PK contains BLOB without raw bytes"
            )
            return
        }
        val binMap = captureRowBinaryValues(data, rowIndex)
        val redisMeta = buildRedisDeleteMeta(activeSession, tab, fullRowMap)
        deleteRow(
            tabId = tab.id,
            primaryKeys = pkValues,
            originalRowValues = fullRowMap,
            originalBinaryValues = binMap,
            redisKeyMeta = redisMeta
        )
    }

    fun deleteRow(
        tabId: String,
        primaryKeys: Map<String, String?>,
        originalRowValues: Map<String, String?>,
        originalBinaryValues: Map<String, ByteArray?> = emptyMap(),
        redisKeyMeta: RedisKeyMeta? = null
    ) {
        if (_uiState.value.isReadOnly) {
            showBanner(if (isRu()) "Режим «Только чтение» — удаление заблокировано" else "Read-only mode — delete blocked")
            return
        }
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tab = _uiState.value.openTabs.firstOrNull { it.id == tabId } as? OpenWorkspaceTab.TableTab ?: return

        viewModelScope.launch {
            val resolvedRedisMeta = if (activeSession is RedisDatabaseSession) {
                activeSession.inspectKeyMeta(
                    schema = tab.table.schema,
                    key = tab.table.name,
                    pkValues = primaryKeys,
                    fullRow = originalRowValues
                ) ?: redisKeyMeta ?: buildRedisDeleteMeta(activeSession, tab, originalRowValues)
            } else {
                redisKeyMeta
            }
            if (gen != sessionGeneration) return@launch
            val res = activeSession.deleteRow(tab.table.schema, tab.table.name, primaryKeys)
            if (gen != sessionGeneration) return@launch
            if (res.isSuccess) {
                val affected = res.getOrDefault(0)
                if (affected == 0) {
                    showBanner(
                        if (isRu()) "Строка не найдена (уже изменена или удалена)"
                        else "Row not found (already modified or deleted)"
                    )
                    loadTableTabDataOnly(tab.id)
                    return@launch
                }
                val normOldRow = if (resolvedRedisMeta?.keyType == "string" && originalRowValues.containsKey("value") && originalRowValues["value"] == null) {
                    originalRowValues.toMutableMap().apply { put("value", "") }
                } else {
                    originalRowValues
                }
                val pkSummary = primaryKeys.entries.joinToString { "${it.key}=${it.value}" }
                val entry = AuditLogEntry(
                    schema = tab.table.schema,
                    tableName = tab.table.name,
                    action = AuditActionType.DELETE,
                    summary = if (isRu()) "Удалена строка из ${tab.table.name} ($pkSummary)"
                    else "Deleted row from ${tab.table.name} ($pkSummary)",
                    pkValues = primaryKeys,
                    oldRowValues = normOldRow,
                    redisKeyMeta = resolvedRedisMeta,
                    oldBinaryValues = originalBinaryValues
                )
                recordAudit(entry)
                showBanner(if (isRu()) "Строка удалена" else "Row deleted", undoEntryId = entry.id)
                loadTableTabDataOnly(tab.id)
                loadSchemasAndTables()
            } else {
                updateTableTab(tab.id) {
                    it.copy(
                        error = redactErr(
                            res.exceptionOrNull(),
                            if (isRu()) "Ошибка удаления" else "Delete error"
                        )
                    )
                }
            }
        }
    }

    fun undoLastAction() {
        val last = _uiState.value.auditLog.firstOrNull { !it.reverted } ?: return
        undoAuditEntry(last.id)
    }

    private fun isPrimaryKeyConflict(error: Throwable?): Boolean {
        val msg = buildString {
            var cur = error
            while (cur != null) {
                append(cur.message.orEmpty()).append(' ')
                cur = cur.cause
            }
        }.lowercase(Locale.ROOT)
        return msg.contains("unique") ||
            msg.contains("duplicate") ||
            msg.contains("primary key") ||
            msg.contains("already exists") ||
            msg.contains("23505") ||
            msg.contains("1062") ||
            msg.contains("2627") ||
            msg.contains("2601")
    }

    fun undoAuditEntry(entryId: String) {
        if (_uiState.value.isReadOnly) {
            showBanner(
                if (isRu()) "Режим «Только чтение» — откат изменений заблокирован"
                else "Read-only mode — undo blocked"
            )
            return
        }
        val activeSession = session ?: return
        val gen = sessionGeneration
        val entry = _uiState.value.auditLog.firstOrNull { it.id == entryId } ?: return
        if (entry.reverted) return
        if (!synchronized(inFlightUndoIds) { inFlightUndoIds.add(entryId) }) return
        val isRedis = _uiState.value.activeConnection?.type == DatabaseType.REDIS

        viewModelScope.launch {
            try {
                val matchingTabs = _uiState.value.openTabs
                    .filterIsInstance<OpenWorkspaceTab.TableTab>()
                    .filter { it.table.name == entry.tableName && it.table.schema == entry.schema }
                val primaryMatchingTab = matchingTabs.firstOrNull()

                val res: Result<Int> = when (entry.action) {
                    AuditActionType.DELETE -> {
                        if (isRedis) {
                            val meta = entry.redisKeyMeta
                            if (meta == null) {
                                Result.failure(
                                    IllegalStateException(
                                        if (isRu()) "Восстановление невозможно: отсутствуют метаданные ключа Redis"
                                        else "Restore blocked: Redis key metadata is missing"
                                    )
                                )
                            } else {
                                val remainingPttl = if (meta.pttlMs > 0L) {
                                    val elapsed = (System.currentTimeMillis() - entry.timestamp).coerceAtLeast(0L)
                                    meta.pttlMs - elapsed
                                } else {
                                    meta.pttlMs
                                }
                                if (meta.pttlMs > 0L && remainingPttl <= 0L) {
                                    Result.failure(
                                        IllegalStateException(
                                            if (isRu()) "Восстановление отменено: срок жизни ключа Redis (TTL) уже истёк"
                                            else "Restore cancelled: Redis key TTL has already expired"
                                        )
                                    )
                                } else {
                                    val restoreMap = linkedMapOf<String, String?>().apply {
                                        putAll(entry.oldRowValues)
                                        if (meta.keyType == "string" && get("value") == null) {
                                            put("value", "")
                                        }
                                        put("__redis_type", meta.keyType)
                                        put("key", meta.key)
                                        if (meta.member != null) {
                                            when (meta.keyType) {
                                                "hash" -> putIfAbsent("field", meta.member)
                                                else -> putIfAbsent("member", meta.member)
                                            }
                                        }
                                        if (meta.score != null) putIfAbsent("score", meta.score.toString())
                                        if (remainingPttl > 0L) {
                                            put("__redis_pttl_ms", remainingPttl.toString())
                                        } else {
                                            remove("__redis_pttl_ms")
                                        }
                                    }
                                    activeSession.insertRowReturningKeys(
                                        schema = "db${meta.dbIndex}",
                                        table = meta.key,
                                        values = restoreMap
                                    ).map { it.affectedRows }
                                }
                            }
                        } else {
                            val rawBins = entry.oldBinaryValues.filterValues { it != null }.mapValues { it.value!! }
                            val unresolvedBlobCols = entry.oldRowValues
                                .filterValues { isBlobPlaceholder(it) }
                                .keys
                                .filterNot { it in rawBins }
                            if (unresolvedBlobCols.isNotEmpty()) {
                                Result.failure(
                                    IllegalStateException(
                                        if (isRu()) "Восстановление невозможно: строка содержит BLOB-колонки (${unresolvedBlobCols.joinToString(", ")})"
                                        else "Restore blocked: row contains BLOB columns (${unresolvedBlobCols.joinToString(", ")})"
                                    )
                                )
                            } else {
                                // Exclude generated columns BEFORE the first write attempt (#24)
                                val cols = primaryMatchingTab?.columns?.takeIf { it.isNotEmpty() }
                                    ?: activeSession.getTableColumns(entry.schema, entry.tableName).getOrElse { emptyList() }
                                if (gen != sessionGeneration) return@launch
                                val generatedNames = cols
                                    .filter { it.isGenerated && !it.isPrimaryKey }
                                    .map { it.name }
                                    .toSet()
                                val insertValues = if (generatedNames.isNotEmpty()) {
                                    entry.oldRowValues.filterKeys { it !in generatedNames }
                                } else {
                                    entry.oldRowValues
                                }
                                val firstRes = if (rawBins.isNotEmpty()) {
                                    activeSession.insertRowReturningKeys(
                                        schema = entry.schema,
                                        table = entry.tableName,
                                        values = insertValues.filterKeys { it !in rawBins },
                                        binaryValues = rawBins
                                    ).map { it.affectedRows }
                                } else {
                                    activeSession.insertRow(entry.schema, entry.tableName, insertValues)
                                }
                                if (firstRes.isFailure && isPrimaryKeyConflict(firstRes.exceptionOrNull())) {
                                    Result.failure(
                                        IllegalStateException(
                                            if (isRu()) "Конфликт ключа: строка с таким ID уже существует"
                                            else "Key conflict: a row with this ID already exists"
                                        )
                                    )
                                } else {
                                    firstRes
                                }
                            }
                        }
                    }
                    AuditActionType.UPDATE -> {
                        if (entry.oldRowValues.isEmpty() && entry.oldBinaryValues.isEmpty()) {
                            Result.failure(IllegalStateException(if (isRu()) "Нет данных для отката" else "No data to revert"))
                        } else {
                            val binUpdates = entry.oldBinaryValues
                            val rawTextUpdates = entry.oldRowValues.filterKeys { it !in binUpdates }
                            val textUpdates = if (isRedis && entry.redisKeyMeta?.keyType == "string" && rawTextUpdates.containsKey("value") && rawTextUpdates["value"] == null) {
                                rawTextUpdates.toMutableMap().apply { put("value", "") }
                            } else {
                                rawTextUpdates
                            }
                            val unresolvedBlobs = textUpdates.filterValues { isBlobPlaceholder(it) }.keys
                            if (unresolvedBlobs.isNotEmpty()) {
                                Result.failure(
                                    IllegalStateException(
                                        if (isRu()) "Откат заблокирован: отсутствуют исходные бинарные данные для BLOB-колонок (${unresolvedBlobs.joinToString(", ")})"
                                        else "Undo blocked: raw binary data missing for BLOB columns (${unresolvedBlobs.joinToString(", ")})"
                                    )
                                )
                            } else {
                                val updateRes = activeSession.updateRow(
                                    schema = entry.schema,
                                    table = entry.tableName,
                                    primaryKeys = entry.pkValues,
                                    updates = textUpdates,
                                    expectedValues = entry.newValues.takeIf { it.isNotEmpty() },
                                    binaryUpdates = binUpdates
                                )
                                if (gen != sessionGeneration) return@launch
                                if (updateRes.isSuccess && updateRes.getOrDefault(0) == 0) {
                                    matchingTabs.forEach { loadTableTabDataOnly(it.id) }
                                    Result.failure(
                                        IllegalStateException(
                                            if (isRu()) "Конфликт: строка была изменена другим запросом"
                                            else "Conflict: row was modified by another query"
                                        )
                                    )
                                } else {
                                    updateRes
                                }
                            }
                        }
                    }
                    AuditActionType.INSERT -> {
                        if (isRedis) {
                            val meta = entry.redisKeyMeta
                            when {
                                meta == null -> {
                                    Result.failure(
                                        IllegalStateException(
                                            if (isRu()) "Невозможно откатить вставку Redis: метаданные ключа не сохранены"
                                            else "Cannot undo Redis insert: key metadata was not captured"
                                        )
                                    )
                                }
                                meta.keyType == "list" -> {
                                    Result.failure(
                                        IllegalStateException(
                                            if (isRu()) "Откат добавления элемента в Redis List (RPUSH) не поддерживается"
                                            else "Undo for Redis List append (RPUSH) is not supported"
                                        )
                                    )
                                }
                                meta.keyType in setOf("hash", "set", "zset", "string") -> {
                                    val redisPk = linkedMapOf<String, String?>()
                                    when (meta.keyType) {
                                        "hash" -> if (meta.member != null) redisPk["field"] = meta.member
                                        "set", "zset" -> if (meta.member != null) redisPk["member"] = meta.member
                                        "string" -> redisPk["key"] = meta.key
                                    }
                                    if (redisPk.isEmpty()) {
                                        Result.failure(
                                            IllegalStateException(
                                                if (isRu()) "Невозможно откатить вставку Redis: не указан целевой элемент ключа"
                                                else "Cannot undo Redis insert: target field/member is missing"
                                            )
                                        )
                                    } else {
                                        val delRes = activeSession.deleteRow(
                                            schema = "db${meta.dbIndex}",
                                            table = meta.key,
                                            pkValues = redisPk,
                                            expectedValues = entry.newValues.takeIf { it.isNotEmpty() }
                                        )
                                        if (gen != sessionGeneration) return@launch
                                        if (delRes.isSuccess && delRes.getOrDefault(0) == 0) {
                                            matchingTabs.forEach { loadTableTabDataOnly(it.id) }
                                            Result.failure(
                                                IllegalStateException(
                                                    if (isRu()) "Конфликт: строка была изменена другим запросом"
                                                    else "Conflict: row was modified by another query"
                                                )
                                            )
                                        } else {
                                            delRes
                                        }
                                    }
                                }
                                else -> {
                                    Result.failure(
                                        IllegalStateException(
                                            if (isRu()) "Откат вставки не поддерживается для Redis типа «${meta.keyType}»"
                                            else "Undo insert is not supported for Redis type '${meta.keyType}'"
                                        )
                                    )
                                }
                            }
                        } else if (entry.pkValues.isEmpty()) {
                            Result.failure(
                                IllegalStateException(
                                    if (isRu()) "Невозможно откатить вставку: не известен первичный ключ строки"
                                    else "Cannot undo insert: primary key is unknown"
                                )
                            )
                        } else {
                            val delRes = activeSession.deleteRow(
                                schema = entry.schema,
                                table = entry.tableName,
                                pkValues = entry.pkValues,
                                expectedValues = entry.newValues.takeIf { it.isNotEmpty() }
                            )
                            if (gen != sessionGeneration) return@launch
                            if (delRes.isSuccess && delRes.getOrDefault(0) == 0) {
                                matchingTabs.forEach { loadTableTabDataOnly(it.id) }
                                Result.failure(
                                    IllegalStateException(
                                        if (isRu()) "Конфликт: строка была изменена другим запросом"
                                        else "Conflict: row was modified by another query"
                                    )
                                )
                            } else {
                                delRes
                            }
                        }
                    }
                }

                if (gen != sessionGeneration) return@launch
                if (res.isSuccess) {
                    val hasCascadeOrTriggers = primaryMatchingTab?.undoSafety?.hasCascadeDeleteOrTriggers == true
                    val successBanner = if (entry.action == AuditActionType.DELETE && hasCascadeOrTriggers) {
                        if (isRu()) "Строка восстановлена (каскадные дочерние записи могут требовать проверки)"
                        else "Row restored (cascaded child records may need verification)"
                    } else {
                        if (isRu()) "Откат выполнен: ${entry.summary}" else "Reverted: ${entry.summary}"
                    }
                    _uiState.update { state ->
                        state.copy(
                            auditLog = state.auditLog.map {
                                if (it.id == entryId) {
                                    it.copy(
                                        reverted = true,
                                        oldRowValues = emptyMap(),
                                        newValues = emptyMap(),
                                        oldBinaryValues = emptyMap(),
                                        redisKeyMeta = null
                                    )
                                } else {
                                    it
                                }
                            }
                        )
                    }
                    showBanner(successBanner)
                    if (matchingTabs.isNotEmpty()) {
                        matchingTabs.forEach { loadTableTabDataOnly(it.id) }
                    } else {
                        _uiState.value.activeTableTab?.let { loadTableTabDataOnly(it.id) }
                    }
                    loadSchemasAndTables()
                } else {
                    val errMsg = redactErr(res.exceptionOrNull(), if (isRu()) "Ошибка отката" else "Undo error")
                    showBanner(if (isRu()) "Не удалось откатить: $errMsg" else "Undo failed: $errMsg")
                }
            } finally {
                synchronized(inFlightUndoIds) { inFlightUndoIds.remove(entryId) }
            }
        }
    }

    // Import CSV / JSON into active table
    fun importDataFileIntoActiveTable(uri: Uri) {
        if (_uiState.value.isReadOnly) {
            showBanner(
                if (isRu()) "Режим «Только чтение» — импорт заблокирован"
                else "Read-only mode — import blocked"
            )
            return
        }
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tab = _uiState.value.activeTableTab ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(importProgress = if (isRu()) "Чтение файла..." else "Reading file...") }
            val contentRes = withContext(Dispatchers.IO) { readUriTextWithName(uri) }
            if (gen != sessionGeneration) return@launch
            if (contentRes.isFailure) {
                _uiState.update { it.copy(importProgress = null) }
                val err = redactErr(contentRes.exceptionOrNull(), "")
                showBanner(
                    if (isRu()) {
                        if (err.isNotBlank()) "Ошибка чтения файла: $err" else "Ошибка чтения файла"
                    } else {
                        if (err.isNotBlank()) "File read error: $err" else "File read error"
                    }
                )
                return@launch
            }
            val (fileName, text) = contentRes.getOrThrow()
            val parsedMaps = withContext(Dispatchers.Default) {
                runCatching {
                    val isJson = fileName.endsWith(".json", true) || text.trimStart().startsWith("[") || text.trimStart().startsWith("{")
                    if (isJson) {
                        DataImporter.parseJsonArrayAsMaps(text).second
                    } else {
                        val (headers, rows) = DataImporter.parseCsv(text, validateCsvWidths = true)
                        rows.map { row ->
                            linkedMapOf<String, String?>().apply {
                                headers.forEachIndexed { cIdx, h -> put(h, row.getOrNull(cIdx)) }
                            }
                        }
                    }
                }
            }
            if (gen != sessionGeneration) return@launch
            if (parsedMaps.isFailure) {
                _uiState.update { it.copy(importProgress = null) }
                val err = redactErr(parsedMaps.exceptionOrNull(), if (isRu()) "Некорректный формат" else "Invalid format")
                showBanner(if (isRu()) "Ошибка парсинга: $err" else "Parse error: $err")
                return@launch
            }
            val rowMaps = parsedMaps.getOrThrow()
            if (rowMaps.isEmpty()) {
                _uiState.update { it.copy(importProgress = null) }
                showBanner(if (isRu()) "Файл пуст" else "File is empty")
                return@launch
            }
            var inserted = 0
            var failed = 0
            val sampleErrors = mutableListOf<String>()
            for ((idx, map) in rowMaps.withIndex()) {
                if (gen != sessionGeneration || !coroutineContext.isActive) return@launch
                if (idx % 5 == 0) {
                    _uiState.update {
                        it.copy(
                            importProgress = if (isRu()) "Импорт в ${tab.table.name}: ${idx + 1} / ${rowMaps.size}"
                            else "Importing into ${tab.table.name}: ${idx + 1} / ${rowMaps.size}"
                        )
                    }
                }
                val r = activeSession.insertRow(tab.table.schema, tab.table.name, map)
                if (r.isSuccess && r.getOrDefault(0) > 0) {
                    inserted++
                } else {
                    failed++
                    if (sampleErrors.size < 3) {
                        val errMsg = redactErr(
                            r.exceptionOrNull(),
                            if (isRu()) "0 строк добавлено" else "0 rows inserted"
                        )
                        sampleErrors.add("#${idx + 1}: $errMsg")
                    }
                }
            }
            if (gen != sessionGeneration) return@launch
            _uiState.update { it.copy(importProgress = null) }
            val errSuffix = if (sampleErrors.isNotEmpty()) " (${sampleErrors.joinToString("; ")})" else ""
            showBanner(
                if (isRu()) "Импорт завершён: добавлено $inserted, ошибок $failed$errSuffix"
                else "Import complete: $inserted inserted, $failed failed$errSuffix"
            )
            loadTableTabDataOnly(tab.id)
            loadSchemasAndTables()
        }
    }

    // Import & execute .sql dump file
    fun importSqlDumpFile(uri: Uri) {
        if (_uiState.value.isReadOnly) {
            showBanner(
                if (isRu()) "Режим «Только чтение» — выполнение SQL-дампа заблокировано"
                else "Read-only mode — SQL dump execution blocked"
            )
            return
        }
        val activeSession = session ?: return
        val gen = sessionGeneration
        val dialect = _uiState.value.activeConnection?.type
        viewModelScope.launch {
            _uiState.update { it.copy(importProgress = if (isRu()) "Чтение SQL-дампа..." else "Reading SQL dump...") }
            val contentRes = withContext(Dispatchers.IO) { readUriTextWithName(uri) }
            if (gen != sessionGeneration) return@launch
            if (contentRes.isFailure) {
                _uiState.update { it.copy(importProgress = null) }
                val err = redactErr(contentRes.exceptionOrNull(), "")
                showBanner(
                    if (isRu()) {
                        if (err.isNotBlank()) "Ошибка чтения SQL-файла: $err" else "Ошибка чтения SQL-файла"
                    } else {
                        if (err.isNotBlank()) "SQL file read error: $err" else "SQL file read error"
                    }
                )
                return@launch
            }
            val (_, text) = contentRes.getOrThrow()
            val statements = withContext(Dispatchers.Default) {
                DataImporter.splitSqlStatements(text, dialect = dialect)
            }
            if (gen != sessionGeneration) return@launch
            if (statements.isEmpty()) {
                _uiState.update { it.copy(importProgress = null) }
                showBanner(if (isRu()) "SQL-файл не содержит запросов" else "SQL file contains no statements")
                return@launch
            }
            var ok = 0
            var failedIndex: Int? = null
            var failedMessage: String? = null
            for ((idx, stmt) in statements.withIndex()) {
                if (gen != sessionGeneration || !coroutineContext.isActive) return@launch
                if (idx % 3 == 0) {
                    _uiState.update {
                        it.copy(
                            importProgress = if (isRu()) "Выполнение SQL: ${idx + 1} / ${statements.size}"
                            else "Executing SQL: ${idx + 1} / ${statements.size}"
                        )
                    }
                }
                val r = activeSession.executeQuery(stmt)
                if (r.isSuccess) {
                    ok++
                } else {
                    failedIndex = idx + 1
                    failedMessage = redactErr(r.exceptionOrNull(), if (isRu()) "Ошибка SQL" else "SQL error")
                    break
                }
            }
            if (gen != sessionGeneration) return@launch
            val banner = if (failedIndex != null) {
                if (isRu()) "SQL-дамп остановлен на запросе #$failedIndex/${statements.size}: $failedMessage (выполнено: $ok)"
                else "SQL dump stopped at statement #$failedIndex/${statements.size}: $failedMessage (succeeded: $ok)"
            } else {
                if (isRu()) "SQL-дамп выполнен: успешно $ok" else "SQL dump completed: $ok succeeded"
            }
            _uiState.update {
                it.copy(
                    importProgress = null,
                    erNodes = emptyList(),
                    erRelations = emptyList()
                )
            }
            showBanner(banner)
            loadSchemasAndTables()
        }
    }

    private fun readUriTextWithName(
        uri: Uri,
        maxBytes: Long = 25L * 1024L * 1024L
    ): Result<Pair<String, String>> = runCatching {
        val resolver = getApplication<Application>().contentResolver
        var name = "file"
        var reportedSize = -1L
        resolver.query(uri, null, null, null, null)?.use { c ->
            val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
            if (c.moveToFirst()) {
                if (nameIdx >= 0) name = c.getString(nameIdx) ?: name
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) reportedSize = c.getLong(sizeIdx)
            }
        }
        val maxMb = (maxBytes / (1024L * 1024L)).coerceAtLeast(1L)
        if (reportedSize > maxBytes) {
            throw IOException(
                if (isRu()) "Файл превышает максимальный размер $maxMb МБ"
                else "File exceeds maximum allowed size ($maxMb MB)"
            )
        }
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buf)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    throw IOException(
                        if (isRu()) "Файл превышает максимальный размер $maxMb МБ"
                        else "File exceeds maximum allowed size ($maxMb MB)"
                    )
                }
                out.write(buf, 0, read)
            }
            out.toByteArray()
        } ?: error(if (isRu()) "Не удалось открыть файл" else "Unable to open file")
        val text = DataImporter.decodeTextBytes(bytes)
        name to text
    }

    fun exportActiveTable(format: ExportFormat) {
        val tab = _uiState.value.activeTableTab ?: return
        val data = tab.data ?: return
        val dbType = _uiState.value.activeConnection?.type ?: DatabaseType.MYSQL
        val tableName = tab.table.name
        viewModelScope.launch {
            val res = runCatching {
                val content = withContext(Dispatchers.Default) {
                    DataExporter.formatResult(data, tableName, format, dbType)
                }
                withContext(Dispatchers.IO) {
                    DataExporter.shareExport(getApplication(), tableName, content, format).getOrThrow()
                }
            }
            res.onFailure {
                val safeErr = redactErr(it, if (isRu()) "Ошибка экспорта" else "Export error")
                showBanner(if (isRu()) "Ошибка экспорта: $safeErr" else "Export error: $safeErr")
            }
        }
    }

    fun exportActiveSqlResult(format: ExportFormat) {
        val tab = _uiState.value.activeSqlTab ?: return
        val data = tab.activeResult ?: return
        val dbType = _uiState.value.activeConnection?.type ?: DatabaseType.MYSQL
        val title = tab.title
        viewModelScope.launch {
            val res = runCatching {
                val content = withContext(Dispatchers.Default) {
                    DataExporter.formatResult(data, title, format, dbType)
                }
                withContext(Dispatchers.IO) {
                    DataExporter.shareExport(getApplication(), title, content, format).getOrThrow()
                }
            }
            res.onFailure {
                val safeErr = redactErr(it, if (isRu()) "Ошибка экспорта" else "Export error")
                showBanner(if (isRu()) "Ошибка экспорта: $safeErr" else "Export error: $safeErr")
            }
        }
    }

    private fun extractRowKey(
        schemaCols: List<ColumnInfo>,
        resultCols: List<String>,
        row: List<String?>
    ): Map<String, String?> {
        val pkCols = schemaCols.filter { it.isPrimaryKey }.map { it.name }
        val keyNames = if (pkCols.isNotEmpty()) pkCols else resultCols
        val map = linkedMapOf<String, String?>()
        keyNames.forEach { key ->
            val idx = resultCols.indexOfFirst { it == key }
            if (idx >= 0) map[resultCols[idx]] = row.getOrNull(idx)
        }
        return map
    }

    // SQL Editor
    fun updateSqlText(newText: String) {
        val tabId = _uiState.value.activeSqlTab?.id ?: return
        updateSqlTab(tabId) { it.copy(sqlText = newText) }
    }

    fun selectSqlResultTab(index: Int) {
        val tabId = _uiState.value.activeSqlTab?.id ?: return
        updateSqlTab(tabId) { it.copy(selectedResultIndex = index, showLogTab = false) }
    }

    fun selectSqlLogTab() {
        val tabId = _uiState.value.activeSqlTab?.id ?: return
        updateSqlTab(tabId) { it.copy(showLogTab = true) }
    }

    fun beautifySql() {
        val tab = _uiState.value.activeSqlTab ?: return
        val dialect = _uiState.value.activeConnection?.type
        val original = tab.sqlText
        viewModelScope.launch {
            val formatted = withContext(Dispatchers.Default) {
                DataImporter.formatSqlBeautify(original, dialect = dialect)
            }
            updateSqlTab(tab.id) { current ->
                if (current.sqlText == original) current.copy(sqlText = formatted) else current
            }
        }
    }

    fun cancelSql() {
        val tabId = _uiState.value.activeSqlTab?.id ?: return
        session?.cancelCurrentQuery(tabId)
        sqlJobs.remove(tabId)?.cancel()
        sqlRunIds.remove(tabId)
        updateSqlTab(tabId) {
            it.copy(
                isRunning = false,
                error = if (isRu()) "Запрос отменён пользователем" else "Query cancelled by user"
            )
        }
    }

    fun explainSql(sqlOverride: String? = null) {
        val activeSession = session ?: return
        val gen = sessionGeneration
        val dialect = _uiState.value.activeConnection?.type
        val sqlTab = _uiState.value.activeSqlTab ?: return
        val raw = (sqlOverride ?: sqlTab.sqlText).trim()
        if (raw.isEmpty()) return

        sqlJobs.remove(sqlTab.id)?.cancel()
        val runId = UUID.randomUUID().toString()
        sqlRunIds[sqlTab.id] = runId
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val firstStmt = withContext(Dispatchers.Default) {
                    DataImporter.splitSqlStatements(raw, dialect = dialect).firstOrNull()
                }
                if (gen != sessionGeneration || sqlRunIds[sqlTab.id] != runId) return@launch
                if (firstStmt == null) return@launch
                updateSqlTab(sqlTab.id) { it.copy(isRunning = true, error = null) }
                val res = activeSession.explainQuery(firstStmt, sqlTab.id)
                if (gen != sessionGeneration || sqlRunIds[sqlTab.id] != runId) return@launch
                if (res.isSuccess) {
                    val r = res.getOrThrow().copy(
                        title = "EXPLAIN",
                        executedSql = firstStmt,
                        statementIndex = 1
                    )
                    updateSqlTab(sqlTab.id) {
                        it.copy(
                            results = listOf(r),
                            selectedResultIndex = 0,
                            executionLog = emptyList(),
                            showLogTab = false,
                            resultRunCounter = it.resultRunCounter + 1,
                            error = null,
                            isRunning = false
                        )
                    }
                } else {
                    updateSqlTab(sqlTab.id) {
                        it.copy(
                            results = emptyList(),
                            selectedResultIndex = 0,
                            executionLog = emptyList(),
                            showLogTab = false,
                            error = redactErr(
                                res.exceptionOrNull(),
                                if (isRu()) "Ошибка EXPLAIN" else "EXPLAIN error"
                            ),
                            isRunning = false
                        )
                    }
                }
            } catch (_: CancellationException) {
                if (gen == sessionGeneration && sqlRunIds[sqlTab.id] == runId) {
                    updateSqlTab(sqlTab.id) {
                        it.copy(isRunning = false, error = if (isRu()) "Запрос отменён" else "Query cancelled")
                    }
                }
            } finally {
                if (sqlRunIds[sqlTab.id] == runId) {
                    sqlRunIds.remove(sqlTab.id)
                    sqlJobs.remove(sqlTab.id)
                }
            }
        }
        sqlJobs[sqlTab.id] = job
        job.start()
    }

    fun findStatementAtCursor(sql: String, cursorPos: Int, dialect: DatabaseType? = _uiState.value.activeConnection?.type): String? {
        val isRedis = dialect == DatabaseType.REDIS
        return findSqlStatementAtCursor(sql, cursorPos, isRedis = isRedis, dialect = dialect)
    }

    fun executeSqlAtCursor(sql: String, cursorPos: Int) {
        val stmt = findStatementAtCursor(sql, cursorPos) ?: return
        executeSql(stmt)
    }

    fun executeSql(sqlOverride: String? = null) {
        val activeSession = session ?: return
        val gen = sessionGeneration
        val activeConn = _uiState.value.activeConnection ?: return
        val connId = activeConn.id
        val dialect = activeConn.type
        val isRedis = dialect == DatabaseType.REDIS
        val readOnly = _uiState.value.isReadOnly
        val sqlTab = _uiState.value.activeSqlTab ?: return
        val rawQuery = (sqlOverride ?: sqlTab.sqlText).trim()
        if (rawQuery.isEmpty()) return

        val maxRows = _uiState.value.settings.sqlMaxRows
        val historyLimit = _uiState.value.settings.historyLimit
        sqlJobs.remove(sqlTab.id)?.cancel()
        val runId = UUID.randomUUID().toString()
        sqlRunIds[sqlTab.id] = runId
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val collectedResults = mutableListOf<QueryResult>()
            var schemaChanged = false
            var failedError: String? = null
            var failedStmtIdx: Int? = null
            var failedStmtSql: String? = null

            try {
                val (statements, blocked) = withContext(Dispatchers.Default) {
                    val stmts = if (isRedis) {
                        rawQuery.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
                    } else {
                        DataImporter.splitSqlStatements(rawQuery, dialect = dialect)
                    }
                    val isBlocked = readOnly && stmts.isNotEmpty() && if (isRedis) {
                        stmts.any { DataImporter.isWriteRedisCommand(it) }
                    } else {
                        DataImporter.isWriteSql(rawQuery, dialect = dialect)
                    }
                    stmts to isBlocked
                }
                if (gen != sessionGeneration || sqlRunIds[sqlTab.id] != runId) return@launch
                if (statements.isEmpty()) return@launch
                if (blocked) {
                    updateSqlTab(sqlTab.id) {
                        it.copy(
                            error = if (isRu()) {
                                "Режим «Только чтение» (Read-Only): запросы на изменение данных заблокированы."
                            } else {
                                "Read-Only mode: write/mutation statements are blocked."
                            }
                        )
                    }
                    return@launch
                }

                updateSqlTab(sqlTab.id) { it.copy(isRunning = true, error = null) }

                for ((idx, stmt) in statements.withIndex()) {
                    val res = activeSession.executeQueryResults(
                        sql = stmt,
                        operationId = sqlTab.id,
                        maxRows = maxRows
                    )
                    if (gen != sessionGeneration || sqlRunIds[sqlTab.id] != runId) return@launch
                    if (res.isSuccess) {
                        val subResults = res.getOrThrow()
                        subResults.forEachIndexed { subIdx, subRes ->
                            val fallbackTitle = when {
                                statements.size > 1 && subResults.size > 1 -> "Result ${idx + 1}.${subIdx + 1}"
                                statements.size > 1 -> "Result ${idx + 1}"
                                subResults.size > 1 -> "Result ${subIdx + 1}"
                                else -> "Result"
                            }
                            collectedResults.add(
                                subRes.copy(
                                    title = fallbackTitle,
                                    executedSql = stmt,
                                    statementIndex = idx + 1
                                )
                            )
                        }
                        val up = withContext(Dispatchers.Default) {
                            DataImporter.stripCommentsAndLiterals(stmt, dialect = dialect).trim().uppercase(Locale.ROOT)
                        }
                        if (up.startsWith("CREATE") || up.startsWith("DROP") || up.startsWith("ALTER")) {
                            schemaChanged = true
                        }
                    } else {
                        val err = res.exceptionOrNull()
                        val networkErr = NetworkDiagnostics.describeIfNetworkError(
                            context = getApplication(),
                            config = _uiState.value.activeConnection,
                            error = err,
                            isRu = isRu()
                        )
                        val rawErr = networkErr?.let { PinSecurityHelper.redactSecrets(it) } ?: redactErr(
                            err,
                            if (isRu()) "Ошибка SQL" else "SQL Error"
                        )
                        failedStmtIdx = idx + 1
                        failedStmtSql = stmt
                        failedError = if (isRu()) {
                            "Запрос #${idx + 1}: $rawErr"
                        } else {
                            "Statement #${idx + 1}: $rawErr"
                        }
                        break
                    }
                }
            } catch (_: CancellationException) {
                if (gen == sessionGeneration && sqlRunIds[sqlTab.id] == runId) {
                    updateSqlTab(sqlTab.id) {
                        it.copy(isRunning = false, error = if (isRu()) "Запрос отменён" else "Query cancelled")
                    }
                }
                return@launch
            } finally {
                if (sqlRunIds[sqlTab.id] == runId) {
                    sqlRunIds.remove(sqlTab.id)
                    sqlJobs.remove(sqlTab.id)
                }
            }

            if (gen != sessionGeneration) return@launch

            val prepared = withContext(Dispatchers.Default) {
                SqlResultFormatter.prepareExecutionResults(
                    rawResults = collectedResults,
                    dialect = dialect,
                    isRu = isRu(),
                    failedStatementIndex = failedStmtIdx,
                    failedSql = failedStmtSql,
                    failedError = failedError
                )
            }
            if (gen != sessionGeneration) return@launch
            val totalMs = collectedResults.sumOf { it.executionTimeMs }
            val rawSummary = failedError?.take(80) ?: (collectedResults.lastOrNull()?.message ?: "OK (${collectedResults.size})")

            // Publish results to the UI before persisting history asynchronously on IO
            updateSqlTab(sqlTab.id) {
                it.copy(
                    results = if (failedError != null && prepared.visibleResults.isEmpty() && prepared.logEntries.isEmpty()) {
                        emptyList()
                    } else {
                        prepared.visibleResults
                    },
                    selectedResultIndex = prepared.defaultSelectedIndex,
                    executionLog = prepared.logEntries,
                    showLogTab = prepared.showLogByDefault,
                    resultRunCounter = it.resultRunCounter + 1,
                    error = failedError,
                    isRunning = false
                )
            }
            if (schemaChanged) {
                _uiState.update { state ->
                    state.copy(erNodes = emptyList(), erRelations = emptyList())
                }
                loadSchemasAndTables()
            }
            val historyItem = QueryHistoryItem(
                connectionId = connId,
                sql = rawQuery,
                executionTimeMs = totalMs,
                success = failedError == null,
                summary = PinSecurityHelper.redactSecrets(rawSummary)
            )
            viewModelScope.launch(Dispatchers.IO) {
                val updatedHistory = storageMutex.withLock {
                    runCatching { storage.addHistoryItem(historyItem, limit = historyLimit) }.getOrNull()
                }
                if (updatedHistory != null) {
                    _uiState.update { state -> state.copy(queryHistory = updatedHistory) }
                }
            }
        }
        sqlJobs[sqlTab.id] = job
        job.start()
    }

    fun saveScript(title: String, sql: String) {
        val fallbackTitle = if (isRu()) "Скрипт" else "Script"
        val script = SavedScript(title = title.ifBlank { fallbackTitle }, sql = sql)
        val updated = listOf(script) + _uiState.value.savedScripts
        _uiState.update { it.copy(savedScripts = updated) }
        persistAsync { storage.saveScripts(updated) }
        showBanner(if (isRu()) "Скрипт «${script.title}» сохранён" else "Script '${script.title}' saved")
    }

    fun deleteScript(id: String) {
        val updated = _uiState.value.savedScripts.filterNot { it.id == id }
        _uiState.update { it.copy(savedScripts = updated) }
        persistAsync { storage.saveScripts(updated) }
        showBanner(if (isRu()) "Скрипт удалён" else "Script deleted")
    }

    fun createTableFromGui(createSql: String, onDone: (Result<Unit>) -> Unit) {
        if (_uiState.value.isReadOnly) {
            onDone(
                Result.failure(
                    IllegalStateException(
                        if (isRu()) "Режим «Только чтение» — создание таблиц заблокировано"
                        else "Read-only mode — table creation blocked"
                    )
                )
            )
            return
        }
        val activeSession = session ?: return
        val gen = sessionGeneration
        viewModelScope.launch {
            val res = activeSession.executeQuery(createSql)
            if (gen != sessionGeneration) return@launch
            if (res.isSuccess) {
                _uiState.update { it.copy(erNodes = emptyList(), erRelations = emptyList()) }
                showBanner(if (isRu()) "Таблица создана" else "Table created")
                loadSchemasAndTables()
                onDone(Result.success(Unit))
            } else {
                val safeMsg = redactErr(
                    res.exceptionOrNull(),
                    if (isRu()) "Ошибка создания таблицы" else "Table creation failed"
                )
                onDone(Result.failure(Exception(safeMsg)))
            }
        }
    }

    fun loadErDiagram() {
        val activeSession = session ?: return
        val gen = sessionGeneration
        val tables = _uiState.value.tables.take(30)
        erJob?.cancel()
        lateinit var job: Job
        job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                _uiState.update { it.copy(isLoadingEr = true) }
                val nodes = mutableListOf<ErTableNode>()
                val relations = mutableListOf<ErRelation>()
                val allCols = mutableSetOf<String>()

                tables.forEach { t ->
                    val cols = activeSession.getTableColumns(t.schema, t.name).getOrElse { emptyList() }
                    if (gen != sessionGeneration) return@launch
                    nodes.add(ErTableNode(tableName = t.name, columns = cols))
                    cols.forEach { col ->
                        allCols.add(col.name)
                        val fk = col.foreignKeyRef
                        if (!fk.isNullOrBlank()) {
                            val refTable = normalizeErRefTableName(fk)
                            val refCol = fk.substringAfter("(", "").substringBefore(")").trim().trim('"', '`', '[', ']')
                            if (refTable.isNotBlank()) {
                                relations.add(ErRelation(t.name, col.name, refTable, refCol))
                            }
                        }
                    }
                }
                if (gen != sessionGeneration) return@launch
                _uiState.update {
                    it.copy(
                        erNodes = nodes,
                        erRelations = relations,
                        isLoadingEr = false,
                        allKnownColumns = (it.allKnownColumns + allCols).distinct()
                    )
                }
            } finally {
                if (erJob === job) {
                    erJob = null
                }
            }
        }
        erJob = job
        job.start()
    }

    override fun onCleared() {
        super.onCleared()
        sessionGeneration++
        cancelSessionJobs()
        pendingTestCallback = null
        synchronized(inFlightUndoIds) { inFlightUndoIds.clear() }
        val closingSession = session
        session = null
        if (closingSession != null) {
            Thread { runCatching { closingSession.disconnect() } }.start()
        }
    }
}

internal fun isBlobPlaceholder(value: String?): Boolean =
    value != null && value.startsWith("<BLOB ") && value.endsWith(" bytes>")

internal fun quoteSqlIdentifier(name: String, dbType: DatabaseType): String = when (dbType) {
    DatabaseType.MYSQL, DatabaseType.MARIADB -> "`${name.replace("`", "``")}`"
    DatabaseType.MSSQL -> "[${name.replace("]", "]]")}]"
    else -> "\"${name.replace("\"", "\"\"")}\""
}

internal fun qualifyTableName(dbType: DatabaseType, schema: String?, table: String): String =
    if (!schema.isNullOrBlank() && dbType != DatabaseType.SQLITE) {
        "${quoteSqlIdentifier(schema, dbType)}.${quoteSqlIdentifier(table, dbType)}"
    } else {
        quoteSqlIdentifier(table, dbType)
    }

private val SAFE_SQL_DEFAULT_KEYWORDS = setOf(
    "NULL", "TRUE", "FALSE", "CURRENT_TIMESTAMP", "CURRENT_DATE", "CURRENT_TIME"
)
private val SAFE_SQL_NUMERIC_REGEX = Regex("""^-?\d+(?:\.\d+)?$""")

internal fun formatSafeSqlDefault(rawDefault: String, dbType: DatabaseType): String? {
    val trimmed = rawDefault.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.contains(';') ||
        trimmed.contains("--") ||
        trimmed.contains("/*") ||
        trimmed.contains("*/") ||
        trimmed.contains('\n') ||
        trimmed.contains('\r') ||
        trimmed.contains('\u0000')
    ) {
        throw IllegalArgumentException("Недопустимые символы в значении DEFAULT")
    }
    val upper = trimmed.uppercase(Locale.ROOT)
    if (upper in SAFE_SQL_DEFAULT_KEYWORDS) return upper
    if (SAFE_SQL_NUMERIC_REGEX.matches(trimmed)) return trimmed

    val unquoted = if (trimmed.length >= 2 && trimmed.startsWith('\'') && trimmed.endsWith('\'')) {
        val inner = trimmed.substring(1, trimmed.length - 1)
        val withoutEscaped = inner.replace("''", "")
        if (withoutEscaped.contains('\'')) {
            throw IllegalArgumentException("Недопустимые кавычки в значении DEFAULT")
        }
        inner.replace("''", "'")
    } else {
        trimmed
    }
    val escaped = when (dbType) {
        DatabaseType.MYSQL, DatabaseType.MARIADB -> unquoted.replace("\\", "\\\\").replace("'", "''")
        else -> unquoted.replace("'", "''")
    }
    return "'$escaped'"
}

internal fun buildAlterAddColumnSql(
    dbType: DatabaseType,
    schema: String?,
    tableName: String,
    columnName: String,
    dataType: String,
    notNull: Boolean,
    defaultValue: String
): String {
    val cleanName = columnName.trim()
    require(cleanName.isNotEmpty()) { "Имя колонки не может быть пустым" }
    val cleanType = dataType.trim()
    require(DataImporter.isValidSqlColumnType(cleanType)) {
        "Некорректный тип данных колонки: $cleanType"
    }
    val qualified = qualifyTableName(dbType, schema, tableName)
    val nn = if (notNull) " NOT NULL" else ""
    val formattedDefault = formatSafeSqlDefault(defaultValue, dbType)
    val def = if (formattedDefault != null) " DEFAULT $formattedDefault" else ""
    val addKeyword = if (dbType == DatabaseType.MSSQL) "ADD" else "ADD COLUMN"
    return "ALTER TABLE $qualified $addKeyword ${quoteSqlIdentifier(cleanName, dbType)} $cleanType$nn$def;"
}

internal fun buildRenameColumnSql(
    dbType: DatabaseType,
    schema: String?,
    tableName: String,
    oldName: String,
    newName: String
): String {
    val qualified = qualifyTableName(dbType, schema, tableName)
    return when (dbType) {
        DatabaseType.MSSQL -> {
            val obj = "$qualified.${quoteSqlIdentifier(oldName, dbType)}".replace("'", "''")
            val target = newName.trim().replace("'", "''")
            "EXEC sp_rename '$obj', '$target', 'COLUMN';"
        }
        else -> "ALTER TABLE $qualified RENAME COLUMN ${quoteSqlIdentifier(oldName, dbType)} TO ${quoteSqlIdentifier(newName.trim(), dbType)};"
    }
}

internal fun normalizeErRefTableName(foreignKeyRef: String): String {
    val raw = foreignKeyRef.substringBefore("(").trim()
    if (raw.isBlank()) return ""
    val tablePart = if (raw.contains('.')) raw.substringAfterLast('.') else raw
    return tablePart.trim().trim('"', '`', '[', ']')
}

internal fun buildSelectPreviewSql(
    dbType: DatabaseType,
    schema: String?,
    table: String,
    limit: Int = 100
): String {
    val qualified = qualifyTableName(dbType, schema, table)
    return when (dbType) {
        DatabaseType.MSSQL -> "SELECT TOP $limit * FROM $qualified;"
        else -> "SELECT * FROM $qualified LIMIT $limit;"
    }
}

internal fun findSqlStatementAtCursor(
    sql: String,
    cursorPos: Int,
    isRedis: Boolean = false,
    dialect: DatabaseType? = null
): String? {
    if (sql.isBlank()) return null
    return SqlLexer.findStatementAtCursor(
        text = sql,
        cursorPos = cursorPos,
        dialect = dialect,
        isRedis = isRedis || dialect == DatabaseType.REDIS
    )
}

internal fun findStatementAtCursor(
    sql: String,
    cursorPos: Int,
    isRedis: Boolean = false,
    dialect: DatabaseType? = null
): String? = findSqlStatementAtCursor(sql, cursorPos, isRedis, dialect)

