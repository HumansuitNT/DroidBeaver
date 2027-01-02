package com.droidbeaver.app.ui.screens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import com.droidbeaver.app.ui.components.HyperScreenMorph
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AirplanemodeActive
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.droidbeaver.app.data.ConnectionUriParser
import com.droidbeaver.app.data.NetworkDiagnostics
import com.droidbeaver.app.model.AppLanguage
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.DeleteConfirmMode
import com.droidbeaver.app.model.EnvironmentTag
import com.droidbeaver.app.model.SslMode
import com.droidbeaver.app.ui.AppUiState
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.components.HyperButton
import com.droidbeaver.app.ui.components.HyperButtonStyle
import com.droidbeaver.app.ui.components.HyperChip
import com.droidbeaver.app.ui.components.HyperIconButton
import com.droidbeaver.app.ui.components.HyperMorphDialog
import com.droidbeaver.app.ui.components.LiquidFlowConfirmButton
import com.droidbeaver.app.ui.components.LiquidFlowMenuButton
import com.droidbeaver.app.ui.components.LiquidGlassTriggerBox
import com.droidbeaver.app.ui.components.LiquidMenuEntry
import com.droidbeaver.app.ui.components.LocalLiquidFlowController
import com.droidbeaver.app.ui.components.SecureDialogWindow
import com.droidbeaver.app.ui.components.SshHostKeyPromptDialog
import com.droidbeaver.app.ui.components.TripleConfirmDeleteDialog
import com.droidbeaver.app.ui.components.HyperAnchorBounds
import com.droidbeaver.app.ui.components.hyperAnchor
import com.droidbeaver.app.ui.components.hyperTactile
import com.droidbeaver.app.ui.components.rememberHyperAnchor
import com.droidbeaver.app.ui.theme.IdeColors
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionsScreen(
    state: AppUiState,
    viewModel: MainViewModel,
    isPreviewOnly: Boolean = false
) {
    val str = L10n
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isRu = state.settings.language == AppLanguage.RU
    val secureDialogs = state.settings.screenProtection || state.isAppLocked
    val liquidController = LocalLiquidFlowController.current
    val biometricsAvailable = remember(context) {
        val mgr = BiometricManager.from(context)
        mgr.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS ||
            mgr.canAuthenticate(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL
            ) == BiometricManager.BIOMETRIC_SUCCESS
    }
    var editingConfig by remember { mutableStateOf<ConnectionConfig?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<ConnectionConfig?>(null) }
    var showSecurityDialog by remember { mutableStateOf(false) }
    var pendingQuickBackupUri by remember { mutableStateOf<Uri?>(null) }

    val onSqliteUriPicked: (Uri?) -> Unit = { uri ->
        if (uri != null) {
            viewModel.importSqliteFile(uri) { res ->
                res.onSuccess { path ->
                    val cfg = ConnectionConfig(
                        name = path.substringAfterLast('/').ifBlank { "SQLite DB" },
                        type = DatabaseType.SQLITE,
                        filePath = path,
                        envTag = EnvironmentTag.LOCAL
                    )
                    viewModel.saveConnection(cfg)
                    viewModel.connect(cfg)
                }.onFailure { err ->
                    viewModel.showBanner(err.localizedMessage ?: "SQLite import error")
                }
            }
        }
    }
    val sqliteOpenDocContract = remember { ActivityResultContracts.OpenDocument() }
    val sqliteGetContentContract = remember { ActivityResultContracts.GetContent() }
    val sqliteQuickPicker = rememberLauncherForActivityResult(sqliteOpenDocContract, onSqliteUriPicked)
    val sqliteFallbackPicker = rememberLauncherForActivityResult(sqliteGetContentContract, onSqliteUriPicked)

    val backupOpenDocContract = remember { ActivityResultContracts.OpenDocument() }
    val backupGetContentContract = remember { ActivityResultContracts.GetContent() }
    val backupQuickPicker = rememberLauncherForActivityResult(backupOpenDocContract) { uri ->
        if (uri != null) pendingQuickBackupUri = uri
    }
    val backupFallbackPicker = rememberLauncherForActivityResult(backupGetContentContract) { uri ->
        if (uri != null) pendingQuickBackupUri = uri
    }

    fun launchPickerSafely(
        primary: androidx.activity.result.ActivityResultLauncher<Array<String>>,
        fallback: androidx.activity.result.ActivityResultLauncher<String>
    ) {
        liquidController?.dismissImmediate()
        runCatching {
            primary.launch(arrayOf("*/*"))
        }.recoverCatching {
            fallback.launch("*/*")
        }.onFailure { err ->
            viewModel.showBanner(
                if (isRu) "Не удалось открыть выбор файла: ${err.localizedMessage.orEmpty()}"
                else "Unable to open file picker: ${err.localizedMessage.orEmpty()}"
            )
        }
    }

    val fabAnchor = rememberHyperAnchor()
    val securityAnchor = rememberHyperAnchor()
    var editorAnchor by remember { mutableStateOf<HyperAnchorBounds?>(null) }

    var networkSnapshot by remember(context) { mutableStateOf(NetworkDiagnostics.readSnapshot(context)) }
    DisposableEffect(context, isPreviewOnly) {
        if (isPreviewOnly) return@DisposableEffect onDispose { }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val mainExecutor = ContextCompat.getMainExecutor(context)
        val refresh = { mainExecutor.execute { networkSnapshot = NetworkDiagnostics.readSnapshot(context) } }
        val networkCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = refresh()
            override fun onLost(network: Network) = refresh()
            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = refresh()
        }
        val registeredCallback = runCatching {
            cm?.registerDefaultNetworkCallback(networkCallback)
            cm != null
        }.getOrDefault(false)
        val airplaneReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) = refresh()
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                airplaneReceiver,
                IntentFilter(Intent.ACTION_AIRPLANE_MODE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
        refresh()
        onDispose {
            if (registeredCallback) {
                runCatching { cm?.unregisterNetworkCallback(networkCallback) }
            }
            runCatching { context.unregisterReceiver(airplaneReceiver) }
        }
    }
    val networkWarning = NetworkDiagnostics.statusChipMessage(networkSnapshot, isRu)

    Scaffold(
        containerColor = IdeColors.Background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = IdeColors.Surface,
                    titleContentColor = IdeColors.OnSurface
                ),
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Storage,
                            contentDescription = null,
                            tint = IdeColors.Primary,
                            modifier = Modifier.size(24.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column {
                            Text(str.appTitle, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    Icons.Default.Lock,
                                    contentDescription = null,
                                    tint = IdeColors.Success,
                                    modifier = Modifier.size(11.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    str.connectionsSubtitle,
                                    fontSize = 11.sp,
                                    color = IdeColors.OnSurfaceMuted
                                )
                            }
                        }
                    }
                },
                actions = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = 8.dp)
                    ) {
                        HyperIconButton(
                            icon = Icons.Default.Lock,
                            contentDescription = str.securityLockTitle,
                            onClick = { showSecurityDialog = true },
                            active = state.settings.lockEnabled || showSecurityDialog,
                            activeColor = IdeColors.Success,
                            inactiveTint = IdeColors.OnSurfaceMuted,
                            modifier = Modifier.hyperAnchor(securityAnchor)
                        )
                        val settingsAnchor = rememberHyperAnchor()
                        HyperIconButton(
                            icon = Icons.Default.Settings,
                            contentDescription = str.settings,
                            modifier = Modifier.hyperAnchor(settingsAnchor),
                            onClick = {
                                HyperScreenMorph.lastSourceBounds = settingsAnchor.boundsInRoot
                                HyperScreenMorph.lastSourceColor = null
                                viewModel.openSettings()
                            }
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            LiquidFlowMenuButton(
                entries = listOf(
                    LiquidMenuEntry.Action(
                        id = "new_conn",
                        label = str.newConnection,
                        icon = Icons.Default.Add,
                        onClick = {
                            editingConfig = null
                            editorAnchor = fabAnchor
                            showEditor = true
                        }
                    ),
                    LiquidMenuEntry.Action(
                        id = "open_sqlite",
                        label = str.openSqliteFile,
                        icon = Icons.Default.FolderOpen,
                        onClick = { launchPickerSafely(sqliteQuickPicker, sqliteFallbackPicker) }
                    ),
                    LiquidMenuEntry.Action(
                        id = "import_backup",
                        label = str.importBackup,
                        icon = Icons.Default.FileUpload,
                        onClick = { launchPickerSafely(backupQuickPicker, backupFallbackPicker) }
                    )
                ),
                icon = Icons.Default.Add,
                contentDescription = str.newConnection,
                active = true,
                activeColor = IdeColors.Primary,
                size = 56.dp,
                iconSize = 26.dp,
                shape = CircleShape,
                menuWidth = 236.dp,
                preferAlignEnd = true,
                preferAbove = true,
                modifier = Modifier.hyperAnchor(fabAnchor),
                trigger = { isOpen ->
                    LiquidGlassTriggerBox(
                        shape = CircleShape,
                        active = true,
                        activeColor = IdeColors.Primary,
                        modifier = Modifier.size(56.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = str.newConnection,
                            tint = IdeColors.Primary,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                }
            )
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
                if (state.isConnecting) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = IdeColors.Primary
                    )
                }

                networkWarning?.let { warningText ->
                    Surface(
                        color = IdeColors.Warning.copy(alpha = 0.14f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .clip(RoundedCornerShape(12.dp))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (networkSnapshot.airplaneModeOn && !networkSnapshot.hasWifiOrEthernet && !networkSnapshot.hasVpn) {
                                    Icons.Default.AirplanemodeActive
                                } else {
                                    Icons.Default.WifiOff
                                },
                                contentDescription = null,
                                tint = IdeColors.Warning,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = warningText,
                                color = IdeColors.Warning,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                state.connectionError?.let { err ->
                    Surface(
                        color = IdeColors.Error.copy(alpha = 0.16f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp)
                            .clip(RoundedCornerShape(12.dp))
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = err,
                                color = IdeColors.Error,
                                fontSize = 13.sp,
                                modifier = Modifier.weight(1f)
                            )
                            HyperButton(
                                onClick = { viewModel.clearConnectionError() },
                                style = HyperButtonStyle.TONAL,
                                accentColor = IdeColors.Error,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(str.ok, fontSize = 12.sp)
                            }
                        }
                    }
                }

                if (state.connections.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                Icons.Default.Storage,
                                contentDescription = null,
                                tint = IdeColors.OnSurfaceMuted,
                                modifier = Modifier.size(56.dp)
                            )
                            Spacer(Modifier.height(12.dp))
                            Text(str.noConnections, color = IdeColors.OnSurface)
                            Spacer(Modifier.height(4.dp))
                            Text(
                                str.noConnectionsHint,
                                color = IdeColors.OnSurfaceMuted,
                                fontSize = 13.sp
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(12.dp, 12.dp, 12.dp, 88.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(state.connections, key = { it.id }) { conn ->
                            val cardAnchor = rememberHyperAnchor()
                            ConnectionCard(
                                config = conn,
                                anchor = cardAnchor,
                                deleteConfirmMode = state.settings.deleteConfirmMode,
                                isConnecting = state.isConnecting,
                                isRu = isRu,
                                onConnect = { viewModel.connect(conn) },
                                onEdit = {
                                    editingConfig = conn
                                    editorAnchor = cardAnchor
                                    showEditor = true
                                },
                                onDeleteImmediate = { viewModel.deleteConnection(conn.id) },
                                onDelete = { deleteCandidate = conn }
                            )
                        }
                    }
                }
            }

            state.statusBanner?.let { banner ->
                Snackbar(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(start = 12.dp, end = 12.dp, bottom = 76.dp),
                    containerColor = IdeColors.SurfaceVariant,
                    contentColor = IdeColors.OnSurface,
                    action = {
                        HyperButton(
                            onClick = { viewModel.clearBanner() },
                            style = HyperButtonStyle.TONAL,
                            accentColor = IdeColors.Primary,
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

    if (!isPreviewOnly) {
        ConnectionEditorDialog(
            visible = showEditor,
            anchor = editorAnchor,
            initial = editingConfig,
            screenProtection = secureDialogs,
            isRu = isRu,
            viewModel = viewModel,
            onDismiss = { showEditor = false },
            onSave = { saved ->
                viewModel.saveConnection(saved)
                showEditor = false
            }
        )

        deleteCandidate?.let { candidate ->
            TripleConfirmDeleteDialog(
                title = str.deleteConnectionTitle,
                description = "${str.deleteConnectionDescPrefix} «${candidate.name}» (${candidate.subtitle()}) ${str.deleteConnectionDescSuffix}",
                confirmMode = state.settings.deleteConfirmMode,
                onConfirmFinal = {
                    viewModel.deleteConnection(candidate.id)
                    deleteCandidate = null
                },
                onDismiss = { deleteCandidate = null }
            )
        }

        var lockEnabled by remember { mutableStateOf(state.settings.lockEnabled) }
        var currentPin by remember { mutableStateOf("") }
        var newPin by remember { mutableStateOf("") }
        var securityError by remember { mutableStateOf<String?>(null) }
        var isSecurityBusy by remember { mutableStateOf(false) }
        LaunchedEffect(showSecurityDialog) {
            if (showSecurityDialog) {
                lockEnabled = state.settings.lockEnabled
                currentPin = ""
                newPin = ""
                securityError = null
                isSecurityBusy = false
            }
        }
        val hasExistingPin = state.settings.hasPin
        HyperMorphDialog(
            visible = showSecurityDialog,
            anchor = securityAnchor,
            onDismissRequest = { if (!isSecurityBusy) showSecurityDialog = false },
            screenProtection = secureDialogs
        ) {
            Text(str.securityLockTitle, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = IdeColors.OnSurface)
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(str.requireUnlockOnStart, modifier = Modifier.weight(1f), fontSize = 13.sp, color = IdeColors.OnSurface)
                    Switch(
                        checked = lockEnabled,
                        enabled = !isSecurityBusy,
                        onCheckedChange = {
                            lockEnabled = it
                            securityError = null
                        }
                    )
                }
                if (hasExistingPin) {
                    OutlinedTextField(
                        value = currentPin,
                        enabled = !isSecurityBusy,
                        onValueChange = {
                            currentPin = it.filter { ch -> ch.isDigit() }.take(8)
                            securityError = null
                        },
                        label = { Text(if (isRu) "Текущий PIN-код" else "Current PIN") },
                        supportingText = {
                            Text(
                                if (isRu) "Требуется для смены/удаления PIN или отключения блокировки"
                                else "Required to change/remove PIN or disable App Lock",
                                fontSize = 11.sp
                            )
                        },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = newPin,
                    enabled = !isSecurityBusy,
                    onValueChange = {
                        newPin = it.filter { ch -> ch.isDigit() }.take(8)
                        securityError = null
                    },
                    label = { Text(str.backupPinLabel) },
                    supportingText = {
                        Text(
                            if (isRu) "Минимум 6 цифр (оставьте пустым, чтобы не менять PIN)"
                            else "Minimum 6 digits (leave empty to keep existing PIN)",
                            fontSize = 11.sp
                        )
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, autoCorrectEnabled = false),
                    modifier = Modifier.fillMaxWidth()
                )
                securityError?.let { err ->
                    Text(err, color = IdeColors.Error, fontSize = 12.sp)
                }
                Text(
                    str.biometricsHint,
                    color = IdeColors.OnSurfaceMuted,
                    fontSize = 11.sp
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                if (hasExistingPin) {
                    HyperButton(
                        enabled = !isSecurityBusy && currentPin.length >= 4,
                        onClick = {
                            if (isSecurityBusy) return@HyperButton
                            if (lockEnabled && !biometricsAvailable) {
                                securityError = if (isRu) {
                                    "Нельзя удалить PIN без настроенной биометрии при включённой блокировке"
                                } else {
                                    "Cannot remove PIN while app lock is enabled without biometrics"
                                }
                                return@HyperButton
                            }
                            isSecurityBusy = true
                            val curChars = currentPin.toCharArray()
                            scope.launch {
                                val res = try {
                                    viewModel.updatePinSecure(
                                        currentPin = curChars,
                                        newPin = CharArray(0),
                                        enableLock = lockEnabled
                                    )
                                } finally {
                                    curChars.fill('\u0000')
                                    isSecurityBusy = false
                                }
                                res.onSuccess {
                                    showSecurityDialog = false
                                }.onFailure { err ->
                                    securityError = err.localizedMessage
                                }
                            }
                        },
                        style = HyperButtonStyle.OUTLINED
                    ) {
                        Text(if (isRu) "Удалить PIN" else "Remove PIN", fontSize = 12.sp, color = IdeColors.Error)
                    }
                }
                HyperButton(
                    enabled = !isSecurityBusy,
                    onClick = { showSecurityDialog = false },
                    style = HyperButtonStyle.TONAL
                ) {
                    Text(str.cancel, fontSize = 12.sp)
                }
                HyperButton(
                    enabled = !isSecurityBusy,
                    onClick = {
                        if (isSecurityBusy) return@HyperButton
                        val curChars = if (hasExistingPin && currentPin.isNotEmpty()) currentPin.toCharArray() else null
                        val newChars = if (newPin.isNotEmpty()) newPin.toCharArray() else null
                        isSecurityBusy = true
                        scope.launch {
                            val res = try {
                                when {
                                    newChars != null -> {
                                        viewModel.updatePinSecure(
                                            currentPin = curChars,
                                            newPin = newChars,
                                            enableLock = lockEnabled
                                        )
                                    }
                                    lockEnabled != state.settings.lockEnabled -> {
                                        viewModel.toggleAppLock(
                                            enabled = lockEnabled,
                                            currentPin = curChars,
                                            biometricsAvailable = biometricsAvailable
                                        )
                                    }
                                    else -> Result.success(Unit)
                                }
                            } finally {
                                curChars?.fill('\u0000')
                                newChars?.fill('\u0000')
                                isSecurityBusy = false
                            }
                            res.onSuccess {
                                showSecurityDialog = false
                            }.onFailure { err ->
                                securityError = err.localizedMessage
                            }
                        }
                    },
                    style = HyperButtonStyle.FILLED
                ) {
                    Text(str.save, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        pendingQuickBackupUri?.let { uri ->
            var masterPass by remember(uri) { mutableStateOf("") }
            HyperMorphDialog(
                visible = true,
                onDismissRequest = { pendingQuickBackupUri = null },
                screenProtection = secureDialogs
            ) {
                Text(
                    if (isRu) "Расшифровка бэкапа" else "Decrypt Backup",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = IdeColors.OnSurface
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = masterPass,
                    onValueChange = { masterPass = it },
                    label = { Text(if (isRu) "Введите мастер-пароль" else "Enter master password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(14.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    HyperButton(onClick = { pendingQuickBackupUri = null }, style = HyperButtonStyle.TONAL) {
                        Text(str.cancel, fontSize = 12.sp)
                    }
                    HyperButton(
                        enabled = masterPass.isNotEmpty(),
                        onClick = {
                            viewModel.importEncryptedBackup(uri, masterPass)
                            pendingQuickBackupUri = null
                        },
                        style = HyperButtonStyle.FILLED
                    ) {
                        Text(if (isRu) "Восстановить" else "Restore", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }

        state.pendingSshHostKeyPrompt?.let { prompt ->
            SshHostKeyPromptDialog(
                prompt = prompt,
                screenProtection = secureDialogs,
                onAccept = { viewModel.acceptSshHostKey() },
                onDismiss = { viewModel.dismissSshHostKeyPrompt() }
            )
        }
    }
}

@Composable
private fun ConnectionCard(
    config: ConnectionConfig,
    anchor: HyperAnchorBounds,
    deleteConfirmMode: DeleteConfirmMode,
    isConnecting: Boolean,
    isRu: Boolean,
    onConnect: () -> Unit,
    onEdit: () -> Unit,
    onDeleteImmediate: () -> Unit,
    onDelete: () -> Unit
) {
    val str = L10n
    val cardBorder = if (config.envTag != EnvironmentTag.NONE) {
        Color(config.envTag.colorHex)
    } else {
        IdeColors.Border
    }
    val cardShape = RoundedCornerShape(16.dp)
    Surface(
        color = IdeColors.Surface,
        shape = cardShape,
        border = BorderStroke(if (config.envTag != EnvironmentTag.NONE) 1.5.dp else 1.dp, cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .hyperAnchor(anchor)
            .hyperTactile(
                pressedScale = 0.98f,
                maxTiltDeg = 12f,
                maxShiftDp = 2.5.dp,
                glowColor = Color(config.type.accentColor),
                glowAlpha = 0.14f,
                glowShape = cardShape
            )
            .clickable(
                enabled = !isConnecting,
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                HyperScreenMorph.lastSourceBounds = anchor.boundsInRoot
                onConnect()
            }
    ) {
        Column {
            if (config.envTag != EnvironmentTag.NONE) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(Color(config.envTag.colorHex))
                )
            }
            Row(
                modifier = Modifier.padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 56.dp, height = 40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(config.type.accentColor).copy(alpha = 0.2f))
                        .border(1.dp, Color(config.type.accentColor).copy(alpha = 0.6f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = config.type.shortLabel,
                        color = Color(config.type.accentColor),
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                }

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = config.name,
                            color = IdeColors.OnSurface,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (config.envTag != EnvironmentTag.NONE) {
                            Text(
                                text = config.envTag.label,
                                color = Color.White,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(config.envTag.colorHex))
                                    .padding(horizontal = 5.dp, vertical = 1.dp)
                            )
                        }
                        if (config.readOnly) {
                            Text(
                                text = "RO",
                                color = IdeColors.Warning,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = config.subtitle(),
                        color = IdeColors.OnSurfaceMuted,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HyperIconButton(
                        icon = Icons.Default.Edit,
                        contentDescription = if (isRu) "Изменить" else "Edit",
                        onClick = onEdit,
                        inactiveTint = IdeColors.OnSurfaceMuted,
                        size = 34.dp,
                        iconSize = 17.dp
                    )
                    if (deleteConfirmMode == DeleteConfirmMode.SINGLE) {
                        LiquidFlowConfirmButton(
                            title = str.deleteConnectionTitle,
                            description = config.name,
                            confirmLabel = str.delete,
                            cancelLabel = str.cancel,
                            onConfirm = onDeleteImmediate,
                            icon = Icons.Default.Delete,
                            contentDescription = str.delete,
                            inactiveTint = IdeColors.OnSurfaceMuted,
                            activeColor = IdeColors.Error,
                            size = 34.dp,
                            iconSize = 17.dp,
                            preferAlignEnd = true
                        )
                    } else {
                        HyperIconButton(
                            icon = Icons.Default.Delete,
                            contentDescription = str.delete,
                            onClick = onDelete,
                            inactiveTint = IdeColors.OnSurfaceMuted,
                            activeColor = IdeColors.Error,
                            size = 34.dp,
                            iconSize = 17.dp
                        )
                    }
                    HyperIconButton(
                        icon = Icons.Default.PlayArrow,
                        contentDescription = if (isRu) "Подключиться" else "Connect",
                        onClick = onConnect,
                        enabled = !isConnecting,
                        active = true,
                        activeColor = IdeColors.Success,
                        size = 34.dp,
                        iconSize = 19.dp
                    )
                }
            }
        }
    }
}

@Composable
private fun ConnectionEditorDialog(
    visible: Boolean,
    anchor: HyperAnchorBounds?,
    initial: ConnectionConfig?,
    screenProtection: Boolean,
    isRu: Boolean,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onSave: (ConnectionConfig) -> Unit
) {
    val str = L10n
    var type by remember(initial?.id) { mutableStateOf(initial?.type ?: DatabaseType.MYSQL) }
    var name by remember(initial?.id) { mutableStateOf(initial?.name ?: "") }
    var host by remember(initial?.id) { mutableStateOf(initial?.host ?: "127.0.0.1") }
    var port by remember(initial?.id) { mutableStateOf((initial?.port ?: (initial?.type ?: DatabaseType.MYSQL).defaultPort).toString()) }
    var database by remember(initial?.id) { mutableStateOf(initial?.database ?: "") }
    var username by remember(initial?.id) { mutableStateOf(initial?.username ?: "") }
    var password by remember(initial?.id) { mutableStateOf(initial?.password ?: "") }
    var filePath by remember(initial?.id) { mutableStateOf(initial?.filePath ?: "") }
    var useSsl by remember(initial?.id) {
        mutableStateOf(
            if (initial == null) {
                true
            } else {
                initial.effectiveSslMode() != SslMode.DISABLE
            }
        )
    }
    var sslMode by remember(initial?.id) {
        mutableStateOf(
            initial?.effectiveSslMode()?.takeIf { it != SslMode.DISABLE } ?: SslMode.VERIFY_FULL
        )
    }
    var readOnly by remember(initial?.id) { mutableStateOf(initial?.readOnly ?: false) }
    var envTag by remember(initial?.id) { mutableStateOf(initial?.envTag ?: EnvironmentTag.NONE) }

    // SSH Tunnel fields
    var useSsh by remember(initial?.id) { mutableStateOf(initial?.useSsh ?: false) }
    var sshHost by remember(initial?.id) { mutableStateOf(initial?.sshHost ?: "") }
    var sshPort by remember(initial?.id) { mutableStateOf((initial?.sshPort ?: 22).toString()) }
    var sshUsername by remember(initial?.id) { mutableStateOf(initial?.sshUsername ?: "root") }
    var sshPassword by remember(initial?.id) { mutableStateOf(initial?.sshPassword ?: "") }
    var sshPrivateKey by remember(initial?.id) { mutableStateOf(initial?.sshPrivateKey ?: "") }

    var testing by remember(initial?.id) { mutableStateOf(false) }
    var testMessage by remember(initial?.id) { mutableStateOf<String?>(null) }
    var testSuccess by remember(initial?.id) { mutableStateOf(false) }
    var uriInput by remember(initial?.id) { mutableStateOf("") }

    LaunchedEffect(initial?.id, visible) {
        if (visible) {
            type = initial?.type ?: DatabaseType.MYSQL
            name = initial?.name ?: ""
            host = initial?.host ?: "127.0.0.1"
            port = (initial?.port ?: (initial?.type ?: DatabaseType.MYSQL).defaultPort).toString()
            database = initial?.database ?: ""
            username = initial?.username ?: ""
            password = initial?.password ?: ""
            filePath = initial?.filePath ?: ""
            useSsl = if (initial == null) true else initial.effectiveSslMode() != SslMode.DISABLE
            sslMode = initial?.effectiveSslMode()?.takeIf { it != SslMode.DISABLE } ?: SslMode.VERIFY_FULL
            readOnly = initial?.readOnly ?: false
            envTag = initial?.envTag ?: EnvironmentTag.NONE
            useSsh = initial?.useSsh ?: false
            sshHost = initial?.sshHost ?: ""
            sshPort = (initial?.sshPort ?: 22).toString()
            sshUsername = initial?.sshUsername ?: "root"
            sshPassword = initial?.sshPassword ?: ""
            sshPrivateKey = initial?.sshPrivateKey ?: ""
            testing = false
            testMessage = null
            testSuccess = false
            uriInput = ""
        }
    }

    var passwordVisible by remember(initial?.id, visible) { mutableStateOf(false) }
    var sshPasswordVisible by remember(initial?.id, visible) { mutableStateOf(false) }

    val isSqlite = type == DatabaseType.SQLITE
    val parsedPort = port.toIntOrNull()
    val hostError = !isSqlite && host.isBlank()
    val portError = !isSqlite && (parsedPort == null || parsedPort !in 1..65535)
    val parsedSshPort = sshPort.toIntOrNull()
    val sshHostError = !isSqlite && useSsh && sshHost.isBlank()
    val sshPortError = !isSqlite && useSsh && (parsedSshPort == null || parsedSshPort !in 1..65535)
    val isFormValid = if (isSqlite) {
        filePath.isNotBlank()
    } else {
        !hostError && !portError && !sshHostError && !sshPortError
    }

    val filePickerContract = remember { ActivityResultContracts.OpenDocument() }
    val filePicker = rememberLauncherForActivityResult(
        contract = filePickerContract
    ) { uri ->
        if (uri != null) {
            viewModel.importSqliteFile(uri) { res ->
                res.onSuccess { path ->
                    filePath = path
                    if (name.isBlank()) name = path.substringAfterLast('/')
                    testSuccess = true
                    testMessage = if (isRu) {
                        "Файл импортирован: ${path.substringAfterLast('/')}"
                    } else {
                        "File imported: ${path.substringAfterLast('/')}"
                    }
                }.onFailure { err ->
                    testSuccess = false
                    testMessage = err.localizedMessage
                }
            }
        }
    }

    fun buildConfig(): ConnectionConfig {
        val defaultName = when (type) {
            DatabaseType.SQLITE -> filePath.substringAfterLast('/').ifBlank { "SQLite DB" }
            else -> "${type.displayName} ($host)"
        }
        val effectiveMode = if (useSsl && type != DatabaseType.SQLITE) sslMode else SslMode.DISABLE
        return ConnectionConfig(
            id = initial?.id ?: java.util.UUID.randomUUID().toString(),
            name = name.ifBlank { defaultName },
            type = type,
            host = host.trim(),
            port = parsedPort ?: type.defaultPort,
            database = database.trim(),
            username = username.trim(),
            password = password,
            filePath = filePath.trim(),
            useSsl = effectiveMode != SslMode.DISABLE,
            sslMode = effectiveMode,
            readOnly = readOnly,
            envTag = envTag,
            useSsh = useSsh && type != DatabaseType.SQLITE,
            sshHost = sshHost.trim(),
            sshPort = parsedSshPort ?: 22,
            sshUsername = sshUsername.trim(),
            sshPassword = sshPassword,
            sshPrivateKey = sshPrivateKey
        )
    }

    HyperMorphDialog(
        visible = visible,
        anchor = anchor,
        onDismissRequest = onDismiss,
        screenProtection = screenProtection
    ) {
        Text(
            text = if (initial == null) str.newConnection else str.editConnection,
            fontWeight = FontWeight.Bold,
            fontSize = 17.sp,
            color = IdeColors.OnSurface
        )
        Spacer(Modifier.height(10.dp))

        val dialogScroll = rememberScrollState()
        LaunchedEffect(testMessage, testing) {
            if (testMessage != null || testing) {
                dialogScroll.animateScrollTo(dialogScroll.maxValue)
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .verticalScroll(dialogScroll),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Quick Connection URI Parser (from .env / Supabase / Railway / Render)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = uriInput,
                    onValueChange = { uriInput = it },
                    label = { Text(str.pasteUriHint, fontSize = 11.sp) },
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                    modifier = Modifier.weight(1f)
                )
                HyperButton(
                    enabled = uriInput.isNotBlank(),
                    style = HyperButtonStyle.TONAL,
                    active = uriInput.isNotBlank(),
                    onClick = {
                        ConnectionUriParser.parse(uriInput).onSuccess { parsed ->
                            type = parsed.type
                            host = parsed.host
                            port = parsed.port.toString()
                            database = parsed.database
                            username = parsed.username
                            password = parsed.password
                            useSsl = parsed.useSsl
                            if (parsed.sslMode != SslMode.DISABLE) {
                                sslMode = parsed.sslMode
                            }
                            if (name.isBlank()) {
                                name = "${parsed.type.displayName} (${parsed.database.ifBlank { parsed.host }})"
                            }
                            testSuccess = true
                            testMessage = if (isRu) {
                                "URI успешно распознан (${parsed.type.displayName})"
                            } else {
                                "URI parsed (${parsed.type.displayName})"
                            }
                            uriInput = ""
                        }.onFailure { err ->
                            testSuccess = false
                            testMessage = err.localizedMessage
                        }
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text("URI", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }

            Text(if (isRu) "Драйвер СУБД" else "Database Driver", fontSize = 12.sp, color = IdeColors.OnSurfaceMuted)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                DatabaseType.entries.forEach { dbType ->
                    HyperChip(
                        selected = dbType == type,
                        onClick = {
                            type = dbType
                            if (dbType.defaultPort > 0) port = dbType.defaultPort.toString()
                            testMessage = null
                        },
                        label = dbType.shortLabel,
                        activeColor = Color(dbType.accentColor)
                    )
                }
            }

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(if (isRu) "Название подключения" else "Connection name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Text(if (isRu) "Метка окружения и защита" else "Environment tag & protection", fontSize = 11.sp, color = IdeColors.OnSurfaceMuted)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                EnvironmentTag.entries.forEach { tag ->
                    HyperChip(
                        selected = envTag == tag,
                        onClick = { envTag = tag },
                        label = if (tag == EnvironmentTag.NONE) (if (isRu) "Нет" else "None") else tag.label,
                        activeColor = if (tag == EnvironmentTag.NONE) IdeColors.Primary else Color(tag.colorHex),
                        fontSizeSp = 10.5f
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = readOnly, onCheckedChange = { readOnly = it })
                Text(
                    if (isRu) "Режим «Только чтение» (Read-Only / Защита PROD)"
                    else "Read-Only mode (PROD protection)",
                    fontSize = 12.sp,
                    color = IdeColors.OnSurface
                )
            }

            if (type == DatabaseType.SQLITE) {
                OutlinedTextField(
                    value = filePath,
                    onValueChange = { filePath = it },
                    label = { Text(if (isRu) "Путь к файлу .db / .sqlite" else "Path to .db / .sqlite file") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    HyperButton(
                        onClick = { filePicker.launch(arrayOf("*/*")) },
                        style = HyperButtonStyle.OUTLINED,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isRu) "Выбрать файл" else "Pick file", fontSize = 12.sp)
                    }
                    HyperButton(
                        onClick = {
                            val dbName = name.ifBlank { "my_database_${System.currentTimeMillis() % 1000}" }
                            filePath = viewModel.createNewSqliteFile(dbName)
                            if (name.isBlank()) name = dbName
                            testSuccess = true
                            testMessage = if (isRu) "Создана пустая БД SQLite" else "Empty SQLite DB created"
                        },
                        style = HyperButtonStyle.OUTLINED,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp)
                    ) {
                        Text(if (isRu) "Создать новую" else "Create new", fontSize = 12.sp)
                    }
                }
                HyperButton(
                    onClick = {
                        filePath = viewModel.createDemoSqliteFile()
                        if (name.isBlank()) name = "Demo Shop (SQLite)"
                        testSuccess = true
                        testMessage = if (isRu) "Подключена демо-база Demo Shop" else "Demo Shop SQLite DB ready"
                    },
                    style = HyperButtonStyle.TONAL,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(if (isRu) "Использовать встроенную Demo Shop БД" else "Use built-in Demo Shop DB", fontSize = 12.sp)
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = { Text(if (isRu) "Хост / IP" else "Host / IP") },
                        isError = hostError,
                        supportingText = if (hostError) {
                            { Text(if (isRu) "Укажите хост" else "Host required", fontSize = 10.sp) }
                        } else null,
                        singleLine = true,
                        modifier = Modifier.weight(2f)
                    )
                    OutlinedTextField(
                        value = port,
                        onValueChange = { port = it.filter { ch -> ch.isDigit() } },
                        label = { Text(if (isRu) "Порт" else "Port") },
                        isError = portError,
                        supportingText = if (portError) {
                            { Text("1–65535", fontSize = 10.sp) }
                        } else null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.weight(1f)
                    )
                }

                OutlinedTextField(
                    value = database,
                    onValueChange = { database = it },
                    label = { Text(if (isRu) "База данных (необязательно)" else "Database (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(if (isRu) "Пользователь" else "Username") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text(if (isRu) "Пароль (шифруется в Keystore)" else "Password (Keystore encrypted)") },
                    singleLine = true,
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                        imeAction = if (useSsh) ImeAction.Next else ImeAction.Done
                    ),
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                contentDescription = if (passwordVisible) (if (isRu) "Скрыть" else "Hide") else (if (isRu) "Показать" else "Show")
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Checkbox(
                        checked = useSsl,
                        onCheckedChange = { checked ->
                            useSsl = checked
                            if (checked && sslMode == SslMode.DISABLE) {
                                sslMode = SslMode.VERIFY_FULL
                            }
                        }
                    )
                    Text("SSL / TLS", fontSize = 13.sp, color = IdeColors.OnSurface)
                    Spacer(Modifier.width(12.dp))
                    Checkbox(checked = useSsh, onCheckedChange = { useSsh = it })
                    Text(if (isRu) "SSH-туннель" else "SSH Tunnel", fontSize = 13.sp, color = IdeColors.OnSurface)
                }

                if (useSsl) {
                    Text(if (isRu) "Режим TLS / SSL" else "TLS / SSL Mode", fontSize = 11.sp, color = IdeColors.OnSurfaceMuted)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(SslMode.REQUIRE, SslMode.VERIFY_CA, SslMode.VERIFY_FULL).forEach { mode ->
                            HyperChip(
                                selected = sslMode == mode,
                                onClick = { sslMode = mode },
                                label = mode.pgValue,
                                activeColor = if (mode == SslMode.VERIFY_FULL) IdeColors.Success else IdeColors.Primary,
                                fontSizeSp = 10.5f
                            )
                        }
                    }
                    if (sslMode == SslMode.REQUIRE || sslMode == SslMode.PREFER) {
                        Text(
                            text = if (isRu) {
                                "⚠ Режим ${sslMode.pgValue} не проверяет сертификат сервера (риск MitM). Рекомендуется verify-full."
                            } else {
                                "⚠ ${sslMode.pgValue} does not verify server certificate (MitM risk). verify-full is recommended."
                            },
                            color = IdeColors.Warning,
                            fontSize = 11.sp
                        )
                    }
                } else {
                    Text(
                        text = if (isRu) {
                            "⚠ SSL/TLS отключён: учётные данные и запросы передаются без шифрования (используйте только в локальной сети или через SSH-туннель)."
                        } else {
                            "⚠ SSL/TLS disabled: credentials and queries travel unencrypted (use only on trusted LAN or via SSH tunnel)."
                        },
                        color = IdeColors.Warning,
                        fontSize = 11.sp
                    )
                }

                if (type == DatabaseType.MSSQL) {
                    if (useSsl && sslMode == SslMode.VERIFY_FULL) {
                        Text(
                            text = if (isRu) {
                                "ℹ jTDS проверяет цепочку CA через TLS (ssl=authenticate)."
                            } else {
                                "ℹ jTDS validates the CA chain over TLS (ssl=authenticate)."
                            },
                            color = IdeColors.OnSurfaceMuted,
                            fontSize = 11.sp
                        )
                    }
                    Text(
                        text = if (isRu) {
                            "⚠ Драйвер jTDS (MSSQL) не проверяет имя хоста в TLS-сертификате — для внешних сетей рекомендуется SSH-туннель."
                        } else {
                            "⚠ jTDS (MSSQL) does not verify the TLS certificate hostname — SSH tunnel is recommended for external networks."
                        },
                        color = IdeColors.Warning,
                        fontSize = 11.sp
                    )
                }

                if (useSsh) {
                    HorizontalDivider(color = IdeColors.Border)
                    Text(
                        if (isRu) "Настройки SSH-туннеля" else "SSH Tunnel Settings",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = IdeColors.Primary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = sshHost,
                            onValueChange = { sshHost = it },
                            label = { Text(if (isRu) "SSH Хост" else "SSH Host") },
                            isError = sshHostError,
                            supportingText = if (sshHostError) {
                                { Text(if (isRu) "Укажите SSH хост" else "SSH host required", fontSize = 10.sp) }
                            } else null,
                            singleLine = true,
                            modifier = Modifier.weight(2f)
                        )
                        OutlinedTextField(
                            value = sshPort,
                            onValueChange = { sshPort = it.filter { ch -> ch.isDigit() } },
                            label = { Text(if (isRu) "Порт" else "Port") },
                            isError = sshPortError,
                            supportingText = if (sshPortError) {
                                { Text("1–65535", fontSize = 10.sp) }
                            } else null,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = sshUsername,
                        onValueChange = { sshUsername = it },
                        label = { Text(if (isRu) "SSH Пользователь" else "SSH User") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = sshPassword,
                        onValueChange = { sshPassword = it },
                        label = { Text(if (isRu) "SSH Пароль / Passphrase" else "SSH Password / Passphrase") },
                        singleLine = true,
                        visualTransformation = if (sshPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Next
                        ),
                        trailingIcon = {
                            IconButton(onClick = { sshPasswordVisible = !sshPasswordVisible }) {
                                Icon(
                                    imageVector = if (sshPasswordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (sshPasswordVisible) (if (isRu) "Скрыть" else "Hide") else (if (isRu) "Показать" else "Show")
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = sshPrivateKey,
                        onValueChange = { sshPrivateKey = it },
                        label = { Text(if (isRu) "Приватный ключ PEM/OpenSSH (опционально)" else "Private key PEM/OpenSSH (optional)") },
                        maxLines = 4,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Password,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Default
                        ),
                        textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            testMessage?.let { msg ->
                val color = if (testSuccess) IdeColors.Success else IdeColors.Error
                Surface(
                    color = color.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                ) {
                    Text(
                        text = msg,
                        color = color,
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            HyperButton(
                enabled = !testing && isFormValid,
                style = HyperButtonStyle.OUTLINED,
                active = testing,
                onClick = {
                    if (!isFormValid) {
                        testSuccess = false
                        testMessage = when {
                            hostError -> if (isRu) "Укажите хост / IP сервера" else "Enter server host / IP"
                            portError -> if (isRu) "Порт должен быть от 1 до 65535" else "Port must be 1–65535"
                            sshHostError -> if (isRu) "Укажите SSH хост" else "Enter SSH host"
                            sshPortError -> if (isRu) "SSH порт должен быть от 1 до 65535" else "SSH port must be 1–65535"
                            else -> if (isRu) "Проверьте поля подключения" else "Check connection fields"
                        }
                        return@HyperButton
                    }
                    testing = true
                    val target = if (isSqlite) filePath.substringAfterLast('/') else "$host:$port"
                    testMessage = if (isRu) "Подключение к $target..." else "Connecting to $target..."
                    testSuccess = true
                    viewModel.testConnection(buildConfig()) { res ->
                        testing = false
                        res.onSuccess { version ->
                            testSuccess = true
                            testMessage = if (isRu) "✓ Успешно: $version" else "✓ Connected: $version"
                        }.onFailure { err ->
                            testSuccess = false
                            val ruNow = viewModel.uiState.value.settings.language == AppLanguage.RU
                            val msg = err.localizedMessage ?: if (ruNow) "Ошибка подключения" else "Connection error"
                            val cause = err.cause?.localizedMessage
                            val extra = if (!cause.isNullOrBlank() && cause != msg) {
                                (if (ruNow) "\nПричина: " else "\nCause: ") + cause
                            } else ""
                            testMessage = "✕ $msg$extra"
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                if (testing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(str.testing, fontSize = 12.sp)
                } else {
                    Text(str.testConnection, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
        ) {
            HyperButton(
                onClick = onDismiss,
                style = HyperButtonStyle.TONAL
            ) {
                Text(str.cancel, fontSize = 12.sp)
            }
            HyperButton(
                onClick = { onSave(buildConfig()) },
                enabled = isFormValid,
                style = HyperButtonStyle.FILLED
            ) {
                Text(str.save, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
