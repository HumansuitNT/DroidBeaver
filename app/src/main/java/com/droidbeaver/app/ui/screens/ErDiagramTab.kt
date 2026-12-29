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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

/**
 * Interactive Pan & Zoom ER-Diagram visualizing all tables and Foreign Key relationships.
 */
@Composable
fun ErDiagramTab(
    state: AppUiState,
    viewModel: MainViewModel
) {
    val palette = LocalIdePalette.current
    val str = L10n
    var scale by remember { mutableFloatStateOf(0.9f) }
    var pan by remember { mutableStateOf(Offset(40f, 40f)) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    val latestScale by rememberUpdatedState(scale)
    val latestPan by rememberUpdatedState(pan)

    val titlePaint = remember(palette.onSurface) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurface.toArgb()
            textSize = 32f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }
    val colPaint = remember(palette.onSurface) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onSurface.toArgb()
            textSize = 25f
            typeface = Typeface.MONOSPACE
        }
    }
    val morePaint = remember(palette.primary) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.primary.toArgb()
            textSize = 23f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD_ITALIC)
        }
    }
    val pkPaint = remember(palette.warning) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.warning.toArgb()
            textSize = 25f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }
    val fkPaint = remember(palette.success) {
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.success.toArgb()
            textSize = 25f
            typeface = Typeface.MONOSPACE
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
                    scale = 0.9f
                    pan = Offset(40f, 40f)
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
                    Text(str.erBuildButton, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                }
            }
        } else {
            val cardWidth = 420f
            val headerH = 56f
            val rowH = 38f
            val gapX = 110f
            val gapY = 90f
            val colsPerRow = 3
            val maxVisibleCols = 12

            val positions = remember(state.erNodes) {
                val map = linkedMapOf<String, Pair<Offset, Size>>()
                val colHeights = FloatArray(colsPerRow) { 0f }
                state.erNodes.forEachIndexed { idx, node ->
                    val gridCol = idx % colsPerRow
                    val visibleCount = node.columns.size.coerceAtMost(maxVisibleCols).coerceAtLeast(1)
                    val extraRows = if (node.columns.size > maxVisibleCols) 1 else 0
                    val h = headerH + ((visibleCount + extraRows) * rowH) + 20f
                    val x = gridCol * (cardWidth + gapX)
                    val y = colHeights[gridCol]
                    map[node.tableName] = Offset(x, y) to Size(cardWidth, h)
                    colHeights[gridCol] = y + h + gapY
                }
                map
            }
            val positionsByLower = remember(positions) {
                positions.entries.associate { (name, box) -> name.lowercase(java.util.Locale.ROOT) to box }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onSizeChanged { canvasSize = it }
                    .pointerInput(Unit) {
                        detectTransformGestures { centroid, gesturePan, gestureZoom, _ ->
                            val oldScale = scale
                            val newScale = (scale * gestureZoom).coerceIn(0.35f, 2.2f)
                            val zoomRatio = newScale / oldScale
                            pan = centroid - (centroid - pan) * zoomRatio + gesturePan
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
                    withTransform({
                        translate(left = pan.x, top = pan.y)
                        scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
                    }) {
                        // Draw Foreign Key Bezier connections
                        state.erRelations.forEach { rel ->
                            val fromBox = positions[rel.fromTable]
                                ?: positionsByLower[rel.fromTable.lowercase(java.util.Locale.ROOT)]
                            val toBox = positions[rel.toTable]
                                ?: positionsByLower[rel.toTable.lowercase(java.util.Locale.ROOT)]
                            if (fromBox != null && toBox != null) {
                                val start = Offset(
                                    fromBox.first.x + fromBox.second.width,
                                    fromBox.first.y + headerH * 0.5f
                                )
                                val end = Offset(
                                    toBox.first.x,
                                    toBox.first.y + headerH * 0.5f
                                )
                                val midX = (start.x + end.x) * 0.5f
                                val path = Path().apply {
                                    moveTo(start.x, start.y)
                                    cubicTo(midX, start.y, midX, end.y, end.x, end.y)
                                }
                                drawPath(path, color = palette.primary, style = Stroke(width = 4f))
                                drawCircle(color = palette.success, radius = 8f, center = start)
                                drawCircle(color = palette.primary, radius = 8f, center = end)
                            }
                        }

                        // Draw Table cards
                        state.erNodes.forEach { node ->
                            val box = positions[node.tableName] ?: return@forEach
                            val pos = box.first
                            val sz = box.second

                            drawRoundRect(
                                color = palette.surface,
                                topLeft = pos,
                                size = sz,
                                cornerRadius = CornerRadius(16f, 16f)
                            )
                            drawRoundRect(
                                color = palette.primaryContainer,
                                topLeft = pos,
                                size = Size(sz.width, headerH),
                                cornerRadius = CornerRadius(16f, 16f)
                            )
                            drawRoundRect(
                                color = palette.border,
                                topLeft = pos,
                                size = sz,
                                cornerRadius = CornerRadius(16f, 16f),
                                style = Stroke(width = 2.5f)
                            )

                            drawIntoCanvas { canvas ->
                                val nc = canvas.nativeCanvas
                                val titleClipped = TextUtils.ellipsize(node.tableName, titlePaint, cardWidth - 32f, TextUtils.TruncateAt.END).toString()
                                nc.drawText(titleClipped, pos.x + 16f, pos.y + 39f, titlePaint)

                                val shownCols = node.columns.take(maxVisibleCols)
                                shownCols.forEachIndexed { cIdx, col ->
                                    val y = pos.y + headerH + 30f + cIdx * rowH
                                    val prefix = when {
                                        col.isPrimaryKey -> "🔑 "
                                        col.foreignKeyRef != null -> "🔗 "
                                        else -> "• "
                                    }
                                    val paint = when {
                                        col.isPrimaryKey -> pkPaint
                                        col.foreignKeyRef != null -> fkPaint
                                        else -> colPaint
                                    }
                                    val line = "$prefix${col.name} : ${col.dataType}"
                                    val clipped = TextUtils.ellipsize(line, paint, cardWidth - 28f, TextUtils.TruncateAt.END).toString()
                                    nc.drawText(clipped, pos.x + 14f, y, paint)
                                }

                                val overflow = node.columns.size - maxVisibleCols
                                if (overflow > 0) {
                                    val moreY = pos.y + headerH + 30f + shownCols.size * rowH
                                    nc.drawText("+$overflow ${str.erMoreColsPrefix}", pos.x + 16f, moreY, morePaint)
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
                        if (oldScale > 0.001f) {
                            val center = if (canvasSize.width > 0 && canvasSize.height > 0) {
                                Offset(canvasSize.width / 2f, canvasSize.height / 2f)
                            } else {
                                Offset.Zero
                            }
                            val zoomRatio = clamped / oldScale
                            pan = center - (center - pan) * zoomRatio
                        }
                        scale = clamped
                    },
                    onReset = {
                        scale = 0.9f
                        pan = Offset(40f, 40f)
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
