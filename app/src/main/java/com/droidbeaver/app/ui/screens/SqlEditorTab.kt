package com.droidbeaver.app.ui.screens

import android.graphics.Paint
import android.text.TextPaint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircleOutline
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
import androidx.compose.ui.platform.LocalContext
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
import com.droidbeaver.app.model.AppLanguage
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.SavedScript
import com.droidbeaver.app.ui.AppUiState
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.SqlHighlighter
import com.droidbeaver.app.ui.components.HyperButton
import com.droidbeaver.app.ui.components.HyperButtonStyle
import com.droidbeaver.app.ui.components.HyperChip
import com.droidbeaver.app.ui.components.HyperIconButton
import com.droidbeaver.app.ui.components.HyperMorphDialog
import com.droidbeaver.app.ui.components.HyperMorphSheet
import com.droidbeaver.app.ui.components.LiquidFlowConfirmButton
import com.droidbeaver.app.ui.components.LiquidFlowMenuButton
import com.droidbeaver.app.ui.components.LiquidMenuEntry
import com.droidbeaver.app.ui.components.LocalLiquidFlowController
import com.droidbeaver.app.ui.components.TripleConfirmDeleteDialog
import com.droidbeaver.app.ui.components.hyperAnchor
import com.droidbeaver.app.ui.components.hyperTactile
import com.droidbeaver.app.ui.components.rememberHyperAnchor
import com.droidbeaver.app.ui.theme.IdeColors
import com.droidbeaver.app.ui.theme.LocalIdePalette
import java.util.Locale

private val QUICK_SNIPPETS = listOf(
    "SELECT ", "FROM ", "WHERE ", "JOIN ", "ORDER BY ", "GROUP BY ", "LIMIT 50", "INSERT INTO ", "UPDATE ", "DELETE FROM ", "*", ";"
)

@Composable
fun SqlEditorTab(
    state: AppUiState,
    viewModel: MainViewModel
) {
    val str = L10n
    val palette = LocalIdePalette.current
    val sqlVisualTransformation = remember(palette) { SqlHighlighter.visualTransformation(palette) }

    val sqlTab = state.activeSqlTab
    if (sqlTab == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(IdeColors.Background),
            contentAlignment = Alignment.Center
        ) {
            HyperButton(onClick = { viewModel.addNewSqlTab() }) {
                Text(str.openNewSqlTab, fontWeight = FontWeight.SemiBold)
            }
        }
        return
    }

    var tfv by remember(sqlTab.id) { mutableStateOf(TextFieldValue(sqlTab.sqlText)) }
    var editorExpanded by remember(sqlTab.id) { mutableStateOf(false) }
    val animatedEditorHeight by animateDpAsState(
        targetValue = if (editorExpanded) 300.dp else 160.dp,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "sqlEditorHeight"
    )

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
    var showChartDialog by remember { mutableStateOf(false) }
    var pendingDestructiveSql by remember { mutableStateOf<String?>(null) }
    var deletingScript by remember { mutableStateOf<SavedScript?>(null) }
    var inspectingCell by remember { mutableStateOf<Pair<String, String?>?>(null) }
    val context = LocalContext.current

    val saveScriptAnchor = rememberHyperAnchor()
    val savedScriptsAnchor = rememberHyperAnchor()
    val historyAnchor = rememberHyperAnchor()

    val liquidController = LocalLiquidFlowController.current
    val sqlDumpContract = remember { ActivityResultContracts.OpenDocument() }
    val sqlDumpPicker = rememberLauncherForActivityResult(
        contract = sqlDumpContract
    ) { uri ->
        if (uri != null) viewModel.importSqlDumpFile(uri)
    }

    val tableNames = remember(state.tables) { state.tables.map { it.name } }
    val cursorStart = tfv.selection.start.coerceIn(0, tfv.text.length)
    val textBeforeCursor = remember(tfv.text, cursorStart) {
        tfv.text.substring(0, cursorStart)
    }
    val suggestions = remember(textBeforeCursor, tableNames, state.allKnownColumns) {
        SqlHighlighter.suggestCompletions(textBeforeCursor, tableNames, state.allKnownColumns)
    }

    fun triggerRun(query: String) {
        if (query.isBlank()) return
        if (SqlHighlighter.isDestructiveSql(query, state.activeConnection?.type)) {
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
        // Balanced Primary SQL Toolbar: Run/Stop, At Cursor, Expand, Clear (Liquid), ⋮ (Liquid)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(IdeColors.Surface)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (sqlTab.isRunning) {
                HyperButton(
                    onClick = { viewModel.cancelSql() },
                    style = HyperButtonStyle.FILLED,
                    active = true,
                    accentColor = IdeColors.Error,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(str.stop, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            } else {
                HyperButton(
                    onClick = { triggerRun(selectedText.ifEmpty { tfv.text }) },
                    enabled = tfv.text.isNotBlank(),
                    style = HyperButtonStyle.FILLED,
                    accentColor = IdeColors.Success,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (selectedText.isNotEmpty()) str.runSelected else str.run, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                if (selectedText.isEmpty()) {
                    HyperButton(
                        onClick = {
                            val stmt = viewModel.findStatementAtCursor(
                                tfv.text,
                                tfv.selection.start,
                                dialect = state.activeConnection?.type
                            )
                            if (!stmt.isNullOrBlank()) triggerRun(stmt)
                        },
                        enabled = tfv.text.isNotBlank(),
                        style = HyperButtonStyle.TONAL,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        Icon(Icons.Default.PlayCircleOutline, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(str.runAtCursor, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            HyperIconButton(
                icon = if (editorExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (editorExpanded) str.collapseEditor else str.expandEditor,
                onClick = { editorExpanded = !editorExpanded },
                active = editorExpanded,
                size = 34.dp,
                iconSize = 19.dp
            )

            LiquidFlowConfirmButton(
                title = str.clearSqlTitle,
                description = str.clearSqlDesc,
                confirmLabel = str.clear,
                cancelLabel = str.cancel,
                onConfirm = {
                    tfv = TextFieldValue("")
                    viewModel.updateSqlText("")
                },
                enabled = tfv.text.isNotBlank(),
                icon = Icons.Default.ClearAll,
                contentDescription = str.clear,
                inactiveTint = IdeColors.OnSurfaceMuted,
                activeColor = IdeColors.Error,
                size = 34.dp,
                iconSize = 18.dp,
                preferAlignEnd = true
            )

            val activeRes = sqlTab.activeResult
            val canChart = activeRes != null && activeRes.isTabular && activeRes.columns.size >= 2 && activeRes.rows.isNotEmpty()
            val canExport = activeRes != null && activeRes.isTabular && !(sqlTab.error != null && sqlTab.results.isEmpty())
            val moreSqlEntries = buildList {
                add(
                    LiquidMenuEntry.Action(
                        id = "explain",
                        label = "EXPLAIN",
                        icon = Icons.Default.Speed,
                        tint = IdeColors.Primary,
                        enabled = !sqlTab.isRunning && tfv.text.isNotBlank(),
                        onClick = { viewModel.explainSql(selectedText.ifEmpty { tfv.text }) }
                    )
                )
                add(
                    LiquidMenuEntry.Action(
                        id = "format",
                        label = "Format SQL",
                        icon = Icons.Default.AutoFixHigh,
                        tint = IdeColors.SqlFunction,
                        enabled = tfv.text.isNotBlank(),
                        onClick = { viewModel.beautifySql() }
                    )
                )
                if (canChart) {
                    add(
                        LiquidMenuEntry.Action(
                            id = "chart",
                            label = str.chart,
                            icon = Icons.Default.BarChart,
                            tint = IdeColors.Success,
                            onClick = { showChartDialog = true }
                        )
                    )
                }
                if (canExport) {
                    add(LiquidMenuEntry.Divider)
                    ExportFormat.entries.forEach { fmt ->
                        add(
                            LiquidMenuEntry.Action(
                                id = "sql_exp_${fmt.name}",
                                label = "Export ${fmt.label}",
                                icon = Icons.Default.FileDownload,
                                tint = IdeColors.Primary,
                                onClick = { viewModel.exportActiveSqlResult(fmt) }
                            )
                        )
                    }
                }
                add(LiquidMenuEntry.Divider)
                if (!state.isReadOnly) {
                    add(
                        LiquidMenuEntry.Action(
                            id = "import_sql",
                            label = "Import .sql",
                            icon = Icons.Default.FileUpload,
                            tint = IdeColors.Warning,
                            onClick = {
                                liquidController?.dismissImmediate()
                                runCatching { sqlDumpPicker.launch(arrayOf("*/*")) }
                                    .onFailure { err ->
                                        viewModel.showBanner(err.localizedMessage ?: "File picker error")
                                    }
                            }
                        )
                    )
                }
                add(
                    LiquidMenuEntry.Action(
                        id = "save_script",
                        label = str.saveSqlScriptTitle,
                        icon = Icons.Default.BookmarkAdd,
                        tint = IdeColors.Warning,
                        enabled = tfv.text.isNotBlank(),
                        onClick = { showSaveScriptDialog = true }
                    )
                )
                add(
                    LiquidMenuEntry.Action(
                        id = "saved_scripts",
                        label = str.savedScripts,
                        icon = Icons.Default.Bookmark,
                        onClick = { showSavedScripts = true }
                    )
                )
                add(
                    LiquidMenuEntry.Action(
                        id = "history",
                        label = str.history,
                        icon = Icons.Default.History,
                        onClick = { showHistory = true }
                    )
                )
            }
            LiquidFlowMenuButton(
                entries = moreSqlEntries,
                icon = Icons.Default.MoreVert,
                contentDescription = str.moreActions,
                active = showChartDialog || showSaveScriptDialog || showSavedScripts || showHistory,
                activeColor = IdeColors.Primary,
                inactiveTint = IdeColors.OnSurface,
                size = 34.dp,
                iconSize = 19.dp,
                menuWidth = 236.dp,
                preferAlignEnd = true
            )
        }

        // Cursor-aware Unicode Autocomplete bar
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
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .hyperTactile(pressedScale = 0.92f, maxTiltDeg = 7f)
                            .clickable {
                                val start = tfv.selection.start.coerceIn(0, tfv.text.length)
                                val end = tfv.selection.end.coerceIn(start, tfv.text.length)
                                val prefix = tfv.text.substring(0, start)
                                val suffix = tfv.text.substring(end)
                                val token = SqlHighlighter.extractTrailingToken(prefix)
                                val insertText = if (suggestion.endsWith("(")) suggestion else "$suggestion "
                                val newBefore = prefix.dropLast(token.length) + insertText
                                val updated = newBefore + suffix
                                tfv = TextFieldValue(updated, TextRange(newBefore.length))
                                viewModel.updateSqlText(updated)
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

        // Cursor-aware Quick SQL keyword bar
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
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .hyperTactile(pressedScale = 0.92f, maxTiltDeg = 7f)
                        .border(1.dp, IdeColors.Border, RoundedCornerShape(8.dp))
                        .clickable {
                            val selMin = tfv.selection.min.coerceIn(0, tfv.text.length)
                            val selMax = tfv.selection.max.coerceIn(selMin, tfv.text.length)
                            val before = tfv.text.substring(0, selMin)
                            val after = tfv.text.substring(selMax)
                            val needsLeadingSpace = before.isNotEmpty() &&
                                !before.endsWith(" ") &&
                                !before.endsWith("\n") &&
                                !before.endsWith("(") &&
                                snippet != ";"
                            val inserted = (if (needsLeadingSpace) " " else "") + snippet
                            val newBefore = before + inserted
                            val updated = newBefore + after
                            tfv = TextFieldValue(updated, TextRange(newBefore.length))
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

        // SQL Code Editor pane with smooth spring height animation
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(animatedEditorHeight)
                .background(IdeColors.EditorBg)
                .border(0.5.dp, IdeColors.Border)
                .verticalScroll(rememberScrollState())
                .padding(12.dp)
        ) {
            if (tfv.text.isEmpty()) {
                Text(
                    text = str.sqlPlaceholder,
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
                visualTransformation = sqlVisualTransformation,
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
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                sqlTab.results.forEachIndexed { idx, res ->
                    val countLabel = if (res.rows.isEmpty() && res.affectedRows > 0) {
                        "${res.affectedRows} ${str.affectedRowsShort}"
                    } else {
                        res.rows.size.toString()
                    }
                    HyperChip(
                        selected = idx == sqlTab.selectedResultIndex,
                        onClick = { viewModel.selectSqlResultTab(idx) },
                        label = "${res.title} ($countLabel)",
                        fontSizeSp = 11f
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
                        .border(1.dp, IdeColors.Error.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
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
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = result.message ?: "OK",
                        color = IdeColors.Success,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    if (result.truncated) {
                        val isRu = state.settings.language == AppLanguage.RU
                        Surface(
                            color = IdeColors.Warning.copy(alpha = 0.16f),
                            shape = RoundedCornerShape(6.dp),
                            modifier = Modifier.border(0.5.dp, IdeColors.Warning.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                        ) {
                            Text(
                                text = if (isRu) "Показаны первые ${result.rows.size} строк" else "Truncated to ${result.rows.size} rows",
                                color = IdeColors.Warning,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = "${result.executionTimeMs} ms",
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
                            text = result.message ?: "OK",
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
                        text = str.sqlRunPrompt,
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
            title = str.destructiveSqlTitle,
            description = "${str.destructiveSqlDescPrefix}\n\n${sql.take(180)}",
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
        HyperMorphDialog(
            visible = true,
            onDismissRequest = { inspectingCell = null },
            screenProtection = state.settings.screenProtection
        ) {
            val badge = smart.badge?.let { " [$it]" } ?: ""
            Text("$colName$badge", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = IdeColors.OnSurface)
            Spacer(Modifier.height(10.dp))
            Column(
                modifier = Modifier
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState()),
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
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                HyperButton(onClick = { inspectingCell = null }, style = HyperButtonStyle.TONAL) {
                    Text(str.close, fontSize = 12.sp)
                }
                HyperButton(
                    onClick = {
                        com.droidbeaver.app.ui.copyToClipboard(
                            context = context,
                            label = "SQL Cell",
                            text = smart.formattedText ?: cellVal ?: "NULL",
                            sensitive = state.settings.screenProtection || state.settings.lockEnabled
                        )
                        inspectingCell = null
                    },
                    style = HyperButtonStyle.FILLED
                ) { Text(str.copy, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }

    // Save Script Dialog morphing from Save Script icon
    run {
        var title by remember(showSaveScriptDialog) { mutableStateOf("") }
        HyperMorphDialog(
            visible = showSaveScriptDialog,
            anchor = saveScriptAnchor,
            onDismissRequest = { showSaveScriptDialog = false },
            screenProtection = state.settings.screenProtection
        ) {
            Text(str.saveSqlScriptTitle, fontWeight = FontWeight.Bold, fontSize = 16.sp, color = IdeColors.OnSurface)
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text(str.scriptNameLabel) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                HyperButton(onClick = { showSaveScriptDialog = false }, style = HyperButtonStyle.TONAL) {
                    Text(str.cancel, fontSize = 12.sp)
                }
                HyperButton(
                    onClick = {
                        viewModel.saveScript(title, tfv.text)
                        showSaveScriptDialog = false
                    },
                    style = HyperButtonStyle.FILLED
                ) { Text(str.save, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }

    // Saved Scripts Half-Screen Expandable Morph Sheet
    HyperMorphSheet(
        visible = showSavedScripts,
        onDismissRequest = { showSavedScripts = false },
        title = "${str.savedScripts} (${state.savedScripts.size})",
        anchor = savedScriptsAnchor,
        heightFraction = 0.56f,
        expandable = true,
        screenProtection = state.settings.screenProtection
    ) {
        if (state.savedScripts.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(str.noSavedScripts, color = IdeColors.OnSurfaceMuted)
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.savedScripts, key = { it.id }) { script ->
                    Surface(
                        color = IdeColors.Background,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .hyperTactile(pressedScale = 0.97f, maxTiltDeg = 4.5f)
                            .border(1.dp, IdeColors.Border, RoundedCornerShape(12.dp))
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
                            HyperIconButton(
                                icon = Icons.Default.Delete,
                                contentDescription = str.delete,
                                onClick = { deletingScript = script },
                                inactiveTint = IdeColors.Error,
                                activeColor = IdeColors.Error,
                                size = 32.dp,
                                iconSize = 17.dp
                            )
                        }
                    }
                }
            }
        }
    }

    deletingScript?.let { script ->
        TripleConfirmDeleteDialog(
            title = str.delete,
            description = "SQL: «${script.title}»",
            confirmMode = state.settings.deleteConfirmMode,
            onConfirmFinal = {
                viewModel.deleteScript(script.id)
                deletingScript = null
            },
            onDismiss = { deletingScript = null }
        )
    }

    // Query History Half-Screen Expandable Morph Sheet
    HyperMorphSheet(
        visible = showHistory,
        onDismissRequest = { showHistory = false },
        title = str.history,
        anchor = historyAnchor,
        heightFraction = 0.58f,
        expandable = true,
        screenProtection = state.settings.screenProtection
    ) {
        val items = state.queryHistory
        if (items.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text(str.historyEmpty, color = IdeColors.OnSurfaceMuted)
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(items, key = { it.id }) { item ->
                    Surface(
                        color = IdeColors.Background,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .hyperTactile(pressedScale = 0.97f, maxTiltDeg = 4.5f)
                            .border(1.dp, IdeColors.Border, RoundedCornerShape(12.dp))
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
                                text = "${item.summary} • ${item.executionTimeMs} ms",
                                color = if (item.success) IdeColors.Success else IdeColors.Error,
                                fontSize = 11.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SqlChartDialog(
    result: QueryResult,
    onDismiss: () -> Unit
) {
    val palette = LocalIdePalette.current
    val str = L10n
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
        title = { Text("${str.chart}: ${result.columns.getOrNull(yColIndex) ?: ""}", fontWeight = FontWeight.Bold, fontSize = 15.sp) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !isLineChart, onClick = { isLineChart = false }, label = { Text(str.barChart, fontSize = 12.sp) })
                    FilterChip(selected = isLineChart, onClick = { isLineChart = true }, label = { Text(str.lineChart, fontSize = 12.sp) })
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
                    Text(str.noNumericChartData, color = IdeColors.OnSurfaceMuted, fontSize = 13.sp)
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
                            nc.drawText(String.format(Locale.US, "%.1f", maxVal), 4f, 22f, labelPaint)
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
            TextButton(onClick = onDismiss) { Text(str.close) }
        }
    )
}
