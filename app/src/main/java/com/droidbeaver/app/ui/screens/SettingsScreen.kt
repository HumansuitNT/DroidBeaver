package com.droidbeaver.app.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbeaver.app.BuildConfig
import com.droidbeaver.app.data.AppUpdater
import com.droidbeaver.app.model.AccentPreset
import com.droidbeaver.app.model.AppLanguage
import com.droidbeaver.app.model.DeleteConfirmMode
import com.droidbeaver.app.model.RowDensity
import com.droidbeaver.app.model.ThemeMode
import com.droidbeaver.app.ui.AppUiState
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.components.SecureDialogWindow
import com.droidbeaver.app.ui.theme.IdeColors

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

    var showExportBackupDialog by remember { mutableStateOf(false) }
    var pendingImportBackupUri by remember { mutableStateOf<Uri?>(null) }
    var showPinDialog by remember { mutableStateOf(false) }
    var showKnownHostsDialog by remember { mutableStateOf(false) }

    val backupPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) pendingImportBackupUri = uri
    }

    BackHandler(enabled = true) { onClose() }

    Scaffold(
        containerColor = IdeColors.Background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = IdeColors.Surface,
                    titleContentColor = IdeColors.OnSurface
                ),
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = str.back)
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
                        FilterChip(
                            selected = s.themeMode == mode,
                            onClick = { viewModel.updateSettings { it.copy(themeMode = mode) } },
                            label = { Text(if (isRu) mode.labelRu else mode.labelEn, fontSize = 11.sp) }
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
                                .size(32.dp)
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
                        FilterChip(
                            selected = s.language == lang,
                            onClick = { viewModel.updateSettings { it.copy(language = lang) } },
                            label = { Text(lang.label, fontSize = 12.sp) }
                        )
                    }
                }

                SettingLabel(if (isRu) "Шрифт таблицы: ${s.tableFontSizeSp} sp" else "Table font size: ${s.tableFontSizeSp} sp")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(10, 11, 12, 14, 16).forEach { sp ->
                        FilterChip(
                            selected = s.tableFontSizeSp == sp,
                            onClick = { viewModel.updateSettings { it.copy(tableFontSizeSp = sp) } },
                            label = { Text("${sp}sp", fontSize = 11.sp) }
                        )
                    }
                }

                SettingLabel(if (isRu) "Шрифт SQL-редактора: ${s.sqlFontSizeSp} sp" else "SQL Editor font: ${s.sqlFontSizeSp} sp")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(11, 12, 13, 15, 17).forEach { sp ->
                        FilterChip(
                            selected = s.sqlFontSizeSp == sp,
                            onClick = { viewModel.updateSettings { it.copy(sqlFontSizeSp = sp) } },
                            label = { Text("${sp}sp", fontSize = 11.sp) }
                        )
                    }
                }

                SettingLabel(if (isRu) "Плотность строк таблицы" else "Row Density")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RowDensity.entries.forEach { d ->
                        FilterChip(
                            selected = s.rowDensity == d,
                            onClick = { viewModel.updateSettings { it.copy(rowDensity = d) } },
                            label = { Text(if (isRu) d.labelRu else d.labelEn, fontSize = 11.sp) }
                        )
                    }
                }

                SwitchRow(
                    title = if (isRu) "Максимальная герцовка (120 / 144 Гц)" else "High Refresh Rate (120 / 144 Hz)",
                    subtitle = if (isRu) "Отключите для экономии заряда батареи" else "Disable to save battery",
                    checked = s.highRefreshRate,
                    onCheckedChange = { v -> viewModel.updateSettings { it.copy(highRefreshRate = v) } }
                )
            }

            // 2. Data & Table
            SettingsCard(if (isRu) "Данные и таблица" else "Data & Table") {
                SettingLabel(if (isRu) "Размер страницы по умолчанию" else "Default Page Size")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(50, 100, 250, 500, 1000).forEach { sz ->
                        FilterChip(
                            selected = s.defaultPageSize == sz,
                            onClick = { viewModel.updateSettings { it.copy(defaultPageSize = sz) } },
                            label = { Text("$sz", fontSize = 11.sp) }
                        )
                    }
                }

                SettingLabel(if (isRu) "Отображение NULL" else "NULL Display")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("NULL" to "NULL", "∅" to "∅", "" to (if (isRu) "(пусто)" else "(empty)")).forEach { (valStr, label) ->
                        FilterChip(
                            selected = s.nullDisplayText == valStr,
                            onClick = { viewModel.updateSettings { it.copy(nullDisplayText = valStr) } },
                            label = { Text(label, fontSize = 11.sp) }
                        )
                    }
                }

                SettingLabel(if (isRu) "Подтверждение удаления" else "Delete Confirmation")
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DeleteConfirmMode.entries.forEach { mode ->
                        FilterChip(
                            selected = s.deleteConfirmMode == mode,
                            onClick = { viewModel.updateSettings { it.copy(deleteConfirmMode = mode) } },
                            label = { Text(if (isRu) mode.labelRu else mode.labelEn, fontSize = 11.sp) }
                        )
                    }
                }
            }

            // 3. SQL & Network
            SettingsCard(if (isRu) "SQL и сеть" else "SQL & Network") {
                SettingLabel(if (isRu) "Таймаут подключения: ${s.connectTimeoutSec} сек" else "Connect Timeout: ${s.connectTimeoutSec}s")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(5, 10, 20, 30).forEach { sec ->
                        FilterChip(
                            selected = s.connectTimeoutSec == sec,
                            onClick = { viewModel.updateSettings { it.copy(connectTimeoutSec = sec) } },
                            label = { Text("${sec}с", fontSize = 11.sp) }
                        )
                    }
                }

                SettingLabel(if (isRu) "Таймаут SQL-запроса: ${s.queryTimeoutSec} сек" else "Query Timeout: ${s.queryTimeoutSec}s")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(15, 45, 90, 180).forEach { sec ->
                        FilterChip(
                            selected = s.queryTimeoutSec == sec,
                            onClick = { viewModel.updateSettings { it.copy(queryTimeoutSec = sec) } },
                            label = { Text("${sec}с", fontSize = 11.sp) }
                        )
                    }
                }

                SettingLabel(if (isRu) "Макс. строк в результате SQL" else "SQL Max Rows")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(500, 1000, 5000).forEach { maxR ->
                        FilterChip(
                            selected = s.sqlMaxRows == maxR,
                            onClick = { viewModel.updateSettings { it.copy(sqlMaxRows = maxR) } },
                            label = { Text("$maxR", fontSize = 11.sp) }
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
                        FilterChip(
                            selected = s.historyLimit == lim,
                            onClick = { viewModel.updateSettings { it.copy(historyLimit = lim) } },
                            label = { Text("$lim", fontSize = 11.sp) }
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { viewModel.clearQueryHistory() }) {
                        Icon(Icons.Default.DeleteSweep, contentDescription = null, modifier = Modifier.size(16.dp), tint = IdeColors.Error)
                        Spacer(Modifier.width(4.dp))
                        Text(str.clear, color = IdeColors.Error, fontSize = 12.sp)
                    }
                }
            }

            // 4. Security & Encrypted Backup
            SettingsCard(if (isRu) "Безопасность и резервное копирование" else "Security & Backup") {
                SwitchRow(
                    title = if (isRu) "Блокировка при входе (Биометрия / PIN)" else "App Lock (Biometrics / PIN)",
                    subtitle = if (s.pinCode.isNotEmpty()) (if (isRu) "PIN задан" else "PIN set") else (if (isRu) "Только биометрия" else "Biometrics only"),
                    checked = s.lockEnabled,
                    onCheckedChange = { v -> viewModel.updateSettings { it.copy(lockEnabled = v) } }
                )
                OutlinedButton(onClick = { showPinDialog = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (isRu) "Настроить резервный PIN-код" else "Configure Backup PIN", fontSize = 12.sp)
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
                        FilterChip(
                            selected = s.autoLockSeconds == sec,
                            onClick = { viewModel.updateSettings { it.copy(autoLockSeconds = sec) } },
                            label = { Text(label, fontSize = 11.sp) }
                        )
                    }
                }

                HorizontalDivider(color = IdeColors.Border)
                OutlinedButton(
                    onClick = { showKnownHostsDialog = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Security, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("${str.knownSshHostsTitle} (${state.knownHosts.size})", fontSize = 12.sp)
                }

                HorizontalDivider(color = IdeColors.Border)
                Text(
                    if (isRu) "Зашифрованный бэкап подключений и скриптов (AES-256)" else "Encrypted Backup (AES-256)",
                    color = IdeColors.OnSurfaceMuted,
                    fontSize = 11.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { showExportBackupDialog = true },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isRu) "Экспорт" else "Export", fontSize = 12.sp)
                    }
                    OutlinedButton(
                        onClick = { backupPicker.launch(arrayOf("*/*")) },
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
                        Button(
                            onClick = { viewModel.checkForUpdates(manual = true) },
                            enabled = !state.isCheckingUpdate,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (state.isCheckingUpdate) (if (isRu) "Проверка..." else "Checking...")
                                else (if (isRu) "Проверить обновления" else "Check Updates"),
                                fontSize = 12.sp
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${AppUpdater.REPO_OWNER}/${AppUpdater.REPO_NAME}"))
                                    )
                                }
                            }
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
                            shape = RoundedCornerShape(8.dp),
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
                    "DroidBeaver Pro v${AppUpdater.getInstalledVersionName(context)} • Kotlin + Jetpack Compose",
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
                        TextButton(onClick = { viewModel.clearBanner() }) {
                            Text(str.ok, color = IdeColors.Primary)
                        }
                    }
                ) {
                    Text(banner, fontSize = 12.sp)
                }
            }
        }
    }

    if (showKnownHostsDialog) {
        AlertDialog(
            onDismissRequest = { showKnownHostsDialog = false },
            containerColor = IdeColors.Surface,
            title = {
                SecureDialogWindow(s.screenProtection)
                Text("${str.knownSshHostsTitle} (${state.knownHosts.size})", fontWeight = FontWeight.Bold, fontSize = 15.sp)
            },
            text = {
                if (state.knownHosts.isEmpty()) {
                    Text(str.noKnownSshHosts, color = IdeColors.OnSurfaceMuted, fontSize = 13.sp)
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        state.knownHosts.forEach { entry ->
                            Surface(
                                color = IdeColors.Background,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, IdeColors.Border, RoundedCornerShape(8.dp))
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
                                    IconButton(
                                        onClick = { viewModel.removeKnownHost(entry.host, entry.port) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Delete,
                                            contentDescription = str.removeKnownHost,
                                            tint = IdeColors.Error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showKnownHostsDialog = false }) { Text(str.close) }
            }
        )
    }

    if (showPinDialog) {
        var pinDraft by remember { mutableStateOf(s.pinCode) }
        AlertDialog(
            onDismissRequest = { showPinDialog = false },
            containerColor = IdeColors.Surface,
            title = {
                SecureDialogWindow(s.screenProtection)
                Text(if (isRu) "PIN-код приложения" else "App PIN Code", fontWeight = FontWeight.Bold)
            },
            text = {
                OutlinedTextField(
                    value = pinDraft,
                    onValueChange = { pinDraft = it.filter { c -> c.isDigit() }.take(8) },
                    label = { Text(if (isRu) "4–8 цифр" else "4-8 digits") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.updateAppLock(s.lockEnabled || pinDraft.isNotEmpty(), pinDraft)
                        showPinDialog = false
                    }
                ) { Text(str.save) }
            },
            dismissButton = {
                TextButton(onClick = { showPinDialog = false }) { Text(str.cancel) }
            }
        )
    }

    if (showExportBackupDialog) {
        var masterPass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showExportBackupDialog = false },
            containerColor = IdeColors.Surface,
            title = {
                SecureDialogWindow(s.screenProtection)
                Text(if (isRu) "Мастер-пароль для бэкапа" else "Backup Master Password", fontWeight = FontWeight.Bold)
            },
            text = {
                OutlinedTextField(
                    value = masterPass,
                    onValueChange = { masterPass = it },
                    label = { Text(if (isRu) "Пароль (мин. 4 символа)" else "Password (min 4 chars)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = masterPass.length >= 4,
                    onClick = {
                        viewModel.exportEncryptedBackup(masterPass)
                        showExportBackupDialog = false
                    }
                ) { Text(if (isRu) "Экспортировать" else "Export") }
            },
            dismissButton = {
                TextButton(onClick = { showExportBackupDialog = false }) { Text(str.cancel) }
            }
        )
    }

    pendingImportBackupUri?.let { uri ->
        var masterPass by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { pendingImportBackupUri = null },
            containerColor = IdeColors.Surface,
            title = {
                SecureDialogWindow(s.screenProtection)
                Text(if (isRu) "Расшифровка бэкапа" else "Decrypt Backup", fontWeight = FontWeight.Bold)
            },
            text = {
                OutlinedTextField(
                    value = masterPass,
                    onValueChange = { masterPass = it },
                    label = { Text(if (isRu) "Введите мастер-пароль" else "Enter master password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = masterPass.isNotEmpty(),
                    onClick = {
                        viewModel.importEncryptedBackup(uri, masterPass)
                        pendingImportBackupUri = null
                    }
                ) { Text(if (isRu) "Восстановить" else "Restore") }
            },
            dismissButton = {
                TextButton(onClick = { pendingImportBackupUri = null }) { Text(str.cancel) }
            }
        )
    }
}

@Composable
private fun SettingsCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = IdeColors.Surface,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, IdeColors.Border, RoundedCornerShape(12.dp))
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
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = IdeColors.OnSurface, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(subtitle, color = IdeColors.OnSurfaceMuted, fontSize = 11.sp)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
