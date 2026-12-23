package com.droidbeaver.app.ui.screens

import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.model.RowDensity
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.theme.LocalIdePalette

private val ROW_NUM_WIDTH = 48.dp
private val ACTION_COL_WIDTH = 42.dp
private val NUMERIC_LITERAL_REGEX = Regex("""^-?\d+(?:\.\d+)?$""")

/**
 * Ultra-fast hardware-accelerated Skia Canvas DataGrid (locked 120 FPS).
 * Supports Freeze First Column, Hidden Columns, Row Density, custom NULL display,
 * Multi-Select checkboxes, tap-to-edit, long-press Row Inspector, and long-press header Column Stats.
 */
@Composable
fun DatabaseDataGrid(
    result: QueryResult,
    primaryKeyColumns: Set<String> = emptySet(),
    sortColumn: String? = null,
    sortAscending: Boolean = true,
    editable: Boolean = false,
    multiSelectMode: Boolean = false,
    selectedRowIndices: Set<Int> = emptySet(),
    freezeFirstColumn: Boolean = false,
    hiddenColumns: Set<String> = emptySet(),
    rowDensity: RowDensity = RowDensity.NORMAL,
    nullDisplayText: String = "NULL",
    rowNumberOffset: Int = 0,
    fontSizeSp: Int = 12,
    onHeaderClick: ((String) -> Unit)? = null,
    onHeaderLongClick: ((String) -> Unit)? = null,
    onCellClick: ((rowIndex: Int, colIndex: Int) -> Unit)? = null,
    onRowLongClick: ((rowIndex: Int) -> Unit)? = null,
    onToggleRowSelect: ((rowIndex: Int) -> Unit)? = null,
    onDeleteRow: ((rowIndex: Int) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val palette = LocalIdePalette.current
    val str = L10n
    val density = LocalDensity.current
    val hScroll = rememberScrollState()
    val listState = rememberLazyListState()
    val showDeleteCol = editable && !multiSelectMode && onDeleteRow != null

    // Map visible column slot -> original result column index
    val visibleColIndices: List<Int> = remember(result.columns, hiddenColumns) {
        result.columns.indices.filter { result.columns[it] !in hiddenColumns }
            .ifEmpty { result.columns.indices.toList() }
    }

    val fontScale = density.fontScale.coerceAtLeast(1f)
    val rowHeight = remember(fontSizeSp, rowDensity, fontScale) { (fontSizeSp * fontScale * 2.1f + rowDensity.extraPaddingDp).dp }
    val headerHeight = remember(fontSizeSp, fontScale) { (fontSizeSp * fontScale * 2.7f + 12f).dp }

    val colWidthsDp: List<Dp> = remember(result.columns, result.rows, visibleColIndices, fontSizeSp, nullDisplayText) {
        val charFactor = fontSizeSp * 0.72f
        visibleColIndices.map { origIdx ->
            val colName = result.columns[origIdx]
            val sampleMax = result.rows.take(25).maxOfOrNull { row ->
                (row.getOrNull(origIdx) ?: nullDisplayText).length
            } ?: 0
            val chars = maxOf(colName.length + 3, sampleMax).coerceIn(10, 28)
            (chars * charFactor + 22f).dp
        }
    }

    val rowNumPx = with(density) { ROW_NUM_WIDTH.toPx() }
    val actionPx = with(density) { ACTION_COL_WIDTH.toPx() }
    val padPx = with(density) { 8.dp.toPx() }
    val colWidthsPx: FloatArray = remember(colWidthsDp, density) {
        FloatArray(colWidthsDp.size) { with(density) { colWidthsDp[it].toPx() } }
    }
    val colStartsPx: FloatArray = remember(colWidthsPx, rowNumPx) {
        FloatArray(colWidthsPx.size + 1).also { arr ->
            var x = rowNumPx
            for (i in colWidthsPx.indices) {
                arr[i] = x
                x += colWidthsPx[i]
            }
            arr[colWidthsPx.size] = x
        }
    }

    val totalWidthDp: Dp = remember(colWidthsDp, showDeleteCol) {
        var sum = ROW_NUM_WIDTH
        colWidthsDp.forEach { sum += it }
        if (showDeleteCol) sum += ACTION_COL_WIDTH
        sum
    }

    val cellPaint = remember(palette.onSurface, fontSizeSp, density) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurface.toArgb()
            textSize = with(density) { fontSizeSp.sp.toPx() }
            typeface = Typeface.MONOSPACE
        }
    }
    val numericCellPaint = remember(palette.onSurface, fontSizeSp, density) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurface.toArgb()
            textSize = with(density) { fontSizeSp.sp.toPx() }
            typeface = Typeface.MONOSPACE
            textAlign = Paint.Align.RIGHT
        }
    }
    val nullPaint = remember(palette.nullText, fontSizeSp, density) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.nullText.toArgb()
            textSize = with(density) { fontSizeSp.sp.toPx() }
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.ITALIC)
        }
    }
    val mutedPaint = remember(palette.onSurfaceMuted, fontSizeSp, density) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurfaceMuted.toArgb()
            textSize = with(density) { (fontSizeSp - 1).coerceAtLeast(9).sp.toPx() }
            typeface = Typeface.MONOSPACE
        }
    }
    val checkPaint = remember(palette.primary, fontSizeSp, density) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.primary.toArgb()
            textSize = with(density) { (fontSizeSp + 3).sp.toPx() }
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
    }
    val headerPaint = remember(palette.onSurface, fontSizeSp, density) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurface.toArgb()
            textSize = with(density) { fontSizeSp.sp.toPx() }
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    }
    val pkPaint = remember(palette.warning, fontSizeSp, density) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.warning.toArgb()
            textSize = with(density) { fontSizeSp.sp.toPx() }
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    }
    val typePaint = remember(palette.onSurfaceMuted, fontSizeSp, density) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurfaceMuted.toArgb()
            textSize = with(density) { (fontSizeSp - 3).coerceAtLeast(8).sp.toPx() }
            typeface = Typeface.SANS_SERIF
        }
    }
    val deletePaint = remember(palette.error, fontSizeSp, density) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.error.toArgb()
            textSize = with(density) { (fontSizeSp + 2).sp.toPx() }
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
    }

    val gridLineColor = palette.border.copy(alpha = 0.65f)
    val selectedBg = palette.primaryContainer.copy(alpha = 0.55f)
    val canFreeze = freezeFirstColumn && visibleColIndices.isNotEmpty()
    val frozenWidthPx = if (canFreeze) rowNumPx + colWidthsPx[0] else 0f

    val latestResult by rememberUpdatedState(result)
    val latestVisibleColIndices by rememberUpdatedState(visibleColIndices)
    val latestColStartsPx by rememberUpdatedState(colStartsPx)
    val latestCanFreeze by rememberUpdatedState(canFreeze)
    val latestFrozenWidthPx by rememberUpdatedState(frozenWidthPx)
    val latestRowNumPx by rememberUpdatedState(rowNumPx)
    val latestMultiSelectMode by rememberUpdatedState(multiSelectMode)
    val latestShowDeleteCol by rememberUpdatedState(showDeleteCol)
    val latestOnHeaderClick by rememberUpdatedState(onHeaderClick)
    val latestOnHeaderLongClick by rememberUpdatedState(onHeaderLongClick)
    val latestOnCellClick by rememberUpdatedState(onCellClick)
    val latestOnRowLongClick by rememberUpdatedState(onRowLongClick)
    val latestOnToggleRowSelect by rememberUpdatedState(onToggleRowSelect)
    val latestOnDeleteRow by rememberUpdatedState(onDeleteRow)

    Box(
        modifier = modifier
            .background(palette.background)
            .horizontalScroll(hScroll)
    ) {
        Column(
            modifier = Modifier
                .width(totalWidthDp)
                .fillMaxHeight()
        ) {
            // Sticky Canvas Header
            Canvas(
                modifier = Modifier
                    .width(totalWidthDp)
                    .height(headerHeight)
                    .background(palette.surfaceVariant)
                    .pointerInput(hScroll) {
                        detectTapGestures(
                            onLongPress = { offset ->
                                val handler = latestOnHeaderLongClick ?: return@detectTapGestures
                                val vis = latestVisibleColIndices
                                val cols = latestResult.columns
                                val starts = latestColStartsPx
                                if (vis.isEmpty()) return@detectTapGestures
                                val sx = hScroll.value.toFloat()
                                val tapX = offset.x
                                val curRowNumPx = latestRowNumPx
                                if (latestCanFreeze) {
                                    if (tapX >= sx && tapX < sx + curRowNumPx) return@detectTapGestures
                                    if (tapX >= sx + curRowNumPx && tapX < sx + latestFrozenWidthPx) {
                                        cols.getOrNull(vis[0])?.let(handler)
                                        return@detectTapGestures
                                    }
                                }
                                for (vIdx in vis.indices) {
                                    if (vIdx + 1 < starts.size && tapX >= starts[vIdx] && tapX < starts[vIdx + 1]) {
                                        cols.getOrNull(vis[vIdx])?.let(handler)
                                        break
                                    }
                                }
                            },
                            onTap = { offset ->
                                val handler = latestOnHeaderClick ?: return@detectTapGestures
                                val vis = latestVisibleColIndices
                                val cols = latestResult.columns
                                val starts = latestColStartsPx
                                if (vis.isEmpty()) return@detectTapGestures
                                val sx = hScroll.value.toFloat()
                                val tapX = offset.x
                                val curRowNumPx = latestRowNumPx
                                if (latestCanFreeze) {
                                    if (tapX >= sx && tapX < sx + curRowNumPx) return@detectTapGestures
                                    if (tapX >= sx + curRowNumPx && tapX < sx + latestFrozenWidthPx) {
                                        cols.getOrNull(vis[0])?.let(handler)
                                        return@detectTapGestures
                                    }
                                }
                                for (vIdx in vis.indices) {
                                    if (vIdx + 1 < starts.size && tapX >= starts[vIdx] && tapX < starts[vIdx + 1]) {
                                        cols.getOrNull(vis[vIdx])?.let(handler)
                                        break
                                    }
                                }
                            }
                        )
                    }
            ) {
                val h = size.height
                val sx = hScroll.value.toFloat()
                drawLine(palette.border, Offset(0f, h - 1f), Offset(size.width, h - 1f), strokeWidth = 2f)

                drawIntoCanvas { canvas ->
                    val nc = canvas.nativeCanvas
                    val baseline1 = h * 0.48f
                    val baseline2 = h * 0.82f

                    if (!canFreeze) {
                        nc.drawText(if (multiSelectMode) "☑" else "#", padPx * 1.4f, h * 0.62f, mutedPaint)
                    }

                    val startSlot = if (canFreeze) 1 else 0
                    for (vIdx in startSlot until visibleColIndices.size) {
                        val origIdx = visibleColIndices[vIdx]
                        val x = colStartsPx[vIdx]
                        drawLine(gridLineColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
                        val colName = result.columns[origIdx]
                        val isPk = colName in primaryKeyColumns
                        val sortArrow = when {
                            sortColumn == colName && sortAscending -> " ▲"
                            sortColumn == colName && !sortAscending -> " ▼"
                            else -> ""
                        }
                        val label = (if (isPk) "🔑 " else "") + colName + sortArrow
                        val maxW = (colWidthsPx[vIdx] - padPx * 2f).coerceAtLeast(10f)
                        val paint = if (isPk) pkPaint else headerPaint
                        val clipped = TextUtils.ellipsize(label, paint, maxW, TextUtils.TruncateAt.END).toString()
                        val colType = result.columnTypes.getOrNull(origIdx).orEmpty()
                        if (colType.isNotBlank()) {
                            nc.drawText(clipped, x + padPx, baseline1, paint)
                            val clippedType = TextUtils.ellipsize(colType, typePaint, maxW, TextUtils.TruncateAt.END).toString()
                            nc.drawText(clippedType, x + padPx, baseline2, typePaint)
                        } else {
                            nc.drawText(clipped, x + padPx, h * 0.62f, paint)
                        }
                    }

                    if (showDeleteCol) {
                        val delX = colStartsPx[visibleColIndices.size]
                        drawLine(gridLineColor, Offset(delX, 0f), Offset(delX, h), strokeWidth = 1f)
                    }

                    // Draw frozen left overlay (# + Col 0)
                    if (canFreeze) {
                        drawRect(palette.surfaceVariant, topLeft = Offset(sx, 0f), size = Size(frozenWidthPx, h - 1f))
                        nc.drawText(if (multiSelectMode) "☑" else "#", sx + padPx * 1.4f, h * 0.62f, mutedPaint)
                        val origIdx0 = visibleColIndices[0]
                        val colX = sx + rowNumPx
                        drawLine(gridLineColor, Offset(colX, 0f), Offset(colX, h), strokeWidth = 1f)
                        val colName = result.columns[origIdx0]
                        val isPk = colName in primaryKeyColumns
                        val sortArrow = when {
                            sortColumn == colName && sortAscending -> " ▲"
                            sortColumn == colName && !sortAscending -> " ▼"
                            else -> ""
                        }
                        val label = "📌 " + (if (isPk) "🔑 " else "") + colName + sortArrow
                        val maxW = (colWidthsPx[0] - padPx * 2f).coerceAtLeast(10f)
                        val paint = if (isPk) pkPaint else headerPaint
                        val clipped = TextUtils.ellipsize(label, paint, maxW, TextUtils.TruncateAt.END).toString()
                        nc.drawText(clipped, colX + padPx, baseline1, paint)
                        val colType = result.columnTypes.getOrNull(origIdx0).orEmpty()
                        if (colType.isNotBlank()) {
                            nc.drawText(TextUtils.ellipsize(colType, typePaint, maxW, TextUtils.TruncateAt.END).toString(), colX + padPx, baseline2, typePaint)
                        }
                        drawLine(palette.primary, Offset(sx + frozenWidthPx, 0f), Offset(sx + frozenWidthPx, h), strokeWidth = 2.5f)
                    }
                }
            }

            if (result.rows.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(24.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(str.noRowsToDisplay, color = palette.onSurfaceMuted, fontSize = 13.sp)
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .width(totalWidthDp)
                        .weight(1f)
                ) {
                    itemsIndexed(
                        items = result.rows,
                        key = { index, _ -> index },
                        contentType = { _, _ -> "canvas_row" }
                    ) { rowIndex, row ->
                        val isSelected = rowIndex in selectedRowIndices
                        val rowBg = when {
                            isSelected -> selectedBg
                            (rowIndex and 1) == 0 -> palette.background
                            else -> palette.altRow
                        }
                        val latestRowIndex by rememberUpdatedState(rowIndex)
                        Canvas(
                            modifier = Modifier
                                .width(totalWidthDp)
                                .height(rowHeight)
                                .background(rowBg)
                                .pointerInput(rowIndex, hScroll) {
                                    detectTapGestures(
                                        onLongPress = { latestOnRowLongClick?.invoke(latestRowIndex) },
                                        onTap = { offset ->
                                            val rIdx = latestRowIndex
                                            if (latestMultiSelectMode) {
                                                latestOnToggleRowSelect?.invoke(rIdx)
                                                return@detectTapGestures
                                            }
                                            val vis = latestVisibleColIndices
                                            val starts = latestColStartsPx
                                            val curRowNumPx = latestRowNumPx
                                            val sx = hScroll.value.toFloat()
                                            val tapX = offset.x
                                            if (latestCanFreeze && vis.isNotEmpty()) {
                                                if (tapX >= sx && tapX < sx + curRowNumPx) {
                                                    latestOnRowLongClick?.invoke(rIdx)
                                                    return@detectTapGestures
                                                }
                                                if (tapX >= sx + curRowNumPx && tapX < sx + latestFrozenWidthPx) {
                                                    latestOnCellClick?.invoke(rIdx, vis[0])
                                                    return@detectTapGestures
                                                }
                                            }
                                            if (latestShowDeleteCol && vis.size < starts.size && tapX >= starts[vis.size]) {
                                                latestOnDeleteRow?.invoke(rIdx)
                                                return@detectTapGestures
                                            }
                                            if (tapX < curRowNumPx) {
                                                latestOnRowLongClick?.invoke(rIdx)
                                                return@detectTapGestures
                                            }
                                            for (vIdx in vis.indices) {
                                                if (vIdx + 1 < starts.size && tapX >= starts[vIdx] && tapX < starts[vIdx + 1]) {
                                                    latestOnCellClick?.invoke(rIdx, vis[vIdx])
                                                    break
                                                }
                                            }
                                        }
                                    )
                                }
                        ) {
                            val h = size.height
                            val sx = hScroll.value.toFloat()
                            val textY = h * 0.5f - (cellPaint.descent() + cellPaint.ascent()) * 0.5f

                            drawLine(gridLineColor, Offset(0f, h - 1f), Offset(size.width, h - 1f), strokeWidth = 1f)

                            drawIntoCanvas { canvas ->
                                val nc = canvas.nativeCanvas
                                if (!canFreeze) {
                                    if (multiSelectMode) {
                                        nc.drawText(if (isSelected) "☑" else "☐", rowNumPx * 0.5f, textY, checkPaint)
                                    } else {
                                        nc.drawText("${rowNumberOffset + rowIndex + 1}", padPx, textY, mutedPaint)
                                    }
                                }

                                val startSlot = if (canFreeze) 1 else 0
                                for (vIdx in startSlot until visibleColIndices.size) {
                                    val origIdx = visibleColIndices[vIdx]
                                    val x = colStartsPx[vIdx]
                                    drawLine(gridLineColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
                                    val rawVal = row.getOrNull(origIdx)
                                    val maxW = (colWidthsPx[vIdx] - padPx * 2f).coerceAtLeast(10f)
                                    if (rawVal == null) {
                                        if (nullDisplayText.isNotEmpty()) nc.drawText(nullDisplayText, x + padPx, textY, nullPaint)
                                    } else {
                                        val singleLine = if (rawVal.contains('\n')) rawVal.replace('\n', ' ') else rawVal
                                        val isNumeric = NUMERIC_LITERAL_REGEX.matches(singleLine)
                                        val display = if (singleLine.length <= 8) {
                                            singleLine
                                        } else {
                                            TextUtils.ellipsize(singleLine, cellPaint, maxW, TextUtils.TruncateAt.END).toString()
                                        }
                                        if (isNumeric) {
                                            nc.drawText(display, x + colWidthsPx[vIdx] - padPx, textY, numericCellPaint)
                                        } else {
                                            nc.drawText(display, x + padPx, textY, cellPaint)
                                        }
                                    }
                                }

                                if (showDeleteCol) {
                                    val delX = colStartsPx[visibleColIndices.size]
                                    drawLine(gridLineColor, Offset(delX, 0f), Offset(delX, h), strokeWidth = 1f)
                                    nc.drawText("✕", delX + actionPx * 0.5f, textY, deletePaint)
                                }

                                // Frozen left strip (# + Col 0)
                                if (canFreeze) {
                                    drawRect(rowBg, topLeft = Offset(sx, 0f), size = Size(frozenWidthPx, h - 1f))
                                    if (multiSelectMode) {
                                        nc.drawText(if (isSelected) "☑" else "☐", sx + rowNumPx * 0.5f, textY, checkPaint)
                                    } else {
                                        nc.drawText("${rowNumberOffset + rowIndex + 1}", sx + padPx, textY, mutedPaint)
                                    }
                                    val colX = sx + rowNumPx
                                    drawLine(gridLineColor, Offset(colX, 0f), Offset(colX, h), strokeWidth = 1f)
                                    val rawVal0 = row.getOrNull(visibleColIndices[0])
                                    val maxW0 = (colWidthsPx[0] - padPx * 2f).coerceAtLeast(10f)
                                    if (rawVal0 == null) {
                                        if (nullDisplayText.isNotEmpty()) nc.drawText(nullDisplayText, colX + padPx, textY, nullPaint)
                                    } else {
                                        val s0 = if (rawVal0.contains('\n')) rawVal0.replace('\n', ' ') else rawVal0
                                        val isNum0 = NUMERIC_LITERAL_REGEX.matches(s0)
                                        val d0 = TextUtils.ellipsize(s0, cellPaint, maxW0, TextUtils.TruncateAt.END).toString()
                                        if (isNum0) {
                                            nc.drawText(d0, colX + colWidthsPx[0] - padPx, textY, numericCellPaint)
                                        } else {
                                            nc.drawText(d0, colX + padPx, textY, cellPaint)
                                        }
                                    }
                                    drawLine(palette.primary.copy(alpha = 0.7f), Offset(sx + frozenWidthPx, 0f), Offset(sx + frozenWidthPx, h), strokeWidth = 2f)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
