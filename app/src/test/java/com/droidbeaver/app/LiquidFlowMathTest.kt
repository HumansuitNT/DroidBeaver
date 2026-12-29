package com.droidbeaver.app

import com.droidbeaver.app.ui.components.LiquidBox
import com.droidbeaver.app.ui.components.LiquidFlowMath
import com.droidbeaver.app.ui.components.LiquidSpring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LiquidFlowMathTest {

    @Test
    fun springConvergesToTargetAndRests() {
        val spring = LiquidSpring(x = 0f, v = 0f, to = 1f)
        repeat(400) {
            spring.step(dt = 0.002f, speed = 22f, bounce = 0.8f)
        }
        assertEquals(1f, spring.x, 0.01f)
        assertTrue(spring.still(near = 0.01f))
    }

    @Test
    fun edgeSdfSignMatchesInsideBoundaryOutside() {
        val box = LiquidBox(x = 100f, y = 100f, w = 80f, h = 40f, r = 12f)
        assertTrue(LiquidFlowMath.edge(100f, 100f, box) < 0f)
        assertEquals(0f, LiquidFlowMath.edge(140f, 100f, box), 0.01f)
        assertTrue(LiquidFlowMath.edge(160f, 100f, box) > 0f)
    }

    @Test
    fun smoothMinBlendsCloseShapesAndMatchesMinWhenFar() {
        val a = LiquidBox(x = 100f, y = 100f, w = 40f, h = 40f, r = 20f)
        val bClose = LiquidBox(x = 138f, y = 100f, w = 40f, h = 40f, r = 20f)
        val neck = 20f
        val dA = LiquidFlowMath.edge(119f, 100f, a)
        val dB = LiquidFlowMath.edge(119f, 100f, bClose)
        val blended = LiquidFlowMath.both(119f, 100f, a, bClose, neck)
        assertTrue("Expected smooth-min < min in neck zone", blended < minOf(dA, dB))

        val bFar = LiquidBox(x = 400f, y = 100f, w = 40f, h = 40f, r = 20f)
        val dAFar = LiquidFlowMath.edge(100f, 100f, a)
        val dBFar = LiquidFlowMath.edge(100f, 100f, bFar)
        val sep = LiquidFlowMath.both(100f, 100f, a, bFar, neck)
        assertEquals(minOf(dAFar, dBFar), sep, 0.001f)
    }

    @Test
    fun betweenInterpolatesFromAnchorToPanelAndFadesNeck() {
        val anchor = LiquidBox(x = 40f, y = 40f, w = 36f, h = 36f, r = 18f)
        val panel = LiquidBox(x = 130f, y = 110f, w = 220f, h = 160f, r = 22f)

        val start = LiquidFlowMath.between(0f, 0f, 0f, anchor, panel, neckFactor = 1f)
        assertEquals(anchor.x, start.drop.x, 0.01f)
        assertEquals(anchor.y, start.drop.y, 0.01f)
        assertEquals(anchor.x, start.rest.x, 0.01f)

        val end = LiquidFlowMath.between(1f, 0f, 0f, anchor, panel, neckFactor = 1f)
        assertEquals(panel.x, end.drop.x, 0.01f)
        assertEquals(panel.y, end.drop.y, 0.01f)
        assertEquals(panel.w, end.drop.w, 0.01f)
        assertEquals(panel.h, end.drop.h, 0.01f)
        assertTrue(end.neck <= 0.01f)
    }

    @Test
    fun rubberBandIsZeroInsideAntisymmetricAndBounded() {
        assertEquals(0f, LiquidFlowMath.rubberBand(50f, 50f, 30f, 26f, 75f), 0.0001f)
        assertEquals(0f, LiquidFlowMath.rubberBand(79f, 50f, 30f, 26f, 75f), 0.0001f)
        val pos = LiquidFlowMath.rubberBand(200f, 50f, 30f, 26f, 75f)
        val neg = LiquidFlowMath.rubberBand(-100f, 50f, 30f, 26f, 75f)
        assertEquals(pos, -neg, 0.001f)
        assertTrue(abs(pos) < 26f && pos > 0f)
    }

    @Test
    fun metaballContourProducesFiniteCoordinates() {
        val drop = LiquidBox(x = 180f, y = 200f, w = 160f, h = 120f, r = 20f)
        val rest = LiquidBox(x = 100f, y = 140f, w = 30f, h = 30f, r = 15f)
        val contour = LiquidFlowMath.sampleMetaballContour(drop, rest, neck = 16f, steps = 96)
        assertEquals(96 * 2, contour.size)
        assertTrue(contour.all { it.isFinite() })
    }

    @Test
    fun computePanelRectClampsInsideViewportForAllCorners() {
        val vpW = 400f
        val vpH = 800f
        val pad = 10f
        val corners = listOf(
            LiquidBox(20f, 20f, 32f, 32f, 16f),
            LiquidBox(380f, 20f, 32f, 32f, 16f),
            LiquidBox(20f, 780f, 32f, 32f, 16f),
            LiquidBox(380f, 780f, 32f, 32f, 16f)
        )
        for (corner in corners) {
            val rect = LiquidFlowMath.computePanelRect(
                anchor = corner,
                panelW = 240f,
                panelH = 180f,
                viewportW = vpW,
                viewportH = vpH,
                padLeft = pad,
                padTop = pad,
                padRight = pad,
                padBottom = pad
            )
            assertTrue(rect.x - rect.w / 2f >= pad - 0.1f)
            assertTrue(rect.x + rect.w / 2f <= vpW - pad + 0.1f)
            assertTrue(rect.y - rect.h / 2f >= pad - 0.1f)
            assertTrue(rect.y + rect.h / 2f <= vpH - pad + 0.1f)
        }
    }
}
