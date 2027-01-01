package com.droidbeaver.app.ui.components

import android.graphics.BlurMaskFilter
import android.graphics.Paint
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import android.provider.Settings
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.annotation.RequiresApi
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.droidbeaver.app.model.LiquidGlassStyle
import com.droidbeaver.app.model.LiquidMotionPreset
import com.droidbeaver.app.ui.theme.IdeColors
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.tanh

// ============================================================================
// Pure-Kotlin Physics & Metaball SDF Math (ported 1:1 from menu.html)
// ============================================================================

class LiquidSpring(
    var x: Float = 0f,
    var v: Float = 0f,
    var to: Float = 0f
) {
    fun step(dt: Float, speed: Float, bounce: Float) {
        v += (speed * speed * (to - x) - 2f * bounce * speed * v) * dt
        x += v * dt
    }

    fun still(near: Float = 0.002f): Boolean =
        abs(to - x) < near && abs(v) < near * 20f

    fun stop() {
        x = to
        v = 0f
    }
}

@Immutable
data class LiquidBox(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val r: Float
)

@Immutable
data class LiquidShapeState(
    val drop: LiquidBox,
    val rest: LiquidBox,
    val neck: Float
)

object LiquidFlowMath {
    fun clamp(x: Float, a: Float = 0f, b: Float = 1f): Float =
        max(a, min(b, x))

    fun mix(a: Float, b: Float, t: Float): Float =
        a + (b - a) * t

    /** Signed distance from (x, y) to rounded rectangle g. Negative inside. */
    fun edge(x: Float, y: Float, g: LiquidBox): Float {
        val a = abs(x - g.x) - g.w / 2f + g.r
        val b = abs(y - g.y) - g.h / 2f + g.r
        return hypot(max(a, 0f), max(b, 0f)) + min(max(a, b), 0f) - g.r
    }

    /** Polynomial smooth-min (Inigo Quilez) uniting drop and rest with a liquid neck. */
    fun both(x: Float, y: Float, drop: LiquidBox, rest: LiquidBox, neck: Float): Float {
        val a = edge(x, y, drop)
        val b = edge(x, y, rest)
        if (neck <= 0.0001f) return min(a, b)
        val near = max(0f, neck - abs(a - b))
        return min(a, b) - near * near / (4f * neck)
    }

    /**
     * Exact menu.html metaball interpolation between button `a` and panel `b`.
     * t = 0 -> button, t = 1 -> panel.
     */
    fun between(
        tRaw: Float,
        sag: Float,
        lift: Float,
        a: LiquidBox,
        b: LiquidBox,
        neckFactor: Float
    ): LiquidShapeState {
        val t = max(tRaw, 0f)
        val q = min(t, 1f)
        val rMin = min(a.w, a.h) / 2f
        val down = if (b.y < a.y) -1f else 1f
        val less = 1f - 0.34f * q
        val w = mix(0.85f * rMin, b.w, t)
        val h = mix(0.85f * rMin, b.h, t)
        val y = mix(a.y, b.y, t)
        val top = mix(a.y, b.y, 0.37f * q)
        val early = clamp(t / 0.05f / max(1f, neckFactor))
        val hang = min(sag * abs(b.y - a.y), max(0f, h / 2f - (y - top) * down))
        val neckVal = max(0.001f, neckFactor * rMin * 1.2f * early * (1f - clamp((t - 0.55f) / 0.45f)))
        return LiquidShapeState(
            drop = LiquidBox(
                x = mix(a.x, b.x, t),
                y = y + hang * down,
                w = max(1f, w),
                h = max(1f, h),
                r = min(b.r + hang, min(max(1f, w) / 2f, max(1f, h) / 2f))
            ),
            rest = LiquidBox(
                x = mix(a.x, b.x, 0.37f * q),
                y = top + lift * rMin * down,
                w = max(1f, a.w * less),
                h = max(1f, a.h * less),
                r = max(0.5f, a.r * less)
            ),
            neck = neckVal
        )
    }

    /** Antisymmetric rubber-band pull outside [-half, half], bounded by maxPull. */
    fun rubberBand(p: Float, center: Float, half: Float, maxPull: Float, scale: Float): Float {
        if (scale <= 0.0001f) return 0f
        val delta = p - center
        val over = max(0f, abs(delta) - half)
        if (over <= 0f) return 0f
        return maxPull * tanh(sign(delta) * over / scale)
    }

    /** Ray-marches a closed contour around (drop.x, drop.y) for Canvas rendering. */
    fun sampleMetaballContour(
        drop: LiquidBox,
        rest: LiquidBox,
        neck: Float,
        steps: Int = 160
    ): FloatArray {
        val count = steps.coerceAtLeast(16)
        val out = FloatArray(count * 2)
        val far = drop.w + drop.h + rest.w + rest.h + hypot(drop.x - rest.x, drop.y - rest.y) + neck
        val stepAngle = (2.0 * PI) / count.toDouble()
        for (i in 0 until count) {
            val angle = i * stepAngle
            val c = cos(angle).toFloat()
            val s = sin(angle).toFloat()
            var r = far
            for (j in 0 until 32) {
                val d = both(drop.x + c * r, drop.y + s * r, drop, rest, neck)
                r -= d
                if (d < 0.05f) break
            }
            if (r < 0f || !r.isFinite()) r = 0f
            out[i * 2] = drop.x + c * r
            out[i * 2 + 1] = drop.y + s * r
        }
        return out
    }

    /**
     * Anchors the expanded panel corner to the trigger corner and clamps inside safe viewport bounds.
     */
    fun computePanelRect(
        anchor: LiquidBox,
        panelW: Float,
        panelH: Float,
        viewportW: Float,
        viewportH: Float,
        padLeft: Float,
        padTop: Float,
        padRight: Float,
        padBottom: Float,
        preferAlignEnd: Boolean? = null,
        preferAbove: Boolean? = null
    ): LiquidBox {
        val availW = max(1f, viewportW - padLeft - padRight)
        val availH = max(1f, viewportH - padTop - padBottom)
        val clampedW = min(panelW, availW)
        val clampedH = min(panelH, availH)

        val anchorLeft = anchor.x - anchor.w / 2f
        val anchorRight = anchor.x + anchor.w / 2f
        val anchorTop = anchor.y - anchor.h / 2f
        val anchorBottom = anchor.y + anchor.h / 2f

        val alignEnd = preferAlignEnd ?: (anchor.x > viewportW * 0.5f)
        val openAbove = preferAbove ?: (anchor.y > viewportH * 0.58f)

        var left = if (alignEnd) anchorRight - clampedW else anchorLeft
        var top = if (openAbove) anchorBottom - clampedH else anchorTop

        val maxLeft = viewportW - padRight - clampedW
        val maxTop = viewportH - padBottom - clampedH
        left = if (maxLeft >= padLeft) clamp(left, padLeft, maxLeft) else padLeft
        top = if (maxTop >= padTop) clamp(top, padTop, maxTop) else padTop

        val cornerR = min(22f * (clampedW / max(1f, panelW)).coerceAtLeast(0.5f), min(clampedW / 2f, clampedH / 2f))
        return LiquidBox(
            x = left + clampedW / 2f,
            y = top + clampedH / 2f,
            w = clampedW,
            h = clampedH,
            r = cornerR
        )
    }
}

// ============================================================================
// AGSL Refractive Glass Shader (Android 13+ / API 33)
// ============================================================================

private const val LIQUID_GLASS_AGSL = """
uniform shader content;
uniform float4 drop;
uniform float4 rest;
uniform float4 form;
uniform float4 look;
uniform float2 resolution;

float sdRoundBox(float2 p, float4 g, float r) {
    float2 q = abs(p - g.xy) - g.zw + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

float sdBoth(float2 p) {
    float a = sdRoundBox(p, drop, form.x);
    float b = sdRoundBox(p, rest, form.y);
    float neck = max(form.z, 0.001);
    float near = max(0.0, neck - abs(a - b));
    return min(a, b) - near * near / (4.0 * neck);
}

half4 sampleBg(float2 p) {
    float2 clamped = clamp(p, float2(0.0), max(resolution - float2(1.0), float2(1.0)));
    return content.eval(clamped);
}

half4 main(float2 p) {
    float k = max(form.w, 0.5);
    float d = sdBoth(p);
    float cover = clamp(0.5 - d, 0.0, 1.0);
    half4 baseCol = sampleBg(p);

    float animStrength = clamp(look.w, 0.0, 1.0);
    float shade = 0.24 * exp(-max(sdBoth(p - float2(0.0, 5.0 * k)), 0.0) / (9.0 * k));
    float hair = 0.14 * (1.0 - smoothstep(0.0, 1.4 * k, d));
    float shadowAmt = clamp(max(shade, hair), 0.0, 0.45) * animStrength;
    float3 outsideRgb = baseCol.rgb * (1.0 - shadowAmt);

    if (cover <= 0.001) {
        return half4(outsideRgb, baseCol.a);
    }

    float2 e = float2(0.75, 0.0);
    float2 n = float2(sdBoth(p + e) - sdBoth(p - e), sdBoth(p + e.yx) - sdBoth(p - e.yx));
    float nLen = max(length(n), 0.001);
    n /= nLen;

    float edgeT = clamp(1.0 + d / (16.0 * k), 0.0, 1.0);
    float2 at = p - n * edgeT * edgeT * look.x * k;
    float2 s = float2(2.4 * max(look.y, 0.0) * k, 0.0);

    float3 acc = float3(0.0);
    float wSum = 0.0;
    for (int i = 0; i < 16; i++) {
        float ri = (float(i) + 0.5) / 16.0;
        float w = exp(-2.2 * ri);
        acc += w * sampleBg(at + s * sqrt(ri)).rgb;
        wSum += w;
        s = float2(-0.7374 * s.x - 0.6755 * s.y, 0.6755 * s.x - 0.7374 * s.y);
    }
    float3 c = acc / max(wSum, 0.001);
    float lum = dot(c, float3(0.2126, 0.7152, 0.0722));
    float3 darkGlass = mix(float3(lum), c, 1.32) * 0.52 + float3(0.065, 0.072, 0.088);
    float3 lightGlass = mix(float3(lum), c, 1.45) * 0.48 + float3(0.50);
    c = mix(lightGlass, darkGlass, look.z);

    float lit = abs(n.y) * (0.72 * smoothstep(-1.6, -0.15, d / k) + 0.28 * smoothstep(-4.5, 0.0, d / k));
    float rimStr = mix(0.75, 0.36, look.z);
    c = mix(c, float3(1.0), clamp(lit * rimStr, 0.0, 1.0));

    float glassMix = animStrength;
    float3 glassRgb = mix(baseCol.rgb, c, glassMix);
    float3 finalRgb = mix(outsideRgb, glassRgb, cover);
    return half4(finalRgb, 1.0);
}
"""

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class LiquidGlassShaderHolder {
    val shader = RuntimeShader(LIQUID_GLASS_AGSL)

    fun buildEffect(
        shape: LiquidShapeState,
        density: Float,
        viewportW: Float,
        viewportH: Float,
        bendPx: Float,
        frostAmt: Float,
        darkTheme: Boolean,
        animStrength: Float
    ): RenderEffect {
        val d = shape.drop
        val r = shape.rest
        shader.setFloatUniform("drop", d.x, d.y, d.w / 2f, d.h / 2f)
        shader.setFloatUniform("rest", r.x, r.y, r.w / 2f, r.h / 2f)
        shader.setFloatUniform("form", d.r, r.r, shape.neck, density)
        shader.setFloatUniform("look", bendPx, frostAmt, if (darkTheme) 1f else 0f, animStrength)
        shader.setFloatUniform("resolution", max(1f, viewportW), max(1f, viewportH))
        return AndroidRenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
    }
}

@RequiresApi(Build.VERSION_CODES.S)
private fun createBlurRenderEffect(radiusPx: Float): RenderEffect =
    AndroidRenderEffect.createBlurEffect(
        radiusPx.coerceAtLeast(0.5f),
        radiusPx.coerceAtLeast(0.5f),
        android.graphics.Shader.TileMode.DECAL
    ).asComposeRenderEffect()

// ============================================================================
// Controller & Active Session
// ============================================================================

@Immutable
data class LiquidGlassColors(
    val fill: Color,
    val sheenTop: Color,
    val rimTop: Color,
    val rimBottom: Color
)

private fun liquidGlassColors(
    style: LiquidGlassStyle,
    darkTheme: Boolean,
    active: Boolean,
    activeColor: Color,
    surfaceColor: Color
): LiquidGlassColors {
    val fill = when {
        style == LiquidGlassStyle.REFRACTIVE && darkTheme ->
            if (active) activeColor.copy(alpha = 0.26f) else Color(0xFF1F232B).copy(alpha = 0.34f)
        style == LiquidGlassStyle.REFRACTIVE ->
            if (active) activeColor.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.54f)
        darkTheme ->
            if (active) activeColor.copy(alpha = 0.24f) else surfaceColor.copy(alpha = 0.78f)
        else ->
            if (active) activeColor.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.80f)
    }
    val sheenTop = Color.White.copy(
        alpha = when {
            style == LiquidGlassStyle.REFRACTIVE && darkTheme -> 0.20f
            style == LiquidGlassStyle.REFRACTIVE -> 0.50f
            darkTheme -> 0.10f
            else -> 0.38f
        }
    )
    val rimTop = when {
        active && style == LiquidGlassStyle.REFRACTIVE -> activeColor.copy(alpha = if (darkTheme) 0.65f else 0.75f)
        style == LiquidGlassStyle.REFRACTIVE && darkTheme -> Color.White.copy(alpha = 0.42f)
        style == LiquidGlassStyle.REFRACTIVE -> Color.White.copy(alpha = 0.92f)
        active -> activeColor.copy(alpha = 0.55f)
        darkTheme -> Color.White.copy(alpha = 0.22f)
        else -> Color.White.copy(alpha = 0.80f)
    }
    val rimBottom = if (darkTheme) {
        Color.White.copy(alpha = if (style == LiquidGlassStyle.REFRACTIVE) 0.12f else 0.08f)
    } else {
        Color.Black.copy(alpha = if (style == LiquidGlassStyle.REFRACTIVE) 0.12f else 0.10f)
    }
    return LiquidGlassColors(fill = fill, sheenTop = sheenTop, rimTop = rimTop, rimBottom = rimBottom)
}

private fun confirmHaptic(): Int =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CLOCK_TICK

@Stable
class LiquidFlowSession(
    val id: String = UUID.randomUUID().toString(),
    val anchor: LiquidBox,
    val estimatedWidthPx: Float,
    val estimatedHeightPx: Float,
    val panelRadiusPx: Float,
    val preferAlignEnd: Boolean?,
    val preferAbove: Boolean?,
    val restingColors: LiquidGlassColors,
    val triggerIconContent: (@Composable BoxScope.() -> Unit)?,
    val panelContent: @Composable (session: LiquidFlowSession) -> Unit,
    val onClosed: () -> Unit = {}
) {
    val t = LiquidSpring(0f, 0f, 1f)
    val sag = LiquidSpring(0f, 0f, 0f)
    val lift = LiquidSpring(0f, 0f, 0f)
    val way = LiquidSpring(0f, 0f, 1f)
    val pullX = LiquidSpring(0f, 0f, 0f)
    val pullY = LiquidSpring(0f, 0f, 0f)

    var isOpen by mutableStateOf(true)
    var frameTick by mutableIntStateOf(0)
    var wakeTick by mutableIntStateOf(0)
    var panelSize by mutableStateOf(IntSize(estimatedWidthPx.toInt().coerceAtLeast(1), estimatedHeightPx.toInt().coerceAtLeast(1)))
    var hoveredItemId by mutableStateOf<String?>(null)
    var panelBox by mutableStateOf(anchor)
    var dragStartInRoot by mutableStateOf(Offset.Unspecified)
    var isDragging by mutableStateOf(false)
    var onDragDelta: ((dx: Float, posInRoot: Offset) -> Unit)? = null
    var onDragEnd: ((wasDragged: Boolean) -> Unit)? = null

    val itemBounds = mutableStateMapOf<String, Rect>()
    val itemActions = mutableMapOf<String, () -> Unit>()

    fun registerItem(id: String, boundsInRoot: Rect, onClick: () -> Unit) {
        itemBounds[id] = boundsInRoot
        itemActions[id] = onClick
    }

    fun unregisterItem(id: String) {
        itemBounds.remove(id)
        itemActions.remove(id)
    }

    fun updatePanelBox(
        viewportW: Float,
        viewportH: Float,
        padLeft: Float,
        padTop: Float,
        padRight: Float,
        padBottom: Float
    ) {
        val w = panelSize.width.toFloat().coerceAtLeast(48f)
        val h = panelSize.height.toFloat().coerceAtLeast(44f)
        val base = LiquidFlowMath.computePanelRect(
            anchor = anchor,
            panelW = w,
            panelH = h,
            viewportW = viewportW,
            viewportH = viewportH,
            padLeft = padLeft,
            padTop = padTop,
            padRight = padRight,
            padBottom = padBottom,
            preferAlignEnd = preferAlignEnd,
            preferAbove = preferAbove
        )
        panelBox = base.copy(r = min(panelRadiusPx, min(base.w / 2f, base.h / 2f)))
    }

    fun shapeState(neckFactor: Float): LiquidShapeState {
        if (t.x == 0f && t.to == 0f) {
            return LiquidShapeState(drop = anchor, rest = anchor, neck = 0.001f)
        }
        val base = LiquidFlowMath.between(t.x, sag.x, lift.x, anchor, panelBox, neckFactor)
        val d = base.drop
        return base.copy(
            drop = d.copy(
                x = d.x + pullX.x,
                y = d.y + pullY.x,
                w = d.w + abs(pullX.x) * 0.45f,
                h = d.h + abs(pullY.x) * 0.45f
            )
        )
    }

    fun step(dt: Float, preset: LiquidMotionPreset) {
        val speed = preset.speed
        val bounce = preset.bounce
        t.step(dt, if (isOpen) speed else speed * 0.62f, if (isOpen) bounce else min(1f, bounce + 0.04f))
        way.step(dt, 42f, 1f)
        sag.to = if (isOpen) {
            max(0f, 1.9f * t.v / speed)
        } else {
            max(0f, -0.9f * t.v / speed) * LiquidFlowMath.clamp(t.x).pow(1.6f)
        }
        sag.step(dt, if (isOpen) 45f else 76f, 1f)
        lift.to = if (isOpen) 0f else 1.6f * t.v / speed
        lift.step(dt, 26f, 0.8f)
        pullX.step(dt, 22f, 0.7f)
        pullY.step(dt, 22f, 0.7f)
    }

    fun isAtRest(): Boolean {
        if (!isOpen && t.x <= 0.004f && abs(t.v) < 0.08f) return true
        return t.still() && sag.still() && lift.still() && way.still() && pullX.still(0.05f) && pullY.still(0.05f)
    }

    fun snapToTarget() {
        t.stop()
        way.stop()
        sag.to = 0f; sag.stop()
        lift.to = 0f; lift.stop()
        pullX.to = 0f; pullX.stop()
        pullY.to = 0f; pullY.stop()
        frameTick++
    }

    fun requestClose(reducedMotion: Boolean = false) {
        if (!isOpen) return
        isOpen = false
        t.to = 0f
        way.to = 0f
        pullX.to = 0f
        pullY.to = 0f
        hoveredItemId = null
        if (reducedMotion) {
            snapToTarget()
        }
        wakeTick++
    }

    fun wake() {
        wakeTick++
    }
}

@Stable
class LiquidFlowController {
    var activeSession by mutableStateOf<LiquidFlowSession?>(null)
    var rootOriginInRoot by mutableStateOf(Offset.Zero)
    var rootSize by mutableStateOf(IntSize.Zero)
    var lastDeafUntilMs by mutableStateOf(0L)
    var reducedMotion by mutableStateOf(false)
    var style by mutableStateOf(LiquidGlassStyle.FROSTED)
    var preset by mutableStateOf(LiquidMotionPreset.SMOOTH)
    var darkTheme by mutableStateOf(true)

    fun open(session: LiquidFlowSession) {
        activeSession?.let { prev ->
            if (prev.id != session.id) {
                prev.onClosed()
            }
        }
        session.isOpen = true
        session.t.to = 1f
        session.way.to = 1f
        if (reducedMotion) {
            session.snapToTarget()
        }
        activeSession = session
        session.wake()
    }

    fun closeActive() {
        activeSession?.requestClose(reducedMotion)
    }

    fun dismissImmediate() {
        val current = activeSession ?: return
        activeSession = null
        current.onClosed()
    }

    fun finishIfClosed(session: LiquidFlowSession) {
        if (!session.isOpen && activeSession?.id == session.id) {
            activeSession = null
            session.onClosed()
        }
    }
}

val LocalLiquidFlowController = staticCompositionLocalOf<LiquidFlowController?> { null }
val LocalLiquidFlowStyle = staticCompositionLocalOf { LiquidGlassStyle.FROSTED }
val LocalLiquidFlowPreset = staticCompositionLocalOf { LiquidMotionPreset.SMOOTH }

// ============================================================================
// Root Overlay Host
// ============================================================================

@Composable
fun LiquidFlowOverlayHost(
    style: LiquidGlassStyle,
    preset: LiquidMotionPreset,
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val controller = remember { LiquidFlowController() }
    val context = LocalContext.current
    val density = LocalDensity.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Detach AGSL RenderEffect cleanly before any external Activity (e.g., file picker) takes focus
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                controller.dismissImmediate()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val animScale = remember(context, controller.activeSession?.id) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
    }
    controller.style = style
    controller.preset = preset
    controller.darkTheme = darkTheme
    controller.reducedMotion = animScale == 0f

    val shaderHolder = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            LiquidGlassShaderHolder()
        } else {
            null
        }
    }

    val active = controller.activeSession
    val padPx = with(density) { 10.dp.toPx() }
    val topPadPx = with(density) { 42.dp.toPx() }
    val bottomPadPx = with(density) { 28.dp.toPx() }

    // Update panel target rect whenever viewport or measured panel size changes
    if (active != null && controller.rootSize.width > 0 && controller.rootSize.height > 0) {
        active.updatePanelBox(
            viewportW = controller.rootSize.width.toFloat(),
            viewportH = controller.rootSize.height.toFloat(),
            padLeft = padPx,
            padTop = topPadPx,
            padRight = padPx,
            padBottom = bottomPadPx
        )
    }

    // Spring animation ticker — runs ONLY while a session is active & moving
    LaunchedEffect(active?.id, active?.wakeTick) {
        val session = active ?: return@LaunchedEffect
        if (controller.reducedMotion) {
            session.snapToTarget()
            if (!session.isOpen) controller.finishIfClosed(session)
            return@LaunchedEffect
        }
        var lastNanos = 0L
        while (true) {
            val done = withFrameNanos { nanos ->
                if (lastNanos == 0L) {
                    lastNanos = nanos
                    return@withFrameNanos false
                }
                val dt = ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.04f)
                lastNanos = nanos
                val subSteps = 10
                val subDt = dt / subSteps
                for (i in 0 until subSteps) {
                    session.step(subDt, controller.preset)
                }
                session.frameTick++
                session.isAtRest()
            }
            if (done) {
                session.snapToTarget()
                if (!session.isOpen) {
                    controller.finishIfClosed(session)
                }
                break
            }
        }
    }

    val surfaceColor = IdeColors.Surface
    val activeAgslHolder = if (style == LiquidGlassStyle.REFRACTIVE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        shaderHolder
    } else {
        null
    }
    val useAgsl = activeAgslHolder != null && active != null

    CompositionLocalProvider(
        LocalLiquidFlowController provides controller,
        LocalLiquidFlowStyle provides style,
        LocalLiquidFlowPreset provides preset
    ) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .onGloballyPositioned { coords ->
                    if (coords.isAttached) {
                        controller.rootSize = coords.size
                        controller.rootOriginInRoot = coords.boundsInRoot().topLeft
                    }
                }
        ) {
            // Layer 1: App content with optional AGSL refractive glass shader
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && activeAgslHolder != null && active != null) {
                            // Subscribe to frameTick so RenderEffect updates smoothly every frame
                            @Suppress("UNUSED_EXPRESSION")
                            active.frameTick
                            val shape = active.shapeState(controller.preset.neck)
                            val tClamped = LiquidFlowMath.clamp(active.t.x)
                            val smoothT = tClamped * tClamped * (3f - 2f * tClamped)
                            renderEffect = activeAgslHolder.buildEffect(
                                shape = shape,
                                density = density.density,
                                viewportW = size.width,
                                viewportH = size.height,
                                bendPx = 22f * smoothT,
                                frostAmt = 1.6f * smoothT,
                                darkTheme = darkTheme,
                                animStrength = smoothT
                            )
                        } else {
                            renderEffect = null
                        }
                    }
            ) {
                content()
            }

            // Layer 2: Active Liquid Flow overlay (only composed when a menu/panel is live)
            if (active != null) {
                BackHandler(enabled = true) {
                    controller.closeActive()
                }

                // Read frameTick so metaball contour + panel transform animate every frame
                @Suppress("UNUSED_EXPRESSION")
                val tick = active.frameTick
                val shape = active.shapeState(controller.preset.neck)
                val tRaw = active.t.x
                val tClamped = LiquidFlowMath.clamp(tRaw)
                val wClamped = LiquidFlowMath.clamp(active.way.x)

                val contour = remember(tick, shape.drop, shape.rest, shape.neck) {
                    LiquidFlowMath.sampleMetaballContour(shape.drop, shape.rest, shape.neck, steps = 140)
                }
                val metaballPath = remember(contour) {
                    Path().apply {
                        if (contour.size >= 4) {
                            moveTo(contour[0], contour[1])
                            for (i in 2 until contour.size step 2) {
                                lineTo(contour[i], contour[i + 1])
                            }
                            close()
                        }
                    }
                }

                val shadowPaint = remember(density.density) {
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = android.graphics.Color.argb(66, 0, 0, 0)
                        maskFilter = BlurMaskFilter(14f * density.density, BlurMaskFilter.Blur.NORMAL)
                    }
                }

                val smoothT = tClamped * tClamped * (3f - 2f * tClamped)
                val expandedGlassFill = when {
                    style == LiquidGlassStyle.REFRACTIVE && darkTheme ->
                        Color(0xFF20232A).copy(alpha = 0.78f)
                    style == LiquidGlassStyle.REFRACTIVE ->
                        Color.White.copy(alpha = 0.74f)
                    darkTheme ->
                        surfaceColor.copy(alpha = 0.94f)
                    else ->
                        Color.White.copy(alpha = 0.90f)
                }
                val expandedSheenTop = Color.White.copy(alpha = if (darkTheme) 0.14f else 0.42f)
                val expandedRimTop = Color.White.copy(
                    alpha = when {
                        style == LiquidGlassStyle.REFRACTIVE && darkTheme -> 0.34f
                        style == LiquidGlassStyle.REFRACTIVE -> 0.92f
                        darkTheme -> 0.20f
                        else -> 0.78f
                    }
                )
                val expandedRimBottom = if (darkTheme) {
                    Color.White.copy(alpha = if (style == LiquidGlassStyle.REFRACTIVE) 0.14f else 0.08f)
                } else {
                    Color.Black.copy(alpha = 0.10f)
                }
                val restCol = active.restingColors
                val glassFillColor = lerp(restCol.fill, expandedGlassFill, tClamped)
                val sheenTopColor = lerp(restCol.sheenTop, expandedSheenTop, tClamped)
                val rimTopColor = lerp(restCol.rimTop, expandedRimTop, tClamped)
                val rimBottomColor = lerp(restCol.rimBottom, expandedRimBottom, tClamped)

                Box(modifier = Modifier.fillMaxSize()) {
                    // Dismiss tap target behind the panel
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(active.id) {
                                awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                                    val p = down.position
                                    val b = active.panelBox
                                    val inside = p.x in (b.x - b.w / 2f)..(b.x + b.w / 2f) &&
                                        p.y in (b.y - b.h / 2f)..(b.y + b.h / 2f)
                                    if (!inside && active.isOpen) {
                                        down.consume()
                                        controller.closeActive()
                                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                    }
                                }
                            }
                    )

                    // Metaball shadow + glass surface canvas
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val minY = min(shape.drop.y - shape.drop.h / 2f, shape.rest.y - shape.rest.h / 2f)
                        val maxY = max(shape.drop.y + shape.drop.h / 2f, shape.rest.y + shape.rest.h / 2f)
                        if (useAgsl) {
                            // Cross-fade exact resting glass tint back in as AGSL fades out (t -> 0)
                            val restFade = 1f - smoothT
                            if (restFade > 0.005f) {
                                drawPath(
                                    path = metaballPath,
                                    color = restCol.fill.copy(alpha = restCol.fill.alpha * restFade)
                                )
                                drawPath(
                                    path = metaballPath,
                                    brush = Brush.verticalGradient(
                                        colors = listOf(
                                            restCol.sheenTop.copy(alpha = restCol.sheenTop.alpha * restFade),
                                            Color.Transparent
                                        ),
                                        startY = minY,
                                        endY = max(minY + 1f, maxY)
                                    )
                                )
                            }
                        } else {
                            shadowPaint.alpha = (66f * tClamped).toInt().coerceIn(0, 66)
                            if (shadowPaint.alpha > 1) {
                                // Outer shadow only outside the glass silhouette (menu.html evenodd cast)
                                clipPath(metaballPath, clipOp = ClipOp.Difference) {
                                    drawIntoCanvas { canvas ->
                                        canvas.nativeCanvas.save()
                                        canvas.nativeCanvas.translate(0f, 5f * density.density)
                                        canvas.nativeCanvas.drawPath(metaballPath.asAndroidPath(), shadowPaint)
                                        canvas.nativeCanvas.restore()
                                    }
                                }
                            }
                            // Glass fill + soft top sheen
                            drawPath(path = metaballPath, color = glassFillColor)
                            drawPath(
                                path = metaballPath,
                                brush = Brush.verticalGradient(
                                    colors = listOf(sheenTopColor, Color.Transparent),
                                    startY = minY,
                                    endY = minY + max(40f, (maxY - minY) * 0.45f)
                                )
                            )
                        }
                        // Crisp rim border smoothly blending between resting and expanded colors
                        drawPath(
                            path = metaballPath,
                            brush = Brush.verticalGradient(
                                colors = listOf(rimTopColor, rimBottomColor),
                                startY = minY,
                                endY = max(minY + 1f, maxY)
                            ),
                            style = Stroke(width = 1.dp.toPx())
                        )
                    }

                    // Morphing trigger icon riding the shrinking `rest` droplet
                    val triggerIcon = active.triggerIconContent
                    if (triggerIcon != null) {
                        val keyScale = LiquidFlowMath.mix(1f - 0.65f * tClamped, 1f, wClamped)
                        val keyAlpha = LiquidFlowMath.mix(
                            (1f - tClamped).pow(0.6f),
                            1f - LiquidFlowMath.clamp(tClamped / 0.22f),
                            wClamped
                        )
                        val keyBlurPx = wClamped * min(6f, 26f * tClamped)
                        val wDp = with(density) { active.anchor.w.toDp() }
                        val hDp = with(density) { active.anchor.h.toDp() }
                        if (keyAlpha > 0.02f) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(wDp, hDp)
                                    .graphicsLayer {
                                        translationX = shape.rest.x - active.anchor.w / 2f
                                        translationY = shape.rest.y - active.anchor.h / 2f
                                        scaleX = keyScale
                                        scaleY = keyScale
                                        alpha = keyAlpha
                                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && keyBlurPx > 0.6f) {
                                            renderEffect = createBlurRenderEffect(keyBlurPx)
                                        }
                                    }
                            ) {
                                triggerIcon()
                            }
                        }
                    }

                    // Panel content riding the growing `drop` metaball
                    val come = LiquidFlowMath.clamp((tClamped - 0.28f) / 0.72f)
                    val leave = LiquidFlowMath.clamp((tClamped - 0.76f) / 0.24f)
                    val panelAlpha = LiquidFlowMath.mix(leave, come, wClamped)
                    val panelBlurPx = 10f * (1f - tClamped)
                    val b = active.panelBox
                    val sx = (shape.drop.w / max(1f, b.w)).coerceIn(0.15f, 1.4f)
                    val sy = (shape.drop.h / max(1f, b.h)).coerceIn(0.15f, 1.4f)

                    val maxPanelW = with(density) { (controller.rootSize.width - 20.dp.toPx()).coerceAtLeast(160f).toDp() }
                    val maxPanelH = with(density) { (controller.rootSize.height * 0.68f).coerceAtLeast(120f).toDp() }

                    Box(
                        modifier = Modifier
                            .widthIn(max = maxPanelW)
                            .heightIn(max = maxPanelH)
                            .onSizeChanged { sz ->
                                if (sz.width > 0 && sz.height > 0 && sz != active.panelSize) {
                                    active.panelSize = sz
                                    active.updatePanelBox(
                                        viewportW = controller.rootSize.width.toFloat(),
                                        viewportH = controller.rootSize.height.toFloat(),
                                        padLeft = padPx,
                                        padTop = topPadPx,
                                        padRight = padPx,
                                        padBottom = bottomPadPx
                                    )
                                }
                            }
                            .graphicsLayer {
                                transformOrigin = TransformOrigin(0.5f, 0.5f)
                                translationX = shape.drop.x - b.w / 2f
                                translationY = shape.drop.y - b.h / 2f
                                scaleX = sx
                                scaleY = sy
                                alpha = panelAlpha
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && panelBlurPx > 0.6f) {
                                    renderEffect = createBlurRenderEffect(panelBlurPx)
                                }
                            }
                            .clip(RoundedCornerShape(with(density) { b.r.toDp() }))
                    ) {
                        active.panelContent(active)
                    }
                }
            }
        }
    }
}

// ============================================================================
// Shared Trigger Gesture Modifier (Tap + Hold-Drag-to-Select + Rubber-Band)
// ============================================================================

@Composable
private fun Modifier.liquidTrigger(
    controller: LiquidFlowController?,
    enabled: Boolean,
    getBounds: () -> Rect?,
    onOpen: (anchor: LiquidBox, originInRoot: Offset) -> LiquidFlowSession
): Modifier {
    val view = LocalView.current
    val density = LocalDensity.current
    val slopPx = with(density) { 8.dp.toPx() }
    val maxPullPx = with(density) { 26.dp.toPx() }
    val pullScalePx = with(density) { 75.dp.toPx() }
    val latestOnOpen by rememberUpdatedState(onOpen)

    return this
        .pointerInput(controller, enabled) {
            if (controller == null || !enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val nowMs = System.currentTimeMillis()
                if (nowMs < controller.lastDeafUntilMs) return@awaitEachGesture

                val bounds = getBounds() ?: return@awaitEachGesture
                val origin = controller.rootOriginInRoot
                val anchor = LiquidBox(
                    x = (bounds.left - origin.x) + bounds.width / 2f,
                    y = (bounds.top - origin.y) + bounds.height / 2f,
                    w = bounds.width,
                    h = bounds.height,
                    r = min(bounds.width, bounds.height) / 2f
                )

                val existing = controller.activeSession
                if (existing != null && existing.isOpen &&
                    abs(existing.anchor.x - anchor.x) < 4f && abs(existing.anchor.y - anchor.y) < 4f
                ) {
                    down.consume()
                    controller.closeActive()
                    return@awaitEachGesture
                }

                down.consume()
                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                val session = latestOnOpen(anchor, origin)
                controller.open(session)
                val startLocal = down.position
                val startInRoot = Offset(bounds.left + startLocal.x, bounds.top + startLocal.y)
                session.dragStartInRoot = startInRoot
                var far = false
                var lastHovered: String? = null

                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || !change.pressed) {
                            break
                        }
                        change.consume()
                        val dx = change.position.x - startLocal.x
                        val dy = change.position.y - startLocal.y
                        if (!far && hypot(dx, dy) >= slopPx) {
                            far = true
                            session.isDragging = true
                        }
                        if (far) {
                            val currentInRoot = Offset(bounds.left + change.position.x, bounds.top + change.position.y)
                            val rootX = currentInRoot.x - origin.x
                            val rootY = currentInRoot.y - origin.y
                            session.onDragDelta?.invoke(dx, currentInRoot)

                            // Hit-test registered panel items
                            val hit = session.itemBounds.entries.firstOrNull { (_, r) ->
                                currentInRoot.x in r.left..r.right && currentInRoot.y in r.top..r.bottom
                            }?.key
                            if (hit != lastHovered) {
                                lastHovered = hit
                                session.hoveredItemId = hit
                                if (hit != null) {
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                            }

                            // Rubber-band stretch when dragging beyond panel bounds
                            val b = session.panelBox
                            session.pullX.to = LiquidFlowMath.rubberBand(rootX, b.x, b.w / 2f, maxPullPx, pullScalePx)
                            session.pullY.to = LiquidFlowMath.rubberBand(rootY, b.y, b.h / 2f, maxPullPx, pullScalePx)
                            session.wake()
                        }
                    }
                } finally {
                    session.pullX.to = 0f
                    session.pullY.to = 0f
                    session.isDragging = false
                    session.hoveredItemId = null
                    session.wake()
                    if (far) {
                        controller.lastDeafUntilMs = System.currentTimeMillis() + 260L
                        val targetAction = lastHovered?.let { session.itemActions[it] }
                        if (targetAction != null) {
                            view.performHapticFeedback(confirmHaptic())
                            controller.closeActive()
                            targetAction()
                        } else {
                            session.onDragEnd?.invoke(true)
                        }
                    } else {
                        session.onDragEnd?.invoke(false)
                    }
                }
            }
        }
}

// ============================================================================
// Transparent Liquid Glass Trigger Surface & Chip
// ============================================================================

@Composable
fun LiquidGlassTriggerBox(
    modifier: Modifier = Modifier,
    shape: Shape = CircleShape,
    active: Boolean = false,
    activeColor: Color = IdeColors.Primary,
    enabled: Boolean = true,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit
) {
    val style = LocalLiquidFlowStyle.current
    val darkTheme = LocalLiquidFlowController.current?.darkTheme ?: true
    val colors = liquidGlassColors(
        style = style,
        darkTheme = darkTheme,
        active = active,
        activeColor = activeColor,
        surfaceColor = IdeColors.Surface
    )

    Box(
        contentAlignment = contentAlignment,
        modifier = modifier
            .graphicsLayer { alpha = if (enabled) 1f else 0.42f }
            .clip(shape)
            .background(colors.fill, shape)
            .background(
                Brush.verticalGradient(colors = listOf(colors.sheenTop, Color.Transparent)),
                shape
            )
            .border(
                width = 1.dp,
                brush = Brush.verticalGradient(colors = listOf(colors.rimTop, colors.rimBottom)),
                shape = shape
            ),
        content = content
    )
}

@Composable
fun LiquidGlassChip(
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    activeColor: Color = IdeColors.Primary,
    leadingIcon: ImageVector? = null,
    fontSizeSp: Float = 11f
) {
    val contentColor = if (active) activeColor else IdeColors.OnSurface
    LiquidGlassTriggerBox(
        modifier = modifier,
        shape = CircleShape,
        active = active,
        activeColor = activeColor
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(14.dp)
                )
            }
            Text(
                text = label,
                color = contentColor,
                fontSize = fontSizeSp.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// ============================================================================
// High-Level Reusable Liquid Flow Components
// ============================================================================

sealed interface LiquidMenuEntry {
    data class Header(val title: String, val accent: Boolean = false) : LiquidMenuEntry
    data object Divider : LiquidMenuEntry
    data class Action(
        val id: String,
        val label: String,
        val icon: ImageVector? = null,
        val checked: Boolean? = null,
        val tint: Color? = null,
        val enabled: Boolean = true,
        val onClick: () -> Unit
    ) : LiquidMenuEntry
}

@Composable
fun LiquidFlowMenuButton(
    entries: List<LiquidMenuEntry>,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    contentDescription: String? = null,
    active: Boolean = false,
    activeColor: Color = IdeColors.Primary,
    inactiveTint: Color = IdeColors.OnSurface,
    size: Dp = 32.dp,
    iconSize: Dp = 18.dp,
    shape: Shape = CircleShape,
    menuWidth: Dp = 224.dp,
    preferAlignEnd: Boolean? = null,
    preferAbove: Boolean? = null,
    triggerInnerContent: (@Composable BoxScope.() -> Unit)? = null,
    trigger: (@Composable (isOpen: Boolean) -> Unit)? = null
) {
    val controller = LocalLiquidFlowController.current
    val style = LocalLiquidFlowStyle.current
    val darkTheme = controller?.darkTheme ?: true
    val restColors = liquidGlassColors(style, darkTheme, active, activeColor, IdeColors.Surface)
    val density = LocalDensity.current
    val view = LocalView.current
    val latestEntries by rememberUpdatedState(entries)
    var bounds by remember { mutableStateOf<Rect?>(null) }
    var mySessionId by remember { mutableStateOf<String?>(null) }
    val isLive = mySessionId != null && controller?.activeSession?.id == mySessionId
    val isOpen = isLive && controller?.activeSession?.isOpen == true

    val contentColor = when {
        !enabled -> IdeColors.OnSurfaceMuted.copy(alpha = 0.42f)
        active || isOpen -> activeColor
        else -> inactiveTint
    }

    val panelRadiusPx = with(density) { 22.dp.toPx() }
    val estW = with(density) { menuWidth.toPx() }
    val estH = with(density) {
        val rowsHeight: Int = entries.sumOf { entry ->
            when (entry) {
                is LiquidMenuEntry.Header -> 28
                is LiquidMenuEntry.Divider -> 10
                is LiquidMenuEntry.Action -> 44
            } as Int
        }
        (rowsHeight + 16).coerceIn(60, 420).dp.toPx()
    }

    val triggerBoxModifier = modifier
        .graphicsLayer { alpha = if (isLive) 0f else 1f }
        .onGloballyPositioned { coords ->
            if (coords.isAttached) bounds = coords.boundsInRoot()
        }
        .liquidTrigger(
            controller = controller,
            enabled = enabled,
            getBounds = { bounds },
            onOpen = { anchor, _ ->
                val iconContent: (@Composable BoxScope.() -> Unit)? = when {
                    triggerInnerContent != null -> triggerInnerContent
                    icon != null -> {
                        {
                            Icon(
                                imageVector = icon,
                                contentDescription = contentDescription,
                                tint = contentColor,
                                modifier = Modifier.size(iconSize)
                            )
                        }
                    }
                    else -> null
                }

                val session = LiquidFlowSession(
                    anchor = anchor,
                    estimatedWidthPx = estW,
                    estimatedHeightPx = estH,
                    panelRadiusPx = panelRadiusPx,
                    preferAlignEnd = preferAlignEnd,
                    preferAbove = preferAbove,
                    restingColors = restColors,
                    triggerIconContent = iconContent,
                    panelContent = { sess ->
                        LiquidMenuPanelContent(
                            entries = latestEntries,
                            session = sess,
                            menuWidth = menuWidth,
                            accentColor = activeColor,
                            onSelect = { action ->
                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                controller?.closeActive()
                                action.onClick()
                            }
                        )
                    },
                    onClosed = { mySessionId = null }
                )
                mySessionId = session.id
                session
            }
        )

    if (trigger != null) {
        Box(modifier = triggerBoxModifier) {
            trigger(isOpen)
        }
    } else {
        LiquidGlassTriggerBox(
            modifier = triggerBoxModifier.size(size),
            shape = shape,
            active = active || isOpen,
            activeColor = activeColor,
            enabled = enabled
        ) {
            if (triggerInnerContent != null) {
                triggerInnerContent()
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = contentColor,
                    modifier = Modifier.size(iconSize)
                )
            }
        }
    }
}

@Composable
private fun LiquidMenuPanelContent(
    entries: List<LiquidMenuEntry>,
    session: LiquidFlowSession,
    menuWidth: Dp,
    accentColor: Color,
    onSelect: (LiquidMenuEntry.Action) -> Unit
) {
    Column(
        modifier = Modifier
            .width(menuWidth)
            .verticalScroll(rememberScrollState())
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        entries.forEach { entry ->
            when (entry) {
                is LiquidMenuEntry.Header -> {
                    Text(
                        text = entry.title,
                        color = if (entry.accent) accentColor else IdeColors.OnSurfaceMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
                is LiquidMenuEntry.Divider -> {
                    HorizontalDivider(
                        color = IdeColors.Border.copy(alpha = 0.55f),
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
                is LiquidMenuEntry.Action -> {
                    val isHovered = session.hoveredItemId == entry.id
                    val textColor = when {
                        !entry.enabled -> IdeColors.OnSurfaceMuted.copy(alpha = 0.45f)
                        entry.tint != null -> entry.tint
                        else -> IdeColors.OnSurface
                    }
                    val rowBg = when {
                        !entry.enabled -> Color.Transparent
                        isHovered -> (entry.tint ?: accentColor).copy(alpha = 0.20f)
                        entry.checked == true -> (entry.tint ?: accentColor).copy(alpha = 0.11f)
                        else -> Color.Transparent
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(rowBg)
                            .onGloballyPositioned { coords ->
                                if (coords.isAttached && entry.enabled) {
                                    session.registerItem(entry.id, coords.boundsInRoot()) {
                                        onSelect(entry)
                                    }
                                }
                            }
                            .clickable(
                                enabled = entry.enabled,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                onSelect(entry)
                            }
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (entry.icon != null) {
                            Icon(
                                imageVector = entry.icon,
                                contentDescription = null,
                                tint = textColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Text(
                            text = entry.label,
                            color = textColor,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (entry.checked == true) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = entry.tint ?: accentColor,
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun LiquidFlowConfirmButton(
    title: String,
    description: String? = null,
    confirmLabel: String,
    cancelLabel: String,
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    destructive: Boolean = true,
    icon: ImageVector? = null,
    contentDescription: String? = null,
    inactiveTint: Color = IdeColors.OnSurfaceMuted,
    activeColor: Color = if (destructive) IdeColors.Error else IdeColors.Primary,
    size: Dp = 32.dp,
    iconSize: Dp = 18.dp,
    shape: Shape = CircleShape,
    active: Boolean = false,
    preferAlignEnd: Boolean? = null,
    preferAbove: Boolean? = null,
    triggerInnerContent: (@Composable BoxScope.() -> Unit)? = null,
    trigger: (@Composable (isOpen: Boolean) -> Unit)? = null
) {
    val controller = LocalLiquidFlowController.current
    val style = LocalLiquidFlowStyle.current
    val darkTheme = controller?.darkTheme ?: true
    val restColors = liquidGlassColors(style, darkTheme, active, activeColor, IdeColors.Surface)
    val density = LocalDensity.current
    val view = LocalView.current
    val latestOnConfirm by rememberUpdatedState(onConfirm)
    var bounds by remember { mutableStateOf<Rect?>(null) }
    var mySessionId by remember { mutableStateOf<String?>(null) }
    val isLive = mySessionId != null && controller?.activeSession?.id == mySessionId
    val isOpen = isLive && controller?.activeSession?.isOpen == true

    val panelW = 240.dp
    val estW = with(density) { panelW.toPx() }
    val estH = with(density) { (if (description.isNullOrBlank()) 142.dp else 178.dp).toPx() }
    val panelRadiusPx = with(density) { 22.dp.toPx() }
    val tint = if (enabled) (if (isOpen) activeColor else inactiveTint) else IdeColors.OnSurfaceMuted.copy(alpha = 0.42f)

    val triggerBoxModifier = modifier
        .graphicsLayer { alpha = if (isLive) 0f else 1f }
        .onGloballyPositioned { coords ->
            if (coords.isAttached) bounds = coords.boundsInRoot()
        }
        .liquidTrigger(
            controller = controller,
            enabled = enabled,
            getBounds = { bounds },
            onOpen = { anchor, _ ->
                val iconContent: (@Composable BoxScope.() -> Unit)? = when {
                    triggerInnerContent != null -> triggerInnerContent
                    icon != null -> {
                        {
                            Icon(
                                imageVector = icon,
                                contentDescription = contentDescription,
                                tint = tint,
                                modifier = Modifier.size(iconSize)
                            )
                        }
                    }
                    else -> null
                }

                val session = LiquidFlowSession(
                    anchor = anchor,
                    estimatedWidthPx = estW,
                    estimatedHeightPx = estH,
                    panelRadiusPx = panelRadiusPx,
                    preferAlignEnd = preferAlignEnd,
                    preferAbove = preferAbove,
                    restingColors = restColors,
                    triggerIconContent = iconContent,
                    panelContent = { sess ->
                        val confirmBtnColor = if (destructive) IdeColors.Error else IdeColors.Primary
                        val hoveredConfirm = sess.hoveredItemId == "confirm"
                        val hoveredCancel = sess.hoveredItemId == "cancel"
                        Column(
                            modifier = Modifier
                                .width(panelW)
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = title,
                                color = IdeColors.OnSurface,
                                fontWeight = FontWeight.Bold,
                                fontSize = 15.sp,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!description.isNullOrBlank()) {
                                Text(
                                    text = description,
                                    color = IdeColors.OnSurfaceMuted,
                                    fontSize = 12.sp,
                                    textAlign = TextAlign.Center,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(42.dp)
                                    .clip(RoundedCornerShape(21.dp))
                                    .background(if (hoveredConfirm) confirmBtnColor.copy(alpha = 0.85f) else confirmBtnColor)
                                    .onGloballyPositioned { coords ->
                                        if (coords.isAttached) {
                                            sess.registerItem("confirm", coords.boundsInRoot()) {
                                                view.performHapticFeedback(confirmHaptic())
                                                controller?.closeActive()
                                                latestOnConfirm()
                                            }
                                        }
                                    }
                                    .clickable {
                                        view.performHapticFeedback(confirmHaptic())
                                        controller?.closeActive()
                                        latestOnConfirm()
                                    }
                            ) {
                                Text(
                                    text = confirmLabel,
                                    color = Color.White,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(40.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(
                                        if (hoveredCancel) IdeColors.OnSurface.copy(alpha = 0.14f)
                                        else Color.Transparent
                                    )
                                    .onGloballyPositioned { coords ->
                                        if (coords.isAttached) {
                                            sess.registerItem("cancel", coords.boundsInRoot()) {
                                                controller?.closeActive()
                                            }
                                        }
                                    }
                                    .clickable { controller?.closeActive() }
                            ) {
                                Text(
                                    text = cancelLabel,
                                    color = IdeColors.OnSurface,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    },
                    onClosed = { mySessionId = null }
                )
                mySessionId = session.id
                session
            }
        )

    if (trigger != null) {
        Box(modifier = triggerBoxModifier) {
            trigger(isOpen)
        }
    } else {
        LiquidGlassTriggerBox(
            modifier = triggerBoxModifier.size(size),
            shape = shape,
            active = isOpen,
            activeColor = activeColor,
            enabled = enabled
        ) {
            if (triggerInnerContent != null) {
                triggerInnerContent()
            } else if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    tint = tint,
                    modifier = Modifier.size(iconSize)
                )
            }
        }
    }
}

@Composable
fun LiquidFlowSearchButton(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    size: Dp = 34.dp,
    iconSize: Dp = 18.dp,
    shape: Shape = CircleShape,
    preferAlignEnd: Boolean = true
) {
    val controller = LocalLiquidFlowController.current
    val style = LocalLiquidFlowStyle.current
    val darkTheme = controller?.darkTheme ?: true
    val active = value.isNotBlank()
    val restColors = liquidGlassColors(style, darkTheme, active, IdeColors.Primary, IdeColors.Surface)
    val density = LocalDensity.current
    val cfg = LocalConfiguration.current
    val panelW = (cfg.screenWidthDp.dp - 32.dp).coerceIn(220.dp, 320.dp)
    val panelH = 46.dp
    val latestValue by rememberUpdatedState(value)
    val latestOnChange by rememberUpdatedState(onValueChange)
    var bounds by remember { mutableStateOf<Rect?>(null) }
    var mySessionId by remember { mutableStateOf<String?>(null) }
    val isLive = mySessionId != null && controller?.activeSession?.id == mySessionId
    val isOpen = isLive && controller?.activeSession?.isOpen == true
    val tint = if (active || isOpen) IdeColors.Primary else IdeColors.OnSurface

    LiquidGlassTriggerBox(
        shape = shape,
        active = active || isOpen,
        activeColor = IdeColors.Primary,
        modifier = modifier
            .size(size)
            .graphicsLayer { alpha = if (isLive) 0f else 1f }
            .onGloballyPositioned { coords ->
                if (coords.isAttached) bounds = coords.boundsInRoot()
            }
            .liquidTrigger(
                controller = controller,
                enabled = true,
                getBounds = { bounds },
                onOpen = { anchor, _ ->
                    val session = LiquidFlowSession(
                        anchor = anchor,
                        estimatedWidthPx = with(density) { panelW.toPx() },
                        estimatedHeightPx = with(density) { panelH.toPx() },
                        panelRadiusPx = with(density) { 23.dp.toPx() },
                        preferAlignEnd = preferAlignEnd,
                        preferAbove = false,
                        restingColors = restColors,
                        triggerIconContent = {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = placeholder,
                                tint = tint,
                                modifier = Modifier.size(iconSize)
                            )
                        },
                        panelContent = { _ ->
                            val focusRequester = remember { FocusRequester() }
                            val keyboard = LocalSoftwareKeyboardController.current
                            var localQuery by remember { mutableStateOf(latestValue) }
                            LaunchedEffect(Unit) {
                                delay(90)
                                runCatching { focusRequester.requestFocus() }
                                keyboard?.show()
                            }
                            Row(
                                modifier = Modifier
                                    .width(panelW)
                                    .height(panelH)
                                    .padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Search,
                                    contentDescription = null,
                                    tint = IdeColors.Primary,
                                    modifier = Modifier.size(18.dp)
                                )
                                Box(
                                    modifier = Modifier.weight(1f),
                                    contentAlignment = Alignment.CenterStart
                                ) {
                                    if (localQuery.isEmpty()) {
                                        Text(
                                            text = placeholder,
                                            color = IdeColors.OnSurfaceMuted,
                                            fontSize = 14.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    BasicTextField(
                                        value = localQuery,
                                        onValueChange = {
                                            localQuery = it
                                            latestOnChange(it)
                                        },
                                        singleLine = true,
                                        textStyle = TextStyle(
                                            color = IdeColors.OnSurface,
                                            fontSize = 14.sp
                                        ),
                                        cursorBrush = SolidColor(IdeColors.Primary),
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                        keyboardActions = KeyboardActions(
                                            onSearch = {
                                                keyboard?.hide()
                                                controller?.closeActive()
                                            }
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .focusRequester(focusRequester)
                                    )
                                }
                                if (localQuery.isNotEmpty()) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = null,
                                        tint = IdeColors.OnSurfaceMuted,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clickable {
                                                localQuery = ""
                                                latestOnChange("")
                                            }
                                    )
                                }
                            }
                        },
                        onClosed = { mySessionId = null }
                    )
                    mySessionId = session.id
                    session
                }
            )
    ) {
        Icon(
            imageVector = Icons.Default.Search,
            contentDescription = placeholder,
            tint = tint,
            modifier = Modifier.size(iconSize)
        )
    }
}

@Composable
fun LiquidFlowSliderButton(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    onReset: (() -> Unit)? = null,
    labelFormatter: (Float) -> String = { String.format(Locale.US, "%.0f%%", it * 100f) },
    icon: ImageVector = Icons.Default.ZoomIn,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    panelWidth: Dp = 228.dp,
    accentColor: Color = IdeColors.Primary
) {
    val controller = LocalLiquidFlowController.current
    val style = LocalLiquidFlowStyle.current
    val darkTheme = controller?.darkTheme ?: true
    val restColors = liquidGlassColors(style, darkTheme, true, accentColor, IdeColors.Surface)
    val density = LocalDensity.current
    val view = LocalView.current
    val panelH = 46.dp
    val estW = with(density) { panelWidth.toPx() }
    val estH = with(density) { panelH.toPx() }
    val latestValue by rememberUpdatedState(value)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestOnReset by rememberUpdatedState(onReset)
    var bounds by remember { mutableStateOf<Rect?>(null) }
    var mySessionId by remember { mutableStateOf<String?>(null) }
    val isLive = mySessionId != null && controller?.activeSession?.id == mySessionId
    val isOpen = isLive && controller?.activeSession?.isOpen == true

    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.001f)
    fun toFraction(v: Float): Float = ((v - valueRange.start) / span).coerceIn(0f, 1f)
    fun fromFraction(f: Float): Float = valueRange.start + f.coerceIn(0f, 1f) * span

    LiquidGlassTriggerBox(
        shape = CircleShape,
        active = true,
        activeColor = accentColor,
        modifier = modifier
            .size(size)
            .graphicsLayer { alpha = if (isLive) 0f else 1f }
            .onGloballyPositioned { coords ->
                if (coords.isAttached) bounds = coords.boundsInRoot()
            }
            .liquidTrigger(
                controller = controller,
                enabled = true,
                getBounds = { bounds },
                onOpen = { anchor, _ ->
                    val startFraction = toFraction(latestValue)
                    val session = LiquidFlowSession(
                        anchor = anchor,
                        estimatedWidthPx = estW,
                        estimatedHeightPx = estH,
                        panelRadiusPx = with(density) { 23.dp.toPx() },
                        preferAlignEnd = true,
                        preferAbove = true,
                        restingColors = restColors,
                        triggerIconContent = {
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = IdeColors.OnSurface,
                                modifier = Modifier.size(20.dp)
                            )
                        },
                        panelContent = { _ ->
                            val frac = toFraction(latestValue)
                            Row(
                                modifier = Modifier
                                    .width(panelWidth)
                                    .height(panelH),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .pointerInput(valueRange) {
                                            awaitEachGesture {
                                                val down = awaitFirstDown(requireUnconsumed = true)
                                                val w = max(1f, this.size.width.toFloat())
                                                latestOnChange(fromFraction(down.position.x / w))
                                                while (true) {
                                                    val ev = awaitPointerEvent()
                                                    val ch = ev.changes.firstOrNull { it.id == down.id }
                                                    if (ch == null || !ch.pressed) break
                                                    ch.consume()
                                                    latestOnChange(fromFraction(ch.position.x / w))
                                                }
                                            }
                                        }
                                ) {
                                    // Filled bar
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth(frac)
                                            .fillMaxHeight()
                                            .background(accentColor.copy(alpha = 0.85f))
                                    )
                                    Row(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Icon(
                                            imageVector = icon,
                                            contentDescription = null,
                                            tint = if (frac > 0.2f) Color.White else IdeColors.OnSurface,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = labelFormatter(latestValue),
                                            color = if (frac > 0.72f) Color.White else IdeColors.OnSurface,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                                if (latestOnReset != null) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(44.dp)
                                            .clickable {
                                                view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                                latestOnReset?.invoke()
                                            }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Refresh,
                                            contentDescription = null,
                                            tint = IdeColors.OnSurface,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        },
                        onClosed = { mySessionId = null }
                    )
                    session.onDragDelta = { dx, _ ->
                        val nextF = (startFraction + dx / estW).coerceIn(0f, 1f)
                        latestOnChange(fromFraction(nextF))
                    }
                    session.onDragEnd = { far ->
                        if (far) {
                            controller?.closeActive()
                        }
                    }
                    mySessionId = session.id
                    session
                }
            )
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (isOpen) accentColor else IdeColors.OnSurface,
            modifier = Modifier.size(20.dp)
        )
    }
}
