package com.droidbeaver.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbeaver.app.data.ConnectionUriParser
import com.droidbeaver.app.model.ConnectionConfig
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.EnvironmentTag
import com.droidbeaver.app.ui.AppUiState
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.components.SecureDialogWindow
import com.droidbeaver.app.ui.components.SshHostKeyPromptDialog
import com.droidbeaver.app.ui.components.TripleConfirmDeleteDialog
import com.droidbeaver.app.ui.theme.IdeColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConnectionsScreen(
    state: AppUiState,
    viewModel: MainViewModel
) {
    val str = L10n
    var editingConfig by remember { mutableStateOf<ConnectionConfig?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<ConnectionConfig?>(null) }
    var showSecurityDialog by remember { mutableStateOf(false) }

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
                    IconButton(onClick = { showSecurityDialog = true }) {
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = str.securityLockTitle,
                            tint = if (state.settings.lockEnabled) IdeColors.Success else IdeColors.OnSurfaceMuted
                        )
                    }
                    IconButton(onClick = { viewModel.openSettings() }) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = str.settings,
                            tint = IdeColors.OnSurface
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = {
                    editingConfig = null
                    showEditor = true
                },
                containerColor = IdeColors.Primary,
                contentColor = Color.White,
                icon = { Icon(Icons.Default.Add, contentDescription = null) },
                text = { Text(str.newConnection) }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            if (state.isConnecting) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth(),
                    color = IdeColors.Primary
                )
            }

            state.connectionError?.let { err ->
                Surface(
                    color = IdeColors.Error.copy(alpha = 0.16f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp)
                        .clip(RoundedCornerShape(8.dp))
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
                        TextButton(onClick = { viewModel.clearBanner() }) {
                            Text(str.ok)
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
                        ConnectionCard(
                            config = conn,
                            onConnect = { viewModel.connect(conn) },
                            onEdit = {
                                editingConfig = conn
                                showEditor = true
                            },
                            onDelete = { deleteCandidate = conn }
                        )
                    }
                }
            }
        }
    }

    if (showEditor) {
        ConnectionEditorDialog(
            initial = editingConfig,
            screenProtection = state.settings.screenProtection,
            viewModel = viewModel,
            onDismiss = { showEditor = false },
            onSave = { saved ->
                viewModel.saveConnection(saved)
                showEditor = false
            }
        )
    }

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

    if (showSecurityDialog) {
        var lockEnabled by remember { mutableStateOf(state.settings.lockEnabled) }
        var pinCode by remember { mutableStateOf(state.settings.pinCode) }
        AlertDialog(
            onDismissRequest = { showSecurityDialog = false },
            containerColor = IdeColors.Surface,
            title = {
                SecureDialogWindow(state.settings.screenProtection)
                Text(str.securityLockTitle, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(str.requireUnlockOnStart, modifier = Modifier.weight(1f), fontSize = 13.sp)
                        Switch(checked = lockEnabled, onCheckedChange = { lockEnabled = it })
                    }
                    OutlinedTextField(
                        value = pinCode,
                        onValueChange = { pinCode = it.filter { ch -> ch.isDigit() }.take(8) },
                        label = { Text(str.backupPinLabel) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        str.biometricsHint,
                        color = IdeColors.OnSurfaceMuted,
                        fontSize = 11.sp
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.updateAppLock(lockEnabled, pinCode)
                        showSecurityDialog = false
                    }
                ) { Text(str.save) }
            },
            dismissButton = {
                TextButton(onClick = { showSecurityDialog = false }) { Text(str.cancel) }
            }
        )
    }

    state.pendingSshHostKeyPrompt?.let { prompt ->
        SshHostKeyPromptDialog(
            prompt = prompt,
            screenProtection = state.settings.screenProtection,
            onAccept = { viewModel.acceptSshHostKey() },
            onDismiss = { viewModel.dismissSshHostKeyPrompt() }
        )
    }
}

@Composable
private fun ConnectionCard(
    config: ConnectionConfig,
    onConnect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val cardBorder = if (config.envTag != EnvironmentTag.NONE) {
        Color(config.envTag.colorHex)
    } else {
        IdeColors.Border
    }
    Surface(
        color = IdeColors.Surface,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(if (config.envTag != EnvironmentTag.NONE) 1.5.dp else 1.dp, cardBorder, RoundedCornerShape(12.dp))
            .clickable(onClick = onConnect)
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
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(config.type.accentColor).copy(alpha = 0.2f))
                    .border(1.dp, Color(config.type.accentColor).copy(alpha = 0.6f), RoundedCornerShape(8.dp)),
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

            IconButton(onClick = onEdit) {
                Icon(Icons.Default.Edit, contentDescription = "Изменить", tint = IdeColors.OnSurfaceMuted)
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "Удалить", tint = IdeColors.OnSurfaceMuted)
            }
            IconButton(onClick = onConnect) {
                Icon(Icons.Default.PlayArrow, contentDescription = "Подключиться", tint = IdeColors.Success)
            }
            }
        }
    }
}

@Composable
private fun ConnectionEditorDialog(
    initial: ConnectionConfig?,
    screenProtection: Boolean,
    viewModel: MainViewModel,
    onDismiss: () -> Unit,
    onSave: (ConnectionConfig) -> Unit
) {
    val str = L10n
    var type by remember { mutableStateOf(initial?.type ?: DatabaseType.MYSQL) }
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var host by remember { mutableStateOf(initial?.host ?: "127.0.0.1") }
    var port by remember { mutableStateOf((initial?.port ?: type.defaultPort).toString()) }
    var database by remember { mutableStateOf(initial?.database ?: "") }
    var username by remember { mutableStateOf(initial?.username ?: "") }
    var password by remember { mutableStateOf(initial?.password ?: "") }
    var filePath by remember { mutableStateOf(initial?.filePath ?: "") }
    var useSsl by remember { mutableStateOf(initial?.useSsl ?: false) }
    var readOnly by remember { mutableStateOf(initial?.readOnly ?: false) }
    var envTag by remember { mutableStateOf(initial?.envTag ?: EnvironmentTag.NONE) }

    // SSH Tunnel fields
    var useSsh by remember { mutableStateOf(initial?.useSsh ?: false) }
    var sshHost by remember { mutableStateOf(initial?.sshHost ?: "") }
    var sshPort by remember { mutableStateOf((initial?.sshPort ?: 22).toString()) }
    var sshUsername by remember { mutableStateOf(initial?.sshUsername ?: "root") }
    var sshPassword by remember { mutableStateOf(initial?.sshPassword ?: "") }
    var sshPrivateKey by remember { mutableStateOf(initial?.sshPrivateKey ?: "") }

    var testing by remember { mutableStateOf(false) }
    var testMessage by remember { mutableStateOf<String?>(null) }
    var testSuccess by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importSqliteFile(uri) { res ->
                res.onSuccess { path ->
                    filePath = path
                    if (name.isBlank()) name = path.substringAfterLast('/')
                    testSuccess = true
                    testMessage = "Файл импортирован: ${path.substringAfterLast('/')}"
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
        return ConnectionConfig(
            id = initial?.id ?: java.util.UUID.randomUUID().toString(),
            name = name.ifBlank { defaultName },
            type = type,
            host = host.trim(),
            port = port.toIntOrNull() ?: type.defaultPort,
            database = database.trim(),
            username = username.trim(),
            password = password,
            filePath = filePath.trim(),
            useSsl = useSsl,
            readOnly = readOnly,
            envTag = envTag,
            useSsh = useSsh && type != DatabaseType.SQLITE,
            sshHost = sshHost.trim(),
            sshPort = sshPort.toIntOrNull() ?: 22,
            sshUsername = sshUsername.trim(),
            sshPassword = sshPassword,
            sshPrivateKey = sshPrivateKey
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = IdeColors.Surface,
        title = {
            SecureDialogWindow(screenProtection)
            Text(
                text = if (initial == null) str.newConnection else str.editConnection,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            val dialogScroll = rememberScrollState()
            var uriInput by remember { mutableStateOf("") }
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
                    FilledTonalButton(
                        enabled = uriInput.isNotBlank(),
                        onClick = {
                            ConnectionUriParser.parse(uriInput).onSuccess { parsed ->
                                type = parsed.type
                                host = parsed.host
                                port = parsed.port.toString()
                                database = parsed.database
                                username = parsed.username
                                password = parsed.password
                                useSsl = parsed.useSsl
                                if (name.isBlank()) {
                                    name = "${parsed.type.displayName} (${parsed.database.ifBlank { parsed.host }})"
                                }
                                testSuccess = true
                                testMessage = "URI успешно распознан (${parsed.type.displayName})"
                                uriInput = ""
                            }.onFailure { err ->
                                testSuccess = false
                                testMessage = err.localizedMessage
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 10.dp)
                    ) {
                        Text("URI", fontSize = 12.sp)
                    }
                }

                Text("Драйвер СУБД", fontSize = 12.sp, color = IdeColors.OnSurfaceMuted)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    DatabaseType.entries.forEach { dbType ->
                        FilterChip(
                            selected = dbType == type,
                            onClick = {
                                type = dbType
                                if (dbType.defaultPort > 0) port = dbType.defaultPort.toString()
                                testMessage = null
                            },
                            label = { Text(dbType.shortLabel, fontSize = 11.sp) }
                        )
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Название подключения") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Метка окружения и защита", fontSize = 11.sp, color = IdeColors.OnSurfaceMuted)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    EnvironmentTag.entries.forEach { tag ->
                        FilterChip(
                            selected = envTag == tag,
                            onClick = { envTag = tag },
                            label = { Text(if (tag == EnvironmentTag.NONE) "Нет" else tag.label, fontSize = 10.sp) }
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = readOnly, onCheckedChange = { readOnly = it })
                    Text("Режим «Только чтение» (Read-Only / Защита PROD)", fontSize = 12.sp)
                }

                if (type == DatabaseType.SQLITE) {
                    OutlinedTextField(
                        value = filePath,
                        onValueChange = { filePath = it },
                        label = { Text("Путь к файлу .db / .sqlite") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { filePicker.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Выбрать файл", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = {
                                val dbName = name.ifBlank { "my_database_${System.currentTimeMillis() % 1000}" }
                                filePath = viewModel.createNewSqliteFile(dbName)
                                if (name.isBlank()) name = dbName
                                testSuccess = true
                                testMessage = "Создана пустая БД SQLite"
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Создать новую", fontSize = 12.sp)
                        }
                    }
                    TextButton(
                        onClick = {
                            filePath = viewModel.createDemoSqliteFile()
                            if (name.isBlank()) name = "Demo Shop (SQLite)"
                            testSuccess = true
                            testMessage = "Подключена демо-база Demo Shop"
                        }
                    ) {
                        Text("Использовать встроенную Demo Shop БД", fontSize = 12.sp)
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = host,
                            onValueChange = { host = it },
                            label = { Text("Хост / IP") },
                            singleLine = true,
                            modifier = Modifier.weight(2f)
                        )
                        OutlinedTextField(
                            value = port,
                            onValueChange = { port = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Порт") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f)
                        )
                    }

                    OutlinedTextField(
                        value = database,
                        onValueChange = { database = it },
                        label = { Text("База данных (необязательно)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    OutlinedTextField(
                        value = username,
                        onValueChange = { username = it },
                        label = { Text("Пользователь") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    var passwordVisible by remember { mutableStateOf(false) }
                    OutlinedTextField(
                        value = password,
                        onValueChange = { password = it },
                        label = { Text("Пароль (шифруется в Keystore)") },
                        singleLine = true,
                        visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            IconButton(onClick = { passwordVisible = !passwordVisible }) {
                                Icon(
                                    imageVector = if (passwordVisible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                    contentDescription = if (passwordVisible) "Скрыть" else "Показать"
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Checkbox(checked = useSsl, onCheckedChange = { useSsl = it })
                        Text("SSL / TLS", fontSize = 13.sp)
                        Spacer(Modifier.width(12.dp))
                        Checkbox(checked = useSsh, onCheckedChange = { useSsh = it })
                        Text("SSH-туннель", fontSize = 13.sp)
                    }

                    if (useSsh) {
                        HorizontalDivider(color = IdeColors.Border)
                        Text("Настройки SSH-туннеля", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = IdeColors.Primary)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = sshHost,
                                onValueChange = { sshHost = it },
                                label = { Text("SSH Хост") },
                                singleLine = true,
                                modifier = Modifier.weight(2f)
                            )
                            OutlinedTextField(
                                value = sshPort,
                                onValueChange = { sshPort = it.filter { ch -> ch.isDigit() } },
                                label = { Text("Порт") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        OutlinedTextField(
                            value = sshUsername,
                            onValueChange = { sshUsername = it },
                            label = { Text("SSH Пользователь") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = sshPassword,
                            onValueChange = { sshPassword = it },
                            label = { Text("SSH Пароль / Passphrase") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = sshPrivateKey,
                            onValueChange = { sshPrivateKey = it },
                            label = { Text("Приватный ключ PEM/OpenSSH (опционально)") },
                            maxLines = 4,
                            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                testMessage?.let { msg ->
                    val color = if (testSuccess) IdeColors.Success else IdeColors.Error
                    Surface(
                        color = color.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, color.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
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

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedButton(
                        enabled = !testing,
                        onClick = {
                            if (type != DatabaseType.SQLITE && host.isBlank()) {
                                testSuccess = false
                                testMessage = "Укажите хост / IP сервера"
                                return@OutlinedButton
                            }
                            testing = true
                            testMessage = "Подключение к ${if (type == DatabaseType.SQLITE) filePath.substringAfterLast('/') else "$host:$port"}..."
                            testSuccess = true
                            viewModel.testConnection(buildConfig()) { res ->
                                testing = false
                                res.onSuccess { version ->
                                    testSuccess = true
                                    testMessage = "✓ Успешно: $version"
                                }.onFailure { err ->
                                    testSuccess = false
                                    val msg = err.localizedMessage ?: "Ошибка подключения"
                                    val cause = err.cause?.localizedMessage
                                    val extra = if (!cause.isNullOrBlank() && cause != msg) "\nПричина: $cause" else ""
                                    testMessage = "✕ ${err::class.java.simpleName}: $msg$extra"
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
                            Text(str.testing)
                        } else {
                            Text(str.testConnection)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(buildConfig()) },
                enabled = (type != DatabaseType.SQLITE || filePath.isNotBlank())
            ) {
                Text("Сохранить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Отмена")
            }
        }
    )
}
