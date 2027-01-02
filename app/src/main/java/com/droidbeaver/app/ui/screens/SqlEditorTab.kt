package com.droidbeaver.app.ui.screens

import android.graphics.Paint
import android.text.TextPaint
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ListAlt
import androidx.compose.material.icons.automirrored.filled.Subject
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ClearAll
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbeaver.app.data.ColumnCopyFormat
import com.droidbeaver.app.data.DataImporter
import com.droidbeaver.app.data.ExportFormat
import com.droidbeaver.app.data.SqlCopyFormat
import com.droidbeaver.app.data.SqlResultFormatter
import com.droidbeaver.app.data.SqlResultViewMode
import com.droidbeaver.app.model.AppLanguage
import com.droidbeaver.app.model.DatabaseType
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.SavedScript
import com.droidbeaver.app.ui.AppUiState
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.SqlHighlighter
import com.droidbeaver.app.ui.components.HyperButton
import com.droidbeaver.app.ui.components.HyperButtonStyle
import com.droidbeaver.app.ui.components.HyperIconButton
import com.droidbeaver.app.ui.components.HyperMorphDialog
import com.droidbeaver.app.ui.components.HyperMorphSheet
import com.droidbeaver.app.ui.components.LiquidFlowConfirmButton
import com.droidbeaver.app.ui.components.LiquidFlowMenuButton
import com.droidbeaver.app.ui.components.LiquidFlowSearchButton
import com.droidbeaver.app.ui.components.LiquidGlassChip
import com.droidbeaver.app.ui.components.LiquidMenuEntry
import com.droidbeaver.app.ui.components.LocalLiquidFlowController
import com.droidbeaver.app.ui.components.LocalScreenProtection
import com.droidbeaver.app.ui.components.SecureDialogWindow
import com.droidbeaver.app.ui.components.TripleConfirmDeleteDialog
import com.droidbeaver.app.ui.components.hyperAnchor
import com.droidbeaver.app.ui.components.hyperTactile
import com.droidbeaver.app.ui.components.rememberHyperAnchor
import com.droidbeaver.app.ui.components.secureDialogProperties
import com.droidbeaver.app.ui.theme.IdeColors
import com.droidbeaver.app.ui.theme.LocalIdePalette
import java.util.Locale
import kotlin.math.abs

private val QUICK_SNIPPETS = listOf(
    "SELECT ", "FROM ", "WHERE ", "JOIN ", "ORDER BY ", "GROUP BY ", "LIMIT 50", "INSERT INTO ", "UPDATE ", "DELETE FROM ", "*", ";"
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SqlEditorTab(
    state: AppUiState,
    viewModel: MainViewModel
) {
    val str = L10n
    val palette = LocalIdePalette.current
    val isRu = state.settings.language == AppLanguage.RU
    val dbType = state.activeConnection?.type ?: DatabaseType.MYSQL
    val dialect = state.activeConnection?.type
    val sensitiveClipboard = state.settings.screenProtection || state.settings.lockEnabled
    val sqlVisualTransformation = remember(palette, dialect) { SqlHighlighter.visualTransformation(palette, dialect) }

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
    var lastDispatchedText by remember(sqlTab.id) { mutableStateOf(sqlTab.sqlText) }
    val editorFocusRequester = remember(sqlTab.id) { FocusRequester() }
    var editorExpanded by remember(sqlTab.id) { mutableStateOf(false) }
    var resultFullscreen by remember(sqlTab.id) { mutableStateOf(false) }
    val animatedEditorHeight by animateDpAsState(
        targetValue = when {
            resultFullscreen -> 0.dp
            editorExpanded -> 300.dp
            else -> 160.dp
        },
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "sqlEditorHeight"
    )

    LaunchedEffect(sqlTab.id, sqlTab.sqlText) {
        if (sqlTab.sqlText != lastDispatchedText) {
            lastDispatchedText = sqlTab.sqlText
            if (tfv.text != sqlTab.sqlText) {
                tfv = TextFieldValue(sqlTab.sqlText, selection = TextRange(sqlTab.sqlText.length))
            }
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
    var inspectingRowIndex by remember(sqlTab.id) { mutableStateOf<Int?>(null) }
    var copyingColumn by remember(sqlTab.id) { mutableStateOf<Pair<Int, String>?>(null) }

    var viewMode by remember(sqlTab.id) { mutableStateOf(SqlResultViewMode.TABLE) }
    var freeTextSelect by remember(sqlTab.id) { mutableStateOf(false) }
    var resultSearch by remember(sqlTab.id) { mutableStateOf("") }
    var multiSelectMode by remember(sqlTab.id) { mutableStateOf(false) }
    var selectedOriginalRowIndices by remember(sqlTab.id) { mutableStateOf<Set<Int>>(emptySet()) }
    var selectedTextLineNumbers by remember(sqlTab.id) { mutableStateOf<Set<Int>>(emptySet()) }

    val resultTabsListState = rememberLazyListState()

    LaunchedEffect(sqlTab.id, sqlTab.resultRunCounter, sqlTab.selectedResultIndex, sqlTab.showLogTab) {
        multiSelectMode = false
        selectedOriginalRowIndices = emptySet()
        selectedTextLineNumbers = emptySet()
        resultSearch = ""
        freeTextSelect = false
        inspectingRowIndex = null
        copyingColumn = null
        if (!sqlTab.showLogTab) {
            viewMode = sqlTab.activeResult?.let { SqlResultFormatter.defaultViewModeFor(it) } ?: SqlResultViewMode.TABLE
        }
    }

    LaunchedEffect(sqlTab.resultRunCounter, sqlTab.selectedResultIndex, sqlTab.showLogTab, sqlTab.results.size, sqlTab.executionLog.size) {
        val showLogChip = sqlTab.executionLog.size > 1 || sqlTab.showLogTab
        val totalItems = sqlTab.results.size + (if (showLogChip) 1 else 0)
        if (totalItems > 0) {
            val targetIdx = if (sqlTab.showLogTab && showLogChip) {
                sqlTab.results.size
            } else {
                sqlTab.selectedResultIndex.coerceIn(0, (sqlTab.results.size - 1).coerceAtLeast(0))
            }
            if (targetIdx in 0 until totalItems) {
                runCatching { resultTabsListState.animateScrollToItem(targetIdx) }
            }
        }
    }

    val context = LocalContext.current
    fun copyWithBanner(label: String, text: String, banner: String = str.copiedToClipboard) {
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
    val cursorStart = tfv.selection.min.coerceIn(0, tfv.text.length)
    val textBeforeCursor = remember(tfv.text, cursorStart) {
        tfv.text.substring(0, cursorStart)
    }
    val suggestions = remember(textBeforeCursor, tableNames, state.allKnownColumns, dialect) {
        SqlHighlighter.suggestCompletions(textBeforeCursor, tableNames, state.allKnownColumns, dialect = dialect)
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
                                tfv.selection.min,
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
                icon = if (editorExpanded && !resultFullscreen) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                contentDescription = if (editorExpanded && !resultFullscreen) str.collapseEditor else str.expandEditor,
                onClick = {
                    if (resultFullscreen) {
                        resultFullscreen = false
                    } else {
                        editorExpanded = !editorExpanded
                    }
                },
                active = editorExpanded && !resultFullscreen,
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
                    lastDispatchedText = ""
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
        if (!resultFullscreen && state.settings.sqlAutocomplete && suggestions.isNotEmpty()) {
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
                                val start = tfv.selection.min.coerceIn(0, tfv.text.length)
                                val end = tfv.selection.max.coerceIn(start, tfv.text.length)
                                val prefix = tfv.text.substring(0, start)
                                val suffix = tfv.text.substring(end)
                                val token = SqlHighlighter.extractTrailingToken(prefix)
                                val insertText = if (suggestion.endsWith("(")) suggestion else "$suggestion "
                                val newBefore = prefix.dropLast(token.length) + insertText
                                val updated = newBefore + suffix
                                tfv = TextFieldValue(updated, TextRange(newBefore.length))
                                lastDispatchedText = updated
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
        if (!resultFullscreen) {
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
                                lastDispatchedText = updated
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
        }

        // SQL Code Editor pane with smooth spring height animation
        if (animatedEditorHeight > 1.dp) {
            val editorMinHeight = (animatedEditorHeight - 24.dp).coerceAtLeast(0.dp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(animatedEditorHeight)
                    .background(IdeColors.EditorBg)
                    .border(0.5.dp, IdeColors.Border)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { editorFocusRequester.requestFocus() }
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
                        if (it.text != lastDispatchedText) {
                            lastDispatchedText = it.text
                            viewModel.updateSqlText(it.text)
                        }
                    },
                    textStyle = TextStyle(
                        color = IdeColors.OnSurface,
                        fontFamily = FontFamily.Monospace,
                        fontSize = state.settings.sqlFontSizeSp.sp,
                        lineHeight = (state.settings.sqlFontSizeSp + 6).sp
                    ),
                    cursorBrush = SolidColor(IdeColors.Primary),
                    visualTransformation = sqlVisualTransformation,
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = editorMinHeight)
                        .focusRequester(editorFocusRequester)
                )
            }
        }

        if (sqlTab.isRunning) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = IdeColors.Success)
        }

        val showLogChip = sqlTab.executionLog.size > 1 || sqlTab.showLogTab
        val showResultTabsStrip = sqlTab.results.size > 1 || showLogChip

        // Multi-Result Tab Strip with auto-scroll & Execution Log tab
        if (showResultTabsStrip) {
            LazyRow(
                state = resultTabsListState,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(IdeColors.SurfaceVariant)
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                itemsIndexed(sqlTab.results, key = { idx, r -> "${sqlTab.resultRunCounter}_${idx}_${r.title}" }) { idx, res ->
                    val countLabel = if (!res.isTabular && res.rows.isEmpty() && res.affectedRows > 0) {
                        "${res.affectedRows} ${str.affectedRowsShort}"
                    } else {
                        res.rows.size.toString()
                    }
                    val tabIcon = when {
                        SqlResultFormatter.isSingleMultilineTextResult(res) -> Icons.AutoMirrored.Filled.Subject
                        res.isTabular && res.columns.isNotEmpty() -> Icons.Default.TableChart
                        else -> Icons.Default.Edit
                    }
                    LiquidGlassChip(
                        label = "${res.title} ($countLabel)",
                        active = !sqlTab.showLogTab && idx == sqlTab.selectedResultIndex,
                        activeColor = IdeColors.Primary,
                        leadingIcon = tabIcon,
                        fontSizeSp = 11f,
                        modifier = Modifier
                            .clip(CircleShape)
                            .hyperTactile(pressedScale = 0.94f, maxTiltDeg = 6f)
                            .clickable { viewModel.selectSqlResultTab(idx) }
                    )
                }
                if (showLogChip) {
                    item(key = "sql_execution_log_${sqlTab.resultRunCounter}") {
                        LiquidGlassChip(
                            label = "${str.executionLog} (${sqlTab.executionLog.size})",
                            active = sqlTab.showLogTab,
                            activeColor = if (sqlTab.error != null) IdeColors.Error else IdeColors.Primary,
                            leadingIcon = Icons.Default.Terminal,
                            fontSizeSp = 11f,
                            modifier = Modifier
                                .clip(CircleShape)
                                .hyperTactile(pressedScale = 0.94f, maxTiltDeg = 6f)
                                .clickable { viewModel.selectSqlLogTab() }
                        )
                    }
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
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp)
                        .border(1.dp, IdeColors.Error.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                ) {
                    Row(
                        modifier = Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 6.dp),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SelectionContainer(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "SQL Error:\n$err",
                                color = IdeColors.Error,
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp
                            )
                        }
                        HyperIconButton(
                            icon = Icons.Default.ContentCopy,
                            contentDescription = str.copyError,
                            onClick = { copyWithBanner("SQL Error", err) },
                            inactiveTint = IdeColors.Error,
                            activeColor = IdeColors.Error,
                            size = 30.dp,
                            iconSize = 16.dp
                        )
                    }
                }
            }

            if (sqlTab.showLogTab) {
                val totalLogMs = remember(sqlTab.executionLog) { sqlTab.executionLog.sumOf { it.executionTimeMs } }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(IdeColors.Surface)
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "${str.executionLog}: ${sqlTab.executionLog.size} • $totalLogMs ms",
                        color = IdeColors.OnSurface,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f)
                    )
                    HyperIconButton(
                        icon = Icons.Default.ContentCopy,
                        contentDescription = str.copyLog,
                        onClick = {
                            copyWithBanner(
                                label = "SQL Log",
                                text = SqlResultFormatter.formatExecutionLog(sqlTab.executionLog, isRu)
                            )
                        },
                        size = 30.dp,
                        iconSize = 16.dp
                    )
                    HyperIconButton(
                        icon = if (resultFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                        contentDescription = if (resultFullscreen) str.exitFullscreen else str.fullscreenResult,
                        onClick = { resultFullscreen = !resultFullscreen },
                        active = resultFullscreen,
                        size = 30.dp,
                        iconSize = 18.dp
                    )
                }
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(sqlTab.executionLog, key = { idx, e -> "${idx}_${e.index}_${e.commandTag}" }) { _, entry ->
                        val accent = if (entry.success) IdeColors.Success else IdeColors.Error
                        Surface(
                            color = IdeColors.Surface,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(0.75.dp, IdeColors.Border, RoundedCornerShape(10.dp))
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = if (entry.success) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "#${entry.index} ${entry.commandTag}",
                                        color = accent,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.sp
                                    )
                                    val metrics = when {
                                        !entry.success -> if (isRu) "Ошибка" else "Error"
                                        entry.isTabular -> "${entry.rowCount} ${str.rowsWord}"
                                        entry.affectedRows > 0 -> "${entry.affectedRows} ${str.affectedRowsShort}"
                                        else -> "OK"
                                    }
                                    Text(
                                        text = "$metrics • ${entry.executionTimeMs} ms",
                                        color = IdeColors.OnSurfaceMuted,
                                        fontSize = 11.sp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (entry.resultTabIndex != null) {
                                        HyperButton(
                                            onClick = { viewModel.selectSqlResultTab(entry.resultTabIndex) },
                                            style = HyperButtonStyle.TONAL,
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                                        ) {
                                            Text(if (isRu) "Открыть" else "Open", fontSize = 10.sp)
                                        }
                                    }
                                    HyperIconButton(
                                        icon = Icons.Default.ContentCopy,
                                        contentDescription = str.copy,
                                        onClick = {
                                            copyWithBanner(
                                                label = "SQL Log #${entry.index}",
                                                text = SqlResultFormatter.formatExecutionLog(listOf(entry), isRu)
                                            )
                                        },
                                        size = 28.dp,
                                        iconSize = 15.dp
                                    )
                                }
                                if (entry.sql.isNotBlank()) {
                                    Text(
                                        text = entry.sql.trim(),
                                        color = IdeColors.OnSurface,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (!entry.success && !entry.message.isNullOrBlank()) {
                                    Text(
                                        text = entry.message,
                                        color = IdeColors.Error,
                                        fontSize = 11.sp
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                val result = sqlTab.activeResult
                if (result != null) {
                    val isTabularResult = result.isTabular && result.columns.isNotEmpty()
                    val filteredIndexedRows = remember(result, resultSearch) {
                        SqlResultFormatter.filterResultRows(result, resultSearch)
                    }
                    val filteredResult = remember(result, filteredIndexedRows, resultSearch) {
                        if (resultSearch.isBlank()) result else result.copy(rows = filteredIndexedRows.map { it.value })
                    }
                    val allTextLines = remember(result, state.settings.nullDisplayText) {
                        SqlResultFormatter.toTextLines(result, state.settings.nullDisplayText)
                    }
                    val filteredTextLines = remember(allTextLines, resultSearch) {
                        SqlResultFormatter.filterTextLines(allTextLines, resultSearch)
                    }

                    val activeCopyIndices: List<Int>? = when {
                        viewMode == SqlResultViewMode.TEXT && selectedTextLineNumbers.isNotEmpty() -> {
                            allTextLines
                                .asSequence()
                                .filter { it.lineNumber in selectedTextLineNumbers }
                                .map { it.sourceRowIndex }
                                .distinct()
                                .sorted()
                                .toList()
                        }
                        selectedOriginalRowIndices.isNotEmpty() -> selectedOriginalRowIndices.toList()
                        viewMode == SqlResultViewMode.TEXT && resultSearch.isNotBlank() -> {
                            filteredTextLines
                                .asSequence()
                                .map { it.sourceRowIndex }
                                .distinct()
                                .sorted()
                                .toList()
                        }
                        resultSearch.isNotBlank() -> filteredIndexedRows.map { it.index }
                        else -> null
                    }

                    fun copyCurrentSelectionOrAll(format: SqlCopyFormat) {
                        if (viewMode == SqlResultViewMode.TEXT &&
                            (format == SqlCopyFormat.SMART_DEFAULT || format == SqlCopyFormat.PLAIN_TEXT) &&
                            selectedTextLineNumbers.isNotEmpty()
                        ) {
                            val text = allTextLines
                                .filter { it.lineNumber in selectedTextLineNumbers }
                                .sortedBy { it.lineNumber }
                                .joinToString("\n") { it.copyText }
                            copyWithBanner("SQL Lines", text)
                            return
                        }
                        if (viewMode == SqlResultViewMode.TEXT &&
                            (format == SqlCopyFormat.SMART_DEFAULT || format == SqlCopyFormat.PLAIN_TEXT) &&
                            resultSearch.isNotBlank() &&
                            selectedOriginalRowIndices.isEmpty()
                        ) {
                            val text = filteredTextLines.joinToString("\n") { it.copyText }
                            copyWithBanner("SQL Text", text)
                            return
                        }
                        val payload = SqlResultFormatter.formatRowsForCopy(
                            result = result,
                            rowIndices = activeCopyIndices,
                            format = format,
                            tableName = result.title.ifBlank { "query_result" },
                            dbType = dbType,
                            nullText = state.settings.nullDisplayText
                        )
                        copyWithBanner("SQL Result", payload)
                    }

                    // Bar Row 1: Status + Copy + Format Menu + Search + Fullscreen
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(IdeColors.Surface)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = result.message ?: "OK",
                                color = IdeColors.Success,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val metaParts = buildList {
                                add("${result.executionTimeMs} ms")
                                if (resultSearch.isNotBlank() && isTabularResult) {
                                    val found = if (viewMode == SqlResultViewMode.TEXT) filteredTextLines.size else filteredIndexedRows.size
                                    val total = if (viewMode == SqlResultViewMode.TEXT) allTextLines.size else result.rows.size
                                    add("$found/$total")
                                }
                            }.joinToString(" • ")
                            Text(
                                text = metaParts,
                                color = IdeColors.OnSurfaceMuted,
                                fontSize = 10.sp,
                                fontFamily = FontFamily.Monospace,
                                maxLines = 1
                            )
                        }
                        if (result.truncated) {
                            Surface(
                                color = IdeColors.Warning.copy(alpha = 0.16f),
                                shape = RoundedCornerShape(6.dp),
                                modifier = Modifier.border(0.5.dp, IdeColors.Warning.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                            ) {
                                Text(
                                    text = "≤${result.rows.size}",
                                    color = IdeColors.Warning,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                )
                            }
                        }
                        if (isTabularResult) {
                            HyperIconButton(
                                icon = Icons.Default.ContentCopy,
                                contentDescription = str.copyAll,
                                onClick = { copyCurrentSelectionOrAll(SqlCopyFormat.SMART_DEFAULT) },
                                size = 30.dp,
                                iconSize = 16.dp
                            )
                            val copyFormatEntries = remember(
                                str,
                                isRu,
                                result,
                                viewMode,
                                selectedOriginalRowIndices,
                                selectedTextLineNumbers,
                                allTextLines,
                                filteredTextLines,
                                filteredIndexedRows,
                                resultSearch,
                                dbType,
                                state.settings.nullDisplayText
                            ) {
                                listOf(
                                    LiquidMenuEntry.Header(if (isRu) "Копировать как" else "Copy as"),
                                    LiquidMenuEntry.Action("fmt_text", str.copyFormatText, Icons.AutoMirrored.Filled.Subject) {
                                        copyCurrentSelectionOrAll(SqlCopyFormat.PLAIN_TEXT)
                                    },
                                    LiquidMenuEntry.Action("fmt_tsv", str.copyFormatTsv, Icons.Default.TableChart) {
                                        copyCurrentSelectionOrAll(SqlCopyFormat.TSV)
                                    },
                                    LiquidMenuEntry.Action("fmt_csv", str.copyFormatCsv, Icons.AutoMirrored.Filled.ListAlt) {
                                        copyCurrentSelectionOrAll(SqlCopyFormat.CSV)
                                    },
                                    LiquidMenuEntry.Action("fmt_json", str.copyFormatJson, Icons.Default.DataObject) {
                                        copyCurrentSelectionOrAll(SqlCopyFormat.JSON)
                                    },
                                    LiquidMenuEntry.Action("fmt_sql", str.copyFormatSql, Icons.Default.Code) {
                                        copyCurrentSelectionOrAll(SqlCopyFormat.SQL_INSERT)
                                    },
                                    LiquidMenuEntry.Action("fmt_md", str.copyFormatMarkdown, Icons.Default.ViewAgenda) {
                                        copyCurrentSelectionOrAll(SqlCopyFormat.MARKDOWN)
                                    },
                                    LiquidMenuEntry.Action("fmt_kv", str.copyFormatKeyValue, Icons.Default.TextFields) {
                                        copyCurrentSelectionOrAll(SqlCopyFormat.KEY_VALUE)
                                    }
                                )
                            }
                            LiquidFlowMenuButton(
                                entries = copyFormatEntries,
                                icon = Icons.AutoMirrored.Filled.ListAlt,
                                contentDescription = str.moreActions,
                                size = 30.dp,
                                iconSize = 16.dp,
                                menuWidth = 216.dp,
                                preferAlignEnd = true
                            )
                            LiquidFlowSearchButton(
                                value = resultSearch,
                                onValueChange = { resultSearch = it },
                                placeholder = str.searchResultPlaceholder,
                                size = 30.dp,
                                iconSize = 16.dp,
                                preferAlignEnd = true
                            )
                        }
                        HyperIconButton(
                            icon = if (resultFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                            contentDescription = if (resultFullscreen) str.exitFullscreen else str.fullscreenResult,
                            onClick = { resultFullscreen = !resultFullscreen },
                            active = resultFullscreen,
                            size = 30.dp,
                            iconSize = 18.dp
                        )
                    }

                    // Bar Row 2: View Switcher (Table / Cards / Text) + Select + Free Select
                    if (isTabularResult) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(IdeColors.SurfaceVariant.copy(alpha = 0.7f))
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            LiquidGlassChip(
                                label = str.viewTable,
                                active = viewMode == SqlResultViewMode.TABLE,
                                leadingIcon = Icons.Default.TableChart,
                                fontSizeSp = 10.5f,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .hyperTactile(pressedScale = 0.94f, maxTiltDeg = 5f)
                                    .clickable {
                                        viewMode = SqlResultViewMode.TABLE
                                        selectedTextLineNumbers = emptySet()
                                    }
                            )
                            LiquidGlassChip(
                                label = str.viewCards,
                                active = viewMode == SqlResultViewMode.CARDS,
                                leadingIcon = Icons.Default.ViewAgenda,
                                fontSizeSp = 10.5f,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .hyperTactile(pressedScale = 0.94f, maxTiltDeg = 5f)
                                    .clickable {
                                        viewMode = SqlResultViewMode.CARDS
                                        selectedTextLineNumbers = emptySet()
                                    }
                            )
                            LiquidGlassChip(
                                label = str.viewText,
                                active = viewMode == SqlResultViewMode.TEXT,
                                leadingIcon = Icons.AutoMirrored.Filled.Subject,
                                fontSizeSp = 10.5f,
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .hyperTactile(pressedScale = 0.94f, maxTiltDeg = 5f)
                                    .clickable {
                                        viewMode = SqlResultViewMode.TEXT
                                        selectedOriginalRowIndices = emptySet()
                                    }
                            )
                            if (viewMode != SqlResultViewMode.TEXT || !freeTextSelect) {
                                LiquidGlassChip(
                                    label = str.selectRows,
                                    active = multiSelectMode,
                                    activeColor = IdeColors.Success,
                                    leadingIcon = Icons.Default.CheckBox,
                                    fontSizeSp = 10.5f,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .hyperTactile(pressedScale = 0.94f, maxTiltDeg = 5f)
                                        .clickable {
                                            multiSelectMode = !multiSelectMode
                                            if (!multiSelectMode) {
                                                selectedOriginalRowIndices = emptySet()
                                                selectedTextLineNumbers = emptySet()
                                            }
                                        }
                                )
                            }
                            if (viewMode == SqlResultViewMode.TEXT) {
                                LiquidGlassChip(
                                    label = if (freeTextSelect) str.lineByLine else str.freeSelect,
                                    active = freeTextSelect,
                                    activeColor = IdeColors.Warning,
                                    leadingIcon = Icons.Default.TextFields,
                                    fontSizeSp = 10.5f,
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .hyperTactile(pressedScale = 0.94f, maxTiltDeg = 5f)
                                        .clickable {
                                            freeTextSelect = !freeTextSelect
                                            if (freeTextSelect) {
                                                multiSelectMode = false
                                                selectedTextLineNumbers = emptySet()
                                            }
                                        }
                                )
                            }
                        }
                    }

                    // Bar Row 3: Active Multi-Select Controls
                    if (isTabularResult && multiSelectMode) {
                        val selectedCount = if (viewMode == SqlResultViewMode.TEXT) {
                            selectedTextLineNumbers.size
                        } else {
                            selectedOriginalRowIndices.size
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(IdeColors.PrimaryContainer.copy(alpha = 0.35f))
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "$selectedCount",
                                color = IdeColors.Primary,
                                fontWeight = FontWeight.Bold,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(horizontal = 4.dp)
                            )
                            HyperButton(
                                onClick = {
                                    if (viewMode == SqlResultViewMode.TEXT) {
                                        selectedTextLineNumbers = filteredTextLines.map { it.lineNumber }.toSet()
                                    } else {
                                        selectedOriginalRowIndices = filteredIndexedRows.map { it.index }.toSet()
                                    }
                                },
                                style = HyperButtonStyle.TONAL,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.SelectAll, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(str.selectAll, fontSize = 11.sp)
                            }
                            HyperButton(
                                onClick = {
                                    selectedOriginalRowIndices = emptySet()
                                    selectedTextLineNumbers = emptySet()
                                },
                                style = HyperButtonStyle.TONAL,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.Deselect, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(str.clearSelection, fontSize = 11.sp)
                            }
                            Spacer(Modifier.weight(1f))
                            HyperButton(
                                onClick = { copyCurrentSelectionOrAll(SqlCopyFormat.SMART_DEFAULT) },
                                enabled = selectedCount > 0,
                                style = HyperButtonStyle.FILLED,
                                accentColor = IdeColors.Success,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("${str.copySelected} ($selectedCount)", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    // Active Result Body
                    if (isTabularResult) {
                        when (viewMode) {
                            SqlResultViewMode.TABLE -> {
                                val mappedSelected = remember(filteredIndexedRows, selectedOriginalRowIndices) {
                                    if (selectedOriginalRowIndices.isEmpty()) emptySet()
                                    else filteredIndexedRows.indices.filter { filteredIndexedRows[it].index in selectedOriginalRowIndices }.toSet()
                                }
                                DatabaseDataGrid(
                                    result = filteredResult,
                                    gridKey = "${sqlTab.id}_res_${sqlTab.selectedResultIndex}_${sqlTab.resultRunCounter}",
                                    editable = false,
                                    multiSelectMode = multiSelectMode,
                                    selectedRowIndices = mappedSelected,
                                    rowDensity = state.settings.rowDensity,
                                    nullDisplayText = state.settings.nullDisplayText,
                                    fontSizeSp = state.settings.tableFontSizeSp,
                                    onHeaderLongClick = { colName ->
                                        val idx = result.columns.indexOf(colName)
                                        if (idx >= 0) copyingColumn = idx to colName
                                    },
                                    onCellClick = { visIdx, colIdx ->
                                        val origEntry = filteredIndexedRows.getOrNull(visIdx) ?: return@DatabaseDataGrid
                                        val col = result.columns.getOrNull(colIdx) ?: "value"
                                        val valStr = origEntry.value.getOrNull(colIdx)
                                        inspectingCell = col to valStr
                                    },
                                    onRowLongClick = { visIdx ->
                                        val origEntry = filteredIndexedRows.getOrNull(visIdx) ?: return@DatabaseDataGrid
                                        inspectingRowIndex = origEntry.index
                                    },
                                    onToggleRowSelect = { visIdx ->
                                        val origIdx = filteredIndexedRows.getOrNull(visIdx)?.index ?: return@DatabaseDataGrid
                                        selectedOriginalRowIndices = if (origIdx in selectedOriginalRowIndices) {
                                            selectedOriginalRowIndices - origIdx
                                        } else {
                                            selectedOriginalRowIndices + origIdx
                                        }
                                    },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .weight(1f)
                                )
                            }

                            SqlResultViewMode.CARDS -> {
                                if (filteredIndexedRows.isEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(1f),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(str.noRowsToDisplay, color = IdeColors.OnSurfaceMuted, fontSize = 13.sp)
                                    }
                                } else {
                                    LazyColumn(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(1f),
                                        contentPadding = PaddingValues(10.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        items(filteredIndexedRows, key = { it.index }) { entry ->
                                            val origIdx = entry.index
                                            val row = entry.value
                                            val isSelected = origIdx in selectedOriginalRowIndices
                                            Surface(
                                                color = if (isSelected) IdeColors.PrimaryContainer.copy(alpha = 0.4f) else IdeColors.Surface,
                                                shape = RoundedCornerShape(12.dp),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .border(
                                                        width = if (isSelected) 1.2.dp else 0.75.dp,
                                                        color = if (isSelected) IdeColors.Primary else IdeColors.Border,
                                                        shape = RoundedCornerShape(12.dp)
                                                    )
                                                    .combinedClickable(
                                                        onClick = {
                                                            if (multiSelectMode) {
                                                                selectedOriginalRowIndices = if (isSelected) {
                                                                    selectedOriginalRowIndices - origIdx
                                                                } else {
                                                                    selectedOriginalRowIndices + origIdx
                                                                }
                                                            } else {
                                                                inspectingRowIndex = origIdx
                                                            }
                                                        },
                                                        onLongClick = {
                                                            multiSelectMode = true
                                                            selectedOriginalRowIndices = selectedOriginalRowIndices + origIdx
                                                        }
                                                    )
                                            ) {
                                                Column(
                                                    modifier = Modifier.padding(10.dp),
                                                    verticalArrangement = Arrangement.spacedBy(5.dp)
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                                    ) {
                                                        if (multiSelectMode) {
                                                            Icon(
                                                                imageVector = if (isSelected) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                                                                contentDescription = null,
                                                                tint = if (isSelected) IdeColors.Primary else IdeColors.OnSurfaceMuted,
                                                                modifier = Modifier.size(18.dp)
                                                            )
                                                        }
                                                        Text(
                                                            text = "#${origIdx + 1}",
                                                            color = IdeColors.Primary,
                                                            fontFamily = FontFamily.Monospace,
                                                            fontWeight = FontWeight.Bold,
                                                            fontSize = 12.sp,
                                                            modifier = Modifier.weight(1f)
                                                        )
                                                        HyperIconButton(
                                                            icon = Icons.Default.ContentCopy,
                                                            contentDescription = str.copyRow,
                                                            onClick = {
                                                                val txt = SqlResultFormatter.formatRowsForCopy(
                                                                    result = result,
                                                                    rowIndices = listOf(origIdx),
                                                                    format = SqlCopyFormat.SMART_DEFAULT,
                                                                    dbType = dbType,
                                                                    nullText = state.settings.nullDisplayText
                                                                )
                                                                copyWithBanner("SQL Row #${origIdx + 1}", txt)
                                                            },
                                                            size = 28.dp,
                                                            iconSize = 15.dp
                                                        )
                                                        val rowCopyEntries = listOf(
                                                            LiquidMenuEntry.Action("r_txt", str.copyFormatText, Icons.AutoMirrored.Filled.Subject) {
                                                                copyWithBanner(
                                                                    "Row Text",
                                                                    SqlResultFormatter.formatRowsForCopy(result, listOf(origIdx), SqlCopyFormat.PLAIN_TEXT, dbType = dbType, nullText = state.settings.nullDisplayText)
                                                                )
                                                            },
                                                            LiquidMenuEntry.Action("r_json", str.copyFormatJson, Icons.Default.DataObject) {
                                                                copyWithBanner(
                                                                    "Row JSON",
                                                                    SqlResultFormatter.formatRowsForCopy(result, listOf(origIdx), SqlCopyFormat.JSON, dbType = dbType, nullText = state.settings.nullDisplayText)
                                                                )
                                                            },
                                                            LiquidMenuEntry.Action("r_csv", str.copyFormatCsv, Icons.AutoMirrored.Filled.ListAlt) {
                                                                copyWithBanner(
                                                                    "Row CSV",
                                                                    SqlResultFormatter.formatRowsForCopy(result, listOf(origIdx), SqlCopyFormat.CSV, dbType = dbType, nullText = state.settings.nullDisplayText)
                                                                )
                                                            },
                                                            LiquidMenuEntry.Action("r_sql", str.copyFormatSql, Icons.Default.Code) {
                                                                copyWithBanner(
                                                                    "Row SQL",
                                                                    SqlResultFormatter.formatRowsForCopy(result, listOf(origIdx), SqlCopyFormat.SQL_INSERT, dbType = dbType, nullText = state.settings.nullDisplayText)
                                                                )
                                                            },
                                                            LiquidMenuEntry.Action("r_kv", str.copyFormatKeyValue, Icons.Default.TextFields) {
                                                                copyWithBanner(
                                                                    "Row Key-Value",
                                                                    SqlResultFormatter.formatRowsForCopy(result, listOf(origIdx), SqlCopyFormat.KEY_VALUE, dbType = dbType, nullText = state.settings.nullDisplayText)
                                                                )
                                                            }
                                                        )
                                                        LiquidFlowMenuButton(
                                                            entries = rowCopyEntries,
                                                            icon = Icons.Default.MoreVert,
                                                            contentDescription = str.copyRow,
                                                            size = 28.dp,
                                                            iconSize = 15.dp,
                                                            menuWidth = 196.dp,
                                                            preferAlignEnd = true
                                                        )
                                                    }
                                                    result.columns.forEachIndexed { colIdx, colName ->
                                                        val rawVal = row.getOrNull(colIdx)
                                                        val displayVal = rawVal ?: state.settings.nullDisplayText
                                                        Column(
                                                            modifier = Modifier
                                                                .fillMaxWidth()
                                                                .clip(RoundedCornerShape(6.dp))
                                                                .clickable {
                                                                    copyWithBanner(colName, rawVal ?: state.settings.nullDisplayText)
                                                                }
                                                                .padding(horizontal = 4.dp, vertical = 2.dp)
                                                        ) {
                                                            Text(
                                                                text = colName,
                                                                color = IdeColors.OnSurfaceMuted,
                                                                fontSize = 10.sp,
                                                                fontWeight = FontWeight.SemiBold
                                                            )
                                                            Text(
                                                                text = displayVal,
                                                                color = if (rawVal == null) IdeColors.NullText else IdeColors.OnSurface,
                                                                fontFamily = FontFamily.Monospace,
                                                                fontSize = state.settings.sqlFontSizeSp.coerceAtMost(14).sp
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            SqlResultViewMode.TEXT -> {
                                if (filteredTextLines.isEmpty()) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(1f),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(str.noRowsToDisplay, color = IdeColors.OnSurfaceMuted, fontSize = 13.sp)
                                    }
                                } else if (freeTextSelect) {
                                    val fullText = remember(filteredTextLines) {
                                        filteredTextLines.joinToString("\n") { it.displayText }
                                    }
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(1f)
                                            .background(IdeColors.EditorBg)
                                            .verticalScroll(rememberScrollState())
                                            .padding(12.dp)
                                    ) {
                                        SelectionContainer {
                                            Text(
                                                text = fullText,
                                                color = IdeColors.OnSurface,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = state.settings.sqlFontSizeSp.sp,
                                                lineHeight = (state.settings.sqlFontSizeSp + 6).sp
                                            )
                                        }
                                    }
                                } else {
                                    LazyColumn(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .weight(1f)
                                            .background(IdeColors.EditorBg),
                                        contentPadding = PaddingValues(vertical = 4.dp)
                                    ) {
                                        items(filteredTextLines, key = { it.lineNumber }) { line ->
                                            val isSelected = line.lineNumber in selectedTextLineNumbers
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(
                                                        if (isSelected) IdeColors.PrimaryContainer.copy(alpha = 0.45f)
                                                        else Color.Transparent
                                                    )
                                                    .combinedClickable(
                                                        onClick = {
                                                            if (multiSelectMode) {
                                                                selectedTextLineNumbers = if (isSelected) {
                                                                    selectedTextLineNumbers - line.lineNumber
                                                                } else {
                                                                    selectedTextLineNumbers + line.lineNumber
                                                                }
                                                            }
                                                        },
                                                        onLongClick = {
                                                            multiSelectMode = true
                                                            selectedTextLineNumbers = selectedTextLineNumbers + line.lineNumber
                                                        }
                                                    )
                                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.Top,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                if (multiSelectMode) {
                                                    Icon(
                                                        imageVector = if (isSelected) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                                                        contentDescription = null,
                                                        tint = if (isSelected) IdeColors.Primary else IdeColors.OnSurfaceMuted,
                                                        modifier = Modifier
                                                            .padding(top = 2.dp)
                                                            .size(18.dp)
                                                    )
                                                } else {
                                                    Text(
                                                        text = line.lineNumber.toString().padStart(2, ' '),
                                                        color = IdeColors.OnSurfaceMuted.copy(alpha = 0.65f),
                                                        fontFamily = FontFamily.Monospace,
                                                        fontSize = (state.settings.sqlFontSizeSp - 2).coerceAtLeast(9).sp,
                                                        modifier = Modifier.widthIn(min = 24.dp)
                                                    )
                                                }
                                                Text(
                                                    text = line.displayText.ifEmpty { " " },
                                                    color = IdeColors.OnSurface,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = state.settings.sqlFontSizeSp.sp,
                                                    lineHeight = (state.settings.sqlFontSizeSp + 5).sp,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                if (!multiSelectMode) {
                                                    HyperIconButton(
                                                        icon = Icons.Default.ContentCopy,
                                                        contentDescription = str.copy,
                                                        onClick = { copyWithBanner("SQL Line ${line.lineNumber}", line.copyText) },
                                                        size = 26.dp,
                                                        iconSize = 14.dp
                                                    )
                                                }
                                            }
                                            HorizontalDivider(color = IdeColors.Border.copy(alpha = 0.35f), thickness = 0.5.dp)
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        // Non-tabular command summary card
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .verticalScroll(rememberScrollState())
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                color = IdeColors.Surface,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .border(0.75.dp, IdeColors.Border, RoundedCornerShape(12.dp))
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = result.message ?: "OK",
                                        color = IdeColors.Success,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                    val statsLine = buildList {
                                        if (result.affectedRows > 0) {
                                            add(if (isRu) "Затронуто строк: ${result.affectedRows}" else "Affected rows: ${result.affectedRows}")
                                        }
                                        add("${result.executionTimeMs} ms")
                                    }.joinToString(" • ")
                                    Text(
                                        text = statsLine,
                                        color = IdeColors.OnSurfaceMuted,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp
                                    )
                                    result.executedSql?.takeIf { it.isNotBlank() }?.let { execSql ->
                                        SelectionContainer {
                                            Text(
                                                text = execSql.trim(),
                                                color = IdeColors.OnSurface,
                                                fontFamily = FontFamily.Monospace,
                                                fontSize = 12.sp,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(IdeColors.EditorBg, RoundedCornerShape(8.dp))
                                                    .padding(10.dp)
                                            )
                                        }
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        HyperButton(
                                            onClick = {
                                                val summary = "${result.message ?: "OK"} ($statsLine)"
                                                copyWithBanner("SQL Summary", summary)
                                            },
                                            style = HyperButtonStyle.TONAL,
                                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                        ) {
                                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(if (isRu) "Сводка" else "Summary", fontSize = 11.sp)
                                        }
                                        result.executedSql?.takeIf { it.isNotBlank() }?.let { execSql ->
                                            HyperButton(
                                                onClick = { copyWithBanner("SQL", execSql) },
                                                style = HyperButtonStyle.OUTLINED,
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                            ) {
                                                Text("SQL", fontSize = 11.sp)
                                            }
                                        }
                                        if (sqlTab.executionLog.size > 1) {
                                            HyperButton(
                                                onClick = { viewModel.selectSqlLogTab() },
                                                style = HyperButtonStyle.OUTLINED,
                                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                            ) {
                                                Text("${str.executionLog} (${sqlTab.executionLog.size})", fontSize = 11.sp)
                                            }
                                        }
                                    }
                                }
                            }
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
    }

    // Quick Chart Dialog (Bar & Line chart from SQL Result!)
    if (showChartDialog) {
        sqlTab.activeResult?.let { res ->
            SqlChartDialog(
                result = res,
                screenProtection = sensitiveClipboard,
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
        val isMultiline = cellVal?.contains('\n') == true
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
                SelectionContainer {
                    Text(
                        text = smart.formattedText ?: cellVal ?: "NULL",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = if (cellVal == null) IdeColors.NullText else IdeColors.OnSurface
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                if (isMultiline) {
                    HyperButton(
                        onClick = {
                            inspectingCell = null
                            viewMode = SqlResultViewMode.TEXT
                            freeTextSelect = false
                        },
                        style = HyperButtonStyle.OUTLINED
                    ) { Text(str.lineByLine, fontSize = 12.sp) }
                }
                HyperButton(onClick = { inspectingCell = null }, style = HyperButtonStyle.TONAL) {
                    Text(str.close, fontSize = 12.sp)
                }
                HyperButton(
                    onClick = {
                        copyWithBanner("SQL Cell", smart.formattedText ?: cellVal ?: "NULL")
                        inspectingCell = null
                    },
                    style = HyperButtonStyle.FILLED
                ) { Text(str.copy, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }

    // SQL Row Inspector (long press row in Table or tap card)
    inspectingRowIndex?.let { rowIdx ->
        val res = sqlTab.activeResult
        val row = res?.rows?.getOrNull(rowIdx)
        if (res != null && row != null) {
            HyperMorphDialog(
                visible = true,
                onDismissRequest = { inspectingRowIndex = null },
                screenProtection = state.settings.screenProtection
            ) {
                Text(
                    "${str.rowInspectorTitle} #${rowIdx + 1}",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = IdeColors.OnSurface
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(
                        SqlCopyFormat.PLAIN_TEXT to (if (isRu) "Текст" else "Text"),
                        SqlCopyFormat.JSON to "JSON",
                        SqlCopyFormat.CSV to "CSV",
                        SqlCopyFormat.SQL_INSERT to "SQL",
                        SqlCopyFormat.KEY_VALUE to (if (isRu) "Ключ: знач." else "Key: Val")
                    ).forEach { (fmt, label) ->
                        HyperButton(
                            onClick = {
                                copyWithBanner(
                                    label = "Row #${rowIdx + 1} $label",
                                    text = SqlResultFormatter.formatRowsForCopy(
                                        result = res,
                                        rowIndices = listOf(rowIdx),
                                        format = fmt,
                                        dbType = dbType,
                                        nullText = state.settings.nullDisplayText
                                    )
                                )
                            },
                            style = HyperButtonStyle.OUTLINED,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 5.dp)
                        ) { Text(label, fontSize = 11.sp) }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    res.columns.forEachIndexed { colIdx, colName ->
                        val rawVal = row.getOrNull(colIdx)
                        Surface(
                            color = IdeColors.Background,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(0.5.dp, IdeColors.Border, RoundedCornerShape(8.dp))
                                .clickable {
                                    copyWithBanner(colName, rawVal ?: state.settings.nullDisplayText)
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(colName, color = IdeColors.OnSurfaceMuted, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        text = rawVal ?: state.settings.nullDisplayText,
                                        color = if (rawVal == null) IdeColors.NullText else IdeColors.OnSurface,
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp
                                    )
                                }
                                Icon(
                                    Icons.Default.ContentCopy,
                                    contentDescription = str.copy,
                                    tint = IdeColors.OnSurfaceMuted,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    HyperButton(onClick = { inspectingRowIndex = null }, style = HyperButtonStyle.TONAL) {
                        Text(str.close, fontSize = 12.sp)
                    }
                }
            }
        }
    }

    // Column Copy Dialog (long press column header in Table)
    copyingColumn?.let { (colIdx, colName) ->
        val res = sqlTab.activeResult
        if (res != null) {
            val filteredRows = remember(res, resultSearch) {
                SqlResultFormatter.filterResultRows(res, resultSearch)
            }
            val targetIndices = when {
                selectedOriginalRowIndices.isNotEmpty() -> selectedOriginalRowIndices.toList()
                resultSearch.isNotBlank() -> filteredRows.map { it.index }
                else -> null
            }
            val rowCount = targetIndices?.size ?: res.rows.size
            val preview = remember(res, colIdx, targetIndices, state.settings.nullDisplayText) {
                val src = targetIndices?.sorted()?.mapNotNull { res.rows.getOrNull(it) } ?: res.rows
                src.take(4).joinToString("\n") { it.getOrNull(colIdx) ?: state.settings.nullDisplayText }
            }
            HyperMorphDialog(
                visible = true,
                onDismissRequest = { copyingColumn = null },
                screenProtection = state.settings.screenProtection
            ) {
                Text(
                    "${str.copyColumn}: $colName ($rowCount)",
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp,
                    color = IdeColors.OnSurface
                )
                Spacer(Modifier.height(8.dp))
                if (preview.isNotBlank()) {
                    Text(
                        text = preview,
                        color = IdeColors.OnSurfaceMuted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(IdeColors.Background, RoundedCornerShape(8.dp))
                            .padding(8.dp)
                    )
                    Spacer(Modifier.height(10.dp))
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        ColumnCopyFormat.NEWLINE to str.copyColNewline,
                        ColumnCopyFormat.COMMA to str.copyColComma,
                        ColumnCopyFormat.SQL_IN to str.copyColSqlIn,
                        ColumnCopyFormat.JSON_ARRAY to str.copyColJson
                    ).forEach { (fmt, label) ->
                        HyperButton(
                            onClick = {
                                copyWithBanner(
                                    label = "Column $colName",
                                    text = SqlResultFormatter.formatColumnForCopy(
                                        result = res,
                                        colIndex = colIdx,
                                        format = fmt,
                                        dbType = dbType,
                                        rowIndices = targetIndices,
                                        nullText = state.settings.nullDisplayText
                                    )
                                )
                                copyingColumn = null
                            },
                            style = HyperButtonStyle.TONAL,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(label, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
                    }
                }
                Spacer(Modifier.height(10.dp))
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    HyperButton(onClick = { copyingColumn = null }, style = HyperButtonStyle.OUTLINED) {
                        Text(str.cancel, fontSize = 12.sp)
                    }
                }
            }
        }
    }

    // Save Script Dialog morphing from Save Script icon
    run {
        var title by remember { mutableStateOf("") }
        LaunchedEffect(showSaveScriptDialog) {
            if (showSaveScriptDialog) title = ""
        }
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
    screenProtection: Boolean = LocalScreenProtection.current,
    onDismiss: () -> Unit
) {
    val palette = LocalIdePalette.current
    val density = LocalDensity.current
    val str = L10n
    var isLineChart by remember { mutableStateOf(false) }

    val numericColIndices = remember(result) {
        result.columns.indices.filter { colIdx ->
            result.rows.take(20).any { it.getOrNull(colIdx)?.toDoubleOrNull()?.isFinite() == true }
        }
    }
    var yColIndex by remember(result) { mutableIntStateOf(numericColIndices.lastOrNull() ?: 1) }
    val xColIndex = if (yColIndex == 0 && result.columns.size > 1) 1 else 0

    val points = remember(result, xColIndex, yColIndex) {
        result.rows.take(40).mapNotNull { row ->
            val y = row.getOrNull(yColIndex)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return@mapNotNull null
            val x = row.getOrNull(xColIndex) ?: ""
            x to y
        }
    }

    val labelTextSizePx = with(density) { 10.sp.toPx() }
    val topPadPx = with(density) { 16.dp.toPx() }
    val bottomPadPx = with(density) { 20.dp.toPx() }
    val leftPadPx = with(density) { 46.dp.toPx() }
    val axisStrokePx = with(density) { 1.dp.toPx() }
    val lineStrokePx = with(density) { 2.dp.toPx() }
    val pointRadiusPx = with(density) { 3.dp.toPx() }
    val minBarWidthPx = with(density) { 2.dp.toPx() }
    val textInsetPx = with(density) { 3.dp.toPx() }

    val labelPaint = remember(palette.onSurfaceMuted, labelTextSizePx) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurfaceMuted.toArgb()
            textSize = labelTextSizePx
        }
    }
    val linePath = remember { Path() }
    val effectiveProtection = screenProtection || LocalScreenProtection.current

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = secureDialogProperties(screenProtection = effectiveProtection),
        containerColor = IdeColors.Surface,
        title = {
            SecureDialogWindow(effectiveProtection)
            Text("${str.chart}: ${result.columns.getOrNull(yColIndex) ?: ""}", fontWeight = FontWeight.Bold, fontSize = 15.sp)
        },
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
                    val rawMin = points.minOf { it.second }
                    val rawMax = points.maxOf { it.second }
                    val includeZero = !isLineChart
                    val minBase = if (includeZero) minOf(rawMin, 0.0) else rawMin
                    val maxBase = if (includeZero) maxOf(rawMax, 0.0) else rawMax
                    val rawSpan = maxBase - minBase
                    val (minVal, maxVal) = if (rawSpan == 0.0 || !rawSpan.isFinite()) {
                        val pad = if (minBase == 0.0) 1.0 else abs(minBase) * 0.2
                        if (includeZero) {
                            when {
                                minBase > 0.0 -> 0.0 to (maxBase + pad)
                                minBase < 0.0 -> (minBase - pad) to 0.0
                                else -> 0.0 to 1.0
                            }
                        } else {
                            (minBase - pad) to (maxBase + pad)
                        }
                    } else {
                        minBase to maxBase
                    }
                    val span = (maxVal - minVal).takeIf { it > 0.0 && it.isFinite() } ?: 1.0
                    val decimals = when {
                        span < 0.01 -> 4
                        span < 0.1 -> 3
                        span < 10.0 -> 2
                        span < 1000.0 -> 1
                        else -> 0
                    }
                    val fmtMax = String.format(Locale.US, "%.${decimals}f", maxVal)
                    val fmtMin = String.format(Locale.US, "%.${decimals}f", minVal)
                    val hasZeroInside = minVal < 0.0 && maxVal > 0.0
                    val fmtZero = String.format(Locale.US, "%.${decimals}f", 0.0)

                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .background(IdeColors.Background, RoundedCornerShape(8.dp))
                            .padding(12.dp)
                    ) {
                        val plotLeft = leftPadPx.coerceAtMost(size.width * 0.35f)
                        val plotWidth = (size.width - plotLeft).coerceAtLeast(1f)
                        val plotTop = topPadPx
                        val plotBottom = (size.height - bottomPadPx).coerceAtLeast(plotTop + 1f)
                        val plotHeight = plotBottom - plotTop

                        fun yFor(v: Double): Float {
                            val ratio = ((v - minVal) / span).toFloat().coerceIn(0f, 1f)
                            return plotBottom - ratio * plotHeight
                        }

                        val baselineY = yFor(0.0.coerceIn(minVal, maxVal))
                        val stepX = plotWidth / points.size.coerceAtLeast(1)

                        // Bottom frame line and zero baseline (for negative values)
                        drawLine(
                            palette.border.copy(alpha = 0.45f),
                            Offset(plotLeft, plotBottom),
                            Offset(size.width, plotBottom),
                            strokeWidth = axisStrokePx
                        )
                        drawLine(
                            palette.border,
                            Offset(plotLeft, baselineY),
                            Offset(size.width, baselineY),
                            strokeWidth = axisStrokePx
                        )
                        drawLine(
                            palette.border.copy(alpha = 0.45f),
                            Offset(plotLeft, plotTop),
                            Offset(plotLeft, plotBottom),
                            strokeWidth = axisStrokePx
                        )

                        if (isLineChart) {
                            linePath.reset()
                            points.forEachIndexed { idx, (_, yVal) ->
                                val cx = plotLeft + idx * stepX + stepX * 0.5f
                                val cy = yFor(yVal)
                                if (idx == 0) linePath.moveTo(cx, cy) else linePath.lineTo(cx, cy)
                                drawCircle(
                                    color = if (yVal < 0.0) palette.error else palette.primary,
                                    radius = pointRadiusPx,
                                    center = Offset(cx, cy)
                                )
                            }
                            drawPath(linePath, palette.primary, style = Stroke(width = lineStrokePx))
                        } else {
                            points.forEachIndexed { idx, (_, yVal) ->
                                val barW = (stepX * 0.7f).coerceAtLeast(minBarWidthPx)
                                val left = plotLeft + idx * stepX + (stepX - barW) * 0.5f
                                val yTop = yFor(yVal)
                                val top = minOf(yTop, baselineY)
                                val barH = abs(baselineY - yTop).coerceAtLeast(axisStrokePx)
                                drawRect(
                                    color = if (yVal < 0.0) palette.error else palette.primary,
                                    topLeft = Offset(left, top),
                                    size = Size(barW, barH)
                                )
                            }
                        }

                        drawIntoCanvas { canvas ->
                            val nc = canvas.nativeCanvas
                            nc.drawText(fmtMax, 0f, plotTop + labelTextSizePx * 0.35f, labelPaint)
                            nc.drawText(fmtMin, 0f, plotBottom, labelPaint)
                            if (hasZeroInside && abs(baselineY - plotTop) > labelTextSizePx && abs(plotBottom - baselineY) > labelTextSizePx) {
                                nc.drawText(fmtZero, 0f, baselineY + labelTextSizePx * 0.35f, labelPaint)
                            }
                            val labelStep = (points.size / 4).coerceAtLeast(1)
                            points.forEachIndexed { idx, (label, _) ->
                                if (idx % labelStep == 0) {
                                    nc.drawText(
                                        label.take(8),
                                        plotLeft + idx * stepX + textInsetPx,
                                        size.height - textInsetPx,
                                        labelPaint
                                    )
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
