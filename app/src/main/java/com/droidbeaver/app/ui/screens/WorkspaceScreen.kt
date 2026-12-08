package com.droidbeaver.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbeaver.app.model.AuditActionType
import com.droidbeaver.app.model.EnvironmentTag
import com.droidbeaver.app.ui.AppUiState
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.OpenWorkspaceTab
import com.droidbeaver.app.ui.WorkspaceTab
import com.droidbeaver.app.ui.theme.IdeColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(
    state: AppUiState,
    viewModel: MainViewModel
) {
    val active = state.activeConnection ?: return
    var showSettingsDialog by remember { mutableStateOf(false) }
    var showAuditDialog by remember { mutableStateOf(false) }

    BackHandler(enabled = true) {
        when (state.currentTab) {
            WorkspaceTab.DATA, WorkspaceTab.SQL, WorkspaceTab.ER_DIAGRAM ->
                viewModel.selectWorkspaceSection(WorkspaceTab.NAVIGATOR)
            WorkspaceTab.NAVIGATOR -> viewModel.disconnect()
        }
    }

    Scaffold(
        containerColor = IdeColors.Background,
        topBar = {
            Column {
                // Colored Environment Strip (PROD / STAGING / DEV / LOCAL / READ-ONLY)
                if (active.envTag != EnvironmentTag.NONE || active.readOnly) {
                    val stripColor = if (active.envTag != EnvironmentTag.NONE) {
                        Color(active.envTag.colorHex)
                    } else {
                        IdeColors.Warning
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(stripColor)
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        val parts = buildList {
                            if (active.envTag != EnvironmentTag.NONE) add(active.envTag.label)
                            if (active.readOnly) add("READ-ONLY (ТОЛЬКО ЧТЕНИЕ)")
                        }
                        Text(
                            text = parts.joinToString(" • "),
                            color = Color.White,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.sp
                        )
                    }
                }

                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = IdeColors.Surface,
                        titleContentColor = IdeColors.OnSurface
                    ),
                    windowInsets = if (active.envTag != EnvironmentTag.NONE || active.readOnly) {
                        WindowInsets(0, 0, 0, 0)
                    } else {
                        TopAppBarDefaults.windowInsets
                    },
                    navigationIcon = {
                        IconButton(onClick = { viewModel.disconnect() }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Отключиться",
                                tint = IdeColors.OnSurface
                            )
                        }
                    },
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(IdeColors.Success)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = active.name,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 15.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${active.type.displayName} • ${active.subtitle()}",
                                    color = IdeColors.OnSurfaceMuted,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    },
                    actions = {
                        if (state.hasUndoableAction) {
                            IconButton(onClick = { viewModel.undoLastAction() }) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Undo,
                                    contentDescription = "Откатить последнее действие",
                                    tint = IdeColors.Warning
                                )
                            }
                        }
                        IconButton(onClick = { showAuditDialog = true }) {
                            Icon(
                                Icons.Default.History,
                                contentDescription = "Аудит-журнал и откат",
                                tint = if (state.auditLog.isNotEmpty()) IdeColors.Primary else IdeColors.OnSurfaceMuted
                            )
                        }
                        IconButton(onClick = { showSettingsDialog = true }) {
                            Icon(Icons.Default.Settings, contentDescription = "Настройки", tint = IdeColors.OnSurface)
                        }
                    }
                )

                // Import progress banner
                state.importProgress?.let { progress ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(IdeColors.PrimaryContainer)
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        Text(progress, color = IdeColors.OnSurface, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(4.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = IdeColors.Primary)
                    }
                }

                // Multi-Tab Strip
                if (state.openTabs.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(IdeColors.Background)
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        state.openTabs.forEach { tab ->
                            val isSelected = tab.id == state.activeTabId &&
                                (state.currentTab == WorkspaceTab.DATA || state.currentTab == WorkspaceTab.SQL)
                            val bg = if (isSelected) IdeColors.PrimaryContainer else IdeColors.Surface
                            val border = if (isSelected) IdeColors.Primary else IdeColors.Border
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(bg)
                                    .border(1.dp, border, RoundedCornerShape(8.dp))
                                    .clickable { viewModel.selectOpenTab(tab.id) }
                                    .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = if (tab is OpenWorkspaceTab.TableTab) Icons.Default.TableChart else Icons.Default.Code,
                                    contentDescription = null,
                                    tint = if (tab is OpenWorkspaceTab.TableTab) IdeColors.Primary else IdeColors.Success,
                                    modifier = Modifier.size(13.dp)
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = tab.title,
                                    color = IdeColors.OnSurface,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    maxLines = 1
                                )
                                Spacer(Modifier.width(4.dp))
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Закрыть вкладку",
                                    tint = IdeColors.OnSurfaceMuted,
                                    modifier = Modifier
                                        .size(15.dp)
                                        .clickable { viewModel.closeOpenTab(tab.id) }
                                )
                            }
                        }

                        Surface(
                            color = IdeColors.Surface,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .border(1.dp, IdeColors.Border, RoundedCornerShape(8.dp))
                                .clickable { viewModel.addNewSqlTab() }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Add, contentDescription = "Новая SQL вкладка", tint = IdeColors.Success, modifier = Modifier.size(14.dp))
                                Text("SQL", fontSize = 11.sp, color = IdeColors.OnSurface)
                            }
                        }
                    }
                    HorizontalDivider(color = IdeColors.Border, thickness = 0.5.dp)
                }
            }
        },
        bottomBar = {
            NavigationBar(
                containerColor = IdeColors.Surface,
                contentColor = IdeColors.OnSurface
            ) {
                NavigationBarItem(
                    selected = state.currentTab == WorkspaceTab.NAVIGATOR,
                    onClick = { viewModel.selectWorkspaceSection(WorkspaceTab.NAVIGATOR) },
                    icon = { Icon(Icons.Default.AccountTree, contentDescription = null) },
                    label = { Text("Навигатор", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = state.currentTab == WorkspaceTab.DATA,
                    onClick = { viewModel.selectWorkspaceSection(WorkspaceTab.DATA) },
                    icon = { Icon(Icons.Default.TableChart, contentDescription = null) },
                    label = { Text("Таблица", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = state.currentTab == WorkspaceTab.SQL,
                    onClick = { viewModel.selectWorkspaceSection(WorkspaceTab.SQL) },
                    icon = { Icon(Icons.Default.Code, contentDescription = null) },
                    label = { Text("SQL", fontSize = 10.sp) }
                )
                NavigationBarItem(
                    selected = state.currentTab == WorkspaceTab.ER_DIAGRAM,
                    onClick = { viewModel.selectWorkspaceSection(WorkspaceTab.ER_DIAGRAM) },
                    icon = { Icon(Icons.Default.Hub, contentDescription = null) },
                    label = { Text("ER-схема", fontSize = 10.sp) }
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (state.currentTab) {
                WorkspaceTab.NAVIGATOR -> NavigatorTab(state = state, viewModel = viewModel)
                WorkspaceTab.DATA -> TableDataTab(state = state, viewModel = viewModel)
                WorkspaceTab.SQL -> SqlEditorTab(state = state, viewModel = viewModel)
                WorkspaceTab.ER_DIAGRAM -> ErDiagramTab(state = state, viewModel = viewModel)
            }

            state.statusBanner?.let { banner ->
                Snackbar(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(12.dp),
                    containerColor = IdeColors.SurfaceVariant,
                    contentColor = IdeColors.OnSurface,
                    action = {
                        Row {
                            if (state.hasUndoableAction && banner.contains("↩")) {
                                TextButton(onClick = { viewModel.undoLastAction() }) {
                                    Text("Откатить", color = IdeColors.Warning)
                                }
                            }
                            TextButton(onClick = { viewModel.clearBanner() }) {
                                Text("OK", color = IdeColors.Primary)
                            }
                        }
                    }
                ) {
                    Text(banner, fontSize = 12.sp)
                }
            }
        }
    }

    // Audit Log & Rollback Dialog
    if (showAuditDialog) {
        val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
        AlertDialog(
            onDismissRequest = { showAuditDialog = false },
            containerColor = IdeColors.Surface,
            title = { Text("Аудит-журнал и откат (${state.auditLog.size})", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                if (state.auditLog.isEmpty()) {
                    Text("Изменений в этой сессии пока не было.", color = IdeColors.OnSurfaceMuted, fontSize = 13.sp)
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 400.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(state.auditLog, key = { it.id }) { entry ->
                            val badgeColor = when (entry.action) {
                                AuditActionType.DELETE -> IdeColors.Error
                                AuditActionType.UPDATE -> IdeColors.Warning
                                AuditActionType.INSERT -> IdeColors.Success
                            }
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
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(
                                                entry.action.name,
                                                color = badgeColor,
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                timeFmt.format(Date(entry.timestamp)),
                                                color = IdeColors.OnSurfaceMuted,
                                                fontSize = 10.sp
                                            )
                                            if (entry.reverted) {
                                                Text("ОТКАЧЕНО", color = IdeColors.Success, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            entry.summary,
                                            color = IdeColors.OnSurface,
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    if (!entry.reverted) {
                                        TextButton(onClick = { viewModel.undoAuditEntry(entry.id) }) {
                                            Text("Откатить", color = IdeColors.Warning, fontSize = 12.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showAuditDialog = false }) { Text("Закрыть") }
            }
        )
    }

    if (showSettingsDialog) {
        AlertDialog(
            onDismissRequest = { showSettingsDialog = false },
            containerColor = IdeColors.Surface,
            title = { Text("Настройки интерфейса", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Тёмная тема IDE", modifier = Modifier.weight(1f), color = IdeColors.OnSurface)
                        Switch(
                            checked = state.settings.darkTheme,
                            onCheckedChange = { viewModel.toggleDarkTheme() }
                        )
                    }
                    Text(
                        "Размер шрифта таблицы и SQL: ${state.settings.fontSizeSp} sp",
                        color = IdeColors.OnSurface,
                        fontSize = 13.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(10, 12, 14, 16).forEach { sp ->
                            FilterChip(
                                selected = state.settings.fontSizeSp == sp,
                                onClick = { viewModel.setFontSize(sp) },
                                label = { Text("${sp}sp", fontSize = 12.sp) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSettingsDialog = false }) { Text("Готово") }
            }
        )
    }
}
