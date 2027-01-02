package com.droidbeaver.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbeaver.app.BuildConfig
import com.droidbeaver.app.data.AppUpdater
import com.droidbeaver.app.model.AccentPreset
import com.droidbeaver.app.model.AppLanguage
import com.droidbeaver.app.model.DeleteConfirmMode
import com.droidbeaver.app.model.KnownHostEntry
import com.droidbeaver.app.model.LiquidGlassStyle
import com.droidbeaver.app.model.LiquidMotionPreset
import com.droidbeaver.app.model.RowDensity
import com.droidbeaver.app.model.ThemeMode
import com.droidbeaver.app.ui.AppUiState
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.components.HyperButton
import com.droidbeaver.app.ui.components.HyperButtonStyle
import com.droidbeaver.app.ui.components.HyperChip
import com.droidbeaver.app.ui.components.HyperIconButton
import com.droidbeaver.app.ui.components.HyperMorphDialog
import com.droidbeaver.app.ui.components.HyperMorphSheet
import com.droidbeaver.app.ui.components.LiquidFlowConfirmButton
import com.droidbeaver.app.ui.components.LiquidGlassChip
import com.droidbeaver.app.ui.components.hyperAnchor
import com.droidbeaver.app.ui.components.hyperTactile
import com.droidbeaver.app.ui.components.rememberHyperAnchor
import com.droidbeaver.app.ui.theme.IdeColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    state: AppUiState,
    viewModel: MainViewModel,
    onClose: () -> Unit
) {
    val s = state.settings
    val str = L10n
    val isRu = s.language == AppLanguage.RU
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val installedVersion = remember(context) { AppUpdater.getInstalledVersionName(context) }

    var showExportBackupDialog by remember { mutableStateOf(false) }
    var pendingImportBackupUri by remember { mutableStateOf<Uri?>(null) }
    var showPinDialog by remember { mutableStateOf(false) }
    var showDisableLockDialog by remember { mutableStateOf(false) }
    var showKnownHostsDialog by remember { mutableStateOf(false) }
    var hostToDelete by remember { mutableStateOf<KnownHostEntry?>(null) }
    var isLockBusy by remember { mutableStateOf(false) }

    val biometricsAvailable = remember(context) {
        val mgr = BiometricManager.from(context)
        mgr.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS ||
            mgr.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            ) == BiometricManager.BIOMETRIC_SUCCESS
    }
    val secureDialogs = s.screenProtection || state.isAppLocked

    val pinAnchor = rememberHyperAnchor()
    val knownHostsAnchor = rememberHyperAnchor()
    val exportBackupAnchor = rememberHyperAnchor()

    val backupContract = remember { ActivityResultContracts.OpenDocument() }
    val backupPicker = rememberLauncherForActivityResult(
        contract = backupContract
    ) { uri ->
        if (uri != null) pendingImportBackupUri = uri
    }

    // Back gesture is handled by MainActivity's PredictiveBackHandler with live previous-screen preview

    Scaffold(
        containerColor = IdeColors.Background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = IdeColors.Surface,
                    titleContentColor = IdeColors.OnSurface
                ),
                navigationIcon = {
                    Box(modifier = Modifier.padding(start = 6.dp)) {
                        HyperIconButton(
                            icon = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = str.back,
                            onClick = onClose,
                            size = 36.dp
                        )
                    }
                },
                title = {
                    Text(
                        text = if (isRu) "Настройки DroidBeaver" else "DroidBeaver Settings",
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp
                    )
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Appearance & UI
            SettingsCard(if (isRu) "Внешний вид и интерфейс" else "Appearance & UI") {
                SettingLabel(if (isRu) "Тема оформления" else "Theme")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    ThemeMode.entries.forEach { mode ->
                        HyperChip(
                            selected = s.themeMode == mode,
                            onClick = { viewModel.updateSettings { it.copy(themeMode = mode) } },
                            label = if (isRu) mode.labelRu else mode.labelEn
                        )
                    }
                }

                SettingLabel(if (isRu) "Акцентный цвет" else "Accent Color")
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    AccentPreset.entries.forEach { preset ->
                        val selected = s.accentPreset == preset
                        val swatchDesc = if (isRu) preset.labelRu else preset.labelEn
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .hyperTactile(pressedScale = 0.88f, maxTiltDeg = 10f, glowColor = Color(preset.hex))
                                .semantics { contentDescription = swatchDesc }
                                .clip(CircleShape)
                                .background(Color(preset.hex))
                                .border(
                                    width = if (selected) 3.dp else 1.dp,
                                    color = if (selected) IdeColors.OnSurface else IdeColors.Border,
                                    shape = CircleShape
                                )
                                .clickable { viewModel.updateSettings { it.copy(accentPreset = preset) } }
                        )
                    }
                }

                SettingLabel(if (isRu) "Язык интерфейса" else "Language")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AppLanguage.entries.forEach { lang ->
                        HyperChip(
                            selected = s.language == lang,
                            onClick = { viewModel.updateSettings { it.copy(language = lang) } },
                            label = lang.label,
                            fontSizeSp = 12f
                        )
                    }
                }

                SettingLabel(if (isRu) "Шрифт таблицы: ${s.tableFontSizeSp} sp" else "Table font size: ${s.tableFontSizeSp} sp")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(10, 11, 12, 14, 16).forEach { sp ->
                        HyperChip(
                            selected = s.tableFontSizeSp == sp,
                            onClick = { viewModel.updateSettings { it.copy(tableFontSizeSp = sp) } },
                            label = "${sp}sp"
                        )
                    }
                }

                SettingLabel(if (isRu) "Шрифт SQL-редактора: ${s.sqlFontSizeSp} sp" else "SQL Editor font: ${s.sqlFontSizeSp} sp")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(11, 12, 13, 15, 17).forEach { sp ->
                        HyperChip(
                            selected = s.sqlFontSizeSp == sp,
                            onClick = { viewModel.updateSettings { it.copy(sqlFontSizeSp = sp) } },
                            label = "${sp}sp"
                        )
                    }
                }

                SettingLabel(if (isRu) "Плотность строк таблицы" else "Row Density")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RowDensity.entries.forEach { d ->
                        HyperChip(
                            selected = s.rowDensity == d,
                            onClick = { viewModel.updateSettings { it.copy(rowDensity = d) } },
                            label = if (isRu) d.labelRu else d.labelEn
                        )
                    }
                }

                SwitchRow(
                    title = if (isRu) "Максимальная герцовка (120 / 144 Гц)" else "High Refresh Rate (120 / 144 Hz)",
                    subtitle = if (isRu) "Отключите для экономии заряда батареи" else "Disable to save battery",
                    checked = s.highRefreshRate,
                    onCheckedChange = { v -> viewModel.updateSettings { it.copy(highRefreshRate = v) } }
                )

                HorizontalDivider(color = IdeColors.Border.copy(alpha = 0.6f))
                SettingLabel(if (isRu) "Стиль жидких меню" else "Liquid Menu Style")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LiquidGlassStyle.entries.forEach { glassStyle ->
                        HyperChip(
                            selected = s.liquidGlassStyle == glassStyle,
                            onClick = { viewModel.updateSettings { it.copy(liquidGlassStyle = glassStyle) } },
                            label = if (isRu) glassStyle.labelRu else glassStyle.labelEn
                        )
                    }
                }
                Text(
                    text = if (isRu) {
                        "«Жидкое стекло» использует реальное преломление фона на Android 13+ и глянцевое стекло на более старых версиях"
                    } else {
                        "Liquid Glass uses real background refraction on Android 13+ and glossy glass on older versions"
                    },
                    color = IdeColors.OnSurfaceMuted,
                    fontSize = 11.sp
                )

                SettingLabel(if (isRu) "Пружина меню" else "Liquid Menu Spring")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    LiquidMotionPreset.entries.forEach { preset ->
                        HyperChip(
                            selected = s.liquidMotionPreset == preset,
                            onClick = { viewModel.updateSettings { it.copy(liquidMotionPreset = preset) } },
                            label = if (isRu) preset.labelRu else preset.labelEn
                        )
                    }
                }
            }

            // 2. Data & Table
            SettingsCard(if (isRu) "Данные и таблица" else "Data & Table") {
                SettingLabel(if (isRu) "Размер страницы по умолчанию" else "Default Page Size")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(50, 100, 250, 500, 1000).forEach { sz ->
                        HyperChip(
                            selected = s.defaultPageSize == sz,
                            onClick = { viewModel.updateSettings { it.copy(defaultPageSize = sz) } },
                            label = "$sz"
                        )
                    }
                }

                SettingLabel(if (isRu) "Отображение NULL" else "NULL Display")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("NULL" to "NULL", "∅" to "∅", "" to (if (isRu) "(пусто)" else "(empty)")).forEach { (valStr, label) ->
                        HyperChip(
                            selected = s.nullDisplayText == valStr,
                            onClick = { viewModel.updateSettings { it.copy(nullDisplayText = valStr) } },
                            label = label
                        )
                    }
                }

                SettingLabel(if (isRu) "Подтверждение удаления" else "Delete Confirmation")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DeleteConfirmMode.entries.forEach { mode ->
                        HyperChip(
                            selected = s.deleteConfirmMode == mode,
                            onClick = { viewModel.updateSettings { it.copy(deleteConfirmMode = mode) } },
                            label = if (isRu) mode.labelRu else mode.labelEn
                        )
                    }
                }
            }

            // 3. SQL & Network
            SettingsCard(if (isRu) "SQL и сеть" else "SQL & Network") {
                SettingLabel(if (isRu) "Таймаут подключения: ${s.connectTimeoutSec} сек" else "Connect Timeout: ${s.connectTimeoutSec}s")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(5, 10, 20, 30).forEach { sec ->
                        HyperChip(
                            selected = s.connectTimeoutSec == sec,
                            onClick = { viewModel.updateSettings { it.copy(connectTimeoutSec = sec) } },
                            label = if (isRu) "${sec}с" else "${sec}s"
                        )
                    }
                }

                SettingLabel(if (isRu) "Таймаут SQL-запроса: ${s.queryTimeoutSec} сек" else "Query Timeout: ${s.queryTimeoutSec}s")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(15, 45, 90, 180).forEach { sec ->
                        HyperChip(
                            selected = s.queryTimeoutSec == sec,
                            onClick = { viewModel.updateSettings { it.copy(queryTimeoutSec = sec) } },
                            label = if (isRu) "${sec}с" else "${sec}s"
                        )
                    }
                }

                SettingLabel(if (isRu) "Макс. строк в результате SQL" else "SQL Max Rows")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(500, 1000, 5000).forEach { maxR ->
                        HyperChip(
                            selected = s.sqlMaxRows == maxR,
                            onClick = { viewModel.updateSettings { it.copy(sqlMaxRows = maxR) } },
                            label = "$maxR"
                        )
                    }
                }

                SwitchRow(
                    title = if (isRu) "Автодополнение в SQL-редакторе" else "SQL Autocomplete",
                    subtitle = if (isRu) "Подсказки таблиц, колонок и ключевых слов" else "Suggest tables, columns, and keywords",
                    checked = s.sqlAutocomplete,
                    onCheckedChange = { v -> viewModel.updateSettings { it.copy(sqlAutocomplete = v) } }
                )

                SettingLabel(if (isRu) "Лимит истории запросов: ${s.historyLimit}" else "History Limit: ${s.historyLimit}")
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    listOf(50, 100, 500).forEach { lim ->
                        HyperChip(
                            selected = s.historyLimit == lim,
                            onClick = { viewModel.updateSettings { it.copy(historyLimit = lim) } },
                            label = "$lim"
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    LiquidFlowConfirmButton(
                        title = str.clearHistoryTitle,
                        description = str.clearHistoryDesc,
                        confirmLabel = str.clear,
                        cancelLabel = str.cancel,
                        onConfirm = { viewModel.clearQueryHistory() },
                        destructive = true,
                        active = true,
                        preferAlignEnd = true,
                        triggerInnerContent = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(Icons.Default.DeleteSweep, contentDescription = null, tint = IdeColors.Error, modifier = Modifier.size(14.dp))
                                Text(str.clear, color = IdeColors.Error, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        },
                        trigger = { isOpen ->
                            LiquidGlassChip(
                                label = str.clear,
                                leadingIcon = Icons.Default.DeleteSweep,
                                active = true,
                                activeColor = IdeColors.Error,
                                fontSizeSp = 11f
                            )
                        }
                    )
                }
            }

            // 4. Security & Encrypted Backup
            SettingsCard(if (isRu) "Безопасность и резервное копирование" else "Security & Backup") {
                SwitchRow(
                    title = if (isRu) "Блокировка при входе (Биометрия / PIN)" else "App Lock (Biometrics / PIN)",
                    subtitle = if (s.hasPin) (if (isRu) "PIN задан (PBKDF2)" else "PIN set (PBKDF2)") else (if (isRu) "Только биометрия" else "Biometrics only"),
                    checked = s.lockEnabled,
                    enabled = !isLockBusy,
                    onCheckedChange = { v ->
                        if (isLockBusy) return@SwitchRow
                        if (v) {
                            isLockBusy = true
                            scope.launch {
                                try {
                                    viewModel.toggleAppLock(
                                        enabled = true,
                                        biometricsAvailable = biometricsAvailable
                                    ).onFailure { err ->
                                        viewModel.showBanner(err.localizedMessage ?: "Cannot enable app lock")
                                    }
                                } finally {
                                    isLockBusy = false
                                }
                            }
                        } else if (s.hasPin) {
                            showDisableLockDialog = true
                        } else {
                            isLockBusy = true
                            scope.launch {
                                try {
                                    viewModel.toggleAppLock(enabled = false)
                                } finally {
                                    isLockBusy = false
                                }
                            }
                        }
                    }
                )
                HyperButton(
                    onClick = { showPinDialog = true },
                    style = HyperButtonStyle.OUTLINED,
                    active = s.hasPin,
                    modifier = Modifier
                        .fillMaxWidth()
                        .hyperAnchor(pinAnchor)
                ) {
                    Text(
                        if (s.hasPin) {
                            if (isRu) "Изменить или удалить PIN-код" else "Change or Remove PIN"
                        } else {
                            if (isRu) "Задать резервный PIN-код (6–8 цифр)" else "Set Backup PIN (6–8 digits)"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium
                    )
                }

                SwitchRow(
                    title = str.screenProtectionTitle,
                    subtitle = str.screenProtectionSubtitle,
                    checked = s.screenProtection,
                    onCheckedChange = { v -> viewModel.updateScreenProtection(v) }
                )

                SettingLabel(if (isRu) "Автоблокировка при сворачивании" else "Auto-lock on background")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        0 to (if (isRu) "Сразу" else "Immediately"),
                        60 to (if (isRu) "1 мин" else "1 min"),
                        300 to (if (isRu) "5 мин" else "5 min"),
                        -1 to (if (isRu) "Выкл" else "Off")
                    ).forEach { (sec, label) ->
                        HyperChip(
                            selected = s.autoLockSeconds == sec,
                            onClick = { viewModel.updateSettings { it.copy(autoLockSeconds = sec) } },
                            label = label
                        )
                    }
                }

                HorizontalDivider(color = IdeColors.Border)
                HyperButton(
                    onClick = { showKnownHostsDialog = true },
                    style = HyperButtonStyle.OUTLINED,
                    active = state.knownHosts.isNotEmpty(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .hyperAnchor(knownHostsAnchor)
                ) {
                    Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("${str.knownSshHostsTitle} (${state.knownHosts.size})", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }

                HorizontalDivider(color = IdeColors.Border)
                Text(
                    if (isRu) "Зашифрованный бэкап подключений и скриптов (AES-256)" else "Encrypted Backup (AES-256)",
                    color = IdeColors.OnSurfaceMuted,
                    fontSize = 11.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HyperButton(
                        onClick = { showExportBackupDialog = true },
                        style = HyperButtonStyle.OUTLINED,
                        modifier = Modifier
                            .weight(1f)
                            .hyperAnchor(exportBackupAnchor)
                    ) {
                        Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isRu) "Экспорт" else "Export", fontSize = 12.sp)
                    }
                    HyperButton(
                        onClick = { backupPicker.launch(arrayOf("*/*")) },
                        style = HyperButtonStyle.OUTLINED,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.FileUpload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isRu) "Импорт" else "Import", fontSize = 12.sp)
                    }
                }
            }

            // 5. About & Auto-Updates
            SettingsCard(
                if (BuildConfig.SELF_UPDATE_ENABLED) {
                    if (isRu) "Обновления и о приложении" else "Updates & About"
                } else {
                    if (isRu) "О приложении" else "About"
                }
            ) {
                if (BuildConfig.SELF_UPDATE_ENABLED) {
                    SwitchRow(
                        title = if (isRu) "Автопроверка обновлений с GitHub" else "Auto-check GitHub Releases",
                        subtitle = if (isRu) "Предлагает обновить APK одной кнопкой" else "Prompts for 1-tap APK update",
                        checked = s.autoCheckUpdates,
                        onCheckedChange = { v -> viewModel.updateSettings { it.copy(autoCheckUpdates = v) } }
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        HyperButton(
                            onClick = { viewModel.checkForUpdates(manual = true) },
                            enabled = !state.isCheckingUpdate,
                            style = HyperButtonStyle.FILLED,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (state.isCheckingUpdate) (if (isRu) "Проверка..." else "Checking...")
                                else (if (isRu) "Проверить обновления" else "Check Updates"),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        HyperButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${AppUpdater.REPO_OWNER}/${AppUpdater.REPO_NAME}"))
                                    )
                                }
                            },
                            style = HyperButtonStyle.OUTLINED
                        ) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("GitHub", fontSize = 12.sp)
                        }
                    }
                    state.updateCheckMessage?.let { msg ->
                        val color = when {
                            state.isCheckingUpdate -> IdeColors.OnSurfaceMuted
                            state.updateCheckIsError -> IdeColors.Error
                            state.availableUpdate != null -> IdeColors.Primary
                            else -> IdeColors.Success
                        }
                        Surface(
                            color = color.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = msg,
                                color = color,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
                Text(
                    "DroidBeaver Pro v$installedVersion • Kotlin + Jetpack Compose",
                    color = IdeColors.OnSurfaceMuted,
                    fontSize = 11.sp
                )
            }
        }

        state.statusBanner?.let { banner ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentAlignment = Alignment.BottomCenter
            ) {
                Snackbar(
                    modifier = Modifier.padding(12.dp),
                    containerColor = IdeColors.SurfaceVariant,
                    contentColor = IdeColors.OnSurface,
                    action = {
                        HyperButton(
                            onClick = { viewModel.clearBanner() },
                            style = HyperButtonStyle.TONAL,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(str.ok, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                ) {
                    Text(banner, fontSize = 12.sp)
                }
            }
        }
    }

    // Known SSH Hosts Half-Screen Expandable Morph Sheet
    HyperMorphSheet(
        visible = showKnownHostsDialog,
        onDismissRequest = { showKnownHostsDialog = false },
        title = "${str.knownSshHostsTitle} (${state.knownHosts.size})",
        anchor = knownHostsAnchor,
        heightFraction = 0.56f,
        expandable = true,
        screenProtection = secureDialogs
    ) {
        if (state.knownHosts.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(str.noKnownSshHosts, color = IdeColors.OnSurfaceMuted, fontSize = 13.sp)
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                state.knownHosts.forEach { entry ->
                    Surface(
                        color = IdeColors.Background,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, IdeColors.Border, RoundedCornerShape(12.dp))
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${entry.host}:${entry.port}",
                                    color = IdeColors.OnSurface,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp
                                )
                                Text(
                                    text = entry.keyType,
                                    color = IdeColors.OnSurfaceMuted,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp
                                )
                                Text(
                                    text = entry.fingerprint,
                                    color = IdeColors.Primary,
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp
                                )
                            }
                            HyperIconButton(
                                icon = Icons.Default.Delete,
                                contentDescription = str.removeKnownHost,
                                onClick = { hostToDelete = entry },
                                inactiveTint = IdeColors.Error,
                                activeColor = IdeColors.Error,
                                size = 32.dp,
                                iconSize = 17.dp
                            )
                        }
                    }
                }
            }
        }
    }

    // Confirm deletion of a Known SSH Host
    hostToDelete?.let { entry ->
        HyperMorphDialog(
            visible = true,
            onDismissRequest = { hostToDelete = null },
            screenProtection = secureDialogs
        ) {
            Text(
                str.removeKnownHost,
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = IdeColors.OnSurface
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (isRu) {
                    "Удалить доверенный SSH-ключ для ${entry.host}:${entry.port}? При следующем подключении потребуется повторное подтверждение."
                } else {
                    "Remove trusted SSH host key for ${entry.host}:${entry.port}? You will be prompted to verify it again on next connect."
                },
                fontSize = 12.sp,
                color = IdeColors.OnSurfaceMuted
            )
            Spacer(Modifier.height(8.dp))
            Text(
                entry.fingerprint,
                color = IdeColors.Primary,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                HyperButton(onClick = { hostToDelete = null }, style = HyperButtonStyle.TONAL) {
                    Text(str.cancel, fontSize = 12.sp)
                }
                HyperButton(
                    onClick = {
                        viewModel.removeKnownHost(entry.host, entry.port)
                        hostToDelete = null
                    },
                    style = HyperButtonStyle.FILLED,
                    accentColor = IdeColors.Error
                ) {
                    Text(str.delete, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }

    // PIN Dialog morphing from Configure PIN button (never pre-fills old PIN)
    run {
        var currentPinDraft by remember { mutableStateOf("") }
        var newPinDraft by remember { mutableStateOf("") }
        var pinError by remember { mutableStateOf<String?>(null) }
        var isPinBusy by remember { mutableStateOf(false) }
        LaunchedEffect(showPinDialog) {
            if (showPinDialog) {
                currentPinDraft = ""
                newPinDraft = ""
                pinError = null
                isPinBusy = false
            }
        }
        HyperMorphDialog(
            visible = showPinDialog,
            anchor = pinAnchor,
            onDismissRequest = { if (!isPinBusy) showPinDialog = false },
            screenProtection = secureDialogs
        ) {
            Text(
                if (isRu) "PIN-код приложения" else "App PIN Code",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = IdeColors.OnSurface
            )
            Spacer(Modifier.height(10.dp))
            if (s.hasPin) {
                OutlinedTextField(
                    value = currentPinDraft,
                    enabled = !isPinBusy,
                    onValueChange = {
                        currentPinDraft = it.filter { c -> c.isDigit() }.take(8)
                        pinError = null
                    },
                    label = { Text(if (isRu) "Текущий PIN-код" else "Current PIN") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
            }
            OutlinedTextField(
                value = newPinDraft,
                enabled = !isPinBusy,
                onValueChange = {
                    newPinDraft = it.filter { c -> c.isDigit() }.take(8)
                    pinError = null
                },
                label = { Text(if (isRu) "Новый PIN-код (6–8 цифр)" else "New PIN (6–8 digits)") },
                supportingText = {
                    Text(
                        if (isRu) "Минимум 6 цифр (хранится как PBKDF2-хэш)"
                        else "Minimum 6 digits (stored as PBKDF2 hash)",
                        fontSize = 11.sp
                    )
                },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth()
            )
            pinError?.let { err ->
                Spacer(Modifier.height(6.dp))
                Text(err, color = IdeColors.Error, fontSize = 12.sp)
            }
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (s.hasPin) {
                    HyperButton(
                        enabled = !isPinBusy && currentPinDraft.length >= 4,
                        onClick = {
                            if (isPinBusy) return@HyperButton
                            if (s.lockEnabled && !biometricsAvailable) {
                                pinError = if (isRu) {
                                    "Нельзя удалить PIN без настроенной биометрии при активной блокировке"
                                } else {
                                    "Cannot remove PIN while app lock is enabled without biometrics"
                                }
                                return@HyperButton
                            }
                            isPinBusy = true
                            val curChars = currentPinDraft.toCharArray()
                            scope.launch {
                                val res = try {
                                    viewModel.updatePinSecure(
                                        currentPin = curChars,
                                        newPin = CharArray(0)
                                    )
                                } finally {
                                    curChars.fill('\u0000')
                                    isPinBusy = false
                                }
                                res.onSuccess {
                                    showPinDialog = false
                                }.onFailure { err ->
                                    pinError = err.localizedMessage
                                }
                            }
                        },
                        style = HyperButtonStyle.OUTLINED
                    ) { Text(if (isRu) "Удалить PIN" else "Remove PIN", fontSize = 12.sp, color = IdeColors.Error) }
                }
                HyperButton(
                    enabled = !isPinBusy,
                    onClick = { showPinDialog = false },
                    style = HyperButtonStyle.TONAL
                ) {
                    Text(str.cancel, fontSize = 12.sp)
                }
                HyperButton(
                    enabled = !isPinBusy && newPinDraft.length in 6..8 && (!s.hasPin || currentPinDraft.length >= 4),
                    onClick = {
                        if (isPinBusy) return@HyperButton
                        isPinBusy = true
                        val curChars = if (s.hasPin) currentPinDraft.toCharArray() else null
                        val newChars = newPinDraft.toCharArray()
                        scope.launch {
                            val res = try {
                                viewModel.updatePinSecure(
                                    currentPin = curChars,
                                    newPin = newChars,
                                    enableLock = true
                                )
                            } finally {
                                curChars?.fill('\u0000')
                                newChars.fill('\u0000')
                                isPinBusy = false
                            }
                            res.onSuccess {
                                showPinDialog = false
                            }.onFailure { err ->
                                pinError = err.localizedMessage
                            }
                        }
                    },
                    style = HyperButtonStyle.FILLED
                ) { Text(str.save, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }

    // Confirm Current PIN Dialog before disabling App Lock
    run {
        var currentPinDraft by remember { mutableStateOf("") }
        var disableError by remember { mutableStateOf<String?>(null) }
        var isDisableBusy by remember { mutableStateOf(false) }
        LaunchedEffect(showDisableLockDialog) {
            if (showDisableLockDialog) {
                currentPinDraft = ""
                disableError = null
                isDisableBusy = false
            }
        }
        HyperMorphDialog(
            visible = showDisableLockDialog,
            onDismissRequest = { if (!isDisableBusy) showDisableLockDialog = false },
            screenProtection = secureDialogs
        ) {
            Text(
                if (isRu) "Отключить блокировку приложения" else "Disable App Lock",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = IdeColors.OnSurface
            )
            Spacer(Modifier.height(8.dp))
            Text(
                if (isRu) "Введите текущий PIN-код для подтверждения отключения защиты."
                else "Enter your current PIN to confirm disabling App Lock.",
                fontSize = 12.sp,
                color = IdeColors.OnSurfaceMuted
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = currentPinDraft,
                enabled = !isDisableBusy,
                onValueChange = {
                    currentPinDraft = it.filter { c -> c.isDigit() }.take(8)
                    disableError = null
                },
                label = { Text(if (isRu) "Текущий PIN-код" else "Current PIN") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth()
            )
            disableError?.let { err ->
                Spacer(Modifier.height(6.dp))
                Text(err, color = IdeColors.Error, fontSize = 12.sp)
            }
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                HyperButton(
                    enabled = !isDisableBusy,
                    onClick = { showDisableLockDialog = false },
                    style = HyperButtonStyle.TONAL
                ) {
                    Text(str.cancel, fontSize = 12.sp)
                }
                HyperButton(
                    enabled = !isDisableBusy && currentPinDraft.length >= 4,
                    onClick = {
                        if (isDisableBusy) return@HyperButton
                        isDisableBusy = true
                        val curChars = currentPinDraft.toCharArray()
                        scope.launch {
                            val res = try {
                                viewModel.toggleAppLock(enabled = false, currentPin = curChars)
                            } finally {
                                curChars.fill('\u0000')
                                isDisableBusy = false
                            }
                            res.onSuccess {
                                showDisableLockDialog = false
                            }.onFailure { err ->
                                disableError = err.localizedMessage
                            }
                        }
                    },
                    style = HyperButtonStyle.FILLED
                ) { Text(if (isRu) "Отключить" else "Disable", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }

    // Export Backup Dialog morphing from Export button
    run {
        var masterPass by remember { mutableStateOf("") }
        var confirmPass by remember { mutableStateOf("") }
        var showMasterPass by remember { mutableStateOf(false) }
        var showConfirmPass by remember { mutableStateOf(false) }
        LaunchedEffect(showExportBackupDialog) {
            if (showExportBackupDialog) {
                masterPass = ""
                confirmPass = ""
                showMasterPass = false
                showConfirmPass = false
            }
        }
        val passwordsMismatch = confirmPass.isNotEmpty() && masterPass != confirmPass
        HyperMorphDialog(
            visible = showExportBackupDialog,
            anchor = exportBackupAnchor,
            onDismissRequest = { showExportBackupDialog = false },
            screenProtection = secureDialogs
        ) {
            Text(if (isRu) "Мастер-пароль для бэкапа" else "Backup Master Password", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = IdeColors.OnSurface)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = masterPass,
                onValueChange = { masterPass = it },
                label = { Text(if (isRu) "Пароль (мин. 8 символов)" else "Password (min 8 chars)") },
                supportingText = {
                    Text(
                        if (isRu) "Минимум 8 символов (рекомендуется 10+ для AES-256-GCM)"
                        else "Minimum 8 characters (10+ recommended for AES-256-GCM)",
                        fontSize = 11.sp
                    )
                },
                singleLine = true,
                visualTransformation = if (showMasterPass) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Next
                ),
                trailingIcon = {
                    IconButton(onClick = { showMasterPass = !showMasterPass }) {
                        Icon(
                            imageVector = if (showMasterPass) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (showMasterPass) (if (isRu) "Скрыть" else "Hide") else (if (isRu) "Показать" else "Show")
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = confirmPass,
                onValueChange = { confirmPass = it },
                label = { Text(if (isRu) "Подтвердите пароль" else "Confirm password") },
                isError = passwordsMismatch,
                supportingText = if (passwordsMismatch) {
                    {
                        Text(
                            if (isRu) "Пароли не совпадают" else "Passwords do not match",
                            color = IdeColors.Error,
                            fontSize = 11.sp
                        )
                    }
                } else null,
                singleLine = true,
                visualTransformation = if (showConfirmPass) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done
                ),
                trailingIcon = {
                    IconButton(onClick = { showConfirmPass = !showConfirmPass }) {
                        Icon(
                            imageVector = if (showConfirmPass) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (showConfirmPass) (if (isRu) "Скрыть" else "Hide") else (if (isRu) "Показать" else "Show")
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                HyperButton(onClick = { showExportBackupDialog = false }, style = HyperButtonStyle.TONAL) {
                    Text(str.cancel, fontSize = 12.sp)
                }
                HyperButton(
                    enabled = masterPass.length >= 8 && masterPass == confirmPass,
                    onClick = {
                        viewModel.exportEncryptedBackup(masterPass)
                        showExportBackupDialog = false
                    },
                    style = HyperButtonStyle.FILLED
                ) { Text(if (isRu) "Экспортировать" else "Export", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }

    pendingImportBackupUri?.let { uri ->
        var masterPass by remember(uri) { mutableStateOf("") }
        var showImportPass by remember(uri) { mutableStateOf(false) }
        HyperMorphDialog(
            visible = true,
            onDismissRequest = { pendingImportBackupUri = null },
            screenProtection = secureDialogs
        ) {
            Text(if (isRu) "Расшифровка бэкапа" else "Decrypt Backup", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = IdeColors.OnSurface)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = masterPass,
                onValueChange = { masterPass = it },
                label = { Text(if (isRu) "Введите мастер-пароль" else "Enter master password") },
                singleLine = true,
                visualTransformation = if (showImportPass) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done
                ),
                trailingIcon = {
                    IconButton(onClick = { showImportPass = !showImportPass }) {
                        Icon(
                            imageVector = if (showImportPass) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            contentDescription = if (showImportPass) (if (isRu) "Скрыть" else "Hide") else (if (isRu) "Показать" else "Show")
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                HyperButton(onClick = { pendingImportBackupUri = null }, style = HyperButtonStyle.TONAL) {
                    Text(str.cancel, fontSize = 12.sp)
                }
                HyperButton(
                    enabled = masterPass.isNotEmpty(),
                    onClick = {
                        viewModel.importEncryptedBackup(uri, masterPass)
                        pendingImportBackupUri = null
                    },
                    style = HyperButtonStyle.FILLED
                ) { Text(if (isRu) "Восстановить" else "Restore", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = IdeColors.Surface,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, IdeColors.Border, RoundedCornerShape(16.dp))
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(title, color = IdeColors.Primary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            content()
        }
    }
}

@Composable
private fun SettingLabel(text: String) {
    Text(text, color = IdeColors.OnSurface, fontSize = 12.sp, fontWeight = FontWeight.Medium)
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange
            )
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = IdeColors.OnSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = IdeColors.OnSurfaceMuted, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}
