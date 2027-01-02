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
import androidx.compose.material.icons.filled.Memory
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
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.OpenWorkspaceTab
import com.droidbeaver.app.ui.WorkspaceTab
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import com.droidbeaver.app.ui.components.HyperButton
import com.droidbeaver.app.ui.components.HyperButtonStyle
import com.droidbeaver.app.ui.components.HyperIconButton
import com.droidbeaver.app.ui.components.HyperMorphSheet
import com.droidbeaver.app.ui.components.LiquidFlowConfirmButton
import com.droidbeaver.app.ui.components.LocalLiquidFlowController
import com.droidbeaver.app.ui.components.SshHostKeyPromptDialog
import com.droidbeaver.app.ui.components.hyperAnchor
import com.droidbeaver.app.ui.components.hyperTactile
import com.droidbeaver.app.ui.components.rememberHyperAnchor
import com.droidbeaver.app.ui.theme.IdeColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(
    state: AppUiState,
    viewModel: MainViewModel,
    isPreviewOnly: Boolean = false
) {
    val active = state.activeConnection ?: return
    val str = L10n
    var showAuditDialog by remember { mutableStateOf(false) }
    val auditAnchor = rememberHyperAnchor()
    val liquidController = LocalLiquidFlowController.current

    LaunchedEffect(state.currentTab, isPreviewOnly) {
        if (!isPreviewOnly) {
            liquidController?.dismissImmediate()
        }
    }

    BackHandler(enabled = !isPreviewOnly && state.currentTab != WorkspaceTab.NAVIGATOR) {
        viewModel.selectWorkspaceSection(WorkspaceTab.NAVIGATOR)
    }

    Scaffold(
        containerColor = IdeColors.Background,
        snackbarHost = {
            state.statusBanner?.let { banner ->
                val undoId = state.bannerUndoEntryId
                Snackbar(
                    modifier = Modifier.padding(12.dp),
                    containerColor = IdeColors.SurfaceVariant,
                    contentColor = IdeColors.OnSurface,
                    action = {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (undoId != null) {
                                HyperButton(
                                    onClick = { viewModel.undoAuditEntry(undoId) },
                                    style = HyperButtonStyle.TONAL,
                                    active = true,
                                    accentColor = IdeColors.Warning,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(str.undo, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            HyperButton(
                                onClick = { viewModel.clearBanner() },
                                style = HyperButtonStyle.TONAL,
                                accentColor = IdeColors.Primary,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(str.ok, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                ) {
                    Text(banner, fontSize = 12.sp)
                }
            }
        },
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
                            if (active.readOnly) add(str.readOnlyBanner)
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
                        Box(modifier = Modifier.padding(start = 6.dp)) {
                            LiquidFlowConfirmButton(
                                title = str.disconnectConfirmTitle,
                                description = "${active.name}\n${str.disconnectConfirmDesc}",
                                confirmLabel = str.disconnect,
                                cancelLabel = str.cancel,
                                onConfirm = { viewModel.disconnect() },
                                icon = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = str.disconnect,
                                inactiveTint = IdeColors.OnSurface,
                                activeColor = IdeColors.Error,
                                size = 36.dp,
                                iconSize = 20.dp,
                                preferAlignEnd = false,
                                preferAbove = false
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
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(end = 8.dp)
                        ) {
                            if (state.hasUndoableAction) {
                                HyperIconButton(
                                    icon = Icons.AutoMirrored.Filled.Undo,
                                    contentDescription = str.undo,
                                    onClick = { viewModel.undoLastAction() },
                                    active = true,
                                    activeColor = IdeColors.Warning,
                                    size = 36.dp
                                )
                            }
                            BadgedBox(
                                modifier = Modifier.hyperAnchor(auditAnchor),
                                badge = {
                                    if (state.auditLog.isNotEmpty()) {
                                        Badge(
                                            containerColor = IdeColors.Primary,
                                            contentColor = Color.White
                                        ) {
                                            Text(
                                                text = if (state.auditLog.size > 99) "99+" else state.auditLog.size.toString(),
                                                fontSize = 9.sp
                                            )
                                        }
                                    }
                                }
                            ) {
                                HyperIconButton(
                                    icon = Icons.Default.History,
                                    contentDescription = str.auditLogTitle,
                                    onClick = { showAuditDialog = true },
                                    active = showAuditDialog || state.auditLog.isNotEmpty(),
                                    activeColor = IdeColors.Primary,
                                    size = 36.dp,
                                    iconSize = 19.dp
                                )
                            }
                            val settingsAnchor = rememberHyperAnchor()
                            HyperIconButton(
                                icon = Icons.Default.Settings,
                                contentDescription = str.settings,
                                modifier = Modifier.hyperAnchor(settingsAnchor),
                                onClick = {
                                    com.droidbeaver.app.ui.components.HyperScreenMorph.lastSourceBounds = settingsAnchor.boundsInRoot
                                    com.droidbeaver.app.ui.components.HyperScreenMorph.lastSourceColor = null
                                    viewModel.openSettings()
                                },
                                size = 36.dp
                            )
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
                            .padding(horizontal = 6.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        state.openTabs.forEach { tab ->
                            key(tab.id) {
                                val isSelected = tab.id == state.activeTabId &&
                                    (state.currentTab == WorkspaceTab.DATA || state.currentTab == WorkspaceTab.SQL)
                                val bg by animateColorAsState(
                                    targetValue = if (isSelected) IdeColors.PrimaryContainer else IdeColors.Surface,
                                    animationSpec = tween(200),
                                    label = "tabBg"
                                )
                                val border by animateColorAsState(
                                    targetValue = if (isSelected) IdeColors.Primary else IdeColors.Border,
                                    animationSpec = tween(200),
                                    label = "tabBorder"
                                )
                                val tabShape = RoundedCornerShape(10.dp)
                                Row(
                                    modifier = Modifier
                                        .heightIn(min = 32.dp)
                                        .hyperTactile(pressedScale = 0.95f, maxTiltDeg = 10f, glowShape = tabShape)
                                        .background(bg, tabShape)
                                        .border(if (isSelected) 1.25.dp else 1.dp, border, tabShape)
                                        .clip(tabShape)
                                        .clickable { viewModel.selectOpenTab(tab.id) }
                                        .padding(start = 9.dp, end = 2.dp),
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
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 140.dp)
                                    )
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .clickable { viewModel.closeOpenTab(tab.id) },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = str.close,
                                            tint = IdeColors.OnSurfaceMuted,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                        }

                        val addSqlShape = RoundedCornerShape(10.dp)
                        Surface(
                            color = IdeColors.Surface,
                            shape = addSqlShape,
                            modifier = Modifier
                                .hyperTactile(pressedScale = 0.95f, maxTiltDeg = 10f, glowColor = IdeColors.Success, glowShape = addSqlShape)
                                .border(1.dp, IdeColors.Border, addSqlShape)
                                .clip(addSqlShape)
                                .clickable { viewModel.addNewSqlTab() }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Add, contentDescription = str.openNewSqlTab, tint = IdeColors.Success, modifier = Modifier.size(14.dp))
                                Text("SQL", fontSize = 11.sp, color = IdeColors.OnSurface, fontWeight = FontWeight.Medium)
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
                    label = { Text(str.navNavigator, fontSize = 10.sp) },
                    modifier = Modifier.hyperTactile(pressedScale = 0.92f, maxTiltDeg = 8f, glowColor = IdeColors.Primary)
                )
                NavigationBarItem(
                    selected = state.currentTab == WorkspaceTab.DATA,
                    onClick = { viewModel.selectWorkspaceSection(WorkspaceTab.DATA) },
                    icon = { Icon(Icons.Default.TableChart, contentDescription = null) },
                    label = { Text(str.navTable, fontSize = 10.sp) },
                    modifier = Modifier.hyperTactile(pressedScale = 0.92f, maxTiltDeg = 8f, glowColor = IdeColors.Primary)
                )
                NavigationBarItem(
                    selected = state.currentTab == WorkspaceTab.SQL,
                    onClick = { viewModel.selectWorkspaceSection(WorkspaceTab.SQL) },
                    icon = { Icon(Icons.Default.Code, contentDescription = null) },
                    label = { Text(str.navSql, fontSize = 10.sp) },
                    modifier = Modifier.hyperTactile(pressedScale = 0.92f, maxTiltDeg = 8f, glowColor = IdeColors.Primary)
                )
                NavigationBarItem(
                    selected = state.currentTab == WorkspaceTab.ER_DIAGRAM,
                    onClick = { viewModel.selectWorkspaceSection(WorkspaceTab.ER_DIAGRAM) },
                    icon = { Icon(Icons.Default.Hub, contentDescription = null) },
                    label = { Text(str.navEr, fontSize = 10.sp) },
                    modifier = Modifier.hyperTactile(pressedScale = 0.92f, maxTiltDeg = 8f, glowColor = IdeColors.Primary)
                )
                NavigationBarItem(
                    selected = state.currentTab == WorkspaceTab.MONITOR,
                    onClick = { viewModel.selectWorkspaceSection(WorkspaceTab.MONITOR) },
                    icon = { Icon(Icons.Default.Memory, contentDescription = null) },
                    label = { Text(str.navMonitor, fontSize = 10.sp) },
                    modifier = Modifier.hyperTactile(pressedScale = 0.92f, maxTiltDeg = 8f, glowColor = IdeColors.Primary)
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
                WorkspaceTab.MONITOR -> ServerMonitorTab(state = state, viewModel = viewModel)
            }
        }
    }

    // Audit Log & Rollback Half-Screen Expandable Morph Sheet
    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    HyperMorphSheet(
        visible = showAuditDialog,
        onDismissRequest = { showAuditDialog = false },
        title = "${str.auditLogTitle} (${state.auditLog.size})",
        anchor = auditAnchor,
        heightFraction = 0.58f,
        expandable = true,
        screenProtection = state.settings.screenProtection
    ) {
        if (state.auditLog.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(str.auditEmpty, color = IdeColors.OnSurfaceMuted, fontSize = 13.sp)
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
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
                                        Text(str.reverted, color = IdeColors.Success, fontSize = 10.sp, fontWeight = FontWeight.Bold)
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
                                HyperButton(
                                    onClick = { viewModel.undoAuditEntry(entry.id) },
                                    style = HyperButtonStyle.TONAL,
                                    active = true,
                                    accentColor = IdeColors.Warning,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text(str.undo, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            }
        }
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
