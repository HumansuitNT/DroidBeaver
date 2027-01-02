package com.droidbeaver.app.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbeaver.app.data.DataExporter
import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.data.ExportFormat
import com.droidbeaver.app.model.AppLanguage
import com.droidbeaver.app.model.ColumnInfo
import com.droidbeaver.app.model.ColumnStats
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.DeleteConfirmMode
import com.droidbeaver.app.model.SearchOperator
import com.droidbeaver.app.model.TableType
import com.droidbeaver.app.ui.AppUiState
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.SqlHighlighter
import com.droidbeaver.app.ui.TableSubTab
import com.droidbeaver.app.ui.components.HyperButton
import com.droidbeaver.app.ui.components.HyperButtonStyle
import com.droidbeaver.app.ui.components.HyperChip
import com.droidbeaver.app.ui.components.HyperIconButton
import com.droidbeaver.app.ui.components.HyperMorphDialog
import com.droidbeaver.app.ui.components.LiquidFlowConfirmButton
import com.droidbeaver.app.ui.components.LiquidFlowMenuButton
import com.droidbeaver.app.ui.components.LiquidGlassChip
import com.droidbeaver.app.ui.components.LiquidMenuEntry
import com.droidbeaver.app.ui.components.LocalLiquidFlowController
import com.droidbeaver.app.ui.components.TripleConfirmDeleteDialog
import com.droidbeaver.app.ui.components.hyperAnchor
import com.droidbeaver.app.ui.components.rememberHyperAnchor
import com.droidbeaver.app.ui.theme.IdeColors
import com.droidbeaver.app.ui.theme.LocalIdePalette
import kotlinx.coroutines.delay

@Composable
fun TableDataTab(
    state: AppUiState,
    viewModel: MainViewModel
) {
    val str = L10n
    val palette = LocalIdePalette.current
    val isRu = state.settings.language == AppLanguage.RU
    val tab = state.activeTableTab
    if (tab == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(IdeColors.Background),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = str.selectTablePrompt,
                color = IdeColors.OnSurfaceMuted,
                fontSize = 14.sp
            )
        }
        return
    }

    val table = tab.table
    val context = LocalContext.current
    val sensitiveClipboard = state.settings.screenProtection || state.settings.lockEnabled
    fun copyWithBanner(label: String, text: String, banner: String) {
        val copied = com.droidbeaver.app.ui.copyToClipboard(
            context = context,
            label = label,
            text = text,
            sensitive = sensitiveClipboard
        )
        viewModel.showBanner(
            if (copied) banner
            else if (isRu) "Слишком большой объём для буфера — используйте Экспорт"
            else "Too large for clipboard — use Export"
        )
    }

    var searchDraft by remember(tab.id) { mutableStateOf(tab.searchText) }
    var filterDraft by remember(tab.id) { mutableStateOf(tab.filterWhere) }
    var showWhereBar by remember(tab.id) { mutableStateOf(tab.filterWhere.isNotBlank()) }
    var showUndoNotes by remember(tab.id) { mutableStateOf(false) }
    var showSearchColsDialog by remember(tab.id) { mutableStateOf(false) }
    var showHideColsDialog by remember(tab.id) { mutableStateOf(false) }
    var showPresetsDialog by remember(tab.id) { mutableStateOf(false) }

    val addRowAnchor = rememberHyperAnchor()
    val hideColsAnchor = rememberHyperAnchor()
    val searchColsAnchor = rememberHyperAnchor()
    val presetsAnchor = rememberHyperAnchor()

    var editingCell by remember(tab.id) { mutableStateOf<CellEditSnapshot?>(null) }
    var inspectingRow by remember(tab.id) { mutableStateOf<RowSnapshot?>(null) }
    var showInsertDialog by remember(tab.id) { mutableStateOf(false) }
    var insertPrefill by remember(tab.id) { mutableStateOf<Map<String, String?>>(emptyMap()) }
    var deletingRow by remember(tab.id) { mutableStateOf<RowSnapshot?>(null) }
    var showBulkDeleteConfirm by remember(tab.id) { mutableStateOf(false) }

    // GUI ALTER TABLE dialogs
    var showAddColumnDialog by remember(tab.id) { mutableStateOf(false) }
    var renamingColumn by remember(tab.id) { mutableStateOf<ColumnInfo?>(null) }
    var droppingColumn by remember(tab.id) { mutableStateOf<ColumnInfo?>(null) }

    var columnStatsDialog by remember(tab.id) { mutableStateOf<ColumnStats?>(null) }
    var columnStatsLoading by remember(tab.id) { mutableStateOf<String?>(null) }

    val liquidController = LocalLiquidFlowController.current
    val hasActiveDialogOrSheet = editingCell != null ||
        inspectingRow != null ||
        deletingRow != null ||
        showInsertDialog ||
        showBulkDeleteConfirm ||
        showSearchColsDialog ||
        showHideColsDialog ||
        showPresetsDialog ||
        showAddColumnDialog ||
        renamingColumn != null ||
        droppingColumn != null ||
        columnStatsDialog != null

    val isLiquidMenuOpen = liquidController?.activeSession != null
    val isAutoRefreshPaused = hasActiveDialogOrSheet || isLiquidMenuOpen || tab.selectedRowIndices.isNotEmpty()

    // Live Auto-Refresh coroutine loop (paused while any dialog/sheet or liquid menu is open or rows are selected)
    LaunchedEffect(tab.id, tab.autoRefreshSec, isAutoRefreshPaused) {
        val sec = tab.autoRefreshSec
        if (sec > 0 && !isAutoRefreshPaused) {
            while (true) {
                delay(sec * 1000L)
                viewModel.silentRefreshActiveTable()
            }
        }
    }

    LaunchedEffect(tab.searchText) {
        if (searchDraft != tab.searchText) searchDraft = tab.searchText
    }
    LaunchedEffect(tab.filterWhere) {
        if (filterDraft != tab.filterWhere) filterDraft = tab.filterWhere
    }

    val importContract = remember { ActivityResultContracts.OpenDocument() }
    val importPicker = rememberLauncherForActivityResult(
        contract = importContract
    ) { uri ->
        if (uri != null) viewModel.importDataFileIntoActiveTable(uri)
    }

    val isEditable = table.type == TableType.TABLE && !state.isReadOnly
    val undoWarnings = tab.undoSafety?.warnings.orEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(IdeColors.Background)
    ) {
        // Balanced Table header bar: +, Export (Liquid), Refresh, ⋮ (Liquid)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(IdeColors.Surface)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = table.name,
                color = IdeColors.OnSurface,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f)
            )
            if (isEditable && tab.subTab == TableSubTab.DATA) {
                HyperIconButton(
                    icon = Icons.Default.Add,
                    contentDescription = str.add,
                    onClick = {
                        insertPrefill = emptyMap()
                        showInsertDialog = true
                    },
                    active = true,
                    activeColor = IdeColors.Success,
                    size = 32.dp,
                    iconSize = 18.dp,
                    modifier = Modifier.hyperAnchor(addRowAnchor)
                )
            }
            if (tab.subTab == TableSubTab.DATA && tab.data != null) {
                val pageCount = tab.data.rows.size
                val totalLabel = tab.data.totalCount?.let { " ($it)" } ?: ""
                val exportEntries = buildList {
                    add(
                        LiquidMenuEntry.Header(
                            if (isRu) "Текущая страница ($pageCount)" else "Current page ($pageCount)"
                        )
                    )
                    ExportFormat.entries.forEach { fmt ->
                        add(
                            LiquidMenuEntry.Action(
                                id = "exp_page_${fmt.name}",
                                label = "Export ${fmt.label}",
                                icon = Icons.Default.FileDownload,
                                onClick = { viewModel.exportActiveTable(fmt) }
                            )
                        )
                    }
                    add(LiquidMenuEntry.Divider)
                    add(
                        LiquidMenuEntry.Header(
                            if (isRu) "Все строки (фильтр)$totalLabel" else "All rows (filtered)$totalLabel",
                            accent = true
                        )
                    )
                    ExportFormat.entries.forEach { fmt ->
                        add(
                            LiquidMenuEntry.Action(
                                id = "exp_all_${fmt.name}",
                                label = if (isRu) "Все → ${fmt.label}" else "All → ${fmt.label}",
                                icon = Icons.Default.FileDownload,
                                tint = IdeColors.Primary,
                                onClick = { viewModel.exportAllTableRows(fmt) }
                            )
                        )
                    }
                }
                LiquidFlowMenuButton(
                    entries = exportEntries,
                    icon = Icons.Default.FileDownload,
                    contentDescription = "Export",
                    inactiveTint = IdeColors.Primary,
                    activeColor = IdeColors.Primary,
                    size = 32.dp,
                    iconSize = 17.dp,
                    menuWidth = 236.dp,
                    preferAlignEnd = true
                )
            }
            HyperIconButton(
                icon = Icons.Default.Refresh,
                contentDescription = str.refresh,
                onClick = { viewModel.reloadActiveTable() },
                size = 32.dp,
                iconSize = 17.dp
            )
            if (tab.subTab == TableSubTab.DATA && tab.data != null) {
                val moreEntries = buildList {
                    add(
                        LiquidMenuEntry.Action(
                            id = "freeze_col",
                            label = if (isRu) "Закрепить 1-й столбец" else "Freeze 1st column",
                            icon = Icons.Default.PushPin,
                            checked = tab.freezeFirstColumn,
                            onClick = { viewModel.toggleFreezeFirstColumn() }
                        )
                    )
                    add(
                        LiquidMenuEntry.Action(
                            id = "hide_cols",
                            label = if (isRu) "Скрыть столбцы" else "Hide columns",
                            icon = Icons.Default.VisibilityOff,
                            checked = tab.hiddenColumns.isNotEmpty(),
                            onClick = { showHideColsDialog = true }
                        )
                    )
                    add(
                        LiquidMenuEntry.Action(
                            id = "multi_select",
                            label = if (isRu) "Мультивыбор" else "Multi-select",
                            icon = Icons.Default.CheckBox,
                            checked = tab.multiSelectMode,
                            onClick = { viewModel.toggleMultiSelectMode() }
                        )
                    )
                    if (isEditable) {
                        add(LiquidMenuEntry.Divider)
                        add(
                            LiquidMenuEntry.Action(
                                id = "import_data",
                                label = if (isRu) "Импорт CSV / JSON" else "Import CSV / JSON",
                                icon = Icons.Default.FileUpload,
                                tint = IdeColors.Warning,
                                onClick = {
                                    liquidController?.dismissImmediate()
                                    runCatching { importPicker.launch(arrayOf("*/*")) }
                                        .onFailure { err ->
                                            viewModel.showBanner(err.localizedMessage ?: "File picker error")
                                        }
                                }
                            )
                        )
                    }
                    if (isEditable && undoWarnings.isNotEmpty()) {
                        add(
                            LiquidMenuEntry.Action(
                                id = "undo_notes",
                                label = if (isRu) "Заметки Undo" else "Undo notes",
                                icon = Icons.Default.Info,
                                checked = showUndoNotes,
                                onClick = { showUndoNotes = !showUndoNotes }
                            )
                        )
                    }
                }
                LiquidFlowMenuButton(
                    entries = moreEntries,
                    icon = Icons.Default.MoreVert,
                    contentDescription = str.moreActions,
                    active = tab.freezeFirstColumn || tab.hiddenColumns.isNotEmpty() || tab.multiSelectMode || showUndoNotes,
                    activeColor = IdeColors.Primary,
                    inactiveTint = IdeColors.OnSurface,
                    size = 32.dp,
                    iconSize = 18.dp,
                    menuWidth = 236.dp,
                    preferAlignEnd = true
                )
            }
        }

        // Collapsible Undo Info Pill Note (only shown when user taps the tiny ⓘ icon)
        AnimatedVisibility(
            visible = showUndoNotes && isEditable && tab.subTab == TableSubTab.DATA && undoWarnings.isNotEmpty(),
            enter = expandVertically(spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Surface(
                color = IdeColors.PrimaryContainer.copy(alpha = 0.45f),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.5.dp, IdeColors.Primary.copy(alpha = 0.4f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = IdeColors.Primary,
                        modifier = Modifier.size(15.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = str.undoUnsafeTitle,
                            color = IdeColors.Primary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        val cleanedWarnings = undoWarnings
                            .map { it.trim().trimEnd('.') }
                            .filter { it.isNotEmpty() }
                        val detail = buildString {
                            if (cleanedWarnings.isNotEmpty()) {
                                append(cleanedWarnings.joinToString(" • "))
                                append(". ")
                            }
                            append(str.undoUnsafeAdvice)
                        }
                        Text(
                            text = detail,
                            color = IdeColors.OnSurface,
                            fontSize = 10.sp,
                            lineHeight = 13.sp
                        )
                    }
                    HyperIconButton(
                        icon = Icons.Default.Close,
                        contentDescription = str.close,
                        onClick = { showUndoNotes = false },
                        size = 26.dp,
                        iconSize = 14.dp
                    )
                }
            }
        }

        // Multi-Select contextual bar
        AnimatedVisibility(
            visible = tab.multiSelectMode && tab.subTab == TableSubTab.DATA,
            enter = expandVertically(spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
            exit = shrinkVertically() + fadeOut()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(IdeColors.PrimaryContainer)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = if (isRu) "Выбрано: ${tab.selectedRowIndices.size}" else "Selected: ${tab.selectedRowIndices.size}",
                    color = IdeColors.OnSurface,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f)
                )
                HyperIconButton(
                    icon = Icons.Default.SelectAll,
                    contentDescription = "Select all",
                    onClick = { viewModel.selectAllVisibleRows() },
                    size = 32.dp,
                    iconSize = 17.dp
                )
                if (tab.selectedRowIndices.isNotEmpty()) {
                    LiquidFlowMenuButton(
                        entries = listOf(
                            LiquidMenuEntry.Header(
                                if (isRu) "Экспорт выбранных (${tab.selectedRowIndices.size})"
                                else "Export selected (${tab.selectedRowIndices.size})"
                            )
                        ) + ExportFormat.entries.map { fmt ->
                            LiquidMenuEntry.Action(
                                id = "exp_sel_${fmt.name}",
                                label = "Selected → ${fmt.label}",
                                icon = Icons.Default.FileDownload,
                                onClick = { viewModel.exportSelectedRows(fmt) }
                            )
                        },
                        icon = Icons.Default.FileDownload,
                        contentDescription = "Export selected",
                        activeColor = IdeColors.Primary,
                        inactiveTint = IdeColors.Primary,
                        size = 32.dp,
                        iconSize = 17.dp,
                        menuWidth = 220.dp,
                        preferAlignEnd = true
                    )
                    if (isEditable) {
                        if (state.settings.deleteConfirmMode == DeleteConfirmMode.SINGLE) {
                            LiquidFlowConfirmButton(
                                title = if (isRu) "Удалить ${tab.selectedRowIndices.size} строк?" else "Delete ${tab.selectedRowIndices.size} rows?",
                                description = if (isRu) "Таблица: ${table.name}" else "Table: ${table.name}",
                                confirmLabel = str.delete,
                                cancelLabel = str.cancel,
                                onConfirm = { viewModel.deleteSelectedRows() },
                                icon = Icons.Default.Delete,
                                contentDescription = str.delete,
                                inactiveTint = IdeColors.Error,
                                activeColor = IdeColors.Error,
                                size = 32.dp,
                                iconSize = 17.dp,
                                preferAlignEnd = true
                            )
                        } else {
                            HyperIconButton(
                                icon = Icons.Default.Delete,
                                contentDescription = str.delete,
                                onClick = { showBulkDeleteConfirm = true },
                                active = true,
                                activeColor = IdeColors.Error,
                                size = 32.dp,
                                iconSize = 17.dp
                            )
                        }
                    }
                }
                HyperIconButton(
                    icon = Icons.Default.Close,
                    contentDescription = str.close,
                    onClick = { viewModel.toggleMultiSelectMode() },
                    size = 32.dp,
                    iconSize = 17.dp
                )
            }
        }

        TabRow(
            selectedTabIndex = tab.subTab.ordinal,
            containerColor = IdeColors.Surface,
            contentColor = IdeColors.Primary
        ) {
            Tab(
                selected = tab.subTab == TableSubTab.DATA,
                onClick = { viewModel.selectTableSubTab(TableSubTab.DATA) },
                text = { Text(str.tabData, fontSize = 12.sp) }
            )
            Tab(
                selected = tab.subTab == TableSubTab.STRUCTURE,
                onClick = { viewModel.selectTableSubTab(TableSubTab.STRUCTURE) },
                text = { Text("${str.tabStructure} (${tab.columns.size})", fontSize = 12.sp) }
            )
            Tab(
                selected = tab.subTab == TableSubTab.DDL,
                onClick = { viewModel.selectTableSubTab(TableSubTab.DDL) },
                text = { Text(str.tabDdl, fontSize = 12.sp) }
            )
        }

        if (tab.isLoading || columnStatsLoading != null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = IdeColors.Primary)
        }

        tab.error?.let { err ->
            Surface(
                color = IdeColors.Error.copy(alpha = 0.16f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp)
            ) {
                Text(
                    text = err,
                    color = IdeColors.Error,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        when (tab.subTab) {
            TableSubTab.DATA -> {
                // Full-table Search bar with Column Picker!
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(IdeColors.SurfaceVariant)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    OutlinedTextField(
                        value = searchDraft,
                        onValueChange = { searchDraft = it },
                        placeholder = {
                            val scope = if (tab.searchColumns.isEmpty()) str.searchScopeAll else "${tab.searchColumns.size} ${str.searchScopeCols}"
                            Text("${str.searchAllRows} $scope...", fontSize = 12.sp)
                        },
                        leadingIcon = {
                            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        },
                        trailingIcon = {
                            if (searchDraft.isNotEmpty() || tab.searchText.isNotEmpty()) {
                                IconButton(
                                    onClick = {
                                        searchDraft = ""
                                        viewModel.applyTableSearch("")
                                    }
                                ) {
                                    Icon(Icons.Default.Close, contentDescription = str.clear, modifier = Modifier.size(18.dp))
                                }
                            }
                        },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = { viewModel.applyTableSearch(searchDraft) }
                        ),
                        textStyle = LocalTextStyle.current.copy(fontSize = 13.sp),
                        modifier = Modifier.weight(1f)
                    )
                    HyperIconButton(
                        icon = Icons.Default.ViewColumn,
                        contentDescription = "Search columns",
                        onClick = { showSearchColsDialog = true },
                        active = tab.searchColumns.isNotEmpty() || showSearchColsDialog,
                        activeColor = IdeColors.Primary,
                        inactiveTint = IdeColors.OnSurfaceMuted,
                        size = 38.dp,
                        iconSize = 19.dp,
                        modifier = Modifier.hyperAnchor(searchColsAnchor)
                    )
                    HyperIconButton(
                        icon = Icons.Default.Search,
                        contentDescription = "Search",
                        onClick = { viewModel.applyTableSearch(searchDraft) },
                        active = searchDraft.isNotBlank() || tab.searchText.isNotBlank(),
                        activeColor = IdeColors.Primary,
                        size = 38.dp,
                        iconSize = 19.dp
                    )
                    HyperIconButton(
                        icon = Icons.Default.FilterAlt,
                        contentDescription = "SQL WHERE",
                        onClick = { showWhereBar = !showWhereBar },
                        active = showWhereBar || tab.filterWhere.isNotBlank(),
                        activeColor = IdeColors.Primary,
                        inactiveTint = IdeColors.OnSurfaceMuted,
                        size = 38.dp,
                        iconSize = 19.dp
                    )
                }

                // Quick 1-tap Column + Operator Search strip
                val quickCols = remember(tab.columns, tab.data) {
                    tab.columns.map { it.name }.ifEmpty { tab.data?.columns.orEmpty() }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(IdeColors.SurfaceVariant)
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 8.dp, end = 8.dp, bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Live Auto-Refresh Liquid Flow menu (Off / 5s / 10s / 30s)
                    val liveLabel = if (tab.autoRefreshSec == 0) str.autoRefreshOff else "Live ${tab.autoRefreshSec}s"
                    LiquidFlowMenuButton(
                        entries = listOf(0, 5, 10, 30).map { sec ->
                            LiquidMenuEntry.Action(
                                id = "live_$sec",
                                label = if (sec == 0) str.autoRefreshOff else "Live ${sec}s",
                                checked = tab.autoRefreshSec == sec,
                                tint = if (sec > 0 && tab.autoRefreshSec == sec) IdeColors.Success else null,
                                onClick = { viewModel.setTableAutoRefresh(sec) }
                            )
                        },
                        active = tab.autoRefreshSec > 0,
                        activeColor = IdeColors.Success,
                        menuWidth = 172.dp,
                        preferAlignEnd = false,
                        triggerInnerContent = {
                            Text(
                                text = liveLabel,
                                color = if (tab.autoRefreshSec > 0) IdeColors.Success else IdeColors.OnSurface,
                                fontSize = 10.5.sp,
                                fontWeight = if (tab.autoRefreshSec > 0) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1
                            )
                        },
                        trigger = { isOpen ->
                            LiquidGlassChip(
                                label = liveLabel,
                                active = tab.autoRefreshSec > 0 || isOpen,
                                activeColor = IdeColors.Success,
                                fontSizeSp = 10.5f
                            )
                        }
                    )

                    // Filter Presets chip
                    HyperChip(
                        selected = showPresetsDialog,
                        onClick = { showPresetsDialog = true },
                        label = str.presets,
                        leadingIcon = Icons.Default.Bookmark,
                        fontSizeSp = 10.5f,
                        modifier = Modifier.hyperAnchor(presetsAnchor)
                    )

                    // Operator selector Liquid Flow menu
                    val opLabel = if (isRu) tab.searchOperator.labelRu else tab.searchOperator.labelEn
                    LiquidFlowMenuButton(
                        entries = SearchOperator.entries.map { op ->
                            LiquidMenuEntry.Action(
                                id = "op_${op.name}",
                                label = if (isRu) op.labelRu else op.labelEn,
                                checked = tab.searchOperator == op,
                                onClick = { viewModel.setSearchOperator(op) }
                            )
                        },
                        active = tab.searchOperator != SearchOperator.CONTAINS,
                        activeColor = IdeColors.Primary,
                        menuWidth = 186.dp,
                        preferAlignEnd = false,
                        triggerInnerContent = {
                            Text(
                                text = opLabel,
                                color = if (tab.searchOperator != SearchOperator.CONTAINS) IdeColors.Primary else IdeColors.OnSurface,
                                fontSize = 10.5.sp,
                                fontWeight = if (tab.searchOperator != SearchOperator.CONTAINS) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1
                            )
                        },
                        trigger = { isOpen ->
                            LiquidGlassChip(
                                label = opLabel,
                                active = tab.searchOperator != SearchOperator.CONTAINS || isOpen,
                                activeColor = IdeColors.Primary,
                                fontSizeSp = 10.5f
                            )
                        }
                    )

                    HyperChip(
                        selected = tab.searchColumns.isEmpty(),
                        onClick = { viewModel.setSearchColumns(emptySet()) },
                        label = str.allCols,
                        fontSizeSp = 11f
                    )
                    quickCols.take(12).forEach { col ->
                        val isOnlyThis = tab.searchColumns.size == 1 && col in tab.searchColumns
                        val isIncluded = col in tab.searchColumns
                        HyperChip(
                            selected = isIncluded,
                            onClick = {
                                if (isOnlyThis) viewModel.setSearchColumns(emptySet())
                                else viewModel.setSearchColumns(setOf(col))
                            },
                            label = col,
                            fontSizeSp = 11f
                        )
                    }
                }

                AnimatedVisibility(
                    visible = showWhereBar,
                    enter = expandVertically(spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(IdeColors.SurfaceVariant)
                            .padding(start = 8.dp, end = 8.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = filterDraft,
                            onValueChange = { filterDraft = it },
                            placeholder = { Text("SQL WHERE (e.g. id > 2 AND active = 1)", fontSize = 12.sp) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = { viewModel.applyFilter(filterDraft) }
                            ),
                            textStyle = LocalTextStyle.current.copy(
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(6.dp))
                        HyperButton(
                            onClick = { viewModel.applyFilter(filterDraft) },
                            style = HyperButtonStyle.TONAL,
                            active = filterDraft.isNotBlank(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(str.ok, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                val data = tab.data
                if (data != null) {
                    val pkSet = tab.columns.filter { it.isPrimaryKey }.map { it.name }.toSet()
                    DatabaseDataGrid(
                        result = data,
                        gridKey = tab.id,
                        primaryKeyColumns = pkSet,
                        sortColumn = tab.sortColumn,
                        sortAscending = tab.sortAscending,
                        editable = isEditable,
                        multiSelectMode = tab.multiSelectMode,
                        selectedRowIndices = tab.selectedRowIndices,
                        freezeFirstColumn = tab.freezeFirstColumn,
                        hiddenColumns = tab.hiddenColumns,
                        rowDensity = state.settings.rowDensity,
                        nullDisplayText = state.settings.nullDisplayText,
                        rowNumberOffset = tab.pageOffset,
                        fontSizeSp = state.settings.tableFontSizeSp,
                        onHeaderClick = { col -> viewModel.toggleSort(col) },
                        onHeaderLongClick = { col ->
                            columnStatsLoading = col
                            viewModel.loadColumnStats(col) { res ->
                                columnStatsLoading = null
                                res.onSuccess { columnStatsDialog = it }
                                    .onFailure { viewModel.showBanner("Stats error: ${it.localizedMessage}") }
                            }
                        },
                        onCellClick = if (isEditable) {
                            { r, c ->
                                val snap = viewModel.snapshotRow(tab, r)
                                val colName = data.columns.getOrNull(c)
                                val origVal = data.rows.getOrNull(r)?.getOrNull(c)
                                if (snap != null && colName != null) {
                                    editingCell = CellEditSnapshot(
                                        tabId = tab.id,
                                        rowIndex = r,
                                        colIndex = c,
                                        displayRowNum = tab.pageOffset + r + 1,
                                        columnName = colName,
                                        originalValue = origVal,
                                        columns = data.columns,
                                        rowList = data.rows.getOrNull(r).orEmpty(),
                                        primaryKeys = snap.first,
                                        originalRowValues = snap.second,
                                        binaryColumnIndices = data.binaryColumnIndices,
                                        originalBinaryValues = extractRowBinaryMap(data, r)
                                    )
                                }
                            }
                        } else {
                            { r, _ ->
                                val snap = viewModel.snapshotRow(tab, r)
                                val rowList = data.rows.getOrNull(r)
                                if (snap != null && rowList != null) {
                                    inspectingRow = RowSnapshot(
                                        tabId = tab.id,
                                        rowIndex = r,
                                        displayRowNum = tab.pageOffset + r + 1,
                                        columns = data.columns,
                                        rowList = rowList,
                                        primaryKeys = snap.first,
                                        originalRowValues = snap.second,
                                        binaryColumnIndices = data.binaryColumnIndices,
                                        originalBinaryValues = extractRowBinaryMap(data, r)
                                    )
                                }
                            }
                        },
                        onRowLongClick = { r ->
                            val snap = viewModel.snapshotRow(tab, r)
                            val rowList = data.rows.getOrNull(r)
                            if (snap != null && rowList != null) {
                                inspectingRow = RowSnapshot(
                                    tabId = tab.id,
                                    rowIndex = r,
                                    displayRowNum = tab.pageOffset + r + 1,
                                    columns = data.columns,
                                    rowList = rowList,
                                    primaryKeys = snap.first,
                                    originalRowValues = snap.second,
                                    binaryColumnIndices = data.binaryColumnIndices,
                                    originalBinaryValues = extractRowBinaryMap(data, r)
                                )
                            }
                        },
                        onToggleRowSelect = { r -> viewModel.toggleRowSelection(r) },
                        onDeleteRow = if (isEditable) {
                            { r ->
                                val snap = viewModel.snapshotRow(tab, r)
                                val rowList = data.rows.getOrNull(r)
                                if (snap != null && rowList != null) {
                                    deletingRow = RowSnapshot(
                                        tabId = tab.id,
                                        rowIndex = r,
                                        displayRowNum = tab.pageOffset + r + 1,
                                        columns = data.columns,
                                        rowList = rowList,
                                        primaryKeys = snap.first,
                                        originalRowValues = snap.second,
                                        binaryColumnIndices = data.binaryColumnIndices,
                                        originalBinaryValues = extractRowBinaryMap(data, r)
                                    )
                                }
                            }
                        } else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )

                    // Pagination + PageSize footer
                    val hasNextPage = data.totalCount?.let { total ->
                        (tab.pageOffset + data.rows.size) < total
                    } ?: (data.rows.size >= tab.pageSize)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(IdeColors.Surface)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val totalPart = data.totalCount?.let { if (isRu) "из $it " else "/ $it " } ?: ""
                        Text(
                            text = "${data.rows.size} $totalPart${str.rowsWord} • ${data.executionTimeMs}ms",
                            color = IdeColors.OnSurfaceMuted,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f)
                        )

                        val pageSizeLabel = "${str.pageLimit}: ${tab.pageSize}"
                        LiquidFlowMenuButton(
                            entries = listOf(50, 100, 500, 1000).map { sz ->
                                LiquidMenuEntry.Action(
                                    id = "page_$sz",
                                    label = "$sz ${str.rowsWord}",
                                    checked = tab.pageSize == sz,
                                    onClick = { viewModel.setPageSize(sz) }
                                )
                            },
                            activeColor = IdeColors.Primary,
                            menuWidth = 176.dp,
                            preferAlignEnd = true,
                            preferAbove = true,
                            triggerInnerContent = {
                                Text(
                                    text = pageSizeLabel,
                                    color = IdeColors.OnSurface,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1
                                )
                            },
                            trigger = { isOpen ->
                                LiquidGlassChip(
                                    label = pageSizeLabel,
                                    active = isOpen,
                                    activeColor = IdeColors.Primary,
                                    fontSizeSp = 11f
                                )
                            }
                        )

                        HyperIconButton(
                            icon = Icons.Default.ChevronLeft,
                            contentDescription = str.prevPage,
                            onClick = { viewModel.prevPage() },
                            enabled = tab.pageOffset > 0,
                            size = 30.dp,
                            iconSize = 18.dp
                        )
                        HyperIconButton(
                            icon = Icons.Default.ChevronRight,
                            contentDescription = str.nextPage,
                            onClick = { viewModel.nextPage() },
                            enabled = hasNextPage,
                            size = 30.dp,
                            iconSize = 18.dp
                        )
                    }
                }
            }

            TableSubTab.STRUCTURE -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item(key = "cols_header") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                if (isRu) "КОЛОНКИ (${tab.columns.size})" else "COLUMNS (${tab.columns.size})",
                                color = IdeColors.OnSurfaceMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.weight(1f)
                            )
                            if (isEditable) {
                                FilledTonalButton(
                                    onClick = { showAddColumnDialog = true },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                                ) {
                                    Text(str.addColumn, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                    items(tab.columns, key = { "col_${it.name}" }) { col ->
                        ColumnInfoCard(
                            col = col,
                            isRu = isRu,
                            editable = isEditable,
                            onRename = { renamingColumn = col },
                            onDrop = { droppingColumn = col }
                        )
                    }

                    if (tab.indexes.isNotEmpty()) {
                        item(key = "indexes_header") {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                if (isRu) "ИНДЕКСЫ (${tab.indexes.size})" else "INDEXES (${tab.indexes.size})",
                                color = IdeColors.OnSurfaceMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        itemsIndexed(
                            tab.indexes,
                            key = { i, idx -> "idx_${idx.name}_${idx.columns.joinToString(",")}_$i" }
                        ) { _, idx ->
                            Surface(
                                color = IdeColors.Surface,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, IdeColors.Border, RoundedCornerShape(8.dp))
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            idx.name,
                                            color = IdeColors.OnSurface,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (idx.unique) {
                                            Text("UNIQUE", color = IdeColors.Warning, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                    Text(
                                        idx.columns.joinToString(", "),
                                        color = IdeColors.OnSurfaceMuted,
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace
                                    )
                                }
                            }
                        }
                    }
                }
            }

            TableSubTab.DDL -> {
                val dialect = state.activeConnection?.type
                val highlightedDdl = remember(tab.ddl, palette, dialect) {
                    SqlHighlighter.highlight(tab.ddl, palette, dialect)
                }
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(IdeColors.SurfaceVariant)
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = {
                                copyWithBanner(
                                    label = "DDL",
                                    text = tab.ddl,
                                    banner = if (isRu) "DDL скопирован в буфер" else "DDL copied to clipboard"
                                )
                            }
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(str.copyDdl, fontSize = 12.sp)
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(14.dp)
                    ) {
                        SelectionContainer {
                            Text(
                                text = highlightedDdl,
                                fontFamily = FontFamily.Monospace,
                                fontSize = state.settings.sqlFontSizeSp.sp,
                                lineHeight = (state.settings.sqlFontSizeSp + 7).sp
                            )
                        }
                    }
                }
            }
        }
    }

    // Column Picker Dialog for Search Scope
    run {
        val availableCols = tab.columns.map { it.name }.ifEmpty { tab.data?.columns.orEmpty() }
        var draftSelection by remember(tab.id) { mutableStateOf(tab.searchColumns) }
        LaunchedEffect(showSearchColsDialog, tab.id) {
            if (showSearchColsDialog) {
                draftSelection = tab.searchColumns
            }
        }
        HyperMorphDialog(
            visible = showSearchColsDialog,
            anchor = searchColsAnchor,
            onDismissRequest = { showSearchColsDialog = false },
            screenProtection = state.settings.screenProtection
        ) {
            Text(
                if (isRu) "Колонки для поиска" else "Search Columns",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = IdeColors.OnSurface
            )
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    HyperButton(
                        onClick = { draftSelection = emptySet() },
                        style = HyperButtonStyle.OUTLINED,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 7.dp)
                    ) {
                        Text(if (isRu) "Все колонки" else "All columns", fontSize = 11.sp)
                    }
                    HyperButton(
                        onClick = { draftSelection = availableCols.toSet() },
                        style = HyperButtonStyle.OUTLINED,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 7.dp)
                    ) {
                        Text(if (isRu) "Отметить все" else "Select all", fontSize = 11.sp)
                    }
                }
                Spacer(Modifier.height(6.dp))
                availableCols.forEach { col ->
                    val checked = col in draftSelection
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                draftSelection = if (checked) draftSelection - col else draftSelection + col
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { c ->
                                draftSelection = if (c) draftSelection + col else draftSelection - col
                            }
                        )
                        Text(col, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = IdeColors.OnSurface)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                HyperButton(onClick = { showSearchColsDialog = false }, style = HyperButtonStyle.TONAL) {
                    Text(str.cancel, fontSize = 12.sp)
                }
                HyperButton(
                    onClick = {
                        viewModel.setSearchColumns(draftSelection)
                        showSearchColsDialog = false
                    },
                    style = HyperButtonStyle.FILLED
                ) { Text(str.apply, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }

    // Column Statistics Dialog
    var lastColumnStats by remember(tab.id) { mutableStateOf<ColumnStats?>(null) }
    LaunchedEffect(columnStatsDialog) {
        if (columnStatsDialog != null) lastColumnStats = columnStatsDialog
    }
    HyperMorphDialog(
        visible = columnStatsDialog != null,
        onDismissRequest = { columnStatsDialog = null },
        screenProtection = state.settings.screenProtection
    ) {
        val stats = columnStatsDialog ?: lastColumnStats
        if (stats != null) {
            Text(
                if (isRu) "Статистика: ${stats.columnName}" else "Statistics: ${stats.columnName}",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = IdeColors.OnSurface
            )
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                StatLine(if (isRu) "Всего строк (COUNT *)" else "Total rows (COUNT *)", stats.totalRows.toString())
                StatLine(if (isRu) "Заполнено (NOT NULL)" else "Non-null (NOT NULL)", stats.nonNullRows.toString())
                StatLine(if (isRu) "Пустых (NULL)" else "Empty (NULL)", stats.nullRows.toString())
                StatLine(if (isRu) "Уникальных (DISTINCT)" else "Unique (DISTINCT)", stats.distinctValues.toString())
                StatLine(if (isRu) "Минимум (MIN)" else "Min (MIN)", stats.minValue ?: "NULL")
                StatLine(if (isRu) "Максимум (MAX)" else "Max (MAX)", stats.maxValue ?: "NULL")
                stats.avgValue?.let { StatLine(if (isRu) "Среднее (AVG)" else "Average (AVG)", it) }
            }
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                HyperButton(onClick = { columnStatsDialog = null }, style = HyperButtonStyle.TONAL) {
                    Text(str.close, fontSize = 12.sp)
                }
            }
        }
    }

    // Cell Edit Dialog (with Smart Preview + FK Jump!)
    editingCell?.let { cellSnap ->
        val colName = cellSnap.columnName
        val colMeta = tab.columns.firstOrNull { it.name.equals(colName, ignoreCase = true) }
        val currentVal = cellSnap.originalValue
        val isBinaryCol = cellSnap.colIndex in cellSnap.binaryColumnIndices
        var textValue by remember(cellSnap) { mutableStateOf(currentVal ?: "") }
        var isNull by remember(cellSnap) { mutableStateOf(currentVal == null) }
        val preview = remember(textValue) { DataImporter.smartPreview(textValue) }

        HyperMorphDialog(
            visible = true,
            onDismissRequest = { editingCell = null },
            screenProtection = state.settings.screenProtection
        ) {
            Text(
                if (isRu) "Изменить: $colName" else "Edit: $colName",
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                color = IdeColors.OnSurface
            )
            Spacer(Modifier.height(10.dp))
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                colMeta?.foreignKeyRef?.let { fkRef ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "🔗 FK → $fkRef",
                            color = IdeColors.Success,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.weight(1f)
                        )
                        if (!currentVal.isNullOrBlank()) {
                            HyperButton(
                                onClick = {
                                    editingCell = null
                                    viewModel.jumpToForeignKey(fkRef, currentVal)
                                },
                                style = HyperButtonStyle.TONAL,
                                accentColor = IdeColors.Success,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Text("${str.jumpToFk} →", fontSize = 11.sp)
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = isNull, onCheckedChange = { isNull = it })
                    Text("NULL", fontSize = 13.sp, color = IdeColors.OnSurface)
                    Spacer(Modifier.weight(1f))
                    HyperButton(
                        onClick = {
                            editingCell = null
                            inspectingRow = RowSnapshot(
                                tabId = cellSnap.tabId,
                                rowIndex = cellSnap.rowIndex,
                                displayRowNum = cellSnap.displayRowNum,
                                columns = cellSnap.columns,
                                rowList = cellSnap.rowList,
                                primaryKeys = cellSnap.primaryKeys,
                                originalRowValues = cellSnap.originalRowValues,
                                binaryColumnIndices = cellSnap.binaryColumnIndices,
                                originalBinaryValues = cellSnap.originalBinaryValues
                            )
                        },
                        style = HyperButtonStyle.TONAL,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
                    ) { Text(if (isRu) "Вся строка" else "Full row", fontSize = 11.sp) }
                }
                OutlinedTextField(
                    value = textValue,
                    onValueChange = {
                        textValue = it
                        isNull = false
                    },
                    enabled = !isNull,
                    label = { Text(if (isRu) "Значение" else "Value") },
                    textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
                preview.subtitleHint?.let { hint ->
                    Text(hint, color = IdeColors.Success, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                preview.formattedText?.let { pretty ->
                    Surface(
                        color = IdeColors.Background,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, IdeColors.Border, RoundedCornerShape(8.dp))
                    ) {
                        Column(modifier = Modifier.padding(8.dp)) {
                            Text(
                                if (isRu) "Форматированный ${preview.badge ?: ""}"
                                else "Formatted ${preview.badge ?: ""}",
                                color = IdeColors.Primary,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = pretty,
                                color = IdeColors.OnSurface,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                HyperButton(onClick = { editingCell = null }, style = HyperButtonStyle.TONAL) {
                    Text(str.cancel, fontSize = 12.sp)
                }
                HyperButton(
                    onClick = {
                        viewModel.updateCell(
                            tabId = cellSnap.tabId,
                            primaryKeys = cellSnap.primaryKeys,
                            columnName = colName,
                            oldValue = currentVal,
                            newValue = if (isNull) null else textValue,
                            isBinaryCol = isBinaryCol,
                            oldBinaryValue = cellSnap.originalBinaryValues[colName]
                        )
                        editingCell = null
                    },
                    style = HyperButtonStyle.FILLED
                ) { Text(str.save, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }

    // Row Inspector (Vertical multi-field editor + Smart JSON / HTML / Unix Timestamp hints!)
    inspectingRow?.let { rowSnap ->
        val dbType = state.activeConnection?.type ?: DatabaseType.MYSQL
        val fieldValues = remember(rowSnap) {
            mutableStateMapOf<String, String?>().apply {
                rowSnap.columns.forEach { col -> put(col, rowSnap.originalRowValues[col]) }
            }
        }
        HyperMorphDialog(
            visible = true,
            onDismissRequest = { inspectingRow = null },
            screenProtection = state.settings.screenProtection
        ) {
            Text(
                "${str.rowInspectorTitle} #${rowSnap.displayRowNum}",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = IdeColors.OnSurface
            )
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 430.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HyperButton(
                        onClick = {
                            copyWithBanner(
                                label = "Row JSON",
                                text = DataExporter.formatSingleRowAsJson(rowSnap.columns, rowSnap.rowList),
                                banner = if (isRu) "Строка скопирована как JSON" else "Row copied as JSON"
                            )
                        },
                        style = HyperButtonStyle.OUTLINED,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 7.dp)
                    ) { Text("JSON", fontSize = 11.sp) }
                    HyperButton(
                        onClick = {
                            copyWithBanner(
                                label = "Row SQL INSERT",
                                text = DataExporter.formatSingleRowAsInsert(
                                    tableName = table.name,
                                    columns = rowSnap.columns,
                                    row = rowSnap.rowList,
                                    dbType = dbType,
                                    binaryColumnIndices = rowSnap.binaryColumnIndices
                                ),
                                banner = if (isRu) "INSERT скопирован в буфер" else "SQL INSERT copied"
                            )
                        },
                        style = HyperButtonStyle.OUTLINED,
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 7.dp)
                    ) { Text("SQL", fontSize = 11.sp) }
                    if (isEditable) {
                        HyperButton(
                            onClick = {
                                val pkNames = tab.columns.filter { it.isPrimaryKey }.map { it.name }.toSet()
                                val prefill = linkedMapOf<String, String?>()
                                rowSnap.columns.forEachIndexed { idx, col ->
                                    if (col !in pkNames) {
                                        prefill[col] = rowSnap.rowList.getOrNull(idx)
                                    }
                                }
                                insertPrefill = prefill
                                inspectingRow = null
                                showInsertDialog = true
                            },
                            style = HyperButtonStyle.TONAL,
                            active = true,
                            modifier = Modifier.weight(1.2f),
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 7.dp)
                        ) { Text(str.duplicateRow, fontSize = 11.sp) }
                    }
                }
                rowSnap.columns.forEach { col ->
                    val currentVal = fieldValues[col]
                    val isFieldNull = currentVal == null
                    val colMeta = tab.columns.firstOrNull { it.name.equals(col, ignoreCase = true) }
                    val smart = remember(currentVal) { DataImporter.smartPreview(currentVal) }
                    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedTextField(
                                value = currentVal ?: "",
                                onValueChange = { fieldValues[col] = it },
                                enabled = !isFieldNull,
                                readOnly = !isEditable,
                                label = {
                                    val suffix = buildString {
                                        if (isFieldNull) append(" (NULL)")
                                        if (smart.badge != null) append(" [${smart.badge}]")
                                    }
                                    Text("$col$suffix")
                                },
                                textStyle = LocalTextStyle.current.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 12.sp
                                ),
                                maxLines = 5,
                                modifier = Modifier.weight(1f)
                            )
                            if (isEditable) {
                                HyperChip(
                                    selected = isFieldNull,
                                    onClick = {
                                        fieldValues[col] = if (isFieldNull) "" else null
                                    },
                                    label = str.setNull,
                                    fontSizeSp = 10f
                                )
                            }
                        }
                        colMeta?.foreignKeyRef?.let { fkRef ->
                            if (!currentVal.isNullOrBlank()) {
                                TextButton(
                                    onClick = {
                                        inspectingRow = null
                                        viewModel.jumpToForeignKey(fkRef, currentVal)
                                    },
                                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                ) {
                                    Text("🔗 ${str.jumpToFk} $fkRef = $currentVal →", color = IdeColors.Success, fontSize = 11.sp)
                                }
                            }
                        }
                        smart.subtitleHint?.let { hint ->
                            Text(hint, color = IdeColors.Success, fontSize = 11.sp)
                        }
                        smart.formattedText?.let { pretty ->
                            Text(
                                text = pretty.take(400),
                                color = IdeColors.OnSurfaceMuted,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 10.sp,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(IdeColors.Background)
                                    .padding(6.dp)
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isEditable) {
                    HyperButton(
                        onClick = {
                            inspectingRow = null
                            deletingRow = rowSnap
                        },
                        style = HyperButtonStyle.TONAL,
                        active = true,
                        accentColor = IdeColors.Error
                    ) { Text(str.delete, fontSize = 12.sp) }
                    Spacer(Modifier.weight(1f))
                }
                HyperButton(onClick = { inspectingRow = null }, style = HyperButtonStyle.TONAL) {
                    Text(if (isEditable) str.cancel else str.close, fontSize = 12.sp)
                }
                if (isEditable) {
                    HyperButton(
                        onClick = {
                            viewModel.updateRowMultipleColumns(
                                tabId = rowSnap.tabId,
                                primaryKeys = rowSnap.primaryKeys,
                                originalRowValues = rowSnap.originalRowValues,
                                updatedValues = fieldValues.toMap(),
                                originalBinaryValues = rowSnap.originalBinaryValues
                            )
                            inspectingRow = null
                        },
                        style = HyperButtonStyle.FILLED
                    ) { Text(str.save, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }

    // Insert / Duplicate Row Dialog (morphing from "+" button)
    run {
        val insertableColumns = remember(tab.columns) { tab.columns.filterNot { it.isGenerated } }
        // Mode per column: "DEFAULT" (omit from INSERT), "NULL" (send explicit null), "VALUE" (send string)
        val modeMap = remember(tab.id) { mutableStateMapOf<String, String>() }
        val valuesMap = remember(tab.id) { mutableStateMapOf<String, String>() }
        LaunchedEffect(showInsertDialog, insertableColumns, insertPrefill) {
            if (showInsertDialog) {
                modeMap.clear()
                valuesMap.clear()
                insertableColumns.forEach { col ->
                    val pre = insertPrefill[col.name]
                    val hasDefault = !col.defaultValue.isNullOrBlank()
                    val initialMode = when {
                        col.isAutoIncrement -> "DEFAULT"
                        pre != null -> "VALUE"
                        hasDefault -> "DEFAULT"
                        col.nullable -> "NULL"
                        else -> "VALUE"
                    }
                    modeMap[col.name] = initialMode
                    valuesMap[col.name] = pre ?: ""
                }
            }
        }
        HyperMorphDialog(
            visible = showInsertDialog,
            anchor = addRowAnchor,
            onDismissRequest = { showInsertDialog = false },
            screenProtection = state.settings.screenProtection
        ) {
            Text("${str.newRowTitle} ${table.name}", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = IdeColors.OnSurface)
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    if (isRu) "DEF — пропустить колонку (авто/значение по умолчанию), NULL — явный NULL"
                    else "DEF — omit column (auto/default value), NULL — explicit NULL",
                    color = IdeColors.OnSurfaceMuted,
                    fontSize = 11.sp
                )
                insertableColumns.forEach { col ->
                    val mode = modeMap[col.name] ?: "VALUE"
                    val cur = valuesMap[col.name] ?: ""
                    val isEditable = mode == "VALUE"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        OutlinedTextField(
                            value = if (isEditable) cur else "",
                            onValueChange = {
                                valuesMap[col.name] = it
                                modeMap[col.name] = "VALUE"
                            },
                            enabled = isEditable,
                            label = {
                                val modeSuffix = when (mode) {
                                    "DEFAULT" -> " (DEF)"
                                    "NULL" -> " (NULL)"
                                    else -> ""
                                }
                                Text("${col.name} (${col.dataType})${if (col.isPrimaryKey) " PK" else ""}$modeSuffix")
                            },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        HyperChip(
                            selected = mode == "DEFAULT",
                            onClick = {
                                modeMap[col.name] = if (mode == "DEFAULT") "VALUE" else "DEFAULT"
                            },
                            label = "DEF",
                            fontSizeSp = 10f
                        )
                        HyperChip(
                            selected = mode == "NULL",
                            onClick = {
                                modeMap[col.name] = if (mode == "NULL") "VALUE" else "NULL"
                            },
                            label = str.setNull,
                            fontSizeSp = 10f
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                HyperButton(onClick = { showInsertDialog = false }, style = HyperButtonStyle.TONAL) {
                    Text(str.cancel, fontSize = 12.sp)
                }
                HyperButton(
                    onClick = {
                        val payload = linkedMapOf<String, String?>()
                        insertableColumns.forEach { col ->
                            when (modeMap[col.name] ?: "VALUE") {
                                "DEFAULT" -> Unit // Omit so DB applies SERIAL/IDENTITY/DEFAULT
                                "NULL" -> payload[col.name] = null
                                else -> payload[col.name] = valuesMap[col.name] ?: ""
                            }
                        }
                        viewModel.insertRow(payload)
                        showInsertDialog = false
                    },
                    style = HyperButtonStyle.FILLED,
                    accentColor = IdeColors.Success
                ) { Text(str.add, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }

    // Filter Presets Dialog (morphing from Presets chip)
    run {
        val tablePresets = state.filterPresets.filter { it.tableName.equals(table.name, ignoreCase = true) }
        var newPresetName by remember(tab.id) { mutableStateOf("") }
        LaunchedEffect(showPresetsDialog) {
            if (showPresetsDialog) newPresetName = ""
        }
        HyperMorphDialog(
            visible = showPresetsDialog,
            anchor = presetsAnchor,
            onDismissRequest = { showPresetsDialog = false },
            screenProtection = state.settings.screenProtection
        ) {
            Text("${str.presets}: ${table.name}", fontWeight = FontWeight.Bold, fontSize = 16.sp, color = IdeColors.OnSurface)
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newPresetName,
                        onValueChange = { newPresetName = it },
                        label = { Text(str.savePreset, fontSize = 11.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    HyperButton(
                        enabled = tab.searchText.isNotBlank() || tab.filterWhere.isNotBlank(),
                        onClick = {
                            viewModel.saveCurrentFilterPreset(newPresetName)
                            newPresetName = ""
                        },
                        style = HyperButtonStyle.FILLED,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) { Text(str.save, fontSize = 11.sp, fontWeight = FontWeight.SemiBold) }
                }
                if (tablePresets.isEmpty()) {
                    Text(
                        if (isRu) "Нет сохранённых пресетов для этой таблицы."
                        else "No saved presets for this table.",
                        color = IdeColors.OnSurfaceMuted,
                        fontSize = 12.sp
                    )
                } else {
                    tablePresets.forEach { preset ->
                        Surface(
                            color = IdeColors.Background,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, IdeColors.Border, RoundedCornerShape(10.dp))
                                .clickable {
                                    viewModel.applyFilterPreset(preset)
                                    showPresetsDialog = false
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(preset.title, color = IdeColors.OnSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                    val desc = buildString {
                                        if (preset.searchText.isNotBlank()) {
                                            append(if (isRu) "Поиск: «${preset.searchText}» " else "Search: \"${preset.searchText}\" ")
                                        }
                                        if (preset.filterWhere.isNotBlank()) append("WHERE ${preset.filterWhere}")
                                    }
                                    Text(desc, color = IdeColors.OnSurfaceMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                }
                                HyperIconButton(
                                    icon = Icons.Default.Delete,
                                    contentDescription = str.delete,
                                    onClick = { viewModel.deleteFilterPreset(preset.id) },
                                    inactiveTint = IdeColors.Error,
                                    activeColor = IdeColors.Error,
                                    size = 30.dp,
                                    iconSize = 16.dp
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                HyperButton(onClick = { showPresetsDialog = false }, style = HyperButtonStyle.TONAL) {
                    Text(str.close, fontSize = 12.sp)
                }
            }
        }
    }

    // GUI ALTER TABLE: Add Column
    if (showAddColumnDialog) {
        var colName by remember(tab.id) { mutableStateOf("") }
        var colType by remember(tab.id) {
            mutableStateOf(if (state.activeConnection?.type == DatabaseType.SQLITE) "TEXT" else "VARCHAR(255)")
        }
        var notNull by remember(tab.id) { mutableStateOf(false) }
        var defVal by remember(tab.id) { mutableStateOf("") }
        HyperMorphDialog(
            visible = true,
            onDismissRequest = { showAddColumnDialog = false },
            screenProtection = state.settings.screenProtection
        ) {
            Text("ALTER TABLE: ${str.addColumn}", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = IdeColors.OnSurface)
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = colName,
                    onValueChange = { colName = it },
                    label = { Text(if (isRu) "Имя колонки" else "Column name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = colType,
                    onValueChange = { colType = it },
                    label = { Text(if (isRu) "Тип данных (TEXT, INT, VARCHAR(255))" else "Data type (TEXT, INT, VARCHAR(255))") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = defVal,
                    onValueChange = { defVal = it },
                    label = { Text(if (isRu) "DEFAULT (опционально)" else "DEFAULT (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = notNull, onCheckedChange = { notNull = it })
                    Text("NOT NULL", fontSize = 13.sp, color = IdeColors.OnSurface)
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                HyperButton(onClick = { showAddColumnDialog = false }, style = HyperButtonStyle.TONAL) {
                    Text(str.cancel, fontSize = 12.sp)
                }
                HyperButton(
                    enabled = colName.isNotBlank() && colType.isNotBlank(),
                    onClick = {
                        viewModel.alterAddColumn(colName, colType, notNull, defVal)
                        showAddColumnDialog = false
                    },
                    style = HyperButtonStyle.FILLED
                ) { Text(str.add, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }

    // GUI ALTER TABLE: Rename Column
    renamingColumn?.let { col ->
        var newName by remember(tab.id, col.name) { mutableStateOf(col.name) }
        HyperMorphDialog(
            visible = true,
            onDismissRequest = { renamingColumn = null },
            screenProtection = state.settings.screenProtection
        ) {
            Text("${str.renameColumn}: ${col.name}", fontWeight = FontWeight.Bold, fontSize = 15.sp, color = IdeColors.OnSurface)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                label = { Text(if (isRu) "Новое имя колонки" else "New column name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                HyperButton(onClick = { renamingColumn = null }, style = HyperButtonStyle.TONAL) {
                    Text(str.cancel, fontSize = 12.sp)
                }
                HyperButton(
                    enabled = newName.isNotBlank() && newName != col.name,
                    onClick = {
                        viewModel.alterRenameColumn(col.name, newName)
                        renamingColumn = null
                    },
                    style = HyperButtonStyle.FILLED
                ) { Text(str.save, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }

    // GUI ALTER TABLE: Drop Column (Triple confirmation!)
    droppingColumn?.let { col ->
        TripleConfirmDeleteDialog(
            title = "${str.dropColumn}: ${col.name}",
            description = if (isRu) {
                "Выполнить ALTER TABLE ${table.name} DROP COLUMN ${col.name}? Все данные в этой колонке будут удалены."
            } else {
                "Run ALTER TABLE ${table.name} DROP COLUMN ${col.name}? All data in this column will be permanently deleted."
            },
            confirmMode = state.settings.deleteConfirmMode,
            allowSkipForLocal = state.activeConnection?.type == DatabaseType.SQLITE,
            onConfirmFinal = {
                viewModel.alterDropColumn(col.name)
                droppingColumn = null
            },
            onDismiss = { droppingColumn = null }
        )
    }

    // Hide/Show Columns Dialog (morphing from Hide Columns icon)
    run {
        val availableCols = tab.columns.map { it.name }.ifEmpty { tab.data?.columns.orEmpty() }
        var draftHidden by remember(tab.id) { mutableStateOf(tab.hiddenColumns) }
        LaunchedEffect(showHideColsDialog, tab.id) {
            if (showHideColsDialog) {
                draftHidden = tab.hiddenColumns
            }
        }
        HyperMorphDialog(
            visible = showHideColsDialog,
            anchor = hideColsAnchor,
            onDismissRequest = { showHideColsDialog = false },
            screenProtection = state.settings.screenProtection
        ) {
            Text(
                if (isRu) "Видимость колонок" else "Column Visibility",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp,
                color = IdeColors.OnSurface
            )
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                HyperButton(
                    onClick = { draftHidden = emptySet() },
                    style = HyperButtonStyle.TONAL,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(if (isRu) "Показать все колонки" else "Show all columns", fontSize = 11.sp)
                }
                Spacer(Modifier.height(6.dp))
                availableCols.forEach { col ->
                    val visible = col !in draftHidden
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                draftHidden = if (visible) draftHidden + col else draftHidden - col
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Checkbox(
                            checked = visible,
                            onCheckedChange = { show ->
                                draftHidden = if (show) draftHidden - col else draftHidden + col
                            }
                        )
                        Text(col, fontFamily = FontFamily.Monospace, fontSize = 13.sp, color = IdeColors.OnSurface)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                HyperButton(onClick = { showHideColsDialog = false }, style = HyperButtonStyle.TONAL) {
                    Text(str.cancel, fontSize = 12.sp)
                }
                HyperButton(
                    onClick = {
                        viewModel.setHiddenColumns(draftHidden)
                        showHideColsDialog = false
                    },
                    style = HyperButtonStyle.FILLED
                ) { Text(str.apply, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }

    // 3-Step Delete Single Row Confirmation
    val isLocalSqlite = state.activeConnection?.type == DatabaseType.SQLITE
    deletingRow?.let { rowSnap ->
        TripleConfirmDeleteDialog(
            title = if (isRu) "Удалить строку #${rowSnap.displayRowNum}" else "Delete row #${rowSnap.displayRowNum}",
            description = if (isRu) {
                "Запись #${rowSnap.displayRowNum} будет удалена из таблицы «${table.name}» (после удаления доступен откат ↩)."
            } else {
                "Row #${rowSnap.displayRowNum} will be deleted from table \"${table.name}\" (undo ↩ is available after deletion)."
            },
            confirmMode = state.settings.deleteConfirmMode,
            allowSkipForLocal = isLocalSqlite,
            onConfirmFinal = {
                viewModel.deleteRow(
                    tabId = rowSnap.tabId,
                    primaryKeys = rowSnap.primaryKeys,
                    originalRowValues = rowSnap.originalRowValues,
                    originalBinaryValues = rowSnap.originalBinaryValues
                )
                deletingRow = null
            },
            onDismiss = { deletingRow = null }
        )
    }

    // 3-Step Bulk Delete Confirmation
    if (showBulkDeleteConfirm) {
        TripleConfirmDeleteDialog(
            title = if (isRu) "Удалить ${tab.selectedRowIndices.size} строк" else "Delete ${tab.selectedRowIndices.size} rows",
            description = if (isRu) {
                "Выбранные ${tab.selectedRowIndices.size} записей будут удалены из таблицы «${table.name}» (после удаления доступен откат ↩)."
            } else {
                "Selected ${tab.selectedRowIndices.size} rows will be deleted from table \"${table.name}\" (undo ↩ is available after deletion)."
            },
            confirmMode = state.settings.deleteConfirmMode,
            allowSkipForLocal = isLocalSqlite,
            onConfirmFinal = {
                showBulkDeleteConfirm = false
                viewModel.deleteSelectedRows()
            },
            onDismiss = { showBulkDeleteConfirm = false }
        )
    }
}

@Composable
private fun StatLine(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(label, color = IdeColors.OnSurfaceMuted, fontSize = 12.sp, modifier = Modifier.weight(1f))
        Text(value, color = IdeColors.OnSurface, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
    }
}

@Composable
private fun ColumnInfoCard(
    col: ColumnInfo,
    isRu: Boolean,
    editable: Boolean = false,
    onRename: () -> Unit = {},
    onDrop: () -> Unit = {}
) {
    Surface(
        color = IdeColors.Surface,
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
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (col.isPrimaryKey) {
                        Icon(Icons.Default.Key, contentDescription = "PK", tint = IdeColors.Warning, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = col.name,
                        color = IdeColors.OnSurface,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp
                    )
                }
                Spacer(Modifier.height(2.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(col.dataType, color = IdeColors.SqlFunction, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    Text(
                        text = if (col.nullable) "NULL" else "NOT NULL",
                        color = if (col.nullable) IdeColors.OnSurfaceMuted else IdeColors.SqlKeyword,
                        fontSize = 11.sp
                    )
                    col.defaultValue?.let { def ->
                        Text("DEFAULT $def", color = IdeColors.OnSurfaceMuted, fontSize = 11.sp)
                    }
                }
                col.foreignKeyRef?.let { fk ->
                    Spacer(Modifier.height(2.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Link, contentDescription = "FK", tint = IdeColors.Success, modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("FK -> $fk", color = IdeColors.Success, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                }
            }
            if (editable) {
                IconButton(onClick = onRename, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Edit,
                        contentDescription = if (isRu) "Переименовать" else "Rename",
                        tint = IdeColors.OnSurfaceMuted,
                        modifier = Modifier.size(17.dp)
                    )
                }
                if (!col.isPrimaryKey) {
                    IconButton(onClick = onDrop, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Default.Delete,
                            contentDescription = if (isRu) "Удалить колонку" else "Drop column",
                            tint = IdeColors.Error,
                            modifier = Modifier.size(17.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun extractRowBinaryMap(
    data: com.droidbeaver.app.model.QueryResult,
    rowIndex: Int
): Map<String, ByteArray?> {
    val raw = data.rowBinaryValues.getOrNull(rowIndex) ?: return emptyMap()
    if (raw.isEmpty()) return emptyMap()
    val out = linkedMapOf<String, ByteArray?>()
    raw.forEach { (colIdx, bytes) ->
        val colName = data.columns.getOrNull(colIdx) ?: return@forEach
        out[colName] = bytes
    }
    return out
}

private data class CellEditSnapshot(
    val tabId: String,
    val rowIndex: Int,
    val colIndex: Int,
    val displayRowNum: Int,
    val columnName: String,
    val originalValue: String?,
    val columns: List<String>,
    val rowList: List<String?>,
    val primaryKeys: Map<String, String?>,
    val originalRowValues: Map<String, String?>,
    val binaryColumnIndices: Set<Int>,
    val originalBinaryValues: Map<String, ByteArray?> = emptyMap()
)

private data class RowSnapshot(
    val tabId: String,
    val rowIndex: Int,
    val displayRowNum: Int,
    val columns: List<String>,
    val rowList: List<String?>,
    val primaryKeys: Map<String, String?>,
    val originalRowValues: Map<String, String?>,
    val binaryColumnIndices: Set<Int>,
    val originalBinaryValues: Map<String, ByteArray?> = emptyMap()
)

