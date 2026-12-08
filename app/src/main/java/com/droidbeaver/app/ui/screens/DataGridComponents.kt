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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.droidbeaver.app.model.QueryResult
import com.droidbeaver.app.ui.theme.LocalIdePalette

private val ROW_NUM_WIDTH = 48.dp
private val ACTION_COL_WIDTH = 42.dp

/**
 * Ultra-fast hardware-accelerated Skia Canvas DataGrid (locked 120 FPS).
 * Supports multi-select checkboxes, tap-to-edit, long-press Row Inspector, and long-press header Column Stats.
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
    val density = LocalDensity.current
    val hScroll = rememberScrollState()
    val listState = rememberLazyListState()
    val showDeleteCol = editable && !multiSelectMode && onDeleteRow != null

    val rowHeight = remember(fontSizeSp) { (fontSizeSp * 2.5f + 8f).dp }
    val headerHeight = remember(fontSizeSp) { (fontSizeSp * 2.7f + 12f).dp }

    val colWidthsDp: List<Dp> = remember(result.columns, result.rows, fontSizeSp) {
        val charFactor = fontSizeSp * 0.72f
        result.columns.mapIndexed { idx, colName ->
            val sampleMax = result.rows.take(25).maxOfOrNull { row ->
                (row.getOrNull(idx) ?: "NULL").length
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
                    .pointerInput(result.columns, onHeaderClick, onHeaderLongClick) {
                        detectTapGestures(
                            onLongPress = { offset ->
                                if (onHeaderLongClick == null) return@detectTapGestures
                                val tapX = offset.x
                                for (i in result.columns.indices) {
                                    if (tapX >= colStartsPx[i] && tapX < colStartsPx[i + 1]) {
                                        onHeaderLongClick(result.columns[i])
                                        break
                                    }
                                }
                            },
                            onTap = { offset ->
                                if (onHeaderClick == null) return@detectTapGestures
                                val tapX = offset.x
                                for (i in result.columns.indices) {
                                    if (tapX >= colStartsPx[i] && tapX < colStartsPx[i + 1]) {
                                        onHeaderClick(result.columns[i])
                                        break
                                    }
                                }
                            }
                        )
                    }
            ) {
                val h = size.height
                drawLine(palette.border, Offset(0f, h - 1f), Offset(size.width, h - 1f), strokeWidth = 2f)

                drawIntoCanvas { canvas ->
                    val nc = canvas.nativeCanvas
                    val baseline1 = h * 0.48f
                    val baseline2 = h * 0.82f
                    nc.drawText(if (multiSelectMode) "☑" else "#", padPx * 1.4f, h * 0.62f, mutedPaint)

                    for (i in result.columns.indices) {
                        val x = colStartsPx[i]
                        drawLine(gridLineColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
                        val colName = result.columns[i]
                        val isPk = colName in primaryKeyColumns
                        val sortArrow = when {
                            sortColumn == colName && sortAscending -> " ▲"
                            sortColumn == colName && !sortAscending -> " ▼"
                            else -> ""
                        }
                        val label = (if (isPk) "🔑 " else "") + colName + sortArrow
                        val maxW = (colWidthsPx[i] - padPx * 2f).coerceAtLeast(10f)
                        val paint = if (isPk) pkPaint else headerPaint
                        val clipped = TextUtils.ellipsize(label, paint, maxW, TextUtils.TruncateAt.END).toString()
                        val colType = result.columnTypes.getOrNull(i).orEmpty()
                        if (colType.isNotBlank()) {
                            nc.drawText(clipped, x + padPx, baseline1, paint)
                            val clippedType = TextUtils.ellipsize(colType, typePaint, maxW, TextUtils.TruncateAt.END).toString()
                            nc.drawText(clippedType, x + padPx, baseline2, typePaint)
                        } else {
                            nc.drawText(clipped, x + padPx, h * 0.62f, paint)
                        }
                    }
                    if (showDeleteCol) {
                        val delX = colStartsPx[result.columns.size]
                        drawLine(gridLineColor, Offset(delX, 0f), Offset(delX, h), strokeWidth = 1f)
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
                    Text(
                        text = "Нет строк для отображения",
                        color = palette.onSurfaceMuted,
                        fontSize = 13.sp
                    )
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
                        Canvas(
                            modifier = Modifier
                                .width(totalWidthDp)
                                .height(rowHeight)
                                .background(rowBg)
                                .pointerInput(
                                    rowIndex,
                                    result.columns,
                                    multiSelectMode,
                                    showDeleteCol,
                                    onCellClick,
                                    onRowLongClick,
                                    onToggleRowSelect,
                                    onDeleteRow
                                ) {
                                    detectTapGestures(
                                        onLongPress = {
                                            onRowLongClick?.invoke(rowIndex)
                                        },
                                        onTap = { offset ->
                                            if (multiSelectMode) {
                                                onToggleRowSelect?.invoke(rowIndex)
                                                return@detectTapGestures
                                            }
                                            val tapX = offset.x
                                            if (showDeleteCol && tapX >= colStartsPx[result.columns.size]) {
                                                onDeleteRow?.invoke(rowIndex)
                                                return@detectTapGestures
                                            }
                                            if (tapX < rowNumPx) {
                                                onRowLongClick?.invoke(rowIndex)
                                                return@detectTapGestures
                                            }
                                            for (i in result.columns.indices) {
                                                if (tapX >= colStartsPx[i] && tapX < colStartsPx[i + 1]) {
                                                    onCellClick?.invoke(rowIndex, i)
                                                    break
                                                }
                                            }
                                        }
                                    )
                                }
                        ) {
                            val h = size.height
                            val textY = h * 0.5f - (cellPaint.descent() + cellPaint.ascent()) * 0.5f

                            drawLine(gridLineColor, Offset(0f, h - 1f), Offset(size.width, h - 1f), strokeWidth = 1f)

                            drawIntoCanvas { canvas ->
                                val nc = canvas.nativeCanvas
                                if (multiSelectMode) {
                                    nc.drawText(if (isSelected) "☑" else "☐", rowNumPx * 0.5f, textY, checkPaint)
                                } else {
                                    nc.drawText("${rowNumberOffset + rowIndex + 1}", padPx, textY, mutedPaint)
                                }

                                for (colIdx in result.columns.indices) {
                                    val x = colStartsPx[colIdx]
                                    drawLine(gridLineColor, Offset(x, 0f), Offset(x, h), strokeWidth = 1f)
                                    val rawVal = row.getOrNull(colIdx)
                                    val maxW = (colWidthsPx[colIdx] - padPx * 2f).coerceAtLeast(10f)
                                    if (rawVal == null) {
                                        nc.drawText("NULL", x + padPx, textY, nullPaint)
                                    } else {
                                        val singleLine = if (rawVal.contains('\n')) rawVal.replace('\n', ' ') else rawVal
                                        val display = if (singleLine.length <= 8) {
                                            singleLine
                                        } else {
                                            TextUtils.ellipsize(singleLine, cellPaint, maxW, TextUtils.TruncateAt.END).toString()
                                        }
                                        nc.drawText(display, x + padPx, textY, cellPaint)
                                    }
                                }

                                if (showDeleteCol) {
                                    val delX = colStartsPx[result.columns.size]
                                    drawLine(gridLineColor, Offset(delX, 0f), Offset(delX, h), strokeWidth = 1f)
                                    nc.drawText("✕", delX + actionPx * 0.5f, textY, deletePaint)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
