package com.droidbeaver.app.ui.screens

import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import com.droidbeaver.app.model.TableInfo
import com.droidbeaver.app.ui.AppUiState
import com.droidbeaver.app.ui.L10n
import com.droidbeaver.app.ui.MainViewModel
import com.droidbeaver.app.ui.components.HyperButton
import com.droidbeaver.app.ui.components.HyperButtonStyle
import com.droidbeaver.app.ui.components.HyperIconButton
import com.droidbeaver.app.ui.components.LiquidFlowSliderButton
import com.droidbeaver.app.ui.theme.IdeColors
import com.droidbeaver.app.ui.theme.LocalIdePalette

private data class ErPreparedColumn(
    val text: String,
    val kind: Int // 0 = normal, 1 = PK, 2 = FK
)

private data class ErPreparedCard(
    val tableName: String,
    val pos: Offset,
    val size: Size,
    val titleEllipsized: String,
    val columns: List<ErPreparedColumn>,
    val moreLabel: String?
)

private data class ErPreparedEdge(
    val path: Path,
    val start: Offset,
    val end: Offset,
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float
)

private fun clampErPan(
    candidate: Offset,
    targetScale: Float,
    viewport: IntSize,
    worldBounds: Rect,
    marginPx: Float
): Offset {
    if (viewport.width <= 0 || viewport.height <= 0 || worldBounds.isEmpty) {
        return candidate
    }
    val minX = marginPx - worldBounds.right * targetScale
    val maxX = viewport.width - marginPx - worldBounds.left * targetScale
    val minY = marginPx - worldBounds.bottom * targetScale
    val maxY = viewport.height - marginPx - worldBounds.top * targetScale
    val clampedX = if (minX <= maxX) candidate.x.coerceIn(minX, maxX) else (minX + maxX) * 0.5f
    val clampedY = if (minY <= maxY) candidate.y.coerceIn(minY, maxY) else (minY + maxY) * 0.5f
    return Offset(clampedX, clampedY)
}

/**
 * Interactive Pan & Zoom ER-Diagram visualizing all tables and Foreign Key relationships.
 */
@Composable
fun ErDiagramTab(
    state: AppUiState,
    viewModel: MainViewModel
) {
    val palette = LocalIdePalette.current
    val density = LocalDensity.current
    val str = L10n

    val titleTextSizePx = with(density) { 12.sp.toPx() }
    val colTextSizePx = with(density) { 9.5.sp.toPx() }
    val moreTextSizePx = with(density) { 9.sp.toPx() }
    val cardWidthPx = with(density) { 196.dp.toPx() }
    val headerHPx = max(with(density) { 26.dp.toPx() }, titleTextSizePx * 2.1f)
    val rowHPx = max(with(density) { 18.dp.toPx() }, colTextSizePx * 1.65f)
    val bottomPadPx = with(density) { 8.dp.toPx() }
    val gapXPx = with(density) { 48.dp.toPx() }
    val gapYPx = with(density) { 36.dp.toPx() }
    val cornerRadiusPx = with(density) { 8.dp.toPx() }
    val borderStrokePx = with(density) { 1.dp.toPx() }
    val edgeStrokePx = with(density) { 1.75.dp.toPx() }
    val dotRadiusPx = with(density) { 3.5.dp.toPx() }
    val titlePadXPx = with(density) { 8.dp.toPx() }
    val colPadXPx = with(density) { 7.dp.toPx() }
    val initialPanPx = remember(density) {
        with(density) { Offset(16.dp.toPx(), 16.dp.toPx()) }
    }
    val selfLoopReachPx = with(density) { 38.dp.toPx() }
    val selfLoopSpreadYPx = with(density) { 18.dp.toPx() }
    val panMarginPx = with(density) { 48.dp.toPx() }

    val cornerRadius = remember(cornerRadiusPx) { CornerRadius(cornerRadiusPx, cornerRadiusPx) }
    val cardBorderStroke = remember(borderStrokePx) { Stroke(width = borderStrokePx) }
    val edgeStroke = remember(edgeStrokePx) { Stroke(width = edgeStrokePx) }

    var scale by remember { mutableFloatStateOf(0.95f) }
    var pan by remember(initialPanPx) { mutableStateOf(initialPanPx) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    val titlePaint = remember(palette.onSurface, titleTextSizePx) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurface.toArgb()
            textSize = titleTextSizePx
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }
    val colPaint = remember(palette.onSurface, colTextSizePx) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurface.toArgb()
            textSize = colTextSizePx
            typeface = Typeface.MONOSPACE
        }
    }
    val morePaint = remember(palette.primary, moreTextSizePx) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.primary.toArgb()
            textSize = moreTextSizePx
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD_ITALIC)
        }
    }
    val pkPaint = remember(palette.warning, colTextSizePx) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.warning.toArgb()
            textSize = colTextSizePx
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }
    val fkPaint = remember(palette.success, colTextSizePx) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.success.toArgb()
            textSize = colTextSizePx
            typeface = Typeface.MONOSPACE
        }
    }

    val titleBaselineOffset = remember(titlePaint, headerHPx) {
        (headerHPx - (titlePaint.ascent() + titlePaint.descent())) * 0.5f
    }
    val rowBaselineOffset = remember(colPaint, rowHPx) {
        (rowHPx - (colPaint.ascent() + colPaint.descent())) * 0.5f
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
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "${str.erDiagramPrefix}: ${state.erNodes.size} ${str.erTablesShort} • ${state.erRelations.size} ${str.erRelationsShort}",
                color = IdeColors.OnSurface,
                fontSize = 13.sp,
                modifier = Modifier.weight(1f)
            )
            HyperIconButton(
                icon = Icons.Default.CenterFocusStrong,
                contentDescription = str.erResetZoom,
                onClick = {
                    scale = 0.95f
                    pan = initialPanPx
                },
                size = 34.dp,
                iconSize = 18.dp
            )
            HyperIconButton(
                icon = Icons.Default.Refresh,
                contentDescription = str.erRefresh,
                onClick = { viewModel.loadErDiagram() },
                size = 34.dp,
                iconSize = 18.dp
            )
        }

        if (state.isLoadingEr) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = IdeColors.Primary)
        }

        if (state.erNodes.isEmpty() && !state.isLoadingEr) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                HyperButton(
                    onClick = { viewModel.loadErDiagram() },
                    style = HyperButtonStyle.FILLED
                ) {
                    Text(str.erBuildButton, fontWeight = FontWeight.SemiBold)
                }
            }
        } else {
            val colsPerRow = 3
            val maxVisibleCols = 12

            val positions = remember(state.erNodes, cardWidthPx, headerHPx, rowHPx, bottomPadPx, gapXPx, gapYPx) {
                val map = linkedMapOf<String, Pair<Offset, Size>>()
                val colHeights = FloatArray(colsPerRow) { 0f }
                state.erNodes.forEachIndexed { idx, node ->
                    val gridCol = idx % colsPerRow
                    val visibleCount = node.columns.size.coerceAtMost(maxVisibleCols).coerceAtLeast(1)
                    val extraRows = if (node.columns.size > maxVisibleCols) 1 else 0
                    val h = headerHPx + ((visibleCount + extraRows) * rowHPx) + bottomPadPx
                    val x = gridCol * (cardWidthPx + gapXPx)
                    val y = colHeights[gridCol]
                    map[node.tableName] = Offset(x, y) to Size(cardWidthPx, h)
                    colHeights[gridCol] = y + h + gapYPx
                }
                map
            }
            val positionsByLower = remember(positions) {
                positions.entries.associate { (name, box) -> name.lowercase(Locale.ROOT) to box }
            }

            val preparedCards = remember(
                state.erNodes,
                positions,
                titlePaint,
                colPaint,
                pkPaint,
                fkPaint,
                cardWidthPx,
                titlePadXPx,
                colPadXPx,
                str.erMoreColsPrefix
            ) {
                val maxTitleW = (cardWidthPx - titlePadXPx * 2f).coerceAtLeast(0f)
                val maxColW = (cardWidthPx - colPadXPx * 2f).coerceAtLeast(0f)
                state.erNodes.mapNotNull { node ->
                    val box = positions[node.tableName] ?: return@mapNotNull null
                    val titleClipped = TextUtils.ellipsize(
                        node.tableName,
                        titlePaint,
                        maxTitleW,
                        TextUtils.TruncateAt.END
                    ).toString()
                    val shownCols = node.columns.take(maxVisibleCols).map { col ->
                        val kind = when {
                            col.isPrimaryKey -> 1
                            col.foreignKeyRef != null -> 2
                            else -> 0
                        }
                        val prefix = when (kind) {
                            1 -> "🔑 "
                            2 -> "🔗 "
                            else -> "• "
                        }
                        val paint = when (kind) {
                            1 -> pkPaint
                            2 -> fkPaint
                            else -> colPaint
                        }
                        val clipped = TextUtils.ellipsize(
                            "$prefix${col.name} : ${col.dataType}",
                            paint,
                            maxColW,
                            TextUtils.TruncateAt.END
                        ).toString()
                        ErPreparedColumn(text = clipped, kind = kind)
                    }
                    val overflow = node.columns.size - maxVisibleCols
                    val moreLabel = if (overflow > 0) "+$overflow ${str.erMoreColsPrefix}" else null
                    ErPreparedCard(
                        tableName = node.tableName,
                        pos = box.first,
                        size = box.second,
                        titleEllipsized = titleClipped,
                        columns = shownCols,
                        moreLabel = moreLabel
                    )
                }
            }

            val preparedEdges = remember(
                state.erRelations,
                positions,
                positionsByLower,
                headerHPx,
                rowHPx,
                gapXPx,
                selfLoopReachPx,
                selfLoopSpreadYPx,
                dotRadiusPx
            ) {
                val pad = dotRadiusPx * 2f
                state.erRelations.mapNotNull { rel ->
                    val fromBox = positions[rel.fromTable]
                        ?: positionsByLower[rel.fromTable.lowercase(Locale.ROOT)]
                        ?: return@mapNotNull null
                    val toBox = positions[rel.toTable]
                        ?: positionsByLower[rel.toTable.lowercase(Locale.ROOT)]
                        ?: return@mapNotNull null

                    val isSelfLoop = rel.fromTable.equals(rel.toTable, ignoreCase = true) || fromBox === toBox
                    if (isSelfLoop) {
                        val right = fromBox.first.x + fromBox.second.width
                        val start = Offset(right, fromBox.first.y + headerHPx * 0.38f)
                        val end = Offset(
                            right,
                            fromBox.first.y + headerHPx + (rowHPx * 0.55f).coerceAtMost(selfLoopSpreadYPx)
                        )
                        val ctrlX = right + selfLoopReachPx
                        val ctrl1Y = start.y - selfLoopSpreadYPx * 0.45f
                        val ctrl2Y = end.y + selfLoopSpreadYPx * 0.45f
                        val path = Path().apply {
                            moveTo(start.x, start.y)
                            cubicTo(ctrlX, ctrl1Y, ctrlX, ctrl2Y, end.x, end.y)
                        }
                        ErPreparedEdge(
                            path = path,
                            start = start,
                            end = end,
                            minX = right - pad,
                            minY = minOf(start.y, ctrl1Y, end.y, ctrl2Y) - pad,
                            maxX = ctrlX + pad,
                            maxY = maxOf(start.y, ctrl1Y, end.y, ctrl2Y) + pad
                        )
                    } else {
                        val start = Offset(
                            fromBox.first.x + fromBox.second.width,
                            fromBox.first.y + headerHPx * 0.5f
                        )
                        val end = Offset(
                            toBox.first.x,
                            toBox.first.y + headerHPx * 0.5f
                        )
                        val ctrl1X: Float
                        val ctrl2X: Float
                        if (end.x >= start.x) {
                            val midX = (start.x + end.x) * 0.5f
                            ctrl1X = midX
                            ctrl2X = midX
                        } else {
                            val pull = max(abs(end.x - start.x) * 0.35f, gapXPx * 0.65f)
                            ctrl1X = start.x + pull
                            ctrl2X = end.x - pull
                        }
                        val path = Path().apply {
                            moveTo(start.x, start.y)
                            cubicTo(ctrl1X, start.y, ctrl2X, end.y, end.x, end.y)
                        }
                        ErPreparedEdge(
                            path = path,
                            start = start,
                            end = end,
                            minX = minOf(start.x, ctrl1X, ctrl2X, end.x) - pad,
                            minY = minOf(start.y, end.y) - pad,
                            maxX = maxOf(start.x, ctrl1X, ctrl2X, end.x) + pad,
                            maxY = maxOf(start.y, end.y) + pad
                        )
                    }
                }
            }

            val worldBounds = remember(preparedCards, preparedEdges) {
                if (preparedCards.isEmpty()) {
                    Rect.Zero
                } else {
                    var minX = Float.POSITIVE_INFINITY
                    var minY = Float.POSITIVE_INFINITY
                    var maxX = Float.NEGATIVE_INFINITY
                    var maxY = Float.NEGATIVE_INFINITY
                    preparedCards.forEach { card ->
                        minX = minOf(minX, card.pos.x)
                        minY = minOf(minY, card.pos.y)
                        maxX = maxOf(maxX, card.pos.x + card.size.width)
                        maxY = maxOf(maxY, card.pos.y + card.size.height)
                    }
                    preparedEdges.forEach { edge ->
                        minX = minOf(minX, edge.minX)
                        minY = minOf(minY, edge.minY)
                        maxX = maxOf(maxX, edge.maxX)
                        maxY = maxOf(maxY, edge.maxY)
                    }
                    Rect(minX, minY, maxX, maxY)
                }
            }

            val latestScale by rememberUpdatedState(scale)
            val latestPan by rememberUpdatedState(pan)
            val latestCanvasSize by rememberUpdatedState(canvasSize)
            val latestWorldBounds by rememberUpdatedState(worldBounds)
            val latestPanMarginPx by rememberUpdatedState(panMarginPx)

            LaunchedEffect(worldBounds, canvasSize, panMarginPx) {
                if (canvasSize.width > 0 && canvasSize.height > 0 && !worldBounds.isEmpty) {
                    pan = clampErPan(pan, scale, canvasSize, worldBounds, panMarginPx)
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(Unit) {
                        detectTransformGestures { centroid, gesturePan, gestureZoom, _ ->
                            val oldScale = latestScale
                            val newScale = (oldScale * gestureZoom).coerceIn(0.35f, 2.2f)
                            val zoomRatio = newScale / oldScale
                            val rawPan = centroid - (centroid - latestPan) * zoomRatio + gesturePan
                            pan = clampErPan(rawPan, newScale, latestCanvasSize, latestWorldBounds, latestPanMarginPx)
                            scale = newScale
                        }
                    }
                    .pointerInput(positions, state.tables, state.selectedSchema) {
                        detectTapGestures { tapOffset ->
                            val worldX = (tapOffset.x - latestPan.x) / latestScale
                            val worldY = (tapOffset.y - latestPan.y) / latestScale
                            val hitName = positions.entries.firstOrNull { (_, box) ->
                                val pos = box.first
                                val sz = box.second
                                worldX in pos.x..(pos.x + sz.width) && worldY in pos.y..(pos.y + sz.height)
                            }?.key
                            if (hitName != null) {
                                val tableInfo = state.tables.firstOrNull {
                                    it.name.equals(hitName, ignoreCase = true)
                                } ?: TableInfo(schema = state.selectedSchema, name = hitName)
                                viewModel.openTable(tableInfo)
                            }
                        }
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val viewLeft = -pan.x / scale
                    val viewTop = -pan.y / scale
                    val viewRight = (size.width - pan.x) / scale
                    val viewBottom = (size.height - pan.y) / scale

                    withTransform({
                        translate(left = pan.x, top = pan.y)
                        scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
                    }) {
                        // Draw visible Foreign Key Bezier connections (including self-loops)
                        preparedEdges.forEach { edge ->
                            if (edge.maxX < viewLeft || edge.minX > viewRight ||
                                edge.maxY < viewTop || edge.minY > viewBottom
                            ) {
                                return@forEach
                            }
                            drawPath(edge.path, color = palette.primary, style = edgeStroke)
                            drawCircle(color = palette.success, radius = dotRadiusPx, center = edge.start)
                            drawCircle(color = palette.primary, radius = dotRadiusPx, center = edge.end)
                        }

                        // Draw visible Table cards
                        preparedCards.forEach { card ->
                            val pos = card.pos
                            val sz = card.size
                            if (pos.x + sz.width < viewLeft || pos.x > viewRight ||
                                pos.y + sz.height < viewTop || pos.y > viewBottom
                            ) {
                                return@forEach
                            }

                            drawRoundRect(
                                color = palette.surface,
                                topLeft = pos,
                                size = sz,
                                cornerRadius = cornerRadius
                            )
                            drawRoundRect(
                                color = palette.primaryContainer,
                                topLeft = pos,
                                size = Size(sz.width, headerHPx),
                                cornerRadius = cornerRadius
                            )
                            drawRoundRect(
                                color = palette.border,
                                topLeft = pos,
                                size = sz,
                                cornerRadius = cornerRadius,
                                style = cardBorderStroke
                            )

                            drawIntoCanvas { canvas ->
                                val nc = canvas.nativeCanvas
                                nc.drawText(
                                    card.titleEllipsized,
                                    pos.x + titlePadXPx,
                                    pos.y + titleBaselineOffset,
                                    titlePaint
                                )

                                card.columns.forEachIndexed { cIdx, col ->
                                    val y = pos.y + headerHPx + cIdx * rowHPx + rowBaselineOffset
                                    val paint = when (col.kind) {
                                        1 -> pkPaint
                                        2 -> fkPaint
                                        else -> colPaint
                                    }
                                    nc.drawText(col.text, pos.x + colPadXPx, y, paint)
                                }

                                card.moreLabel?.let { moreText ->
                                    val moreY = pos.y + headerHPx + card.columns.size * rowHPx + rowBaselineOffset
                                    nc.drawText(moreText, pos.x + titlePadXPx, moreY, morePaint)
                                }
                            }
                        }
                    }
                }

                // Floating Liquid Flow zoom slider (35% - 220%)
                LiquidFlowSliderButton(
                    value = scale,
                    valueRange = 0.35f..2.2f,
                    onValueChange = { newScale ->
                        val clamped = newScale.coerceIn(0.35f, 2.2f)
                        val oldScale = scale
                        val rawPan = if (oldScale > 0.001f) {
                            val center = if (canvasSize.width > 0 && canvasSize.height > 0) {
                                Offset(canvasSize.width / 2f, canvasSize.height / 2f)
                            } else {
                                Offset.Zero
                            }
                            val zoomRatio = clamped / oldScale
                            center - (center - pan) * zoomRatio
                        } else {
                            pan
                        }
                        pan = clampErPan(rawPan, clamped, canvasSize, worldBounds, panMarginPx)
                        scale = clamped
                    },
                    onReset = {
                        scale = 0.95f
                        pan = initialPanPx
                    },
                    labelFormatter = { v -> "${(v * 100f).roundToInt()}%" },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(16.dp)
                )
            }
        }
    }
}
