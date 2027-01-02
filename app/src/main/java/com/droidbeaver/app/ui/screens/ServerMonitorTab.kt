package com.droidbeaver.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbeaver.app.model.DeleteConfirmMode
import com.droidbeaver.app.model.ServerProcessInfo
import com.droidbeaver.app.ui.AppUiState
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.LocalAppStrings
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.RuStrings
import com.droidbeaver.app.ui.components.HyperButton
import com.droidbeaver.app.ui.components.HyperButtonStyle
import com.droidbeaver.app.ui.components.HyperIconButton
import com.droidbeaver.app.ui.components.LiquidFlowConfirmButton
import com.droidbeaver.app.ui.components.LiquidFlowMenuButton
import com.droidbeaver.app.ui.components.LiquidGlassChip
import com.droidbeaver.app.ui.components.LiquidMenuEntry
import com.droidbeaver.app.ui.components.LocalLiquidFlowController
import com.droidbeaver.app.ui.components.TripleConfirmDeleteDialog
import com.droidbeaver.app.ui.theme.IdeColors
import kotlinx.coroutines.delay
import java.util.Locale

@Composable
fun ServerMonitorTab(
    state: AppUiState,
    viewModel: MainViewModel
) {
    val str = L10n
    val isRu = LocalAppStrings.current == RuStrings
    val killLabel = if (isRu) "Завершить" else "KILL"
    var killCandidate by remember { mutableStateOf<ServerProcessInfo?>(null) }
    val hasActiveLiquidPopup = LocalLiquidFlowController.current?.activeSession != null
    val isRefreshPaused = killCandidate != null || hasActiveLiquidPopup

    LaunchedEffect(state.monitorAutoRefreshSec, isRefreshPaused) {
        val sec = state.monitorAutoRefreshSec
        if (sec > 0 && !isRefreshPaused) {
            while (true) {
                delay(sec * 1000L)
                viewModel.loadServerMonitor()
            }
        }
    }

    val monitor = state.serverMonitor
    val keyedProcesses = remember(monitor?.processes) {
        val seen = hashMapOf<String, Int>()
        monitor?.processes.orEmpty().map { proc ->
            val base = proc.id.ifBlank { "${proc.user}@${proc.host}:${proc.db}:${proc.query.hashCode()}" }
            val count = seen.getOrDefault(base, 0)
            seen[base] = count + 1
            val key = if (count == 0) "P_$base" else "P_${base}_$count"
            key to proc
        }
    }
    val keyedTables = remember(monitor?.largestTables) {
        val seen = hashMapOf<String, Int>()
        monitor?.largestTables.orEmpty().map { tbl ->
            val base = tbl.tableName
            val count = seen.getOrDefault(base, 0)
            seen[base] = count + 1
            val key = if (count == 0) "T_$base" else "T_${base}_$count"
            key to tbl
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(IdeColors.Background)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(IdeColors.Surface)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(Icons.Default.Memory, contentDescription = null, tint = IdeColors.Primary, modifier = Modifier.size(18.dp))
            Text(
                text = str.serverMonitorTitle,
                color = IdeColors.OnSurface,
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f)
            )
            // Live Auto-Refresh Liquid Flow menu (Off / 5s / 10s / 30s)
            val monLiveLabel = when {
                state.monitorAutoRefreshSec == 0 -> str.autoRefreshOff
                isRu -> "Авто: ${state.monitorAutoRefreshSec}с"
                else -> "Live: ${state.monitorAutoRefreshSec}s"
            }
            LiquidFlowMenuButton(
                entries = listOf(0, 5, 10, 30).map { sec ->
                    val entryLabel = when {
                        sec == 0 -> str.autoRefreshOff
                        isRu -> "Авто: ${sec}с"
                        else -> "Live: ${sec}s"
                    }
                    LiquidMenuEntry.Action(
                        id = "mon_live_$sec",
                        label = entryLabel,
                        checked = state.monitorAutoRefreshSec == sec,
                        tint = if (sec > 0 && state.monitorAutoRefreshSec == sec) IdeColors.Success else null,
                        onClick = { viewModel.setMonitorAutoRefresh(sec) }
                    )
                },
                active = state.monitorAutoRefreshSec > 0,
                activeColor = IdeColors.Success,
                menuWidth = 176.dp,
                preferAlignEnd = true,
                triggerInnerContent = {
                    Text(
                        text = monLiveLabel,
                        color = if (state.monitorAutoRefreshSec > 0) IdeColors.Success else IdeColors.OnSurface,
                        fontSize = 10.5.sp,
                        fontWeight = if (state.monitorAutoRefreshSec > 0) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1
                    )
                },
                trigger = { isOpen ->
                    LiquidGlassChip(
                        label = monLiveLabel,
                        active = state.monitorAutoRefreshSec > 0 || isOpen,
                        activeColor = IdeColors.Success,
                        fontSizeSp = 10.5f
                    )
                }
            )
            HyperIconButton(
                icon = Icons.Default.Refresh,
                contentDescription = str.refresh,
                onClick = { viewModel.loadServerMonitor() },
                size = 34.dp,
                iconSize = 18.dp
            )
        }

        if (state.isLoadingMonitor) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = IdeColors.Primary)
        }

        if (monitor == null && !state.isLoadingMonitor) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.widthIn(max = 360.dp)
                ) {
                    val errorHint = state.connectionError ?: state.statusBanner
                    if (!errorHint.isNullOrBlank()) {
                        val isError = state.connectionError != null
                        Surface(
                            color = if (isError) {
                                IdeColors.Error.copy(alpha = 0.14f)
                            } else {
                                IdeColors.SurfaceVariant.copy(alpha = 0.7f)
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(
                                    1.dp,
                                    if (isError) IdeColors.Error.copy(alpha = 0.45f) else IdeColors.Border,
                                    RoundedCornerShape(12.dp)
                                )
                        ) {
                            Text(
                                text = errorHint,
                                color = if (isError) IdeColors.Error else IdeColors.OnSurface,
                                fontSize = 12.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    } else {
                        Text(
                            text = if (isRu) {
                                "Состояние сервера ещё не загружено"
                            } else {
                                "Server status has not been loaded yet"
                            },
                            color = IdeColors.OnSurfaceMuted,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                    HyperButton(
                        onClick = { viewModel.loadServerMonitor() },
                        style = HyperButtonStyle.FILLED
                    ) {
                        Text(str.loadServerStatus, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        } else if (monitor != null) {
            LazyColumn(
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Summary Card
                item {
                    Surface(
                        color = IdeColors.Surface,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, IdeColors.Border, RoundedCornerShape(14.dp))
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(monitor.serverInfo, color = IdeColors.OnSurface, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            monitor.totalSizeMb?.let { mb ->
                                val sizeText = if (mb >= 1024.0) {
                                    String.format(Locale.US, "%.2f GB", mb / 1024.0)
                                } else {
                                    String.format(Locale.US, "%.2f MB", mb)
                                }
                                Text("${str.totalDbSize}: $sizeText", color = IdeColors.Success, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Text(
                                "${str.monitorProcessesLabel}: ${monitor.processes.size} • ${str.monitorTopTablesLabel}: ${monitor.largestTables.size}",
                                color = IdeColors.OnSurfaceMuted,
                                fontSize = 11.sp
                            )
                        }
                    }
                }

                // Active Processes
                if (keyedProcesses.isNotEmpty()) {
                    item {
                        Text(
                            "${str.activeProcesses} (${keyedProcesses.size})",
                            color = IdeColors.OnSurfaceMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    items(keyedProcesses, key = { it.first }) { (_, proc) ->
                        Surface(
                            color = IdeColors.Surface,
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
                                        "#${proc.id} • ${proc.user}@${proc.host} • ${proc.timeSec}s [${proc.state}]",
                                        color = IdeColors.Primary,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    if (proc.db.isNotBlank()) {
                                        Text("DB: ${proc.db}", color = IdeColors.OnSurfaceMuted, fontSize = 10.sp)
                                    }
                                    if (proc.query.isNotBlank()) {
                                        Text(
                                            proc.query,
                                            color = IdeColors.OnSurface,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (!state.isReadOnly && proc.id.isNotBlank()) {
                                    if (state.settings.deleteConfirmMode == DeleteConfirmMode.SINGLE) {
                                        LiquidFlowConfirmButton(
                                            title = "${str.killProcessTitle} #${proc.id}",
                                            description = "${proc.user}: ${proc.query.take(80)}",
                                            confirmLabel = killLabel,
                                            cancelLabel = str.cancel,
                                            onConfirm = { viewModel.killServerProcess(proc.id) },
                                            icon = Icons.Default.Close,
                                            contentDescription = killLabel,
                                            inactiveTint = IdeColors.Error,
                                            activeColor = IdeColors.Error,
                                            size = 32.dp,
                                            iconSize = 16.dp,
                                            preferAlignEnd = true
                                        )
                                    } else {
                                        HyperIconButton(
                                            icon = Icons.Default.Close,
                                            contentDescription = killLabel,
                                            onClick = { killCandidate = proc },
                                            active = true,
                                            activeColor = IdeColors.Error,
                                            size = 32.dp,
                                            iconSize = 16.dp
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Top Largest Tables
                if (keyedTables.isNotEmpty()) {
                    item {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${str.largestTables} (${keyedTables.size})",
                            color = IdeColors.OnSurfaceMuted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    items(keyedTables, key = { it.first }) { (_, tbl) ->
                        Surface(
                            color = IdeColors.Surface,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, IdeColors.Border, RoundedCornerShape(8.dp))
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.Storage, contentDescription = null, tint = IdeColors.Warning, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(8.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(tbl.tableName, color = IdeColors.OnSurface, fontFamily = FontFamily.Monospace, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    tbl.rowCount?.let { r ->
                                        Text("~$r ${str.rowsWord}", color = IdeColors.OnSurfaceMuted, fontSize = 10.sp)
                                    }
                                }
                                if (tbl.sizeMb > 0.0) {
                                    val lbl = if (tbl.sizeMb >= 1024.0) {
                                        String.format(Locale.US, "%.2f GB", tbl.sizeMb / 1024.0)
                                    } else {
                                        String.format(Locale.US, "%.2f MB", tbl.sizeMb)
                                    }
                                    Text(lbl, color = IdeColors.Primary, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    killCandidate?.let { proc ->
        TripleConfirmDeleteDialog(
            title = "${str.killProcessTitle} #${proc.id}",
            description = "${str.killProcessDescPrefix} #${proc.id} (${proc.user})?\n\n${proc.query.take(120)}",
            confirmMode = state.settings.deleteConfirmMode,
            onConfirmFinal = {
                viewModel.killServerProcess(proc.id)
                killCandidate = null
            },
            onDismiss = { killCandidate = null }
        )
    }
}
