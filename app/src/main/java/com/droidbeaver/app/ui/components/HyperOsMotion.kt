package com.droidbeaver.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.droidbeaver.app.ui.theme.IdeColors
import kotlinx.coroutines.delay
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Global finger position tracker (window coordinates) so buttons and DB cards feel a held finger
 * gliding across or near them with subtle glass reflection and micro-tilt.
 */
object HyperGlobalPointer {
    var positionInWindow by mutableStateOf(Offset.Unspecified)
    var isDown by mutableStateOf(false)
}

/**
 * Attach once on the root app container in MainActivity to broadcast held finger coordinates
 * without ever consuming pointer events.
 */
fun Modifier.hyperPointerTracker(): Modifier = this.pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        HyperGlobalPointer.positionInWindow = down.position
        HyperGlobalPointer.isDown = true
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val active = event.changes.firstOrNull { it.pressed }
                if (active == null) break
                HyperGlobalPointer.positionInWindow = active.position
            }
        } finally {
            HyperGlobalPointer.isDown = false
            HyperGlobalPointer.positionInWindow = Offset.Unspecified
        }
    }
}

/**
 * HyperOS 4 tactile modifier:
 * - Captures exact finger press coordinates without blocking scroll or click handlers.
 * - Also reacts to a held finger gliding across or near the surface (subtle glass reflection + gentle tilt).
 * - Hinges on the opposite side of the finger so the pressed side visibly caves inward.
 * - Clips the 3D hardware layer strictly to [glowShape] so no sharp rectangular corners ever appear.
 */
fun Modifier.hyperTactile(
    enabled: Boolean = true,
    pressedScale: Float = 0.975f,
    maxTiltDeg: Float = 16f,
    maxShiftDp: Dp = 2.5.dp,
    glowColor: Color = Color.White,
    glowAlpha: Float = 0.14f,
    glowShape: Shape = RoundedCornerShape(14.dp)
): Modifier = composed {
    if (!enabled) return@composed this

    val density = LocalDensity.current
    val maxShiftPx = with(density) { maxShiftDp.toPx() }
    val proximityRadiusPx = with(density) { 88.dp.toPx() }

    var isDirectPressed by remember { mutableStateOf(false) }
    var directNormX by remember { mutableFloatStateOf(0f) }
    var directNormY by remember { mutableFloatStateOf(0f) }
    var directPressOffset by remember { mutableStateOf(Offset.Unspecified) }
    var myBounds by remember { mutableStateOf<Rect?>(null) }

    // Compute finger-glide hover/proximity influence when finger is held anywhere on screen
    var glideIntensity = 0f
    var glideNormX = 0f
    var glideNormY = 0f
    var glideLocalOffset = Offset.Unspecified

    val globalPos = HyperGlobalPointer.positionInWindow
    val bounds = myBounds
    if (!isDirectPressed && HyperGlobalPointer.isDown && globalPos != Offset.Unspecified && bounds != null && bounds.width > 1f && bounds.height > 1f) {
        val localX = globalPos.x - bounds.left
        val localY = globalPos.y - bounds.top
        val dxOutside = when {
            globalPos.x < bounds.left -> bounds.left - globalPos.x
            globalPos.x > bounds.right -> globalPos.x - bounds.right
            else -> 0f
        }
        val dyOutside = when {
            globalPos.y < bounds.top -> bounds.top - globalPos.y
            globalPos.y > bounds.bottom -> globalPos.y - bounds.bottom
            else -> 0f
        }
        val distOutside = hypot(dxOutside, dyOutside)
        if (distOutside <= proximityRadiusPx) {
            // 1.0 when finger is directly over the card/button, fading smoothly to 0 at proximityRadiusPx
            val rawProximity = 1f - (distOutside / proximityRadiusPx)
            glideIntensity = if (distOutside == 0f) 0.58f else (rawProximity * rawProximity * 0.32f)
            glideNormX = (((localX / bounds.width) - 0.5f) * 2f).coerceIn(-1f, 1f)
            glideNormY = (((localY / bounds.height) - 0.5f) * 2f).coerceIn(-1f, 1f)
            glideLocalOffset = Offset(localX, localY)
        }
    }

    val activeNormX = if (isDirectPressed) directNormX else glideNormX
    val activeNormY = if (isDirectPressed) directNormY else glideNormY
    val activeOffset = if (isDirectPressed) directPressOffset else glideLocalOffset

    val targetScale = when {
        isDirectPressed -> pressedScale
        glideIntensity > 0.01f -> 1f - (1f - pressedScale) * (glideIntensity * 0.65f)
        else -> 1f
    }
    val targetRotY = when {
        isDirectPressed -> directNormX * maxTiltDeg
        glideIntensity > 0.01f -> glideNormX * maxTiltDeg * glideIntensity * 0.7f
        else -> 0f
    }
    val targetRotX = when {
        isDirectPressed -> -directNormY * maxTiltDeg
        glideIntensity > 0.01f -> -glideNormY * maxTiltDeg * glideIntensity * 0.7f
        else -> 0f
    }
    val targetShiftX = when {
        isDirectPressed -> directNormX * maxShiftPx
        glideIntensity > 0.01f -> glideNormX * maxShiftPx * glideIntensity * 0.5f
        else -> 0f
    }
    val targetShiftY = when {
        isDirectPressed -> directNormY * maxShiftPx
        glideIntensity > 0.01f -> glideNormY * maxShiftPx * glideIntensity * 0.5f
        else -> 0f
    }
    val targetGlow = when {
        isDirectPressed -> glowAlpha
        glideIntensity > 0.01f -> (glowAlpha * 0.85f * glideIntensity).coerceAtLeast(0.02f)
        else -> 0f
    }

    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(
            dampingRatio = 0.42f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "hyperScale"
    )
    val rotY by animateFloatAsState(
        targetValue = targetRotY,
        animationSpec = spring(
            dampingRatio = 0.48f,
            stiffness = Spring.StiffnessMedium
        ),
        label = "hyperRotY"
    )
    val rotX by animateFloatAsState(
        targetValue = targetRotX,
        animationSpec = spring(
            dampingRatio = 0.48f,
            stiffness = Spring.StiffnessMedium
        ),
        label = "hyperRotX"
    )
    val shiftX by animateFloatAsState(
        targetValue = targetShiftX,
        animationSpec = spring(
            dampingRatio = 0.52f,
            stiffness = Spring.StiffnessMedium
        ),
        label = "hyperShiftX"
    )
    val shiftY by animateFloatAsState(
        targetValue = targetShiftY,
        animationSpec = spring(
            dampingRatio = 0.52f,
            stiffness = Spring.StiffnessMedium
        ),
        label = "hyperShiftY"
    )
    val animatedGlow by animateFloatAsState(
        targetValue = targetGlow,
        animationSpec = tween(durationMillis = if (targetGlow > 0f) 75 else 210),
        label = "hyperGlow"
    )

    this
        .onGloballyPositioned { coords ->
            if (coords.isAttached) {
                myBounds = coords.boundsInWindow()
            }
        }
        .pointerInput(enabled) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val w = size.width.coerceAtLeast(1).toFloat()
                val h = size.height.coerceAtLeast(1).toFloat()
                directPressOffset = down.position
                directNormX = (((down.position.x / w) - 0.5f) * 2f).coerceIn(-1f, 1f)
                directNormY = (((down.position.y / h) - 0.5f) * 2f).coerceIn(-1f, 1f)
                isDirectPressed = true

                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || !change.pressed) {
                            break
                        }
                        if (change.position != change.previousPosition && change.isConsumed) {
                            break
                        }
                        val pos = change.position
                        directPressOffset = pos
                        directNormX = (((pos.x / w) - 0.5f) * 2f).coerceIn(-1f, 1f)
                        directNormY = (((pos.y / h) - 0.5f) * 2f).coerceIn(-1f, 1f)
                    }
                } finally {
                    isDirectPressed = false
                }
            }
        }
        .graphicsLayer {
            transformOrigin = TransformOrigin(
                pivotFractionX = (0.5f - activeNormX * 0.30f).coerceIn(0.15f, 0.85f),
                pivotFractionY = (0.5f - activeNormY * 0.30f).coerceIn(0.15f, 0.85f)
            )
            scaleX = scale
            scaleY = scale
            rotationX = rotX
            rotationY = rotY
            translationX = shiftX
            translationY = shiftY
            cameraDistance = 6.5f * density.density
            shape = glowShape
            clip = true
        }
        .drawWithContent {
            drawContent()
            if (animatedGlow > 0.004f && activeOffset != Offset.Unspecified) {
                val radius = maxOf(size.width, size.height).coerceAtLeast(56f) * 0.82f
                val outline = glowShape.createOutline(size, layoutDirection, this)
                drawOutline(
                    outline = outline,
                    brush = Brush.radialGradient(
                        colors = listOf(
                            glowColor.copy(alpha = animatedGlow),
                            glowColor.copy(alpha = animatedGlow * 0.35f),
                            Color.Transparent
                        ),
                        center = activeOffset,
                        radius = radius
                    )
                )
            }
        }
}

enum class HyperButtonStyle {
    FILLED,
    TONAL,
    OUTLINED
}

@Composable
fun HyperButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: HyperButtonStyle = HyperButtonStyle.FILLED,
    enabled: Boolean = true,
    active: Boolean = false,
    accentColor: Color = IdeColors.Primary,
    shape: Shape = RoundedCornerShape(14.dp),
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 9.dp),
    content: @Composable RowScope.() -> Unit
) {
    val targetBg = when (style) {
        HyperButtonStyle.FILLED -> when {
            !enabled -> accentColor.copy(alpha = 0.35f)
            active -> accentColor
            else -> accentColor
        }
        HyperButtonStyle.TONAL -> when {
            !enabled -> IdeColors.SurfaceVariant.copy(alpha = 0.5f)
            active -> accentColor.copy(alpha = 0.24f)
            else -> IdeColors.SurfaceVariant
        }
        HyperButtonStyle.OUTLINED -> when {
            !enabled -> Color.Transparent
            active -> accentColor.copy(alpha = 0.16f)
            else -> IdeColors.Surface
        }
    }

    val targetContent = when (style) {
        HyperButtonStyle.FILLED -> if (enabled) Color.White else Color.White.copy(alpha = 0.6f)
        HyperButtonStyle.TONAL -> when {
            !enabled -> IdeColors.OnSurfaceMuted.copy(alpha = 0.5f)
            active -> accentColor
            else -> IdeColors.OnSurface
        }
        HyperButtonStyle.OUTLINED -> when {
            !enabled -> IdeColors.OnSurfaceMuted.copy(alpha = 0.5f)
            active -> accentColor
            else -> IdeColors.OnSurface
        }
    }

    val targetBorder = when (style) {
        HyperButtonStyle.FILLED -> if (active) Color.White.copy(alpha = 0.45f) else Color.White.copy(alpha = 0.14f)
        HyperButtonStyle.TONAL -> if (active) accentColor.copy(alpha = 0.65f) else IdeColors.Border.copy(alpha = 0.6f)
        HyperButtonStyle.OUTLINED -> if (active) accentColor else IdeColors.Border
    }

    val bgColor by animateColorAsState(
        targetValue = targetBg,
        animationSpec = tween(200),
        label = "hyperBtnBg"
    )
    val contentColor by animateColorAsState(
        targetValue = targetContent,
        animationSpec = tween(200),
        label = "hyperBtnContent"
    )
    val borderColor by animateColorAsState(
        targetValue = targetBorder,
        animationSpec = tween(200),
        label = "hyperBtnBorder"
    )

    Surface(
        color = bgColor,
        contentColor = contentColor,
        shape = shape,
        border = BorderStroke(if (active) 1.25.dp else 1.dp, borderColor),
        modifier = modifier
            .hyperTactile(
                enabled = enabled,
                pressedScale = 0.97f,
                maxTiltDeg = 16f,
                glowColor = if (style == HyperButtonStyle.FILLED) Color.White else accentColor,
                glowShape = shape
            )
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
    ) {
        Row(
            modifier = Modifier.padding(contentPadding),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            CompositionLocalProvider(LocalContentColor provides contentColor) {
                content()
            }
        }
    }
}

@Composable
fun HyperIconButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
    activeColor: Color = IdeColors.Primary,
    inactiveTint: Color = IdeColors.OnSurface,
    size: Dp = 36.dp,
    shape: Shape = RoundedCornerShape(12.dp),
    content: @Composable BoxScope.() -> Unit
) {
    val bgColor by animateColorAsState(
        targetValue = when {
            !enabled -> Color.Transparent
            active -> activeColor.copy(alpha = 0.20f)
            else -> IdeColors.SurfaceVariant.copy(alpha = 0.55f)
        },
        animationSpec = tween(200),
        label = "hyperIconBg"
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            !enabled -> Color.Transparent
            active -> activeColor.copy(alpha = 0.72f)
            else -> IdeColors.Border.copy(alpha = 0.45f)
        },
        animationSpec = tween(200),
        label = "hyperIconBorder"
    )
    val tintColor by animateColorAsState(
        targetValue = when {
            !enabled -> IdeColors.OnSurfaceMuted.copy(alpha = 0.42f)
            active -> activeColor
            else -> inactiveTint
        },
        animationSpec = tween(200),
        label = "hyperIconTint"
    )

    Box(
        modifier = modifier
            .size(size)
            .hyperTactile(
                enabled = enabled,
                pressedScale = 0.95f,
                maxTiltDeg = 18f,
                maxShiftDp = 1.8.dp,
                glowColor = if (active) activeColor else Color.White,
                glowAlpha = 0.18f,
                glowShape = shape
            )
            .background(bgColor, shape)
            .border(1.dp, borderColor, shape)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        CompositionLocalProvider(LocalContentColor provides tintColor) {
            content()
        }
    }
}

@Composable
fun HyperIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
    activeColor: Color = IdeColors.Primary,
    inactiveTint: Color = IdeColors.OnSurface,
    size: Dp = 36.dp,
    iconSize: Dp = 19.dp,
    shape: Shape = RoundedCornerShape(12.dp)
) {
    HyperIconButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        active = active,
        activeColor = activeColor,
        inactiveTint = inactiveTint,
        size = size,
        shape = shape
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            modifier = Modifier.size(iconSize)
        )
    }
}

@Composable
fun HyperChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    activeColor: Color = IdeColors.Primary,
    leadingIcon: ImageVector? = null,
    fontSizeSp: Float = 11.5f
) {
    val shape = RoundedCornerShape(12.dp)
    val bgColor by animateColorAsState(
        targetValue = if (selected) activeColor.copy(alpha = 0.22f) else IdeColors.SurfaceVariant.copy(alpha = 0.65f),
        animationSpec = tween(200),
        label = "hyperChipBg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) activeColor else IdeColors.Border.copy(alpha = 0.65f),
        animationSpec = tween(200),
        label = "hyperChipBorder"
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) activeColor else IdeColors.OnSurface,
        animationSpec = tween(200),
        label = "hyperChipText"
    )

    Row(
        modifier = modifier
            .hyperTactile(
                enabled = enabled,
                pressedScale = 0.965f,
                maxTiltDeg = 16f,
                maxShiftDp = 1.8.dp,
                glowColor = activeColor,
                glowShape = shape
            )
            .background(bgColor, shape)
            .border(if (selected) 1.25.dp else 1.dp, borderColor, shape)
            .clickable(
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (leadingIcon != null) {
            Icon(
                imageVector = leadingIcon,
                contentDescription = null,
                tint = textColor,
                modifier = Modifier.size(14.dp)
            )
        }
        Text(
            text = label,
            color = textColor,
            fontSize = fontSizeSp.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun HyperCard(
    modifier: Modifier = Modifier,
    active: Boolean = false,
    activeBorderColor: Color = IdeColors.Primary,
    containerColor: Color = IdeColors.Surface,
    shape: Shape = RoundedCornerShape(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val borderColor by animateColorAsState(
        targetValue = if (active) activeBorderColor else IdeColors.Border,
        animationSpec = tween(200),
        label = "hyperCardBorder"
    )
    val tactileModifier = if (onClick != null) {
        modifier
            .hyperTactile(
                enabled = true,
                pressedScale = 0.98f,
                maxTiltDeg = 12f,
                maxShiftDp = 2.5.dp,
                glowColor = activeBorderColor,
                glowAlpha = 0.12f,
                glowShape = shape
            )
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
    } else {
        modifier
    }

    Surface(
        color = containerColor,
        shape = shape,
        border = BorderStroke(if (active) 1.25.dp else 1.dp, borderColor),
        modifier = tactileModifier
    ) {
        Column(content = content)
    }
}

/**
 * Tracks a trigger button's window bounds so dialogs, sheets, and screens morph directly out of it.
 */
@Stable
class HyperAnchorBounds {
    var boundsInRoot by mutableStateOf<Rect?>(null)
}

@Composable
fun rememberHyperAnchor(): HyperAnchorBounds = remember { HyperAnchorBounds() }

fun Modifier.hyperAnchor(anchor: HyperAnchorBounds): Modifier =
    this.onGloballyPositioned { coords ->
        if (coords.isAttached) {
            anchor.boundsInRoot = coords.boundsInWindow()
        }
    }

/**
 * Shared registry for full-screen morph transitions (DB cards -> Workspace, Settings button -> Settings).
 */
object HyperScreenMorph {
    var lastSourceBounds by mutableStateOf<Rect?>(null)
    var lastSourceColor by mutableStateOf<Color?>(null)
}

private fun lerpFloat(start: Float, end: Float, fraction: Float): Float =
    start + (end - start) * fraction

/**
 * Morphs a full-screen destination directly from [HyperScreenMorph.lastSourceBounds]'s exact
 * button/card rectangle into full screen with zero squishing or layout splitting.
 */
@Composable
fun HyperScreenMorphReveal(
    transitionKey: Any?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val sourceRect = remember(transitionKey) { HyperScreenMorph.lastSourceBounds }
    val sourceColor = remember(transitionKey) { HyperScreenMorph.lastSourceColor }
    var rootBounds by remember { mutableStateOf<Rect?>(null) }
    var entered by remember(transitionKey) { mutableStateOf(false) }

    LaunchedEffect(transitionKey) {
        entered = false
        entered = true
    }

    val progress by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.85f,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "screenMorphProgress"
    )

    val p = progress.coerceIn(0f, 1f)
    val rb = rootBounds

    Box(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    val b = coords.boundsInWindow()
                    if (b.width > 0f && b.height > 0f) rootBounds = b
                }
            }
    ) {
        if (sourceRect != null && rb != null && p < 0.995f) {
            val curLeft = lerpFloat(sourceRect.left - rb.left, 0f, p)
            val curTop = lerpFloat(sourceRect.top - rb.top, 0f, p)
            val curW = lerpFloat(sourceRect.width, rb.width, p).coerceAtLeast(1f)
            val curH = lerpFloat(sourceRect.height, rb.height, p).coerceAtLeast(1f)
            val cornerDp = (18f * (1f - p)).coerceAtLeast(0f).dp
            val contentAlpha = ((p - 0.14f) / 0.86f).coerceIn(0f, 1f)
            val scrimAlpha = (0.36f * p).coerceIn(0f, 0.36f)

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = scrimAlpha))
            )

            Box(
                modifier = Modifier
                    .offset { IntOffset(curLeft.roundToInt(), curTop.roundToInt()) }
                    .size(
                        width = with(density) { curW.toDp() },
                        height = with(density) { curH.toDp() }
                    )
                    .clip(RoundedCornerShape(cornerDp))
                    .background(IdeColors.Background)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = contentAlpha }
                ) {
                    content()
                }
                if (sourceColor != null && p < 0.35f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(sourceColor.copy(alpha = (1f - p / 0.35f).coerceIn(0f, 1f) * 0.45f))
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(IdeColors.Background)
            ) {
                content()
            }
        }
    }
}

/**
 * HyperOS 4 container-morph dialog that flows pixel-for-pixel out of [anchor]'s exact button rectangle.
 */
@Composable
fun HyperMorphDialog(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    anchor: HyperAnchorBounds? = null,
    screenProtection: Boolean = false,
    maxWidth: Dp = 460.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    var renderDialog by remember { mutableStateOf(visible) }
    var animateIn by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (visible) {
            renderDialog = true
            animateIn = true
        } else if (renderDialog) {
            animateIn = false
            delay(220L)
            renderDialog = false
        }
    }

    if (!renderDialog) return

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        SecureDialogWindow(screenProtection)

        val density = LocalDensity.current
        var rootBounds by remember { mutableStateOf<Rect?>(null) }
        var targetBounds by remember { mutableStateOf<Rect?>(null) }
        var entered by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { entered = true }
        val active = animateIn && entered

        val progress by animateFloatAsState(
            targetValue = if (active) 1f else 0f,
            animationSpec = spring(
                dampingRatio = 0.84f,
                stiffness = Spring.StiffnessMediumLow
            ),
            label = "morphDialogProgress"
        )
        val scrimAlpha by animateFloatAsState(
            targetValue = if (active) 0.56f else 0f,
            animationSpec = tween(durationMillis = if (active) 200 else 160),
            label = "morphDialogScrim"
        )

        val p = progress.coerceIn(0f, 1f)
        val anchorRect = anchor?.boundsInRoot
        val rb = rootBounds
        val tb = targetBounds

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        val b = coords.boundsInWindow()
                        if (b.width > 0f && b.height > 0f) rootBounds = b
                    }
                }
                .background(Color.Black.copy(alpha = scrimAlpha))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest
                )
        ) {
            // Invisible measurement slot to get exact centered dialog bounds
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .systemBarsPadding()
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 20.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = maxWidth)
                        .onGloballyPositioned { coords ->
                            if (coords.isAttached) {
                                val b = coords.boundsInWindow()
                                if (b.width > 0f && b.height > 0f) targetBounds = b
                            }
                        }
                        .graphicsLayer { alpha = if (anchorRect != null && rb != null && tb != null && p < 0.995f) 0f else if (anchorRect == null) p else 1f }
                ) {
                    Surface(
                        color = IdeColors.Surface,
                        shape = RoundedCornerShape(22.dp),
                        border = BorderStroke(1.dp, IdeColors.Border.copy(alpha = 0.85f)),
                        shadowElevation = 18.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {}
                            )
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            content = content
                        )
                    }
                }
            }

            // Active morphing container interpolating exact pixel rect from anchor -> target
            if (anchorRect != null && rb != null && tb != null && p < 0.995f) {
                val curLeft = lerpFloat(anchorRect.left - rb.left, tb.left - rb.left, p)
                val curTop = lerpFloat(anchorRect.top - rb.top, tb.top - rb.top, p)
                val curW = lerpFloat(anchorRect.width, tb.width, p).coerceAtLeast(1f)
                val curH = lerpFloat(anchorRect.height, tb.height, p).coerceAtLeast(1f)
                val cornerDp = lerpFloat(14f, 22f, p).dp
                val shellAlpha = (p / 0.12f).coerceIn(0f, 1f)
                val innerAlpha = ((p - 0.18f) / 0.82f).coerceIn(0f, 1f)

                Surface(
                    color = IdeColors.Surface,
                    shape = RoundedCornerShape(cornerDp),
                    border = BorderStroke(1.dp, IdeColors.Border.copy(alpha = 0.85f * shellAlpha)),
                    shadowElevation = (18f * p).dp,
                    modifier = Modifier
                        .offset { IntOffset(curLeft.roundToInt(), curTop.roundToInt()) }
                        .size(
                            width = with(density) { curW.toDp() },
                            height = with(density) { curH.toDp() }
                        )
                        .graphicsLayer {
                            alpha = shellAlpha
                            shape = RoundedCornerShape(cornerDp)
                            clip = true
                        }
                ) {
                    Column(
                        modifier = Modifier
                            .padding(18.dp)
                            .graphicsLayer { alpha = innerAlpha },
                        content = content
                    )
                }
            }
        }
    }
}

/**
 * HyperOS 4 expandable half-screen / full-screen morph sheet flowing pixel-for-pixel from [anchor]'s rectangle.
 */
@Composable
fun HyperMorphSheet(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    title: String,
    anchor: HyperAnchorBounds? = null,
    heightFraction: Float = 0.58f,
    expandable: Boolean = true,
    screenProtection: Boolean = false,
    headerExtra: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    var renderSheet by remember { mutableStateOf(visible) }
    var animateIn by remember { mutableStateOf(false) }
    var expandedFull by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (visible) {
            expandedFull = false
            renderSheet = true
            animateIn = true
        } else if (renderSheet) {
            animateIn = false
            delay(220L)
            renderSheet = false
        }
    }

    if (!renderSheet) return

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        SecureDialogWindow(screenProtection)

        val density = LocalDensity.current
        var rootBounds by remember { mutableStateOf<Rect?>(null) }
        var targetBounds by remember { mutableStateOf<Rect?>(null) }
        var entered by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { entered = true }
        val active = animateIn && entered

        val targetFraction = if (expandedFull) 0.90f else heightFraction.coerceIn(0.35f, 0.92f)
        val animatedHeightFraction by animateFloatAsState(
            targetValue = targetFraction,
            animationSpec = spring(
                dampingRatio = 0.78f,
                stiffness = Spring.StiffnessMediumLow
            ),
            label = "morphSheetHeight"
        )
        val progress by animateFloatAsState(
            targetValue = if (active) 1f else 0f,
            animationSpec = spring(
                dampingRatio = 0.84f,
                stiffness = Spring.StiffnessMediumLow
            ),
            label = "morphSheetProgress"
        )
        val scrimAlpha by animateFloatAsState(
            targetValue = if (active) 0.54f else 0f,
            animationSpec = tween(durationMillis = if (active) 200 else 160),
            label = "morphSheetScrim"
        )

        val p = progress.coerceIn(0f, 1f)
        val anchorRect = anchor?.boundsInRoot
        val rb = rootBounds
        val tb = targetBounds

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        val b = coords.boundsInWindow()
                        if (b.width > 0f && b.height > 0f) rootBounds = b
                    }
                }
                .background(Color.Black.copy(alpha = scrimAlpha))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onDismissRequest
                )
        ) {
            val isMorphing = anchorRect != null && rb != null && tb != null && p < 0.995f
            val fallbackSlideY = if (anchorRect == null) (1f - p) * 260f else 0f

            // Target bottom-sheet layout (also measures exact targetBounds)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding(),
                contentAlignment = Alignment.BottomCenter
            ) {
                Surface(
                    color = IdeColors.Surface,
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    border = BorderStroke(1.dp, IdeColors.Border.copy(alpha = 0.75f)),
                    shadowElevation = 22.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(animatedHeightFraction)
                        .onGloballyPositioned { coords ->
                            if (coords.isAttached) {
                                val b = coords.boundsInWindow()
                                if (b.width > 0f && b.height > 0f) targetBounds = b
                            }
                        }
                        .graphicsLayer {
                            translationY = fallbackSlideY
                            alpha = if (isMorphing) 0f else if (anchorRect == null) p else 1f
                        }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {}
                        )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .navigationBarsPadding()
                            .imePadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    enabled = expandable,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null
                                ) { expandedFull = !expandedFull }
                                .padding(vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(42.dp)
                                    .height(4.dp)
                                    .clip(CircleShape)
                                    .background(IdeColors.OnSurfaceMuted.copy(alpha = 0.45f))
                            )
                        }

                        Spacer(Modifier.height(6.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = title,
                                color = IdeColors.OnSurface,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (headerExtra != null) {
                                headerExtra()
                            }
                            if (expandable) {
                                HyperIconButton(
                                    icon = if (expandedFull) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                                    contentDescription = null,
                                    onClick = { expandedFull = !expandedFull },
                                    active = expandedFull,
                                    size = 32.dp,
                                    iconSize = 18.dp
                                )
                            }
                            HyperIconButton(
                                icon = Icons.Default.Close,
                                contentDescription = null,
                                onClick = onDismissRequest,
                                size = 32.dp,
                                iconSize = 18.dp
                            )
                        }

                        Spacer(Modifier.height(10.dp))

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            content = content
                        )
                    }
                }
            }

            // Morphing shell expanding directly out of the tapped button's exact rectangle
            if (isMorphing && anchorRect != null && rb != null && tb != null) {
                val curLeft = lerpFloat(anchorRect.left - rb.left, tb.left - rb.left, p)
                val curTop = lerpFloat(anchorRect.top - rb.top, tb.top - rb.top, p)
                val curW = lerpFloat(anchorRect.width, tb.width, p).coerceAtLeast(1f)
                val curH = lerpFloat(anchorRect.height, tb.height, p).coerceAtLeast(1f)
                val sheetShape = RoundedCornerShape(
                    topStart = lerpFloat(14f, 24f, p).dp,
                    topEnd = lerpFloat(14f, 24f, p).dp,
                    bottomStart = lerpFloat(14f, 0f, p).dp,
                    bottomEnd = lerpFloat(14f, 0f, p).dp
                )
                val shellAlpha = (p / 0.12f).coerceIn(0f, 1f)

                Surface(
                    color = IdeColors.Surface,
                    shape = sheetShape,
                    border = BorderStroke(1.dp, IdeColors.Border.copy(alpha = 0.75f * shellAlpha)),
                    shadowElevation = (20f * p).dp,
                    modifier = Modifier
                        .offset { IntOffset(curLeft.roundToInt(), curTop.roundToInt()) }
                        .size(
                            width = with(density) { curW.toDp() },
                            height = with(density) { curH.toDp() }
                        )
                        .graphicsLayer {
                            alpha = shellAlpha
                            shape = sheetShape
                            clip = true
                        }
                ) {
                    Box(modifier = Modifier.fillMaxSize())
                }
            }
        }
    }
}
