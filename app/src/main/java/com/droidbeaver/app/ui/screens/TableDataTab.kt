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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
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
import com.droidbeaver.app.model.SearchOperator
import com.droidbeaver.app.model.TableType
import com.droidbeaver.app.ui.AppUiState
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.SqlHighlighter
import com.droidbeaver.app.ui.TableSubTab
import com.droidbeaver.app.ui.components.TripleConfirmDeleteDialog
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
    val clipboard = LocalClipboardManager.current
    var searchDraft by remember(tab.id) { mutableStateOf(tab.searchText) }
    var filterDraft by remember(tab.id) { mutableStateOf(tab.filterWhere) }
    var showWhereBar by remember(tab.id) { mutableStateOf(tab.filterWhere.isNotBlank()) }
    var showExportMenu by remember { mutableStateOf(false) }
    var showSelectedExportMenu by remember { mutableStateOf(false) }
    var showPageSizeMenu by remember { mutableStateOf(false) }
    var showSearchColsDialog by remember { mutableStateOf(false) }
    var showHideColsDialog by remember { mutableStateOf(false) }
    var showPresetsDialog by remember { mutableStateOf(false) }

    var editingCell by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var inspectingRowIndex by remember { mutableStateOf<Int?>(null) }
    var showInsertDialog by remember { mutableStateOf(false) }
    var insertPrefill by remember { mutableStateOf<Map<String, String?>>(emptyMap()) }
    var deletingRowIndex by remember { mutableStateOf<Int?>(null) }
    var showBulkDeleteConfirm by remember { mutableStateOf(false) }

    // GUI ALTER TABLE dialogs
    var showAddColumnDialog by remember { mutableStateOf(false) }
    var renamingColumn by remember { mutableStateOf<ColumnInfo?>(null) }
    var droppingColumn by remember { mutableStateOf<ColumnInfo?>(null) }

    var columnStatsDialog by remember { mutableStateOf<ColumnStats?>(null) }
    var columnStatsLoading by remember { mutableStateOf<String?>(null) }

    // Live Auto-Refresh coroutine loop
    LaunchedEffect(tab.id, tab.autoRefreshSec) {
        val sec = tab.autoRefreshSec
        if (sec > 0) {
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

    val importPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importDataFileIntoActiveTable(uri)
    }

    val isEditable = table.type == TableType.TABLE && !state.isReadOnly

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(IdeColors.Background)
    ) {
        // Table header bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(IdeColors.Surface)
                .padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = table.name,
                color = IdeColors.OnSurface,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                fontSize = 14.sp,
                modifier = Modifier.weight(1f)
            )
            if (tab.subTab == TableSubTab.DATA && tab.data != null) {
                IconButton(
                    onClick = { viewModel.toggleFreezeFirstColumn() },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.Default.PushPin,
                        contentDescription = "Freeze first column",
                        tint = if (tab.freezeFirstColumn) IdeColors.Primary else IdeColors.OnSurfaceMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = { showHideColsDialog = true },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.Default.VisibilityOff,
                        contentDescription = "Hide columns",
                        tint = if (tab.hiddenColumns.isNotEmpty()) IdeColors.Warning else IdeColors.OnSurfaceMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = { viewModel.toggleMultiSelectMode() },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        Icons.Default.CheckBox,
                        contentDescription = "Multi-select",
                        tint = if (tab.multiSelectMode) IdeColors.Primary else IdeColors.OnSurfaceMuted,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            if (isEditable && tab.subTab == TableSubTab.DATA) {
                IconButton(
                    onClick = {
                        insertPrefill = emptyMap()
                        showInsertDialog = true
                    },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = str.add, tint = IdeColors.Success)
                }
                IconButton(onClick = { importPicker.launch(arrayOf("*/*")) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Default.FileUpload, contentDescription = "Import CSV/JSON", tint = IdeColors.Warning)
                }
            }
            if (tab.subTab == TableSubTab.DATA && tab.data != null) {
                Box {
                    IconButton(onClick = { showExportMenu = true }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.FileDownload, contentDescription = "Export", tint = IdeColors.Primary)
                    }
                    DropdownMenu(
                        expanded = showExportMenu,
                        onDismissRequest = { showExportMenu = false }
                    ) {
                        ExportFormat.entries.forEach { fmt ->
                            DropdownMenuItem(
                                text = { Text("Export ${fmt.label}") },
                                onClick = {
                                    showExportMenu = false
                                    viewModel.exportActiveTable(fmt)
                                }
                            )
                        }
                    }
                }
            }
            IconButton(onClick = { viewModel.reloadActiveTable() }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.Refresh, contentDescription = str.refresh, tint = IdeColors.OnSurface)
            }
        }

        // Multi-Select contextual bar
        if (tab.multiSelectMode && tab.subTab == TableSubTab.DATA) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(IdeColors.PrimaryContainer)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (isRu) "Выбрано: ${tab.selectedRowIndices.size}" else "Selected: ${tab.selectedRowIndices.size}",
                    color = IdeColors.OnSurface,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { viewModel.selectAllVisibleRows() }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.SelectAll, contentDescription = "Select all", tint = IdeColors.OnSurface)
                }
                if (tab.selectedRowIndices.isNotEmpty()) {
                    Box {
                        IconButton(onClick = { showSelectedExportMenu = true }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.FileDownload, contentDescription = "Export selected", tint = IdeColors.Primary)
                        }
                        DropdownMenu(
                            expanded = showSelectedExportMenu,
                            onDismissRequest = { showSelectedExportMenu = false }
                        ) {
                            ExportFormat.entries.forEach { fmt ->
                                DropdownMenuItem(
                                    text = { Text("Selected -> ${fmt.label}") },
                                    onClick = {
                                        showSelectedExportMenu = false
                                        viewModel.exportSelectedRows(fmt)
                                    }
                                )
                            }
                        }
                    }
                    if (isEditable) {
                        IconButton(onClick = { showBulkDeleteConfirm = true }, modifier = Modifier.size(32.dp)) {
                            Icon(Icons.Default.Delete, contentDescription = str.delete, tint = IdeColors.Error)
                        }
                    }
                }
                IconButton(onClick = { viewModel.toggleMultiSelectMode() }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.Close, contentDescription = str.close, tint = IdeColors.OnSurface)
                }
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

        // Undo safety warning banner (no PK, CASCADE/triggers, BLOBs, etc.)
        val undoSafety = tab.undoSafety
        if (isEditable && tab.subTab == TableSubTab.DATA && undoSafety != null &&
            (!undoSafety.isSafeForDeleteUndo || !undoSafety.isSafeForUpdateUndo)
        ) {
            Surface(
                color = IdeColors.Warning.copy(alpha = 0.14f),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.5.dp, IdeColors.Warning.copy(alpha = 0.45f))
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = IdeColors.Warning,
                        modifier = Modifier.size(16.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = str.undoUnsafeTitle,
                            color = IdeColors.Warning,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold
                        )
                        val detail = buildString {
                            if (undoSafety.warnings.isNotEmpty()) {
                                append(undoSafety.warnings.joinToString(" • "))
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
                }
            }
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
                    verticalAlignment = Alignment.CenterVertically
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
                    Spacer(Modifier.width(4.dp))
                    // Column Scope Selector button
                    IconButton(onClick = { showSearchColsDialog = true }) {
                        Icon(
                            Icons.Default.ViewColumn,
                            contentDescription = "Search columns",
                            tint = if (tab.searchColumns.isNotEmpty()) IdeColors.Primary else IdeColors.OnSurfaceMuted
                        )
                    }
                    FilledTonalIconButton(onClick = { viewModel.applyTableSearch(searchDraft) }) {
                        Icon(Icons.Default.Search, contentDescription = "Search")
                    }
                    IconButton(onClick = { showWhereBar = !showWhereBar }) {
                        Icon(
                            Icons.Default.FilterAlt,
                            contentDescription = "SQL WHERE",
                            tint = if (showWhereBar || tab.filterWhere.isNotBlank()) IdeColors.Primary else IdeColors.OnSurfaceMuted
                        )
                    }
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
                    // Live Auto-Refresh chip (Off -> 5s -> 10s -> 30s)
                    FilterChip(
                        selected = tab.autoRefreshSec > 0,
                        onClick = {
                            val next = when (tab.autoRefreshSec) {
                                0 -> 5
                                5 -> 10
                                10 -> 30
                                else -> 0
                            }
                            viewModel.setTableAutoRefresh(next)
                        },
                        label = {
                            Text(
                                if (tab.autoRefreshSec == 0) str.autoRefreshOff else "Live ${tab.autoRefreshSec}s",
                                fontSize = 10.sp
                            )
                        }
                    )

                    // Filter Presets chip
                    AssistChip(
                        onClick = { showPresetsDialog = true },
                        leadingIcon = { Icon(Icons.Default.Bookmark, contentDescription = null, modifier = Modifier.size(14.dp)) },
                        label = { Text(str.presets, fontSize = 10.sp) }
                    )

                    // Operator selector chip (cycles Contains -> Equals -> Starts With)
                    AssistChip(
                        onClick = {
                            val ops = SearchOperator.entries
                            val next = ops[(tab.searchOperator.ordinal + 1) % ops.size]
                            viewModel.setSearchOperator(next)
                        },
                        label = {
                            Text(
                                if (isRu) tab.searchOperator.labelRu else tab.searchOperator.labelEn,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    )

                    FilterChip(
                        selected = tab.searchColumns.isEmpty(),
                        onClick = { viewModel.setSearchColumns(emptySet()) },
                        label = { Text(str.allCols, fontSize = 11.sp) }
                    )
                    quickCols.take(12).forEach { col ->
                        val isOnlyThis = tab.searchColumns.size == 1 && col in tab.searchColumns
                        val isIncluded = col in tab.searchColumns
                        FilterChip(
                            selected = isIncluded,
                            onClick = {
                                if (isOnlyThis) viewModel.setSearchColumns(emptySet())
                                else viewModel.setSearchColumns(setOf(col))
                            },
                            label = { Text(col, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                        )
                    }
                }

                if (showWhereBar) {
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
                        FilledTonalButton(
                            onClick = { viewModel.applyFilter(filterDraft) },
                            contentPadding = PaddingValues(horizontal = 10.dp)
                        ) {
                            Text(str.ok, fontSize = 12.sp)
                        }
                    }
                }

                val data = tab.data
                if (data != null) {
                    val pkSet = tab.columns.filter { it.isPrimaryKey }.map { it.name }.toSet()
                    DatabaseDataGrid(
                        result = data,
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
                            { r, c -> editingCell = r to c }
                        } else {
                            { r, _ -> inspectingRowIndex = r }
                        },
                        onRowLongClick = { r -> inspectingRowIndex = r },
                        onToggleRowSelect = { r -> viewModel.toggleRowSelection(r) },
                        onDeleteRow = if (isEditable) {
                            { r -> deletingRowIndex = r }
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
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val totalPart = data.totalCount?.let { if (isRu) "из $it " else "/ $it " } ?: ""
                        Text(
                            text = "${data.rows.size} $totalPart${str.rowsWord} • ${data.executionTimeMs}ms",
                            color = IdeColors.OnSurfaceMuted,
                            fontSize = 11.sp,
                            modifier = Modifier.weight(1f)
                        )

                        Box {
                            TextButton(
                                onClick = { showPageSizeMenu = true },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp)
                            ) {
                                Text("${str.pageLimit}: ${tab.pageSize}", fontSize = 11.sp)
                            }
                            DropdownMenu(
                                expanded = showPageSizeMenu,
                                onDismissRequest = { showPageSizeMenu = false }
                            ) {
                                listOf(50, 100, 500, 1000).forEach { sz ->
                                    DropdownMenuItem(
                                        text = { Text("$sz ${str.rowsWord}") },
                                        onClick = {
                                            showPageSizeMenu = false
                                            viewModel.setPageSize(sz)
                                        }
                                    )
                                }
                            }
                        }

                        IconButton(
                            onClick = { viewModel.prevPage() },
                            enabled = tab.pageOffset > 0,
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(Icons.Default.ChevronLeft, contentDescription = str.prevPage)
                        }
                        IconButton(
                            onClick = { viewModel.nextPage() },
                            enabled = hasNextPage,
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(Icons.Default.ChevronRight, contentDescription = str.nextPage)
                        }
                    }
                }
            }

            TableSubTab.STRUCTURE -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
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
                    items(tab.columns) { col ->
                        ColumnInfoCard(
                            col = col,
                            editable = isEditable,
                            onRename = { renamingColumn = col },
                            onDrop = { droppingColumn = col }
                        )
                    }

                    if (tab.indexes.isNotEmpty()) {
                        item {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                if (isRu) "ИНДЕКСЫ (${tab.indexes.size})" else "INDEXES (${tab.indexes.size})",
                                color = IdeColors.OnSurfaceMuted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        items(tab.indexes) { idx ->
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
                                clipboard.setText(AnnotatedString(tab.ddl))
                                viewModel.showBanner(if (isRu) "DDL скопирован в буфер" else "DDL copied to clipboard")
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
                        Text(
                            text = SqlHighlighter.highlight(tab.ddl, palette),
                            fontFamily = FontFamily.Monospace,
                            fontSize = state.settings.sqlFontSizeSp.sp,
                            lineHeight = (state.settings.sqlFontSizeSp + 7).sp
                        )
                    }
                }
            }
        }
    }

    // Column Picker Dialog for Search Scope
    if (showSearchColsDialog) {
        val availableCols = tab.columns.map { it.name }.ifEmpty { tab.data?.columns.orEmpty() }
        var draftSelection by remember(tab.id, tab.searchColumns) { mutableStateOf(tab.searchColumns) }
        AlertDialog(
            onDismissRequest = { showSearchColsDialog = false },
            containerColor = IdeColors.Surface,
            title = { Text("Колонки для поиска", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { draftSelection = emptySet() }, modifier = Modifier.weight(1f)) {
                            Text("Все колонки", fontSize = 11.sp)
                        }
                        OutlinedButton(onClick = { draftSelection = availableCols.toSet() }, modifier = Modifier.weight(1f)) {
                            Text("Отметить все", fontSize = 11.sp)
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
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.setSearchColumns(draftSelection)
                        showSearchColsDialog = false
                    }
                ) { Text("Применить") }
            },
            dismissButton = {
                TextButton(onClick = { showSearchColsDialog = false }) { Text("Отмена") }
            }
        )
    }

    // Column Statistics Dialog
    columnStatsDialog?.let { stats ->
        AlertDialog(
            onDismissRequest = { columnStatsDialog = null },
            containerColor = IdeColors.Surface,
            title = { Text("Статистика: ${stats.columnName}", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    StatLine("Всего строк (COUNT *)", stats.totalRows.toString())
                    StatLine("Заполнено (NOT NULL)", stats.nonNullRows.toString())
                    StatLine("Пустых (NULL)", stats.nullRows.toString())
                    StatLine("Уникальных (DISTINCT)", stats.distinctValues.toString())
                    StatLine("Минимум (MIN)", stats.minValue ?: "NULL")
                    StatLine("Максимум (MAX)", stats.maxValue ?: "NULL")
                    stats.avgValue?.let { StatLine("Среднее (AVG)", it) }
                }
            },
            confirmButton = {
                TextButton(onClick = { columnStatsDialog = null }) { Text("Закрыть") }
            }
        )
    }

    // Cell Edit Dialog (with Smart Preview + FK Jump!)
    editingCell?.let { (rowIdx, colIdx) ->
        val data = tab.data
        val colName = data?.columns?.getOrNull(colIdx) ?: ""
        val colMeta = tab.columns.firstOrNull { it.name.equals(colName, ignoreCase = true) }
        val currentVal = data?.rows?.getOrNull(rowIdx)?.getOrNull(colIdx)
        var textValue by remember(rowIdx, colIdx) { mutableStateOf(currentVal ?: "") }
        var isNull by remember(rowIdx, colIdx) { mutableStateOf(currentVal == null) }
        val preview = remember(textValue) { DataImporter.smartPreview(textValue) }

        AlertDialog(
            onDismissRequest = { editingCell = null },
            containerColor = IdeColors.Surface,
            title = { Text("Изменить: $colName", fontFamily = FontFamily.Monospace, fontSize = 15.sp) },
            text = {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.verticalScroll(rememberScrollState())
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
                                TextButton(
                                    onClick = {
                                        editingCell = null
                                        viewModel.jumpToForeignKey(fkRef, currentVal)
                                    },
                                    contentPadding = PaddingValues(horizontal = 6.dp)
                                ) {
                                    Text("${str.jumpToFk} →", fontSize = 11.sp)
                                }
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = isNull, onCheckedChange = { isNull = it })
                        Text("NULL", fontSize = 13.sp)
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = {
                                editingCell = null
                                inspectingRowIndex = rowIdx
                            }
                        ) { Text("Вся строка", fontSize = 12.sp) }
                    }
                    OutlinedTextField(
                        value = textValue,
                        onValueChange = {
                            textValue = it
                            isNull = false
                        },
                        enabled = !isNull,
                        label = { Text("Значение") },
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
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, IdeColors.Border, RoundedCornerShape(6.dp))
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                Text(
                                    "Форматированный ${preview.badge ?: ""}",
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
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.updateCell(rowIdx, colIdx, if (isNull) null else textValue)
                        editingCell = null
                    }
                ) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { editingCell = null }) { Text("Отмена") }
            }
        )
    }

    // Row Inspector (Vertical multi-field editor + Smart JSON / HTML / Unix Timestamp hints!)
    inspectingRowIndex?.let { rowIdx ->
        val data = tab.data
        val row = data?.rows?.getOrNull(rowIdx)
        val dbType = state.activeConnection?.type ?: DatabaseType.MYSQL
        if (data != null && row != null) {
            val fieldValues = remember(rowIdx, data) {
                mutableStateMapOf<String, String?>().apply {
                    data.columns.forEachIndexed { idx, col -> put(col, row.getOrNull(idx)) }
                }
            }
            AlertDialog(
                onDismissRequest = { inspectingRowIndex = null },
                containerColor = IdeColors.Surface,
                title = {
                    Text(
                        "${str.rowInspectorTitle} #${tab.pageOffset + rowIdx + 1}",
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 430.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(DataExporter.formatSingleRowAsJson(data.columns, row)))
                                    viewModel.showBanner(if (isRu) "Строка скопирована как JSON" else "Row copied as JSON")
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 6.dp)
                            ) { Text("JSON", fontSize = 11.sp) }
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(
                                        AnnotatedString(DataExporter.formatSingleRowAsInsert(table.name, data.columns, row, dbType))
                                    )
                                    viewModel.showBanner(if (isRu) "INSERT скопирован в буфер" else "SQL INSERT copied")
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(horizontal = 6.dp)
                            ) { Text("SQL", fontSize = 11.sp) }
                            if (isEditable) {
                                FilledTonalButton(
                                    onClick = {
                                        val pkNames = tab.columns.filter { it.isPrimaryKey }.map { it.name }.toSet()
                                        val prefill = linkedMapOf<String, String?>()
                                        data.columns.forEachIndexed { idx, col ->
                                            if (col !in pkNames) {
                                                prefill[col] = row.getOrNull(idx)
                                            }
                                        }
                                        insertPrefill = prefill
                                        inspectingRowIndex = null
                                        showInsertDialog = true
                                    },
                                    modifier = Modifier.weight(1.2f),
                                    contentPadding = PaddingValues(horizontal = 6.dp)
                                ) { Text(str.duplicateRow, fontSize = 11.sp) }
                            }
                        }
                        data.columns.forEach { col ->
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
                                        FilterChip(
                                            selected = isFieldNull,
                                            onClick = {
                                                fieldValues[col] = if (isFieldNull) "" else null
                                            },
                                            label = { Text(str.setNull, fontSize = 10.sp) }
                                        )
                                    }
                                }
                                colMeta?.foreignKeyRef?.let { fkRef ->
                                    if (!currentVal.isNullOrBlank()) {
                                        TextButton(
                                            onClick = {
                                                inspectingRowIndex = null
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
                },
                confirmButton = {
                    if (isEditable) {
                        Button(
                            onClick = {
                                viewModel.updateRowMultipleColumns(rowIdx, fieldValues.toMap())
                                inspectingRowIndex = null
                            }
                        ) { Text(str.save) }
                    } else {
                        TextButton(onClick = { inspectingRowIndex = null }) { Text(str.close) }
                    }
                },
                dismissButton = {
                    Row {
                        if (isEditable) {
                            TextButton(
                                onClick = {
                                    inspectingRowIndex = null
                                    deletingRowIndex = rowIdx
                                }
                            ) { Text(str.delete, color = IdeColors.Error) }
                        }
                        TextButton(onClick = { inspectingRowIndex = null }) { Text(str.cancel) }
                    }
                }
            )
        }
    }

    // Insert / Duplicate Row Dialog
    if (showInsertDialog) {
        val valuesMap = remember(tab.columns, insertPrefill) {
            mutableStateMapOf<String, String?>().apply {
                tab.columns.forEach { col ->
                    val pre = insertPrefill[col.name]
                    put(col.name, pre)
                }
            }
        }
        AlertDialog(
            onDismissRequest = { showInsertDialog = false },
            containerColor = IdeColors.Surface,
            title = { Text("${str.newRowTitle} ${table.name}", fontSize = 15.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        str.insertEmptyHint,
                        color = IdeColors.OnSurfaceMuted,
                        fontSize = 11.sp
                    )
                    tab.columns.forEach { col ->
                        val cur = valuesMap[col.name]
                        val isFieldNull = cur == null
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            OutlinedTextField(
                                value = cur ?: "",
                                onValueChange = { valuesMap[col.name] = it },
                                enabled = !isFieldNull,
                                label = {
                                    val nullSuffix = if (isFieldNull) " (NULL/DEF)" else ""
                                    Text("${col.name} (${col.dataType})${if (col.isPrimaryKey) " PK" else ""}$nullSuffix")
                                },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            FilterChip(
                                selected = isFieldNull,
                                onClick = {
                                    valuesMap[col.name] = if (isFieldNull) "" else null
                                },
                                label = { Text(str.setNull, fontSize = 10.sp) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.insertRow(valuesMap.toMap())
                        showInsertDialog = false
                    }
                ) { Text(str.add) }
            },
            dismissButton = {
                TextButton(onClick = { showInsertDialog = false }) { Text(str.cancel) }
            }
        )
    }

    // Filter Presets Dialog
    if (showPresetsDialog) {
        val tablePresets = state.filterPresets.filter { it.tableName.equals(table.name, ignoreCase = true) }
        var newPresetName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showPresetsDialog = false },
            containerColor = IdeColors.Surface,
            title = { Text("${str.presets}: ${table.name}", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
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
                        Button(
                            enabled = tab.searchText.isNotBlank() || tab.filterWhere.isNotBlank(),
                            onClick = {
                                viewModel.saveCurrentFilterPreset(newPresetName)
                                newPresetName = ""
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp)
                        ) { Text(str.save, fontSize = 11.sp) }
                    }
                    if (tablePresets.isEmpty()) {
                        Text("Нет сохранённых пресетов для этой таблицы.", color = IdeColors.OnSurfaceMuted, fontSize = 12.sp)
                    } else {
                        tablePresets.forEach { preset ->
                            Surface(
                                color = IdeColors.Background,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, IdeColors.Border, RoundedCornerShape(8.dp))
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
                                            if (preset.searchText.isNotBlank()) append("Поиск: «${preset.searchText}» ")
                                            if (preset.filterWhere.isNotBlank()) append("WHERE ${preset.filterWhere}")
                                        }
                                        Text(desc, color = IdeColors.OnSurfaceMuted, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                    }
                                    IconButton(onClick = { viewModel.deleteFilterPreset(preset.id) }) {
                                        Icon(Icons.Default.Delete, contentDescription = str.delete, tint = IdeColors.Error, modifier = Modifier.size(18.dp))
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPresetsDialog = false }) { Text(str.close) }
            }
        )
    }

    // GUI ALTER TABLE: Add Column
    if (showAddColumnDialog) {
        var colName by remember { mutableStateOf("") }
        var colType by remember {
            mutableStateOf(if (state.activeConnection?.type == DatabaseType.SQLITE) "TEXT" else "VARCHAR(255)")
        }
        var notNull by remember { mutableStateOf(false) }
        var defVal by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddColumnDialog = false },
            containerColor = IdeColors.Surface,
            title = { Text("ALTER TABLE: ${str.addColumn}", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = colName, onValueChange = { colName = it }, label = { Text("Имя колонки") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = colType, onValueChange = { colType = it }, label = { Text("Тип данных (TEXT, INT, VARCHAR(255))") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = defVal, onValueChange = { defVal = it }, label = { Text("DEFAULT (опционально)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = notNull, onCheckedChange = { notNull = it })
                        Text("NOT NULL", fontSize = 13.sp)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = colName.isNotBlank() && colType.isNotBlank(),
                    onClick = {
                        viewModel.alterAddColumn(colName, colType, notNull, defVal)
                        showAddColumnDialog = false
                    }
                ) { Text(str.add) }
            },
            dismissButton = {
                TextButton(onClick = { showAddColumnDialog = false }) { Text(str.cancel) }
            }
        )
    }

    // GUI ALTER TABLE: Rename Column
    renamingColumn?.let { col ->
        var newName by remember(col.name) { mutableStateOf(col.name) }
        AlertDialog(
            onDismissRequest = { renamingColumn = null },
            containerColor = IdeColors.Surface,
            title = { Text("${str.renameColumn}: ${col.name}", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Новое имя колонки") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = newName.isNotBlank() && newName != col.name,
                    onClick = {
                        viewModel.alterRenameColumn(col.name, newName)
                        renamingColumn = null
                    }
                ) { Text(str.save) }
            },
            dismissButton = {
                TextButton(onClick = { renamingColumn = null }) { Text(str.cancel) }
            }
        )
    }

    // GUI ALTER TABLE: Drop Column (Triple confirmation!)
    droppingColumn?.let { col ->
        TripleConfirmDeleteDialog(
            title = "${str.dropColumn}: ${col.name}",
            description = "Выполнить ALTER TABLE ${table.name} DROP COLUMN ${col.name}? Все данные в этой колонке будут удалены.",
            confirmMode = state.settings.deleteConfirmMode,
            allowSkipForLocal = state.activeConnection?.type == DatabaseType.SQLITE,
            onConfirmFinal = {
                viewModel.alterDropColumn(col.name)
                droppingColumn = null
            },
            onDismiss = { droppingColumn = null }
        )
    }

    // Hide/Show Columns Dialog
    if (showHideColsDialog) {
        val availableCols = tab.columns.map { it.name }.ifEmpty { tab.data?.columns.orEmpty() }
        var draftHidden by remember(tab.id, tab.hiddenColumns) { mutableStateOf(tab.hiddenColumns) }
        AlertDialog(
            onDismissRequest = { showHideColsDialog = false },
            containerColor = IdeColors.Surface,
            title = { Text("Видимость колонок", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    TextButton(onClick = { draftHidden = emptySet() }) {
                        Text("Показать все колонки", fontSize = 12.sp)
                    }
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
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.setHiddenColumns(draftHidden)
                        showHideColsDialog = false
                    }
                ) { Text("Применить") }
            },
            dismissButton = {
                TextButton(onClick = { showHideColsDialog = false }) { Text("Отмена") }
            }
        )
    }

    // 3-Step Delete Single Row Confirmation
    val isLocalSqlite = state.activeConnection?.type == DatabaseType.SQLITE
    deletingRowIndex?.let { rowIdx ->
        TripleConfirmDeleteDialog(
            title = "Удалить строку #${tab.pageOffset + rowIdx + 1}",
            description = "Запись #${tab.pageOffset + rowIdx + 1} будет удалена из таблицы «${table.name}» (после удаления доступен откат ↩).",
            confirmMode = state.settings.deleteConfirmMode,
            allowSkipForLocal = isLocalSqlite,
            onConfirmFinal = {
                viewModel.deleteRow(rowIdx)
                deletingRowIndex = null
            },
            onDismiss = { deletingRowIndex = null }
        )
    }

    // 3-Step Bulk Delete Confirmation
    if (showBulkDeleteConfirm) {
        TripleConfirmDeleteDialog(
            title = "Удалить ${tab.selectedRowIndices.size} строк",
            description = "Выбранные ${tab.selectedRowIndices.size} записей будут удалены из таблицы «${table.name}» (после удаления доступен откат ↩).",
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
                    Icon(Icons.Default.Edit, contentDescription = "Переименовать", tint = IdeColors.OnSurfaceMuted, modifier = Modifier.size(17.dp))
                }
                if (!col.isPrimaryKey) {
                    IconButton(onClick = onDrop, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Default.Delete, contentDescription = "Удалить колонку", tint = IdeColors.Error, modifier = Modifier.size(17.dp))
                    }
                }
            }
        }
    }
}
