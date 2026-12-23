package com.droidbeaver.app.ui

import android.app.Application
import android.net.Uri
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
import com.droidbeaver.app.data.SecureVault
import com.droidbeaver.app.engine.DatabaseSession
import com.droidbeaver.app.engine.DemoDatabaseSeeder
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
import com.droidbeaver.app.model.SavedFilterPreset
import com.droidbeaver.app.model.SavedScript
import com.droidbeaver.app.model.SchemaDiffResult
import com.droidbeaver.app.model.SearchOperator
import com.droidbeaver.app.model.ServerMonitorData
import com.droidbeaver.app.model.TableInfo
import com.droidbeaver.app.model.TableUndoSafety
import com.droidbeaver.app.model.ThemeMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
    private var session: DatabaseSession? = null
    private var sqlTabCounter = 1
    private val sqlJobs = mutableMapOf<String, Job>()
    private var pendingTestCallback: ((Result<String>) -> Unit)? = null
    private var backgroundTimestamp: Long = 0L

    private val _uiState = MutableStateFlow(AppUiState())
    val uiState: StateFlow<AppUiState> = _uiState.asStateFlow()

    init {
        refreshSavedData()
        if (BuildConfig.SELF_UPDATE_ENABLED && _uiState.value.settings.autoCheckUpdates) {
            checkForUpdates(manual = false)
        }
    }

    private fun isRu(): Boolean = _uiState.value.settings.language == AppLanguage.RU

    private fun refreshSavedData() {
        var loadedSettings = storage.loadSettings()
        val loadedConns = storage.loadConnections()
        val loadedHosts = storage.getAllKnownHosts()
        if (SecureVault.keyResetDetected && loadedSettings.lockEnabled && loadedSettings.pinCode.isBlank()) {
            loadedSettings = loadedSettings.copy(lockEnabled = false)
            storage.saveSettings(loadedSettings)
        }
        _uiState.update {
            it.copy(
                settings = loadedSettings,
                isAppLocked = loadedSettings.lockEnabled,
                vaultKeyResetWarning = SecureVault.keyResetDetected,
                connections = loadedConns,
                knownHosts = loadedHosts,
                queryHistory = storage.loadHistory(),
                savedScripts = storage.loadSavedScripts(),
                filterPresets = storage.loadFilterPresets()
            )
        }
    }

    fun dismissVaultKeyResetWarning() {
        SecureVault.clearKeyResetFlag()
        _uiState.update { it.copy(vaultKeyResetWarning = false) }
    }

    fun updateScreenProtection(enabled: Boolean) {
        updateSettings { it.copy(screenProtection = enabled) }
    }

    fun removeKnownHost(host: String, port: Int) {
        storage.removeKnownHostFingerprint(host, port)
        _uiState.update {
            it.copy(
                knownHosts = storage.getAllKnownHosts(),
                statusBanner = if (isRu()) "SSH-хост $host:$port удалён" else "SSH host $host:$port removed",
                bannerUndoEntryId = null
            )
        }
    }

    fun onAppBackgrounded() {
        backgroundTimestamp = System.currentTimeMillis()
    }

    fun onAppResumed() {
        val s = _uiState.value.settings
        if (s.lockEnabled && s.autoLockSeconds >= 0 && backgroundTimestamp > 0L) {
            val elapsedSec = (System.currentTimeMillis() - backgroundTimestamp) / 1000L
            if (elapsedSec >= s.autoLockSeconds) {
                _uiState.update { it.copy(isAppLocked = true) }
            }
        }
        backgroundTimestamp = 0L
    }

    fun openSettings() {
        _uiState.update { it.copy(showSettingsScreen = true, knownHosts = storage.getAllKnownHosts()) }
    }

    fun closeSettings() {
        _uiState.update { it.copy(showSettingsScreen = false) }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = transform(_uiState.value.settings)
        storage.saveSettings(next)
        session?.applyRuntimeSettings(next.connectTimeoutSec, next.queryTimeoutSec, next.sqlMaxRows)
        _uiState.update { it.copy(settings = next) }
    }

    fun clearQueryHistory() {
        storage.clearHistory()
        _uiState.update {
            it.copy(
                queryHistory = emptyList(),
                statusBanner = if (isRu()) "История запросов очищена" else "Query history cleared",
                bannerUndoEntryId = null
            )
        }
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
                showBanner(if (isRu()) "Ошибка бэкапа: ${res.exceptionOrNull()?.localizedMessage}" else "Backup error: ${res.exceptionOrNull()?.localizedMessage}")
            }
        }
    }

    fun importEncryptedBackup(uri: Uri, masterPassword: String) {
        viewModelScope.launch {
            val contentRes = withContext(Dispatchers.IO) { readUriTextWithName(uri) }
            if (contentRes.isFailure) {
                showBanner("Не удалось прочитать файл бэкапа")
                return@launch
            }
            val dec = BackupManager.decryptBackup(contentRes.getOrThrow().second, masterPassword)
            dec.onSuccess { (conns, scripts) ->
                val mergedConns = (_uiState.value.connections + conns).distinctBy { it.id }
                val mergedScripts = (_uiState.value.savedScripts + scripts).distinctBy { it.id }
                storage.saveConnections(mergedConns)
                storage.saveScripts(mergedScripts)
                _uiState.update {
                    it.copy(
                        connections = mergedConns,
                        savedScripts = mergedScripts,
                        statusBanner = "Восстановлено: ${conns.size} подключений, ${scripts.size} скриптов"
                    )
                }
            }.onFailure { err ->
                showBanner("Неверный мастер-пароль или файл: ${err.localizedMessage}")
            }
        }
    }

    fun checkForUpdates(manual: Boolean = false) {
        if (!BuildConfig.SELF_UPDATE_ENABLED) return
        viewModelScope.launch {
            val installedVer = AppUpdater.getInstalledVersionName(getApplication())
            if (manual) {
                _uiState.update {
                    it.copy(
                        isCheckingUpdate = true,
                        updateCheckMessage = if (isRu()) "Проверка обновлений на GitHub..." else "Checking GitHub Releases...",
                        updateCheckIsError = false
                    )
                }
            }
            val res = AppUpdater.checkForUpdate(getApplication(), storage.getLastInstalledReleaseTag())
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
                _uiState.update {
                    it.copy(
                        isCheckingUpdate = false,
                        updateCheckMessage = if (manual) {
                            if (isRu()) "✕ Ошибка проверки: ${err.localizedMessage ?: "нет связи с GitHub"}"
                            else "✕ Check failed: ${err.localizedMessage ?: "GitHub unreachable"}"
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
        val info = _uiState.value.availableUpdate ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(updateDownloadProgress = 0) }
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
                _uiState.update {
                    it.copy(
                        updateDownloadProgress = null,
                        statusBanner = if (isRu()) "Ошибка загрузки обновления: ${res.exceptionOrNull()?.localizedMessage}"
                        else "Update download failed: ${res.exceptionOrNull()?.localizedMessage}",
                        bannerUndoEntryId = null
                    )
                }
            }
        }
    }

    fun unlockApp() {
        _uiState.update { it.copy(isAppLocked = false) }
    }

    fun updateAppLock(enabled: Boolean, pin: String) {
        updateSettings { it.copy(lockEnabled = enabled, pinCode = pin) }
        showBanner(
            if (enabled) (if (isRu()) "Защита при входе включена" else "App lock enabled")
            else (if (isRu()) "Защита при входе отключена" else "App lock disabled")
        )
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

    private var bannerDismissJob: Job? = null

    fun clearBanner() {
        bannerDismissJob?.cancel()
        bannerDismissJob = null
        _uiState.update { it.copy(statusBanner = null, bannerUndoEntryId = null, connectionError = null) }
    }

    fun showBanner(msg: String, undoEntryId: String? = null) {
        bannerDismissJob?.cancel()
        _uiState.update { it.copy(statusBanner = msg, bannerUndoEntryId = undoEntryId) }
        bannerDismissJob = viewModelScope.launch {
            kotlinx.coroutines.delay(3500L)
            _uiState.update { state ->
                if (state.statusBanner == msg) state.copy(statusBanner = null, bannerUndoEntryId = null) else state
            }
        }
    }

    fun saveConnection(config: ConnectionConfig) {
        val current = _uiState.value.connections.toMutableList()
        val idx = current.indexOfFirst { it.id == config.id }
        if (idx >= 0) current[idx] = config else current.add(0, config)
        storage.saveConnections(current)
        _uiState.update {
            it.copy(
                connections = current,
                statusBanner = if (isRu()) "Подключение «${config.name}» сохранено" else "Connection '${config.name}' saved",
                bannerUndoEntryId = null
            )
        }
    }

    fun deleteConnection(id: String) {
        if (_uiState.value.activeConnection?.id == id) disconnect()
        val updated = _uiState.value.connections.filterNot { it.id == id }
        storage.saveConnections(updated)
        _uiState.update {
            it.copy(
                connections = updated,
                statusBanner = if (isRu()) "Подключение удалено" else "Connection deleted",
                bannerUndoEntryId = null
            )
        }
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
        storage.saveKnownHostFingerprint(prompt.host, prompt.port, prompt.keyType, prompt.fingerprint)
        val savedCallback = pendingTestCallback
        pendingTestCallback = null
        _uiState.update {
            it.copy(
                pendingSshHostKeyPrompt = null,
                knownHosts = storage.getAllKnownHosts()
            )
        }
        if (prompt.isTestOnly && savedCallback != null) {
            testConnection(prompt.targetConfig, savedCallback)
        } else {
            connect(prompt.targetConfig)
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
        viewModelScope.launch {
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
                onResult(res)
            }
        }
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

    fun connect(config: ConnectionConfig) {
        viewModelScope.launch {
            session?.disconnect()
            _uiState.update {
                it.copy(
                    isConnecting = true,
                    connectionError = null,
                    statusBanner = null,
                    bannerUndoEntryId = null
                )
            }
            val newSession = SessionFactory.create(config, knownHostStore = storage).also {
                val s = _uiState.value.settings
                it.applyRuntimeSettings(s.connectTimeoutSec, s.queryTimeoutSec, s.sqlMaxRows)
            }
            val result = newSession.connect()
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
                _uiState.update {
                    it.copy(
                        activeConnection = config,
                        isConnecting = false,
                        currentTab = WorkspaceTab.NAVIGATOR,
                        openTabs = listOf(initialSqlTab),
                        activeTabId = initialSqlTab.id,
                        auditLog = emptyList(),
                        erNodes = emptyList(),
                        erRelations = emptyList()
                    )
                }
                loadSchemasAndTables()
            } else {
                val ex = result.exceptionOrNull()
                val sshEx = findSshHostKeyException(ex)
                if (sshEx != null) {
                    _uiState.update {
                        it.copy(
                            isConnecting = false,
                            pendingSshHostKeyPrompt = toSshPrompt(sshEx, config, isTestOnly = false)
                        )
                    }
                    return@launch
                }
                val detailed = buildString {
                    if (ex != null) {
                        append(ex::class.java.simpleName)
                        val msg = ex.localizedMessage
                        val causeMsg = ex.cause?.localizedMessage
                        if (!msg.isNullOrBlank()) append(": ").append(msg)
                        if (!causeMsg.isNullOrBlank() && causeMsg != msg) append("\nПричина: ").append(causeMsg)
                    } else {
                        append(if (isRu()) "Ошибка подключения" else "Connection error")
                    }
                }
                _uiState.update { it.copy(isConnecting = false, connectionError = detailed) }
            }
        }
    }

    fun disconnect() {
        bannerDismissJob?.cancel()
        bannerDismissJob = null
        sqlJobs.values.forEach { it.cancel() }
        sqlJobs.clear()
        session?.disconnect()
        session = null
        _uiState.update {
            it.copy(
                activeConnection = null,
                schemas = emptyList(),
                selectedSchema = null,
                tables = emptyList(),
                openTabs = emptyList(),
                activeTabId = null,
                auditLog = emptyList(),
                erNodes = emptyList(),
                erRelations = emptyList(),
                statusBanner = null,
                bannerUndoEntryId = null
            )
        }
    }

    fun selectWorkspaceSection(section: WorkspaceTab) {
        if (section == WorkspaceTab.SQL && _uiState.value.openTabs.none { it is OpenWorkspaceTab.SqlTab }) {
            addNewSqlTab()
        }
        if (section == WorkspaceTab.ER_DIAGRAM && _uiState.value.erNodes.isEmpty()) {
            loadErDiagram()
        }
        if (section == WorkspaceTab.MONITOR) {
            loadServerMonitor()
        }
        _uiState.update { it.copy(currentTab = section) }
    }

    fun selectOpenTab(tabId: String) {
        val tab = _uiState.value.openTabs.firstOrNull { it.id == tabId } ?: return
        val targetSection = when (tab) {
            is OpenWorkspaceTab.TableTab -> WorkspaceTab.DATA
            is OpenWorkspaceTab.SqlTab -> WorkspaceTab.SQL
        }
        _uiState.update { it.copy(activeTabId = tabId, currentTab = targetSection) }
    }

    fun closeOpenTab(tabId: String) {
        sqlJobs.remove(tabId)?.cancel()
        val remaining = _uiState.value.openTabs.filterNot { it.id == tabId }
        val newActive = if (_uiState.value.activeTabId == tabId) remaining.lastOrNull()?.id else _uiState.value.activeTabId
        val nextSection = when (remaining.firstOrNull { it.id == newActive }) {
            is OpenWorkspaceTab.TableTab -> WorkspaceTab.DATA
            is OpenWorkspaceTab.SqlTab -> if (_uiState.value.currentTab == WorkspaceTab.DATA) WorkspaceTab.NAVIGATOR else _uiState.value.currentTab
            null -> WorkspaceTab.NAVIGATOR
        }
        _uiState.update { it.copy(openTabs = remaining, activeTabId = newActive, currentTab = nextSection) }
    }

    fun addNewSqlTab(initialSql: String = "") {
        sqlTabCounter += 1
        val newTab = OpenWorkspaceTab.SqlTab(title = "SQL $sqlTabCounter", sqlText = initialSql)
        _uiState.update {
            it.copy(openTabs = it.openTabs + newTab, activeTabId = newTab.id, currentTab = WorkspaceTab.SQL)
        }
    }

    fun updateTableSearch(query: String) {
        _uiState.update { it.copy(tableSearchQuery = query) }
    }

    fun loadSchemasAndTables() {
        val activeSession = session ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingSchema = true, connectionError = null) }
            val schemasRes = activeSession.getSchemas()
            val schemas = schemasRes.getOrElse { emptyList() }
            val chosenSchema = _uiState.value.selectedSchema?.takeIf { it in schemas } ?: schemas.firstOrNull()
            val tablesRes = activeSession.getTables(chosenSchema)
            _uiState.update {
                it.copy(
                    schemas = schemas,
                    selectedSchema = chosenSchema,
                    tables = tablesRes.getOrElse { emptyList() },
                    isLoadingSchema = false,
                    connectionError = schemasRes.exceptionOrNull()?.localizedMessage
                        ?: tablesRes.exceptionOrNull()?.localizedMessage
                )
            }
        }
    }

    fun selectSchema(schema: String) {
        val activeSession = session ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(selectedSchema = schema, isLoadingSchema = true, connectionError = null, erNodes = emptyList(), erRelations = emptyList()) }
            val tablesRes = activeSession.getTables(schema)
            _uiState.update {
                it.copy(
                    tables = tablesRes.getOrElse { emptyList() },
                    isLoadingSchema = false,
                    connectionError = tablesRes.exceptionOrNull()?.localizedMessage
                )
            }
        }
    }

    fun openTable(table: TableInfo, subTab: TableSubTab = TableSubTab.DATA) {
        val existing = _uiState.value.openTabs
            .filterIsInstance<OpenWorkspaceTab.TableTab>()
            .firstOrNull { it.table.name == table.name && it.table.schema == table.schema }

        if (existing != null) {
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
        _uiState.update {
            it.copy(openTabs = it.openTabs + newTab, activeTabId = newTab.id, currentTab = WorkspaceTab.DATA)
        }
        loadTableTabAll(newTab.id)
    }

    fun openTableInSql(table: TableInfo) {
        val qualified = if (!table.schema.isNullOrBlank() && _uiState.value.activeConnection?.type != DatabaseType.SQLITE) {
            "${table.schema}.${table.name}"
        } else {
            table.name
        }
        val query = "SELECT * FROM $qualified LIMIT 100;"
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
        val tab = _uiState.value.openTabs.firstOrNull { it.id == tabId } as? OpenWorkspaceTab.TableTab ?: return
        viewModelScope.launch {
            updateTableTab(tabId) { it.copy(isLoading = true, error = null, selectedRowIndices = emptySet()) }
            val cols = activeSession.getTableColumns(tab.table.schema, tab.table.name).getOrElse { emptyList() }
            val idxs = activeSession.getTableIndexes(tab.table.schema, tab.table.name).getOrElse { emptyList() }
            val ddl = activeSession.getTableDdl(tab.table.schema, tab.table.name).getOrElse { "-- DDL недоступен" }
            val safety = activeSession.getTableUndoSafety(tab.table.schema, tab.table.name).getOrNull()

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
            updateTableTab(tabId) {
                it.copy(
                    columns = cols,
                    indexes = idxs,
                    ddl = ddl,
                    undoSafety = safety,
                    data = dataRes.getOrNull(),
                    error = dataRes.exceptionOrNull()?.localizedMessage,
                    isLoading = false
                )
            }
        }
    }

    private fun loadTableTabDataOnly(tabId: String) {
        val activeSession = session ?: return
        val tab = _uiState.value.openTabs.firstOrNull { it.id == tabId } as? OpenWorkspaceTab.TableTab ?: return
        viewModelScope.launch {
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
            updateTableTab(tabId) {
                it.copy(
                    data = dataRes.getOrNull() ?: it.data,
                    error = dataRes.exceptionOrNull()?.localizedMessage,
                    isLoading = false
                )
            }
        }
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

    // 1-Tap Foreign Key Jump (e.g. foreignKeyRef = "products(id)", value = "6")
    fun jumpToForeignKey(foreignKeyRef: String, value: String) {
        val refTableName = foreignKeyRef.substringBefore("(").trim()
        val refColName = foreignKeyRef.substringAfter("(", "").substringBefore(")").trim()
        if (refTableName.isBlank() || refColName.isBlank()) return

        val matchedTable = _uiState.value.tables.firstOrNull {
            it.name.equals(refTableName, ignoreCase = true)
        } ?: TableInfo(schema = _uiState.value.selectedSchema, name = refTableName)

        val existing = _uiState.value.openTabs
            .filterIsInstance<OpenWorkspaceTab.TableTab>()
            .firstOrNull { it.table.name.equals(matchedTable.name, ignoreCase = true) }

        val targetTabId = if (existing != null) {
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
            _uiState.update {
                it.copy(openTabs = it.openTabs + newTab, activeTabId = newTab.id, currentTab = WorkspaceTab.DATA)
            }
            newTab.id
        }
        loadTableTabAll(targetTabId)
        showBanner("Переход по FK → $refTableName($refColName = $value)")
    }

    // Filter Presets
    fun saveCurrentFilterPreset(title: String) {
        val tab = _uiState.value.activeTableTab ?: return
        val preset = SavedFilterPreset(
            tableName = tab.table.name,
            title = title.ifBlank { tab.searchText.ifBlank { tab.filterWhere.ifBlank { "Пресет" } } },
            searchText = tab.searchText,
            searchColumns = tab.searchColumns.toList(),
            searchOperator = tab.searchOperator,
            filterWhere = tab.filterWhere
        )
        val updated = listOf(preset) + _uiState.value.filterPresets
        storage.saveFilterPresets(updated)
        _uiState.update { it.copy(filterPresets = updated, statusBanner = "Пресет «${preset.title}» сохранён") }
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
        storage.saveFilterPresets(updated)
        _uiState.update { it.copy(filterPresets = updated) }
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
            showBanner("Режим «Только чтение» — изменение структуры заблокировано")
            return
        }
        val activeSession = session ?: return
        val tab = _uiState.value.activeTableTab ?: return
        val nn = if (notNull) " NOT NULL" else ""
        val def = if (defaultValue.isNotBlank()) " DEFAULT $defaultValue" else ""
        val sql = "ALTER TABLE ${qualifiedActiveTable(tab)} ADD COLUMN ${quoteIdent(name.trim())} ${dataType.trim()}$nn$def;"
        viewModelScope.launch {
            val res = activeSession.executeQuery(sql)
            if (res.isSuccess) {
                _uiState.update { it.copy(erNodes = emptyList(), erRelations = emptyList()) }
                showBanner("Колонка «${name.trim()}» добавлена")
                loadTableTabAll(tab.id)
            } else {
                updateTableTab(tab.id) { it.copy(error = res.exceptionOrNull()?.localizedMessage ?: "Ошибка ALTER TABLE") }
            }
        }
    }

    fun alterRenameColumn(oldName: String, newName: String) {
        if (_uiState.value.isReadOnly) {
            showBanner("Режим «Только чтение» — изменение структуры заблокировано")
            return
        }
        val activeSession = session ?: return
        val tab = _uiState.value.activeTableTab ?: return
        val sql = when (_uiState.value.activeConnection?.type) {
            DatabaseType.MSSQL -> "EXEC sp_rename '${tab.table.name}.$oldName', '${newName.trim()}', 'COLUMN';"
            else -> "ALTER TABLE ${qualifiedActiveTable(tab)} RENAME COLUMN ${quoteIdent(oldName)} TO ${quoteIdent(newName.trim())};"
        }
        viewModelScope.launch {
            val res = activeSession.executeQuery(sql)
            if (res.isSuccess) {
                _uiState.update { it.copy(erNodes = emptyList(), erRelations = emptyList()) }
                showBanner("Колонка переименована: $oldName → ${newName.trim()}")
                loadTableTabAll(tab.id)
            } else {
                updateTableTab(tab.id) { it.copy(error = res.exceptionOrNull()?.localizedMessage ?: "Ошибка переименования") }
            }
        }
    }

    fun alterDropColumn(colName: String) {
        if (_uiState.value.isReadOnly) {
            showBanner("Режим «Только чтение» — удаление колонки заблокировано")
            return
        }
        val activeSession = session ?: return
        val tab = _uiState.value.activeTableTab ?: return
        val sql = "ALTER TABLE ${qualifiedActiveTable(tab)} DROP COLUMN ${quoteIdent(colName)};"
        viewModelScope.launch {
            val res = activeSession.executeQuery(sql)
            if (res.isSuccess) {
                _uiState.update { it.copy(erNodes = emptyList(), erRelations = emptyList()) }
                showBanner("Колонка «$colName» удалена")
                loadTableTabAll(tab.id)
            } else {
                updateTableTab(tab.id) { it.copy(error = res.exceptionOrNull()?.localizedMessage ?: "Ошибка удаления колонки") }
            }
        }
    }

    fun loadServerMonitor() {
        val activeSession = session ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingMonitor = true) }
            val res = activeSession.getServerMonitorData()
            _uiState.update {
                it.copy(
                    serverMonitor = res.getOrNull(),
                    isLoadingMonitor = false,
                    statusBanner = res.exceptionOrNull()?.localizedMessage ?: it.statusBanner
                )
            }
        }
    }

    fun killServerProcess(processId: String) {
        if (_uiState.value.isReadOnly) {
            showBanner("Режим «Только чтение» — KILL заблокирован")
            return
        }
        val activeSession = session ?: return
        viewModelScope.launch {
            val res = activeSession.killProcess(processId)
            if (res.isSuccess) {
                showBanner("Процесс #$processId завершён (KILL)")
                loadServerMonitor()
            } else {
                showBanner("Ошибка KILL: ${res.exceptionOrNull()?.localizedMessage}")
            }
        }
    }

    fun computeSchemaDiff(
        sourceTable: TableInfo,
        targetTable: TableInfo,
        onResult: (Result<SchemaDiffResult>) -> Unit
    ) {
        val activeSession = session ?: return
        val dbType = _uiState.value.activeConnection?.type ?: DatabaseType.SQLITE
        viewModelScope.launch {
            val res = runCatching {
                val srcCols = activeSession.getTableColumns(sourceTable.schema, sourceTable.name).getOrThrow()
                val tgtCols = activeSession.getTableColumns(targetTable.schema, targetTable.name).getOrThrow()
                val srcMap = srcCols.associateBy { it.name.lowercase() }
                val tgtMap = tgtCols.associateBy { it.name.lowercase() }

                val missingInTarget = srcCols.filter { it.name.lowercase() !in tgtMap }
                val extraInTarget = tgtCols.filter { it.name.lowercase() !in srcMap }
                val mismatches = mutableListOf<Triple<String, String, String>>()
                srcCols.forEach { sc ->
                    val tc = tgtMap[sc.name.lowercase()]
                    if (tc != null && !sc.dataType.equals(tc.dataType, ignoreCase = true)) {
                        mismatches.add(Triple(sc.name, sc.dataType, tc.dataType))
                    }
                }

                val q = when (dbType) {
                    DatabaseType.MYSQL, DatabaseType.MARIADB -> "`"
                    DatabaseType.MSSQL -> "["
                    else -> "\""
                }
                val qEnd = if (dbType == DatabaseType.MSSQL) "]" else q
                val tblIdent = "$q${targetTable.name}$qEnd"
                val statements = mutableListOf<String>()
                missingInTarget.forEach { col ->
                    val nn = if (!col.nullable) " NOT NULL" else ""
                    val def = if (!col.defaultValue.isNullOrBlank()) " DEFAULT ${col.defaultValue}" else ""
                    statements.add("ALTER TABLE $tblIdent ADD COLUMN $q${col.name}$qEnd ${col.dataType}$nn$def;")
                }
                mismatches.forEach { (colName, srcType, _) ->
                    val stmt = when (dbType) {
                        DatabaseType.POSTGRESQL -> "ALTER TABLE $tblIdent ALTER COLUMN $q$colName$qEnd TYPE $srcType;"
                        DatabaseType.MYSQL, DatabaseType.MARIADB -> "ALTER TABLE $tblIdent MODIFY COLUMN $q$colName$qEnd $srcType;"
                        else -> "-- Измените тип $colName на $srcType"
                    }
                    statements.add(stmt)
                }
                val alterSql = if (statements.isEmpty()) "-- Структуры таблиц идентичны!" else statements.joinToString("\n")
                SchemaDiffResult(
                    sourceTable = sourceTable.name,
                    targetTable = targetTable.name,
                    missingInTarget = missingInTarget,
                    extraInTarget = extraInTarget,
                    typeMismatches = mismatches,
                    alterSql = alterSql
                )
            }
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
        val rowCount = tab.data?.rows?.size ?: 0
        if (rowCount < tab.pageSize) return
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
        val content = DataExporter.formatResult(subset, "${tab.table.name}_selected", format, dbType)
        DataExporter.shareExport(getApplication(), "${tab.table.name}_selected", content, format)
            .onFailure { showBanner("Ошибка экспорта: ${it.localizedMessage}") }
    }

    fun deleteSelectedRows() {
        if (_uiState.value.isReadOnly) {
            showBanner(if (isRu()) "Режим «Только чтение» — удаление заблокировано" else "Read-only mode — delete blocked")
            return
        }
        val activeSession = session ?: return
        val tab = _uiState.value.activeTableTab ?: return
        val data = tab.data ?: return
        val indices = tab.selectedRowIndices.sortedDescending()
        if (indices.isEmpty()) return

        viewModelScope.launch {
            var deleted = 0
            var lastEntryId: String? = null
            indices.forEach { rowIdx ->
                val row = data.rows.getOrNull(rowIdx) ?: return@forEach
                val pkValues = extractRowKey(tab.columns, data.columns, row)
                val fullRowMap = linkedMapOf<String, String?>()
                data.columns.forEachIndexed { cIdx, col -> fullRowMap[col] = row.getOrNull(cIdx) }
                val res = activeSession.deleteRow(tab.table.schema, tab.table.name, pkValues)
                if (res.isSuccess) {
                    deleted += res.getOrDefault(0)
                    val entry = AuditLogEntry(
                        schema = tab.table.schema,
                        tableName = tab.table.name,
                        action = AuditActionType.DELETE,
                        summary = "Удалена строка из ${tab.table.name} (${pkValues.entries.joinToString { "${it.key}=${it.value}" }})",
                        pkValues = pkValues,
                        oldRowValues = fullRowMap
                    )
                    recordAudit(entry)
                    lastEntryId = entry.id
                }
            }
            updateTableTab(tab.id) { it.copy(selectedRowIndices = emptySet(), multiSelectMode = false) }
            showBanner(
                if (isRu()) "Удалено строк: $deleted" else "Deleted rows: $deleted",
                undoEntryId = lastEntryId
            )
            loadTableTabDataOnly(tab.id)
            loadSchemasAndTables()
        }
    }

    // Column Statistics
    fun loadColumnStats(columnName: String, onResult: (Result<ColumnStats>) -> Unit) {
        val activeSession = session ?: return
        val tab = _uiState.value.activeTableTab ?: return
        viewModelScope.launch {
            onResult(activeSession.getColumnStats(tab.table.schema, tab.table.name, columnName))
        }
    }

    // CRUD + Audit/Undo
    private fun recordAudit(entry: AuditLogEntry) {
        _uiState.update { it.copy(auditLog = (listOf(entry) + it.auditLog).take(100)) }
    }

    fun updateCell(rowIndex: Int, colIndex: Int, newValue: String?) {
        if (_uiState.value.isReadOnly) {
            showBanner(if (isRu()) "Режим «Только чтение» — изменение заблокировано" else "Read-only mode — edit blocked")
            return
        }
        val activeSession = session ?: return
        val tab = _uiState.value.activeTableTab ?: return
        val data = tab.data ?: return
        val row = data.rows.getOrNull(rowIndex) ?: return
        val targetCol = data.columns.getOrNull(colIndex) ?: return
        val oldValue = row.getOrNull(colIndex)
        if (oldValue == newValue) {
            showBanner(if (isRu()) "Нет изменений" else "No changes")
            return
        }
        val pkValues = extractRowKey(tab.columns, data.columns, row)

        viewModelScope.launch {
            val res = activeSession.updateCell(tab.table.schema, tab.table.name, pkValues, targetCol, newValue)
            if (res.isSuccess) {
                val updatedPk = pkValues.toMutableMap().apply {
                    if (containsKey(targetCol)) put(targetCol, newValue)
                }
                val entry = AuditLogEntry(
                    schema = tab.table.schema,
                    tableName = tab.table.name,
                    action = AuditActionType.UPDATE,
                    summary = "${tab.table.name}.$targetCol: ${oldValue ?: "NULL"} → ${newValue ?: "NULL"}",
                    pkValues = updatedPk,
                    oldRowValues = mapOf(targetCol to oldValue),
                    newValues = mapOf(targetCol to newValue)
                )
                recordAudit(entry)
                showBanner(if (isRu()) "Обновлено" else "Updated", undoEntryId = entry.id)
                loadTableTabDataOnly(tab.id)
            } else {
                updateTableTab(tab.id) { it.copy(error = res.exceptionOrNull()?.localizedMessage ?: "Ошибка обновления") }
            }
        }
    }

    fun updateRowMultipleColumns(rowIndex: Int, updatedValues: Map<String, String?>) {
        if (_uiState.value.isReadOnly) {
            showBanner(if (isRu()) "Режим «Только чтение» — изменение заблокировано" else "Read-only mode — edit blocked")
            return
        }
        val activeSession = session ?: return
        val tab = _uiState.value.activeTableTab ?: return
        val data = tab.data ?: return
        val row = data.rows.getOrNull(rowIndex) ?: return
        val currentPk = extractRowKey(tab.columns, data.columns, row).toMutableMap()

        viewModelScope.launch {
            val oldChanged = linkedMapOf<String, String?>()
            val newChanged = linkedMapOf<String, String?>()
            var firstError: String? = null

            updatedValues.forEach { (col, newVal) ->
                val idx = data.columns.indexOf(col)
                val oldVal = if (idx >= 0) row.getOrNull(idx) else null
                if (oldVal != newVal) {
                    val res = activeSession.updateCell(tab.table.schema, tab.table.name, currentPk, col, newVal)
                    if (res.isSuccess) {
                        oldChanged[col] = oldVal
                        newChanged[col] = newVal
                        if (currentPk.containsKey(col)) currentPk[col] = newVal
                    } else if (firstError == null) {
                        firstError = res.exceptionOrNull()?.localizedMessage
                    }
                }
            }
            if (oldChanged.isEmpty() && firstError == null) {
                showBanner(if (isRu()) "Нет изменений" else "No changes")
                return@launch
            }
            var entryId: String? = null
            if (oldChanged.isNotEmpty()) {
                val entry = AuditLogEntry(
                    schema = tab.table.schema,
                    tableName = tab.table.name,
                    action = AuditActionType.UPDATE,
                    summary = "Изменено ${oldChanged.size} полей в ${tab.table.name}",
                    pkValues = currentPk,
                    oldRowValues = oldChanged,
                    newValues = newChanged
                )
                recordAudit(entry)
                entryId = entry.id
            }
            if (firstError != null) {
                updateTableTab(tab.id) { it.copy(error = firstError) }
            } else {
                showBanner(
                    if (isRu()) "Сохранено изменений: ${oldChanged.size}" else "Saved changes: ${oldChanged.size}",
                    undoEntryId = entryId
                )
            }
            loadTableTabDataOnly(tab.id)
        }
    }

    fun insertRow(values: Map<String, String?>) {
        if (_uiState.value.isReadOnly) {
            showBanner(if (isRu()) "Режим «Только чтение» — вставка заблокирована" else "Read-only mode — insert blocked")
            return
        }
        val activeSession = session ?: return
        val tab = _uiState.value.activeTableTab ?: return
        val undoValues = values.filterValues { it != null }.ifEmpty { values }
        viewModelScope.launch {
            val res = activeSession.insertRow(tab.table.schema, tab.table.name, values)
            if (res.isSuccess) {
                val entryId = if (undoValues.isNotEmpty()) {
                    val entry = AuditLogEntry(
                        schema = tab.table.schema,
                        tableName = tab.table.name,
                        action = AuditActionType.INSERT,
                        summary = "Добавлена строка в ${tab.table.name}",
                        newValues = undoValues
                    )
                    recordAudit(entry)
                    entry.id
                } else {
                    null
                }
                showBanner(if (isRu()) "Строка добавлена" else "Row inserted", undoEntryId = entryId)
                loadTableTabDataOnly(tab.id)
                loadSchemasAndTables()
            } else {
                updateTableTab(tab.id) { it.copy(error = res.exceptionOrNull()?.localizedMessage ?: "Ошибка вставки") }
            }
        }
    }

    fun deleteRow(rowIndex: Int) {
        if (_uiState.value.isReadOnly) {
            showBanner(if (isRu()) "Режим «Только чтение» — удаление заблокировано" else "Read-only mode — delete blocked")
            return
        }
        val activeSession = session ?: return
        val tab = _uiState.value.activeTableTab ?: return
        val data = tab.data ?: return
        val row = data.rows.getOrNull(rowIndex) ?: return
        val pkValues = extractRowKey(tab.columns, data.columns, row)
        val fullRowMap = linkedMapOf<String, String?>()
        data.columns.forEachIndexed { idx, col -> fullRowMap[col] = row.getOrNull(idx) }

        viewModelScope.launch {
            val res = activeSession.deleteRow(tab.table.schema, tab.table.name, pkValues)
            if (res.isSuccess) {
                val entry = AuditLogEntry(
                    schema = tab.table.schema,
                    tableName = tab.table.name,
                    action = AuditActionType.DELETE,
                    summary = "Удалена строка из ${tab.table.name} (${pkValues.entries.joinToString { "${it.key}=${it.value}" }})",
                    pkValues = pkValues,
                    oldRowValues = fullRowMap
                )
                recordAudit(entry)
                showBanner(if (isRu()) "Строка удалена" else "Row deleted", undoEntryId = entry.id)
                loadTableTabDataOnly(tab.id)
                loadSchemasAndTables()
            } else {
                updateTableTab(tab.id) { it.copy(error = res.exceptionOrNull()?.localizedMessage ?: "Ошибка удаления") }
            }
        }
    }

    fun undoLastAction() {
        val last = _uiState.value.auditLog.firstOrNull { !it.reverted } ?: return
        undoAuditEntry(last.id)
    }

    fun undoAuditEntry(entryId: String) {
        val activeSession = session ?: return
        val entry = _uiState.value.auditLog.firstOrNull { it.id == entryId } ?: return
        if (entry.reverted) return

        viewModelScope.launch {
            val matchingTabs = _uiState.value.openTabs
                .filterIsInstance<OpenWorkspaceTab.TableTab>()
                .filter { it.table.name.equals(entry.tableName, ignoreCase = true) && it.table.schema == entry.schema }
            val primaryMatchingTab = matchingTabs.firstOrNull()

            val res: Result<Int> = when (entry.action) {
                AuditActionType.DELETE -> {
                    val firstRes = activeSession.insertRow(entry.schema, entry.tableName, entry.oldRowValues)
                    if (firstRes.isSuccess) {
                        firstRes
                    } else {
                        val cols = primaryMatchingTab?.columns?.takeIf { it.isNotEmpty() }
                            ?: activeSession.getTableColumns(entry.schema, entry.tableName).getOrElse { emptyList() }
                        val generatedNames = cols
                            .filter { it.isGenerated }
                            .map { it.name.lowercase(Locale.ROOT) }
                            .toSet()
                        val autoIncOrGenNames = cols
                            .filter { it.isGenerated || it.isAutoIncrement }
                            .map { it.name.lowercase(Locale.ROOT) }
                            .toSet()

                        var retryRes: Result<Int>? = null
                        if (generatedNames.isNotEmpty()) {
                            val withoutGenerated = entry.oldRowValues.filterKeys { it.lowercase(Locale.ROOT) !in generatedNames }
                            if (withoutGenerated.isNotEmpty() && withoutGenerated.size < entry.oldRowValues.size) {
                                val r = activeSession.insertRow(entry.schema, entry.tableName, withoutGenerated)
                                if (r.isSuccess) retryRes = r
                            }
                        }
                        if (retryRes == null && autoIncOrGenNames.isNotEmpty()) {
                            val withoutAutoInc = entry.oldRowValues.filterKeys { it.lowercase(Locale.ROOT) !in autoIncOrGenNames }
                            if (withoutAutoInc.isNotEmpty() && withoutAutoInc.size < entry.oldRowValues.size) {
                                val r = activeSession.insertRow(entry.schema, entry.tableName, withoutAutoInc)
                                if (r.isSuccess) retryRes = r
                            }
                        }
                        if (retryRes == null &&
                            primaryMatchingTab?.undoSafety?.hasGeneratedOrAutoIncrement == true &&
                            autoIncOrGenNames.isEmpty()
                        ) {
                            val pkNames = cols
                                .filter { it.isPrimaryKey }
                                .map { it.name.lowercase(Locale.ROOT) }
                                .toSet()
                            val withoutPk = entry.oldRowValues.filterKeys { it.lowercase(Locale.ROOT) !in pkNames }
                            if (withoutPk.isNotEmpty() && withoutPk.size < entry.oldRowValues.size) {
                                val r = activeSession.insertRow(entry.schema, entry.tableName, withoutPk)
                                if (r.isSuccess) retryRes = r
                            }
                        }
                        retryRes ?: firstRes
                    }
                }
                AuditActionType.UPDATE -> {
                    var okCount = 0
                    var lastErr: Throwable? = null
                    val pk = entry.pkValues.toMutableMap()
                    entry.oldRowValues.forEach { (col, oldVal) ->
                        val r = activeSession.updateCell(entry.schema, entry.tableName, pk, col, oldVal)
                        if (r.isSuccess) {
                            okCount += r.getOrDefault(0)
                            if (pk.containsKey(col)) pk[col] = oldVal
                        } else {
                            lastErr = r.exceptionOrNull()
                        }
                    }
                    if (lastErr != null) Result.failure(lastErr!!) else Result.success(okCount)
                }
                AuditActionType.INSERT -> {
                    if (entry.newValues.isEmpty()) {
                        Result.failure(IllegalStateException("Нет данных для отката пустой вставки"))
                    } else {
                        activeSession.deleteRow(entry.schema, entry.tableName, entry.newValues)
                    }
                }
            }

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
                        auditLog = state.auditLog.map { if (it.id == entryId) it.copy(reverted = true) else it },
                        statusBanner = successBanner,
                        bannerUndoEntryId = null
                    )
                }
                if (matchingTabs.isNotEmpty()) {
                    matchingTabs.forEach { loadTableTabDataOnly(it.id) }
                } else {
                    _uiState.value.activeTableTab?.let { loadTableTabDataOnly(it.id) }
                }
                loadSchemasAndTables()
            } else {
                showBanner(
                    if (isRu()) "Не удалось откатить: ${res.exceptionOrNull()?.localizedMessage}"
                    else "Undo failed: ${res.exceptionOrNull()?.localizedMessage}"
                )
            }
        }
    }

    // Import CSV / JSON into active table
    fun importDataFileIntoActiveTable(uri: Uri) {
        if (_uiState.value.isReadOnly) {
            showBanner("Режим «Только чтение» — импорт заблокирован")
            return
        }
        val activeSession = session ?: return
        val tab = _uiState.value.activeTableTab ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(importProgress = "Чтение файла...") }
            val contentRes = withContext(Dispatchers.IO) { readUriTextWithName(uri) }
            if (contentRes.isFailure) {
                _uiState.update { it.copy(importProgress = null, statusBanner = "Ошибка чтения файла") }
                return@launch
            }
            val (fileName, text) = contentRes.getOrThrow()
            val parsed = runCatching {
                if (fileName.endsWith(".json", true) || text.trimStart().startsWith("[") || text.trimStart().startsWith("{")) {
                    DataImporter.parseJsonArray(text)
                } else {
                    DataImporter.parseCsv(text)
                }
            }
            if (parsed.isFailure) {
                _uiState.update { it.copy(importProgress = null, statusBanner = "Ошибка парсинга: ${parsed.exceptionOrNull()?.localizedMessage}") }
                return@launch
            }
            val (headers, rows) = parsed.getOrThrow()
            if (headers.isEmpty() || rows.isEmpty()) {
                _uiState.update { it.copy(importProgress = null, statusBanner = "Файл пуст") }
                return@launch
            }
            var inserted = 0
            var failed = 0
            rows.forEachIndexed { idx, row ->
                if (idx % 5 == 0) {
                    _uiState.update { it.copy(importProgress = "Импорт в ${tab.table.name}: ${idx + 1} / ${rows.size}") }
                }
                val map = linkedMapOf<String, String?>()
                headers.forEachIndexed { cIdx, h -> map[h] = row.getOrNull(cIdx) }
                val r = activeSession.insertRow(tab.table.schema, tab.table.name, map)
                if (r.isSuccess) inserted++ else failed++
            }
            _uiState.update {
                it.copy(
                    importProgress = null,
                    statusBanner = "Импорт завершён: добавлено $inserted, ошибок $failed"
                )
            }
            loadTableTabDataOnly(tab.id)
            loadSchemasAndTables()
        }
    }

    // Import & execute .sql dump file
    fun importSqlDumpFile(uri: Uri) {
        if (_uiState.value.isReadOnly) {
            showBanner("Режим «Только чтение» — выполнение SQL-дампа заблокировано")
            return
        }
        val activeSession = session ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(importProgress = "Чтение SQL-дампа...") }
            val contentRes = withContext(Dispatchers.IO) { readUriTextWithName(uri) }
            if (contentRes.isFailure) {
                _uiState.update { it.copy(importProgress = null, statusBanner = "Ошибка чтения SQL-файла") }
                return@launch
            }
            val (_, text) = contentRes.getOrThrow()
            val statements = DataImporter.splitSqlStatements(text)
            if (statements.isEmpty()) {
                _uiState.update { it.copy(importProgress = null, statusBanner = "SQL-файл не содержит запросов") }
                return@launch
            }
            var ok = 0
            var failed = 0
            statements.forEachIndexed { idx, stmt ->
                if (idx % 3 == 0) {
                    _uiState.update { it.copy(importProgress = "Выполнение SQL: ${idx + 1} / ${statements.size}") }
                }
                val r = activeSession.executeQuery(stmt)
                if (r.isSuccess) ok++ else failed++
            }
            _uiState.update {
                it.copy(
                    importProgress = null,
                    erNodes = emptyList(),
                    erRelations = emptyList(),
                    statusBanner = "SQL-дамп выполнен: успешно $ok, ошибок $failed",
                    bannerUndoEntryId = null
                )
            }
            loadSchemasAndTables()
        }
    }

    private fun readUriTextWithName(uri: Uri): Result<Pair<String, String>> = runCatching {
        val resolver = getApplication<Application>().contentResolver
        var name = "file"
        resolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) name = c.getString(idx) ?: name
        }
        val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: error("Не удалось открыть файл")
        val text = DataImporter.decodeTextBytes(bytes)
        name to text
    }

    fun exportActiveTable(format: ExportFormat) {
        val tab = _uiState.value.activeTableTab ?: return
        val data = tab.data ?: return
        val dbType = _uiState.value.activeConnection?.type ?: DatabaseType.MYSQL
        val content = DataExporter.formatResult(data, tab.table.name, format, dbType)
        DataExporter.shareExport(getApplication(), tab.table.name, content, format)
            .onFailure { showBanner("Ошибка экспорта: ${it.localizedMessage}") }
    }

    fun exportActiveSqlResult(format: ExportFormat) {
        val tab = _uiState.value.activeSqlTab ?: return
        val data = tab.activeResult ?: return
        val dbType = _uiState.value.activeConnection?.type ?: DatabaseType.MYSQL
        val content = DataExporter.formatResult(data, tab.title, format, dbType)
        DataExporter.shareExport(getApplication(), tab.title, content, format)
            .onFailure { showBanner("Ошибка экспорта: ${it.localizedMessage}") }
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
            val idx = resultCols.indexOfFirst { it.equals(key, ignoreCase = true) }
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
        updateSqlTab(tabId) { it.copy(selectedResultIndex = index) }
    }

    fun beautifySql() {
        val tab = _uiState.value.activeSqlTab ?: return
        updateSqlTab(tab.id) { it.copy(sqlText = DataImporter.formatSqlBeautify(it.sqlText)) }
    }

    fun cancelSql() {
        val tabId = _uiState.value.activeSqlTab?.id ?: return
        session?.cancelCurrentQuery()
        sqlJobs.remove(tabId)?.cancel()
        updateSqlTab(tabId) {
            it.copy(
                isRunning = false,
                error = if (isRu()) "Запрос отменён пользователем" else "Query cancelled by user"
            )
        }
    }

    fun explainSql(sqlOverride: String? = null) {
        val activeSession = session ?: return
        val sqlTab = _uiState.value.activeSqlTab ?: return
        val raw = (sqlOverride ?: sqlTab.sqlText).trim()
        val firstStmt = DataImporter.splitSqlStatements(raw).firstOrNull() ?: return

        sqlJobs.remove(sqlTab.id)?.cancel()
        val job = viewModelScope.launch {
            updateSqlTab(sqlTab.id) { it.copy(isRunning = true, error = null) }
            try {
                val res = activeSession.explainQuery(firstStmt)
                if (res.isSuccess) {
                    val r = res.getOrThrow().copy(title = "EXPLAIN")
                    updateSqlTab(sqlTab.id) {
                        it.copy(results = listOf(r), selectedResultIndex = 0, error = null, isRunning = false)
                    }
                } else {
                    updateSqlTab(sqlTab.id) {
                        it.copy(error = res.exceptionOrNull()?.localizedMessage ?: "Ошибка EXPLAIN", isRunning = false)
                    }
                }
            } catch (_: CancellationException) {
                updateSqlTab(sqlTab.id) {
                    it.copy(isRunning = false, error = if (isRu()) "Запрос отменён" else "Query cancelled")
                }
            } finally {
                sqlJobs.remove(sqlTab.id)
            }
        }
        sqlJobs[sqlTab.id] = job
    }

    fun findStatementAtCursor(sql: String, cursorPos: Int): String? {
        if (sql.isBlank()) return null
        val safeCursor = cursorPos.coerceIn(0, sql.length)
        val isRedis = _uiState.value.activeConnection?.type == DatabaseType.REDIS
        if (isRedis) {
            var lineStart = 0
            sql.lines().forEach { line ->
                val lineEnd = lineStart + line.length
                if (safeCursor in lineStart..lineEnd) {
                    val trimmed = line.trim()
                    if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) return trimmed
                }
                lineStart = lineEnd + 1
            }
            return sql.lines().map { it.trim() }.firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
        }

        // Span-aware SQL statement splitter matching DataImporter.splitSqlStatements rules
        val spans = mutableListOf<Triple<Int, Int, String>>()
        var segStart = 0
        var hasCode = false
        var inSingle = false
        var inDouble = false
        var inBacktick = false
        var inLineComment = false
        var inBlockComment = false
        var dollarTag: String? = null

        var i = 0
        val len = sql.length
        while (i < len) {
            val ch = sql[i]
            val next = if (i + 1 < len) sql[i + 1] else '\u0000'
            if (inLineComment) {
                if (ch == '\n') inLineComment = false
                i++; continue
            }
            if (inBlockComment) {
                if (ch == '*' && next == '/') { inBlockComment = false; i += 2; continue }
                i++; continue
            }
            if (dollarTag != null) {
                if (sql.startsWith(dollarTag, i)) { i += dollarTag.length; dollarTag = null; continue }
                i++; continue
            }
            if (inSingle) {
                if (ch == '\\' && next != '\u0000') { i += 2; continue }
                if (ch == '\'') {
                    if (next == '\'') { i += 2; continue }
                    inSingle = false
                }
                i++; continue
            }
            if (inDouble) {
                if (ch == '"') {
                    if (next == '"') { i += 2; continue }
                    inDouble = false
                }
                i++; continue
            }
            if (inBacktick) {
                if (ch == '`') {
                    if (next == '`') { i += 2; continue }
                    inBacktick = false
                }
                i++; continue
            }
            if (ch == '-' && next == '-') { inLineComment = true; i += 2; continue }
            if (ch == '#') { inLineComment = true; i++; continue }
            if (ch == '/' && next == '*') { inBlockComment = true; i += 2; continue }
            if (ch == '$') {
                val tag = matchDollarTag(sql, i)
                if (tag != null) { dollarTag = tag; hasCode = true; i += tag.length; continue }
            }
            if (ch == ';') {
                val stmt = sql.substring(segStart, i).trim()
                if (hasCode && stmt.isNotEmpty()) {
                    spans.add(Triple(segStart, i + 1, stmt))
                }
                segStart = i + 1
                hasCode = false
                i++; continue
            }
            when (ch) {
                '\'' -> { inSingle = true; hasCode = true }
                '"' -> { inDouble = true; hasCode = true }
                '`' -> { inBacktick = true; hasCode = true }
                else -> if (!ch.isWhitespace()) hasCode = true
            }
            i++
        }
        val tail = sql.substring(segStart).trim()
        if (hasCode && tail.isNotEmpty()) {
            spans.add(Triple(segStart, len, tail))
        }
        if (spans.isEmpty()) return DataImporter.splitSqlStatements(sql).firstOrNull()
        return spans.firstOrNull { (start, end, _) -> safeCursor in start..end }?.third
            ?: spans.lastOrNull { (start, _, _) -> start <= safeCursor }?.third
            ?: spans.first().third
    }

    private fun matchDollarTag(sql: String, start: Int): String? {
        if (start >= sql.length || sql[start] != '$') return null
        if (start + 1 < sql.length && sql[start + 1] == '$') return "$$"
        var j = start + 1
        if (j < sql.length && (sql[j].isLetter() || sql[j] == '_')) {
            j++
            while (j < sql.length && (sql[j].isLetterOrDigit() || sql[j] == '_')) j++
            if (j < sql.length && sql[j] == '$') return sql.substring(start, j + 1)
        }
        return null
    }

    fun executeSqlAtCursor(sql: String, cursorPos: Int) {
        val stmt = findStatementAtCursor(sql, cursorPos) ?: return
        executeSql(stmt)
    }

    fun executeSql(sqlOverride: String? = null) {
        val activeSession = session ?: return
        val activeConn = _uiState.value.activeConnection ?: return
        val connId = activeConn.id
        val isRedis = activeConn.type == DatabaseType.REDIS
        val sqlTab = _uiState.value.activeSqlTab ?: return
        val rawQuery = (sqlOverride ?: sqlTab.sqlText).trim()
        if (rawQuery.isEmpty()) return

        val statements = if (isRedis) {
            rawQuery.lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        } else {
            DataImporter.splitSqlStatements(rawQuery)
        }
        if (statements.isEmpty()) return

        if (_uiState.value.isReadOnly) {
            val blocked = if (isRedis) {
                statements.any { DataImporter.isWriteRedisCommand(it) }
            } else {
                DataImporter.isWriteSql(rawQuery)
            }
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
                return
            }
        }

        sqlJobs.remove(sqlTab.id)?.cancel()
        val job = viewModelScope.launch {
            updateSqlTab(sqlTab.id) { it.copy(isRunning = true, error = null) }
            val collectedResults = mutableListOf<QueryResult>()
            var schemaChanged = false
            var failedError: String? = null

            try {
                for ((idx, stmt) in statements.withIndex()) {
                    val res = activeSession.executeQuery(stmt)
                    if (res.isSuccess) {
                        val r = res.getOrThrow().copy(title = if (statements.size > 1) "Result ${idx + 1}" else "Result")
                        collectedResults.add(r)
                        val up = DataImporter.stripCommentsAndLiterals(stmt).trim().uppercase(Locale.ROOT)
                        if (up.startsWith("CREATE") || up.startsWith("DROP") || up.startsWith("ALTER")) {
                            schemaChanged = true
                        }
                    } else {
                        failedError = if (isRu()) {
                            "Запрос #${idx + 1}: ${res.exceptionOrNull()?.localizedMessage ?: "Ошибка SQL"}"
                        } else {
                            "Statement #${idx + 1}: ${res.exceptionOrNull()?.localizedMessage ?: "SQL Error"}"
                        }
                        break
                    }
                }
            } catch (_: CancellationException) {
                updateSqlTab(sqlTab.id) {
                    it.copy(isRunning = false, error = if (isRu()) "Запрос отменён" else "Query cancelled")
                }
                return@launch
            } finally {
                sqlJobs.remove(sqlTab.id)
            }

            val totalMs = collectedResults.sumOf { it.executionTimeMs }
            val updatedHistory = storage.addHistoryItem(
                QueryHistoryItem(
                    connectionId = connId,
                    sql = rawQuery,
                    executionTimeMs = totalMs,
                    success = failedError == null,
                    summary = failedError?.take(80) ?: (collectedResults.lastOrNull()?.message ?: "OK (${collectedResults.size})")
                ),
                limit = _uiState.value.settings.historyLimit
            )

            updateSqlTab(sqlTab.id) {
                it.copy(
                    results = if (collectedResults.isNotEmpty()) collectedResults else it.results,
                    selectedResultIndex = 0,
                    error = failedError,
                    isRunning = false
                )
            }
            _uiState.update { state ->
                state.copy(
                    queryHistory = updatedHistory,
                    erNodes = if (schemaChanged) emptyList() else state.erNodes,
                    erRelations = if (schemaChanged) emptyList() else state.erRelations
                )
            }
            if (schemaChanged) loadSchemasAndTables()
        }
        sqlJobs[sqlTab.id] = job
    }

    fun saveScript(title: String, sql: String) {
        val script = SavedScript(title = title.ifBlank { "Скрипт" }, sql = sql)
        val updated = listOf(script) + _uiState.value.savedScripts
        storage.saveScripts(updated)
        _uiState.update {
            it.copy(
                savedScripts = updated,
                statusBanner = if (isRu()) "Скрипт «${script.title}» сохранён" else "Script '${script.title}' saved",
                bannerUndoEntryId = null
            )
        }
    }

    fun deleteScript(id: String) {
        val updated = _uiState.value.savedScripts.filterNot { it.id == id }
        storage.saveScripts(updated)
        _uiState.update {
            it.copy(
                savedScripts = updated,
                statusBanner = if (isRu()) "Скрипт удалён" else "Script deleted",
                bannerUndoEntryId = null
            )
        }
    }

    fun createTableFromGui(createSql: String, onDone: (Result<Unit>) -> Unit) {
        if (_uiState.value.isReadOnly) {
            onDone(Result.failure(IllegalStateException("Режим «Только чтение» — создание таблиц заблокировано")))
            return
        }
        val activeSession = session ?: return
        viewModelScope.launch {
            val res = activeSession.executeQuery(createSql)
            if (res.isSuccess) {
                _uiState.update { it.copy(erNodes = emptyList(), erRelations = emptyList()) }
                showBanner(if (isRu()) "Таблица создана" else "Table created")
                loadSchemasAndTables()
                onDone(Result.success(Unit))
            } else {
                onDone(Result.failure(res.exceptionOrNull() ?: Exception("Ошибка создания таблицы")))
            }
        }
    }

    fun loadErDiagram() {
        val activeSession = session ?: return
        val tables = _uiState.value.tables.take(30)
        viewModelScope.launch {
            _uiState.update { it.copy(isLoadingEr = true) }
            val nodes = mutableListOf<ErTableNode>()
            val relations = mutableListOf<ErRelation>()
            val allCols = mutableSetOf<String>()

            tables.forEach { t ->
                val cols = activeSession.getTableColumns(t.schema, t.name).getOrElse { emptyList() }
                nodes.add(ErTableNode(tableName = t.name, columns = cols))
                cols.forEach { col ->
                    allCols.add(col.name)
                    val fk = col.foreignKeyRef
                    if (!fk.isNullOrBlank()) {
                        val refTable = fk.substringBefore("(").trim()
                        val refCol = fk.substringAfter("(", "").substringBefore(")").trim()
                        if (refTable.isNotBlank()) {
                            relations.add(ErRelation(t.name, col.name, refTable, refCol))
                        }
                    }
                }
            }
            _uiState.update {
                it.copy(
                    erNodes = nodes,
                    erRelations = relations,
                    isLoadingEr = false,
                    allKnownColumns = (it.allKnownColumns + allCols).distinct()
                )
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        sqlJobs.values.forEach { it.cancel() }
        sqlJobs.clear()
        session?.disconnect()
    }
}
