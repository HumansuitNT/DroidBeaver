package com.droidbeaver.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.SchemaDiffResult
import com.droidbeaver.app.model.TableInfo
import com.droidbeaver.app.model.TableType
import com.droidbeaver.app.ui.AppUiState
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.TableSubTab
import com.droidbeaver.app.ui.components.HyperChip
import com.droidbeaver.app.ui.components.HyperIconButton
import com.droidbeaver.app.ui.components.LiquidFlowSearchButton
import com.droidbeaver.app.ui.components.hyperTactile
import com.droidbeaver.app.ui.theme.IdeColors

@Composable
fun NavigatorTab(
    state: AppUiState,
    viewModel: MainViewModel
) {
    val str = L10n
    var showCreateTableDialog by remember { mutableStateOf(false) }
    var showDiffDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(IdeColors.Background)
    ) {
        // Schema chips + Create Table + Refresh
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(IdeColors.Surface)
                .padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                state.schemas.forEach { schema ->
                    HyperChip(
                        selected = schema == state.selectedSchema,
                        onClick = { viewModel.selectSchema(schema) },
                        label = schema,
                        fontSizeSp = 12f
                    )
                }
            }
            LiquidFlowSearchButton(
                value = state.tableSearchQuery,
                onValueChange = { viewModel.updateTableSearch(it) },
                placeholder = str.searchTables,
                size = 34.dp,
                iconSize = 18.dp,
                preferAlignEnd = true
            )
            if (state.tables.size >= 2) {
                HyperIconButton(
                    icon = Icons.AutoMirrored.Filled.CompareArrows,
                    contentDescription = "Schema Diff",
                    onClick = { showDiffDialog = true },
                    active = showDiffDialog,
                    activeColor = IdeColors.Primary,
                    inactiveTint = IdeColors.Primary,
                    size = 34.dp,
                    iconSize = 18.dp
                )
            }
            if (!state.isReadOnly && state.activeConnection?.type != DatabaseType.REDIS) {
                HyperIconButton(
                    icon = Icons.Default.Add,
                    contentDescription = str.add,
                    onClick = { showCreateTableDialog = true },
                    active = true,
                    activeColor = IdeColors.Success,
                    size = 34.dp,
                    iconSize = 18.dp
                )
            }
            HyperIconButton(
                icon = Icons.Default.Refresh,
                contentDescription = str.refresh,
                onClick = { viewModel.loadSchemasAndTables() },
                size = 34.dp,
                iconSize = 18.dp
            )
        }

        // Compact active filter pill (only shown when search is non-empty)
        if (state.tableSearchQuery.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(IdeColors.PrimaryContainer.copy(alpha = 0.4f))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = null,
                    tint = IdeColors.Primary,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = state.tableSearchQuery,
                    color = IdeColors.OnSurface,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = str.clear,
                    tint = IdeColors.OnSurfaceMuted,
                    modifier = Modifier
                        .size(16.dp)
                        .clickable { viewModel.updateTableSearch("") }
                )
            }
        }

        if (state.isLoadingSchema) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = IdeColors.Primary)
        }

        state.connectionError?.let { err ->
            Surface(
                color = IdeColors.Error.copy(alpha = 0.16f),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(
                    text = err,
                    color = IdeColors.Error,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        val filtered = state.tables.filter {
            state.tableSearchQuery.isBlank() || it.name.contains(state.tableSearchQuery, ignoreCase = true)
        }
        val onlyTables = filtered.filter { it.type == TableType.TABLE }
        val onlyViews = filtered.filter { it.type == TableType.VIEW }
        val activeTableName = state.activeTableTab?.table?.name

        if (filtered.isEmpty() && !state.isLoadingSchema) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = str.noTablesFound,
                    color = IdeColors.OnSurfaceMuted,
                    fontSize = 14.sp
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (onlyTables.isNotEmpty()) {
                    item { SectionHeader("${str.tablesSection} (${onlyTables.size})") }
                    items(onlyTables, key = { "T_${it.schema}_${it.name}" }) { table ->
                        TableListCard(
                            table = table,
                            isSelected = activeTableName == table.name,
                            onOpenData = { viewModel.openTable(table, TableSubTab.DATA) },
                            onOpenStructure = { viewModel.openTable(table, TableSubTab.STRUCTURE) },
                            onOpenSql = { viewModel.openTableInSql(table) }
                        )
                    }
                }

                if (onlyViews.isNotEmpty()) {
                    item {
                        Spacer(Modifier.height(6.dp))
                        SectionHeader("${str.viewsSection} (${onlyViews.size})")
                    }
                    items(onlyViews, key = { "V_${it.schema}_${it.name}" }) { view ->
                        TableListCard(
                            table = view,
                            isSelected = activeTableName == view.name,
                            onOpenData = { viewModel.openTable(view, TableSubTab.DATA) },
                            onOpenStructure = { viewModel.openTable(view, TableSubTab.STRUCTURE) },
                            onOpenSql = { viewModel.openTableInSql(view) }
                        )
                    }
                }
            }
        }
    }

    if (showCreateTableDialog && state.activeConnection?.type != DatabaseType.REDIS) {
        CreateTableWizardDialog(
            dbType = state.activeConnection?.type ?: DatabaseType.SQLITE,
            schema = state.selectedSchema,
            onDismiss = { showCreateTableDialog = false },
            onCreate = { sql, onError ->
                viewModel.createTableFromGui(sql) { res ->
                    if (res.isSuccess) showCreateTableDialog = false
                    else onError(res.exceptionOrNull()?.localizedMessage ?: "Ошибка")
                }
            }
        )
    }

    if (showDiffDialog && state.tables.size >= 2) {
        SchemaDiffDialog(
            tables = state.tables,
            viewModel = viewModel,
            onDismiss = { showDiffDialog = false }
        )
    }
}

@Composable
private fun SchemaDiffDialog(
    tables: List<TableInfo>,
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    var srcIdx by remember { mutableIntStateOf(0) }
    var tgtIdx by remember { mutableIntStateOf(1.coerceAtMost(tables.lastIndex)) }
    var diffResult by remember { mutableStateOf<SchemaDiffResult?>(null) }
    var loading by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = IdeColors.Surface,
        title = { Text("Сравнение таблиц (Schema Diff)", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Эталонная таблица (Source):", fontSize = 11.sp, color = IdeColors.OnSurfaceMuted)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    tables.forEachIndexed { i, t ->
                        FilterChip(
                            selected = srcIdx == i,
                            onClick = { srcIdx = i; diffResult = null },
                            label = { Text(t.name, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                        )
                    }
                }
                Text("Целевая таблица (Target):", fontSize = 11.sp, color = IdeColors.OnSurfaceMuted)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    tables.forEachIndexed { i, t ->
                        FilterChip(
                            selected = tgtIdx == i,
                            onClick = { tgtIdx = i; diffResult = null },
                            label = { Text(t.name, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
                        )
                    }
                }

                Button(
                    enabled = !loading && srcIdx != tgtIdx,
                    onClick = {
                        loading = true
                        errorMsg = null
                        viewModel.computeSchemaDiff(tables[srcIdx], tables[tgtIdx]) { res ->
                            loading = false
                            res.onSuccess { diffResult = it }.onFailure { errorMsg = it.localizedMessage }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (loading) "Сравнение..." else "Сравнить структуры", fontSize = 12.sp)
                }

                errorMsg?.let { Text(it, color = IdeColors.Error, fontSize = 12.sp) }

                diffResult?.let { diff ->
                    Text(
                        "Не хватает в ${diff.targetTable}: ${diff.missingInTarget.size} • Лишних: ${diff.extraInTarget.size} • Разные типы: ${diff.typeMismatches.size}",
                        color = IdeColors.Primary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        color = IdeColors.Background,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, IdeColors.Border, RoundedCornerShape(8.dp))
                    ) {
                        Text(
                            text = diff.alterSql,
                            color = IdeColors.OnSurface,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            diffResult?.let { diff ->
                Button(
                    onClick = {
                        viewModel.addNewSqlTab(diff.alterSql)
                        onDismiss()
                    }
                ) { Text("Открыть в SQL") }
            } ?: TextButton(onClick = onDismiss) { Text("Закрыть") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

internal data class DraftColumn(
    val name: String,
    val type: String,
    val isPk: Boolean,
    val notNull: Boolean
)

internal fun buildCreateTableSql(
    dbType: DatabaseType,
    schema: String?,
    tableName: String,
    columns: List<DraftColumn>
): String {
    val fullName = com.droidbeaver.app.ui.qualifyTableName(dbType, schema, tableName.trim())
    val validCols = columns.filter { it.name.isNotBlank() }
    val pkCols = validCols.filter { it.isPk }
    val isCompositePk = pkCols.size > 1

    val defs = validCols.map { col ->
        val qCol = com.droidbeaver.app.ui.quoteSqlIdentifier(col.name.trim(), dbType)
        val colType = col.type.trim()
        require(com.droidbeaver.app.data.DataImporter.isValidSqlColumnType(colType)) {
            "Некорректный тип колонки «${col.name.trim()}»: $colType"
        }
        val pk = when {
            isCompositePk -> ""
            col.isPk && dbType == DatabaseType.SQLITE && colType.equals("INTEGER", true) -> " PRIMARY KEY AUTOINCREMENT"
            col.isPk && (dbType == DatabaseType.MYSQL || dbType == DatabaseType.MARIADB) && colType.uppercase(java.util.Locale.ROOT).contains("INT") -> " PRIMARY KEY AUTO_INCREMENT"
            col.isPk -> " PRIMARY KEY"
            else -> ""
        }
        val nn = if (col.notNull && (!col.isPk || isCompositePk) || (col.isPk && isCompositePk)) " NOT NULL" else ""
        "  $qCol $colType$pk$nn"
    }.toMutableList()

    if (isCompositePk) {
        val pkList = pkCols.joinToString(", ") {
            com.droidbeaver.app.ui.quoteSqlIdentifier(it.name.trim(), dbType)
        }
        defs.add("  PRIMARY KEY ($pkList)")
    }
    return "CREATE TABLE $fullName (\n${defs.joinToString(",\n")}\n);"
}

@Composable
private fun CreateTableWizardDialog(
    dbType: DatabaseType,
    schema: String?,
    onDismiss: () -> Unit,
    onCreate: (sql: String, onError: (String) -> Unit) -> Unit
) {
    var tableName by remember { mutableStateOf("") }
    var columns by remember {
        mutableStateOf(
            listOf(
                DraftColumn("id", if (dbType == DatabaseType.POSTGRESQL) "SERIAL" else "INTEGER", isPk = true, notNull = true),
                DraftColumn("name", if (dbType == DatabaseType.SQLITE) "TEXT" else "VARCHAR(255)", isPk = false, notNull = true)
            )
        )
    }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    fun buildCreateSql(): String = buildCreateTableSql(dbType, schema, tableName, columns)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = IdeColors.Surface,
        title = { Text("Конструктор таблицы (CREATE TABLE)", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = tableName,
                    onValueChange = { tableName = it },
                    label = { Text("Имя таблицы") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Колонки:", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = IdeColors.OnSurfaceMuted)

                columns.forEachIndexed { idx, col ->
                    Surface(
                        color = IdeColors.Background,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, IdeColors.Border, RoundedCornerShape(8.dp))
                    ) {
                        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                OutlinedTextField(
                                    value = col.name,
                                    onValueChange = { v ->
                                        columns = columns.toMutableList().also { it[idx] = col.copy(name = v) }
                                    },
                                    label = { Text("Имя", fontSize = 10.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = col.type,
                                    onValueChange = { v ->
                                        columns = columns.toMutableList().also { it[idx] = col.copy(type = v) }
                                    },
                                    label = { Text("Тип", fontSize = 10.sp) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                if (columns.size > 1) {
                                    IconButton(
                                        onClick = { columns = columns.toMutableList().also { it.removeAt(idx) } },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(Icons.Default.Delete, contentDescription = "Убрать", tint = IdeColors.Error, modifier = Modifier.size(16.dp))
                                    }
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = col.isPk,
                                    onCheckedChange = { v ->
                                        columns = columns.toMutableList().also { it[idx] = col.copy(isPk = v) }
                                    }
                                )
                                Text("PK", fontSize = 11.sp)
                                Spacer(Modifier.width(10.dp))
                                Checkbox(
                                    checked = col.notNull,
                                    onCheckedChange = { v ->
                                        columns = columns.toMutableList().also { it[idx] = col.copy(notNull = v) }
                                    }
                                )
                                Text("NOT NULL", fontSize = 11.sp)
                            }
                        }
                    }
                }

                OutlinedButton(
                    onClick = {
                        columns = columns + DraftColumn("col_${columns.size + 1}", if (dbType == DatabaseType.SQLITE) "TEXT" else "VARCHAR(255)", false, false)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Добавить колонку", fontSize = 12.sp)
                }

                errorMsg?.let { Text(it, color = IdeColors.Error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(
                enabled = tableName.isNotBlank() && columns.any { it.name.isNotBlank() },
                onClick = {
                    errorMsg = null
                    val sqlRes = runCatching { buildCreateSql() }
                    sqlRes.onSuccess { sql ->
                        onCreate(sql) { err -> errorMsg = err }
                    }.onFailure { err ->
                        errorMsg = err.localizedMessage ?: "Некорректные параметры таблицы"
                    }
                }
            ) { Text("Создать") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        color = IdeColors.OnSurfaceMuted,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(vertical = 4.dp, horizontal = 4.dp)
    )
}

@Composable
private fun TableListCard(
    table: TableInfo,
    isSelected: Boolean,
    onOpenData: () -> Unit,
    onOpenStructure: () -> Unit,
    onOpenSql: () -> Unit
) {
    val borderColor = if (isSelected) IdeColors.Primary else IdeColors.Border
    Surface(
        color = IdeColors.Surface,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .hyperTactile(
                pressedScale = 0.97f,
                maxTiltDeg = 5f,
                maxShiftDp = 1.5.dp,
                glowColor = if (table.type == TableType.VIEW) IdeColors.SqlFunction else IdeColors.Primary,
                glowAlpha = 0.11f
            )
            .border(if (isSelected) 1.25.dp else 1.dp, borderColor, RoundedCornerShape(14.dp))
            .clickable(onClick = onOpenData)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = if (table.type == TableType.VIEW) Icons.Default.Visibility else Icons.Default.TableChart,
                contentDescription = null,
                tint = if (table.type == TableType.VIEW) IdeColors.SqlFunction else IdeColors.Primary,
                modifier = Modifier.size(20.dp)
            )
            Spacer(Modifier.width(4.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = table.name,
                    color = IdeColors.OnSurface,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 14.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                table.rowCount?.let { count ->
                    Text(
                        text = "$count строк",
                        color = IdeColors.OnSurfaceMuted,
                        fontSize = 11.sp
                    )
                }
            }

            HyperIconButton(
                icon = Icons.Default.Info,
                contentDescription = "Структура",
                onClick = onOpenStructure,
                inactiveTint = IdeColors.OnSurfaceMuted,
                size = 32.dp,
                iconSize = 17.dp
            )
            HyperIconButton(
                icon = Icons.Default.Code,
                contentDescription = "SELECT в SQL",
                onClick = onOpenSql,
                active = true,
                activeColor = IdeColors.Success,
                size = 32.dp,
                iconSize = 17.dp
            )
        }
    }
}
