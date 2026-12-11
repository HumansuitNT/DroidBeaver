package com.droidbeaver.app.ui.screens

import android.graphics.Paint
import android.text.TextPaint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.data.ExportFormat
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.SavedScript
import com.droidbeaver.app.ui.AppUiState
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.SqlHighlighter
import com.droidbeaver.app.ui.components.TripleConfirmDeleteDialog
import com.droidbeaver.app.ui.theme.IdeColors
import com.droidbeaver.app.ui.theme.LocalIdePalette

private val QUICK_SNIPPETS = listOf(
    "SELECT ", "FROM ", "WHERE ", "JOIN ", "ORDER BY ", "GROUP BY ", "LIMIT 50", "INSERT INTO ", "UPDATE ", "DELETE FROM ", "*", ";"
)

@Composable
fun SqlEditorTab(
    state: AppUiState,
    viewModel: MainViewModel
) {
    val sqlTab = state.activeSqlTab
    if (sqlTab == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(IdeColors.Background),
            contentAlignment = Alignment.Center
        ) {
            Button(onClick = { viewModel.addNewSqlTab() }) {
                Text("Открыть новую SQL-вкладку")
            }
        }
        return
    }

    var tfv by remember(sqlTab.id) { mutableStateOf(TextFieldValue(sqlTab.sqlText)) }
    LaunchedEffect(sqlTab.sqlText) {
        if (tfv.text != sqlTab.sqlText) {
            tfv = TextFieldValue(sqlTab.sqlText, selection = TextRange(sqlTab.sqlText.length))
        }
    }

    val selectedText = remember(tfv) {
        val sel = tfv.selection
        if (!sel.collapsed && sel.min >= 0 && sel.max <= tfv.text.length) {
            tfv.text.substring(sel.min, sel.max).trim()
        } else ""
    }

    var showHistory by remember { mutableStateOf(false) }
    var showSavedScripts by remember { mutableStateOf(false) }
    var showSaveScriptDialog by remember { mutableStateOf(false) }
    var showExportMenu by remember { mutableStateOf(false) }
    var showChartDialog by remember { mutableStateOf(false) }
    var pendingDestructiveSql by remember { mutableStateOf<String?>(null) }
    var deletingScript by remember { mutableStateOf<SavedScript?>(null) }
    var inspectingCell by remember { mutableStateOf<Pair<String, String?>?>(null) }
    val clipboard = LocalClipboardManager.current

    val sqlDumpPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.importSqlDumpFile(uri)
    }

    val tableNames = remember(state.tables) { state.tables.map { it.name } }
    val suggestions = remember(tfv.text, tableNames, state.allKnownColumns) {
        SqlHighlighter.suggestCompletions(tfv.text, tableNames, state.allKnownColumns)
    }

    fun triggerRun(query: String) {
        if (SqlHighlighter.isDestructiveSql(query)) {
            pendingDestructiveSql = query
        } else {
            viewModel.executeSql(query)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(IdeColors.Background)
    ) {
        // Primary SQL Toolbar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(IdeColors.Surface)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            if (sqlTab.isRunning) {
                Button(
                    onClick = { viewModel.cancelSql() },
                    colors = ButtonDefaults.buttonColors(containerColor = IdeColors.Error),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Отменить", fontSize = 12.sp)
                }
            } else {
                Button(
                    onClick = { triggerRun(selectedText.ifEmpty { tfv.text }) },
                    enabled = tfv.text.isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = IdeColors.Success),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (selectedText.isNotEmpty()) "Выделенное" else "Выполнить", fontSize = 12.sp)
                }
            }

            IconButton(
                onClick = { viewModel.explainSql(selectedText.ifEmpty { tfv.text }) },
                enabled = !sqlTab.isRunning && tfv.text.isNotBlank(),
                modifier = Modifier.size(34.dp)
            ) {
                Icon(Icons.Default.Speed, contentDescription = "EXPLAIN план", tint = IdeColors.Primary)
            }
            IconButton(
                onClick = { viewModel.beautifySql() },
                enabled = tfv.text.isNotBlank(),
                modifier = Modifier.size(34.dp)
            ) {
                Icon(Icons.Default.AutoFixHigh, contentDescription = "Форматировать SQL", tint = IdeColors.SqlFunction)
            }
            if (!state.isReadOnly) {
                IconButton(
                    onClick = { sqlDumpPicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(Icons.Default.FileUpload, contentDescription = "Импорт .sql дампа", tint = IdeColors.Warning)
                }
            }

            val activeRes = sqlTab.activeResult
            if (activeRes != null && activeRes.isTabular && activeRes.columns.size >= 2 && activeRes.rows.isNotEmpty()) {
                IconButton(
                    onClick = { showChartDialog = true },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(Icons.Default.BarChart, contentDescription = "График", tint = IdeColors.Success)
                }
            }

            if (activeRes != null && activeRes.isTabular) {
                Box {
                    IconButton(onClick = { showExportMenu = true }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Default.FileDownload, contentDescription = "Экспорт", tint = IdeColors.Primary)
                    }
                    DropdownMenu(expanded = showExportMenu, onDismissRequest = { showExportMenu = false }) {
                        ExportFormat.entries.forEach { fmt ->
                            DropdownMenuItem(
                                text = { Text("Экспорт в ${fmt.label}") },
                                onClick = {
                                    showExportMenu = false
                                    viewModel.exportActiveSqlResult(fmt)
                                }
                            )
                        }
                    }
                }
            }

            IconButton(
                onClick = { showSaveScriptDialog = true },
                enabled = tfv.text.isNotBlank(),
                modifier = Modifier.size(34.dp)
            ) {
                Icon(Icons.Default.BookmarkAdd, contentDescription = "Сохранить скрипт", tint = IdeColors.Warning)
            }
            IconButton(onClick = { showSavedScripts = true }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.Bookmark, contentDescription = "Скрипты", tint = IdeColors.OnSurface)
            }
            IconButton(onClick = { showHistory = true }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Default.History, contentDescription = "История", tint = IdeColors.OnSurface)
            }
            IconButton(
                onClick = {
                    tfv = TextFieldValue("")
                    viewModel.updateSqlText("")
                },
                modifier = Modifier.size(34.dp)
            ) {
                Icon(Icons.Default.ClearAll, contentDescription = "Очистить", tint = IdeColors.OnSurfaceMuted)
            }
        }

        // Autocomplete bar
        if (state.settings.sqlAutocomplete && suggestions.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(IdeColors.PrimaryContainer.copy(alpha = 0.45f))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                suggestions.forEach { suggestion ->
                    Surface(
                        color = IdeColors.Primary,
                        shape = RoundedCornerShape(6.dp),
                        modifier = Modifier.clickable {
                            val replaced = tfv.text.replace(Regex("([A-Za-z0-9_]+)$"), "$suggestion ")
                            tfv = TextFieldValue(replaced, TextRange(replaced.length))
                            viewModel.updateSqlText(replaced)
                        }
                    ) {
                        Text(
                            text = suggestion,
                            color = Color.White,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }

        // Quick SQL keyword bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(IdeColors.SurfaceVariant)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            QUICK_SNIPPETS.forEach { snippet ->
                Surface(
                    color = IdeColors.Surface,
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .border(1.dp, IdeColors.Border, RoundedCornerShape(6.dp))
                        .clickable {
                            val current = tfv.text
                            val sep = if (current.isNotEmpty() && !current.endsWith(" ") && !current.endsWith("\n")) " " else ""
                            val updated = current + sep + snippet
                            tfv = TextFieldValue(updated, TextRange(updated.length))
                            viewModel.updateSqlText(updated)
                        }
                ) {
                    Text(
                        text = snippet.trim(),
                        color = IdeColors.SqlKeyword,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        // SQL Code Editor pane
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(155.dp)
                .background(IdeColors.EditorBg)
                .border(0.5.dp, IdeColors.Border)
                .verticalScroll(rememberScrollState())
                .padding(12.dp)
        ) {
            if (tfv.text.isEmpty()) {
                Text(
                    text = "-- Введите один или несколько SQL-запросов через ;\n-- Выделите часть текста, чтобы выполнить только её",
                    color = IdeColors.SqlComment,
                    fontFamily = FontFamily.Monospace,
                    fontSize = state.settings.sqlFontSizeSp.sp
                )
            }
            BasicTextField(
                value = tfv,
                onValueChange = {
                    tfv = it
                    if (it.text != sqlTab.sqlText) viewModel.updateSqlText(it.text)
                },
                textStyle = TextStyle(
                    color = IdeColors.OnSurface,
                    fontFamily = FontFamily.Monospace,
                    fontSize = state.settings.sqlFontSizeSp.sp,
                    lineHeight = (state.settings.sqlFontSizeSp + 6).sp
                ),
                cursorBrush = SolidColor(IdeColors.Primary),
                visualTransformation = SqlHighlighter.visualTransformation,
                modifier = Modifier.fillMaxSize()
            )
        }

        if (sqlTab.isRunning) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = IdeColors.Success)
        }

        // Multi-Result Tab Strip (Result 1, Result 2, ...)
        if (sqlTab.results.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(IdeColors.SurfaceVariant)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                sqlTab.results.forEachIndexed { idx, res ->
                    FilterChip(
                        selected = idx == sqlTab.selectedResultIndex,
                        onClick = { viewModel.selectSqlResultTab(idx) },
                        label = { Text("${res.title} (${res.rows.size})", fontSize = 11.sp) }
                    )
                }
            }
        }

        // Result Pane
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            sqlTab.error?.let { err ->
                Surface(
                    color = IdeColors.Error.copy(alpha = 0.16f),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp)
                        .border(1.dp, IdeColors.Error.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                ) {
                    Text(
                        text = "SQL Error:\n$err",
                        color = IdeColors.Error,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            val result = sqlTab.activeResult
            if (result != null) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(IdeColors.Surface)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = result.message ?: "OK",
                        color = IdeColors.Success,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${result.executionTimeMs} мс",
                        color = IdeColors.OnSurfaceMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }

                if (result.isTabular && result.columns.isNotEmpty()) {
                    DatabaseDataGrid(
                        result = result,
                        editable = false,
                        rowDensity = state.settings.rowDensity,
                        nullDisplayText = state.settings.nullDisplayText,
                        fontSizeSp = state.settings.tableFontSizeSp,
                        onCellClick = { r, c ->
                            val col = result.columns.getOrNull(c) ?: "value"
                            val valStr = result.rows.getOrNull(r)?.getOrNull(c)
                            inspectingCell = col to valStr
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = result.message ?: "Запрос выполнен успешно",
                            color = IdeColors.OnSurface,
                            fontSize = 14.sp
                        )
                    }
                }
            } else if (sqlTab.error == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Нажмите «Выполнить», чтобы увидеть результат запроса",
                        color = IdeColors.OnSurfaceMuted,
                        fontSize = 13.sp
                    )
                }
            }
        }
    }

    // Quick Chart Dialog (Bar & Line chart from SQL Result!)
    if (showChartDialog) {
        sqlTab.activeResult?.let { res ->
            SqlChartDialog(
                result = res,
                onDismiss = { showChartDialog = false }
            )
        }
    }

    // 3-step guard for DELETE / DROP / TRUNCATE SQL
    pendingDestructiveSql?.let { sql ->
        TripleConfirmDeleteDialog(
            title = "Опасный SQL-запрос",
            description = "Запрос содержит DELETE / DROP / TRUNCATE:\n\n${sql.take(180)}",
            confirmMode = state.settings.deleteConfirmMode,
            onConfirmFinal = {
                pendingDestructiveSql = null
                viewModel.executeSql(sql)
            },
            onDismiss = { pendingDestructiveSql = null }
        )
    }

    // Smart Cell Inspector (JSON / HTML / Timestamp)
    inspectingCell?.let { (colName, cellVal) ->
        val smart = remember(cellVal) { DataImporter.smartPreview(cellVal) }
        AlertDialog(
            onDismissRequest = { inspectingCell = null },
            containerColor = IdeColors.Surface,
            title = {
                val badge = smart.badge?.let { " [$it]" } ?: ""
                Text("$colName$badge", fontFamily = FontFamily.Monospace, fontSize = 14.sp)
            },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    smart.subtitleHint?.let {
                        Text(it, color = IdeColors.Success, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                    Text(
                        text = smart.formattedText ?: cellVal ?: "NULL",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = if (cellVal == null) IdeColors.NullText else IdeColors.OnSurface
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(smart.formattedText ?: cellVal ?: "NULL"))
                        inspectingCell = null
                    }
                ) { Text("Копировать") }
            },
            dismissButton = {
                TextButton(onClick = { inspectingCell = null }) { Text("Закрыть") }
            }
        )
    }

    if (showSaveScriptDialog) {
        var title by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSaveScriptDialog = false },
            containerColor = IdeColors.Surface,
            title = { Text("Сохранить SQL-скрипт", fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Название скрипта") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.saveScript(title, tfv.text)
                        showSaveScriptDialog = false
                    }
                ) { Text("Сохранить") }
            },
            dismissButton = {
                TextButton(onClick = { showSaveScriptDialog = false }) { Text("Отмена") }
            }
        )
    }

    if (showSavedScripts) {
        AlertDialog(
            onDismissRequest = { showSavedScripts = false },
            containerColor = IdeColors.Surface,
            title = { Text("Сохранённые скрипты (${state.savedScripts.size})", fontWeight = FontWeight.Bold) },
            text = {
                if (state.savedScripts.isEmpty()) {
                    Text("Нет сохранённых скриптов", color = IdeColors.OnSurfaceMuted)
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(state.savedScripts, key = { it.id }) { script ->
                            Surface(
                                color = IdeColors.Background,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, IdeColors.Border, RoundedCornerShape(8.dp))
                                    .clickable {
                                        viewModel.updateSqlText(script.sql)
                                        showSavedScripts = false
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(script.title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = IdeColors.OnSurface)
                                        Text(
                                            script.sql,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            color = IdeColors.OnSurfaceMuted,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(onClick = { deletingScript = script }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Удалить", tint = IdeColors.Error)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showSavedScripts = false }) { Text("Закрыть") }
            }
        )
    }

    deletingScript?.let { script ->
        TripleConfirmDeleteDialog(
            title = "Удалить скрипт",
            description = "Сохранённый SQL-скрипт «${script.title}» будет удалён.",
            onConfirmFinal = {
                viewModel.deleteScript(script.id)
                deletingScript = null
            },
            onDismiss = { deletingScript = null }
        )
    }

    if (showHistory) {
        AlertDialog(
            onDismissRequest = { showHistory = false },
            containerColor = IdeColors.Surface,
            title = { Text("История запросов", fontWeight = FontWeight.Bold) },
            text = {
                val items = state.queryHistory
                if (items.isEmpty()) {
                    Text("История пока пуста", color = IdeColors.OnSurfaceMuted)
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(items, key = { it.id }) { item ->
                            Surface(
                                color = IdeColors.Background,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(1.dp, IdeColors.Border, RoundedCornerShape(8.dp))
                                    .clickable {
                                        viewModel.updateSqlText(item.sql)
                                        showHistory = false
                                    }
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        text = item.sql,
                                        color = IdeColors.OnSurface,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        text = "${item.summary} • ${item.executionTimeMs} мс",
                                        color = if (item.success) IdeColors.Success else IdeColors.Error,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showHistory = false }) { Text("Закрыть") }
            }
        )
    }
}

@Composable
private fun SqlChartDialog(
    result: QueryResult,
    onDismiss: () -> Unit
) {
    val palette = LocalIdePalette.current
    var isLineChart by remember { mutableStateOf(false) }

    val numericColIndices = remember(result) {
        result.columns.indices.filter { colIdx ->
            result.rows.take(20).any { it.getOrNull(colIdx)?.toDoubleOrNull() != null }
        }
    }
    var yColIndex by remember(result) { mutableIntStateOf(numericColIndices.lastOrNull() ?: 1) }
    val xColIndex = if (yColIndex == 0 && result.columns.size > 1) 1 else 0

    val points = remember(result, xColIndex, yColIndex) {
        result.rows.take(40).mapNotNull { row ->
            val y = row.getOrNull(yColIndex)?.toDoubleOrNull() ?: return@mapNotNull null
            val x = row.getOrNull(xColIndex) ?: ""
            x to y
        }
    }

    val labelPaint = remember(palette.onSurfaceMuted) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurfaceMuted.toArgb()
            textSize = 24f
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = IdeColors.Surface,
        title = { Text("График: ${result.columns.getOrNull(yColIndex) ?: ""}", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !isLineChart, onClick = { isLineChart = false }, label = { Text("Столбцы", fontSize = 12.sp) })
                    FilterChip(selected = isLineChart, onClick = { isLineChart = true }, label = { Text("Линия", fontSize = 12.sp) })
                }

                if (numericColIndices.size > 1) {
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        numericColIndices.forEach { idx ->
                            FilterChip(
                                selected = yColIndex == idx,
                                onClick = { yColIndex = idx },
                                label = { Text(result.columns[idx], fontSize = 11.sp) }
                            )
                        }
                    }
                }

                if (points.isEmpty()) {
                    Text("Нет числовых значений для построения графика.", color = IdeColors.OnSurfaceMuted, fontSize = 13.sp)
                } else {
                    val maxVal = points.maxOf { it.second }.coerceAtLeast(1.0)
                    val minVal = points.minOf { it.second }.coerceAtMost(0.0)
                    val span = (maxVal - minVal).coerceAtLeast(1.0)

                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .background(IdeColors.Background, RoundedCornerShape(8.dp))
                            .padding(12.dp)
                    ) {
                        val w = size.width
                        val h = size.height - 32f
                        val stepX = w / points.size.coerceAtLeast(1)

                        drawLine(palette.border, Offset(0f, h), Offset(w, h), strokeWidth = 2f)

                        if (isLineChart) {
                            val path = Path()
                            points.forEachIndexed { idx, (_, yVal) ->
                                val cx = idx * stepX + stepX * 0.5f
                                val cy = h - ((yVal - minVal) / span).toFloat() * (h - 20f)
                                if (idx == 0) path.moveTo(cx, cy) else path.lineTo(cx, cy)
                                drawCircle(palette.primary, radius = 6f, center = Offset(cx, cy))
                            }
                            drawPath(path, palette.primary, style = Stroke(width = 4f))
                        } else {
                            points.forEachIndexed { idx, (_, yVal) ->
                                val barW = (stepX * 0.7f).coerceAtLeast(6f)
                                val left = idx * stepX + (stepX - barW) * 0.5f
                                val barH = ((yVal - minVal) / span).toFloat() * (h - 20f)
                                drawRect(
                                    color = palette.primary,
                                    topLeft = Offset(left, h - barH),
                                    size = Size(barW, barH)
                                )
                            }
                        }

                        drawIntoCanvas { canvas ->
                            val nc = canvas.nativeCanvas
                            nc.drawText(String.format("%.1f", maxVal), 4f, 22f, labelPaint)
                            val labelStep = (points.size / 4).coerceAtLeast(1)
                            points.forEachIndexed { idx, (label, _) ->
                                if (idx % labelStep == 0) {
                                    nc.drawText(label.take(8), idx * stepX + 4f, size.height - 4f, labelPaint)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
        }
    )
}
