package com.uppala.eightbp.detection

import com.uppala.eightbp.geometry.Pt
import com.uppala.eightbp.geometry.TableGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

class DetectorTest {

    private val imgW = 960
    private val imgH = 540
    private val cornersPx = doubleArrayOf(
        80.0, 60.0,
        880.0, 65.0,
        875.0, 485.0,
        85.0, 480.0
    )

    private val cueTruth = Pt(500.0, 500.0)
    private val ballTruth = listOf(
        Pt(800.0, 300.0) to intArrayOf(240, 210, 30),
        Pt(900.0, 420.0) to intArrayOf(220, 40, 45),
        Pt(1150.0, 600.0) to intArrayOf(40, 70, 220),
        Pt(1400.0, 300.0) to intArrayOf(240, 130, 30),
        Pt(1500.0, 720.0) to intArrayOf(130, 50, 170),
        Pt(700.0, 760.0) to intArrayOf(170, 230, 80),
        Pt(1200.0, 300.0) to intArrayOf(120, 30, 40),
        Pt(1300.0, 800.0) to intArrayOf(15, 15, 15),
        Pt(1600.0, 500.0) to intArrayOf(150, 90, 50),
        Pt(600.0, 300.0) to intArrayOf(30, 140, 200),
        Pt(1000.0, 750.0) to intArrayOf(30, 40, 120),
        Pt(1500.0, 250.0) to intArrayOf(230, 70, 30),
        Pt(800.0, 650.0) to intArrayOf(200, 190, 40),
        Pt(1100.0, 450.0) to intArrayOf(150, 60, 160),
        Pt(1700.0, 650.0) to intArrayOf(160, 30, 50)
    )

    private fun setPx(buf: IntArray, x: Int, y: Int, r: Int, g: Int, b: Int) {
        if (x !in 0 until imgW || y !in 0 until imgH) return
        buf[y * imgW + x] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun fillDisc(buf: IntArray, cx: Double, cy: Double, radius: Double, r: Int, g: Int, b: Int) {
        val x0 = max(0, (cx - radius - 1).toInt())
        val x1 = min(imgW - 1, (cx + radius + 1).toInt())
        val y0 = max(0, (cy - radius - 1).toInt())
        val y1 = min(imgH - 1, (cy + radius + 1).toInt())
        val rr = radius * radius
        for (y in y0..y1) {
            for (x in x0..x1) {
                val dx = x + 0.5 - cx
                val dy = y + 0.5 - cy
                if (dx * dx + dy * dy <= rr) setPx(buf, x, y, r, g, b)
            }
        }
    }

    private fun drawRing(buf: IntArray, cx: Double, cy: Double, radius: Double, thickness: Double, r: Int, g: Int, b: Int) {
        val outer = radius + thickness
        val inner = radius - thickness
        val x0 = max(0, (cx - outer - 1).toInt())
        val x1 = min(imgW - 1, (cx + outer + 1).toInt())
        val y0 = max(0, (cy - outer - 1).toInt())
        val y1 = min(imgH - 1, (cy + outer + 1).toInt())
        val oo = outer * outer
        val ii = inner * inner
        for (y in y0..y1) {
            for (x in x0..x1) {
                val dx = x + 0.5 - cx
                val dy = y + 0.5 - cy
                val d2 = dx * dx + dy * dy
                if (d2 <= oo && d2 >= ii) setPx(buf, x, y, r, g, b)
            }
        }
    }

    private fun renderSyntheticFrame(): IntArray {
        val buf = IntArray(imgW * imgH)
        java.util.Arrays.fill(buf, (0xFF shl 24) or (60 shl 16) or (40 shl 8) or 25) // cushion/wood

        val hTableToPx = TableGeometry.homography(TableGeometry.tableCorners, cornersPx)
        val hPxToTable = TableGeometry.invert(hTableToPx)

        // Felt inside the playable rectangle (the calibrated quad).
        val felt = intArrayOf(20, 130, 75)
        for (y in 0 until imgH) {
            for (x in 0 until imgW) {
                val p = TableGeometry.apply(hPxToTable, x + 0.5, y + 0.5)
                if (p.x >= 0.0 && p.x <= TableGeometry.TABLE_W && p.y >= 0.0 && p.y <= TableGeometry.TABLE_H) {
                    setPx(buf, x, y, felt[0], felt[1], felt[2])
                }
            }
        }

        // Six pocket circles at table pocket centres.
        for (pocket in TableGeometry.pockets) {
            val center = TableGeometry.apply(hTableToPx, pocket.x, pocket.y)
            val ex = TableGeometry.apply(hTableToPx, pocket.x + TableGeometry.POCKET_R, pocket.y)
            val ey = TableGeometry.apply(hTableToPx, pocket.x, pocket.y + TableGeometry.POCKET_R)
            val rpx = 0.5 * (hypot(ex.x - center.x, ex.y - center.y) + hypot(ey.x - center.x, ey.y - center.y))
            fillDisc(buf, center.x, center.y, rpx, 15, 15, 15)
        }

        // 16 balls.
        fun drawBall(pt: Pt, color: IntArray) {
            val c = TableGeometry.apply(hTableToPx, pt.x, pt.y)
            val ex = TableGeometry.apply(hTableToPx, pt.x + TableGeometry.BALL_R, pt.y)
            val ey = TableGeometry.apply(hTableToPx, pt.x, pt.y + TableGeometry.BALL_R)
            val rpx = 0.5 * (hypot(ex.x - c.x, ex.y - c.y) + hypot(ey.x - c.x, ey.y - c.y))
            fillDisc(buf, c.x, c.y, rpx, color[0], color[1], color[2])
        }
        drawBall(cueTruth, intArrayOf(250, 250, 250))
        for ((pt, color) in ballTruth) drawBall(pt, color)

        // Magenta overlay rings drawn on top of every ball (own overlay inside the capture).
        fun ringAround(pt: Pt) {
            val c = TableGeometry.apply(hTableToPx, pt.x, pt.y)
            val ex = TableGeometry.apply(hTableToPx, pt.x + TableGeometry.BALL_R, pt.y)
            val ey = TableGeometry.apply(hTableToPx, pt.x, pt.y + TableGeometry.BALL_R)
            val rpx = 0.5 * (hypot(ex.x - c.x, ex.y - c.y) + hypot(ey.x - c.x, ey.y - c.y))
            drawRing(buf, c.x, c.y, rpx + 6.0, 1.0, 255, 0, 255)
        }
        ringAround(cueTruth)
        for ((pt, _) in ballTruth) ringAround(pt)
        return buf
    }

    @Test
    fun syntheticTableFindsSixteenBallsAndCue() {
        val frame = renderSyntheticFrame()
        // Fully automatic: no calibration passed in, the detector must find the table itself.
        val detector = Detector()
        val result = detector.detect(frame, imgW, imgH, 0L)

        // The auto-detected quad must match the rendered felt rectangle (TL,TR,BR,BL order).
        val q = result.quad
        assertNotNull("expected an auto-detected quad", q)
        val expectedQuad = doubleArrayOf(
            cornersPx[0] / imgW, cornersPx[1] / imgH,
            cornersPx[2] / imgW, cornersPx[3] / imgH,
            cornersPx[4] / imgW, cornersPx[5] / imgH,
            cornersPx[6] / imgW, cornersPx[7] / imgH
        )
        for (i in 0 until 8) {
            assertEquals("quad corner $i", expectedQuad[i], q!![i], 0.05)
        }
        assertEquals("expected 16 balls, got ${result.balls.size}", 16, result.balls.size)

        // Every truth ball has a detection within 50 table units (2.5% of table length).
        // The tolerance covers extreme-point quad recovery error (~25-40 units on synthetic frames).
        val allTruth = listOf(cueTruth) + ballTruth.map { it.first }
        for (truth in allTruth) {
            val nearest = result.balls.minByOrNull { hypot(it.x - truth.x, it.y - truth.y) }
            assertNotNull(nearest)
            val d = hypot(nearest!!.x - truth.x, nearest.y - truth.y)
            assertTrue("ball at $truth missed by $d units (nearest $nearest)", d <= 50.0)
        }

        // Cue ball is the white ball, not the dark 8-ball or any coloured ball.
        val cue = result.cue
        assertNotNull(cue)
        val cueDist = hypot(cue!!.x - cueTruth.x, cue.y - cueTruth.y)
        assertTrue("cue ball wrong: $cue dist=$cueDist", cueDist <= 50.0)
    }

    /** Wood background + green felt quad, no balls: the base for focused detector tests. */
    private fun renderFeltFrame(felt: IntArray = intArrayOf(20, 130, 75)): IntArray {
        val buf = IntArray(imgW * imgH)
        java.util.Arrays.fill(buf, (0xFF shl 24) or (60 shl 16) or (40 shl 8) or 25) // cushion/wood
        val hPxToTable = TableGeometry.invert(
            TableGeometry.homography(TableGeometry.tableCorners, cornersPx)
        )
        for (y in 0 until imgH) {
            for (x in 0 until imgW) {
                val p = TableGeometry.apply(hPxToTable, x + 0.5, y + 0.5)
                if (p.x >= 0.0 && p.x <= TableGeometry.TABLE_W && p.y >= 0.0 && p.y <= TableGeometry.TABLE_H) {
                    setPx(buf, x, y, felt[0], felt[1], felt[2])
                }
            }
        }
        return buf
    }

    /** Draws a ball of the given table-space radius at a table-space point. */
    private fun drawBallScaled(buf: IntArray, pt: Pt, tableRadius: Double, r: Int, g: Int, b: Int) {
        val h = TableGeometry.homography(TableGeometry.tableCorners, cornersPx)
        val c = TableGeometry.apply(h, pt.x, pt.y)
        val e = TableGeometry.apply(h, pt.x + tableRadius, pt.y)
        val rpx = hypot(e.x - c.x, e.y - c.y)
        fillDisc(buf, c.x, c.y, rpx, r, g, b)
    }

    @Test
    fun sizeFilterKeepsOnlyBallsNearTheExpectedRadius() {
        // Three white balls at 0.3x, 1.0x and 3.0x the expected radius: only the middle
        // one sits inside the [0.5x, 2.0x] size window and must be detected.
        val buf = renderFeltFrame()
        drawBallScaled(buf, Pt(600.0, 500.0), TableGeometry.BALL_R * 0.3, 250, 250, 250)
        drawBallScaled(buf, Pt(1000.0, 500.0), TableGeometry.BALL_R * 1.0, 250, 250, 250)
        drawBallScaled(buf, Pt(1400.0, 500.0), TableGeometry.BALL_R * 3.0, 250, 250, 250)
        val result = Detector().detect(buf, imgW, imgH, 0L)
        assertNotNull(result.quad)
        assertEquals("expected exactly one ball in the size window, got ${result.balls.size}", 1, result.balls.size)
        val ball = result.balls[0]
        assertEquals(1000.0, ball.x, 50.0)
        assertEquals(500.0, ball.y, 50.0)
    }

    @Test
    fun colourClassifierLabelsBallsByMedianHue() {
        // The 16-ball synthetic frame carries one ball per classic colour; each must be
        // labelled by its median hue (solids 1-8, white cue).
        val result = Detector().detect(renderSyntheticFrame(), imgW, imgH, 0L)
        assertEquals(16, result.balls.size)

        fun labelAt(tx: Double, ty: Double): String {
            val nearest = result.balls.minByOrNull { hypot(it.x - tx, it.y - ty) }
            assertNotNull("no ball near ($tx,$ty)", nearest)
            return nearest!!.label
        }
        assertEquals("1", labelAt(800.0, 300.0))   // yellow solid (240,210,30)
        assertEquals("2", labelAt(1150.0, 600.0))  // blue solid (40,70,220)
        assertEquals("3", labelAt(900.0, 420.0))   // red solid (220,40,45)
        assertEquals("4", labelAt(1500.0, 720.0))  // purple solid (130,50,170)
        assertEquals("5", labelAt(1400.0, 300.0))  // orange solid (240,130,30)
        assertEquals("6", labelAt(700.0, 760.0))   // green solid (170,230,80)
        assertEquals("7", labelAt(1200.0, 300.0))  // maroon solid (120,30,40)
        assertEquals("8", labelAt(1300.0, 800.0))  // black (15,15,15)
    }

    @Test
    fun cuePickChoosesTheWhiteBallAmongColouredOnes() {
        // One white ball among coloured ones: the cue pick (lowest mean saturation,
        // brighter wins ties) must land on the white ball.
        val buf = renderFeltFrame()
        drawBallScaled(buf, Pt(500.0, 500.0), TableGeometry.BALL_R, 250, 250, 250) // cue: white
        drawBallScaled(buf, Pt(900.0, 400.0), TableGeometry.BALL_R, 220, 40, 45)   // red
        drawBallScaled(buf, Pt(1200.0, 600.0), TableGeometry.BALL_R, 40, 70, 220)  // blue
        drawBallScaled(buf, Pt(1500.0, 400.0), TableGeometry.BALL_R, 240, 210, 30) // yellow
        val result = Detector().detect(buf, imgW, imgH, 0L)
        assertEquals(4, result.balls.size)
        val cue = result.cue
        assertNotNull("cue pick failed", cue)
        assertEquals(500.0, cue!!.x, 50.0)
        assertEquals(500.0, cue.y, 50.0)
        assertEquals("cue", cue.label)
        assertTrue(cue.isCue)
    }

    @Test
    fun aimGuideLineSetsAimAngleTowardTheLine() {
        // White cue ball + a white straight guide line towards +x: the aim estimator
        // must report an angle near 0 degrees (table space).
        val buf = renderFeltFrame()
        drawBallScaled(buf, Pt(500.0, 500.0), TableGeometry.BALL_R, 245, 245, 245)
        // 3 px thick white line from the cue ball towards (750, 500).
        val h = TableGeometry.homography(TableGeometry.tableCorners, cornersPx)
        val a = TableGeometry.apply(h, 500.0, 500.0)
        val b = TableGeometry.apply(h, 750.0, 500.0)
        val steps = 60
        for (i in 0..steps) {
            val t = i.toDouble() / steps
            val x = a.x + (b.x - a.x) * t
            val y = a.y + (b.y - a.y) * t
            for (dy in -1..1) setPx(buf, x.toInt(), (y + dy).toInt(), 245, 245, 245)
        }
        val result = Detector().detect(buf, imgW, imgH, 0L)
        assertNotNull(result.cue)
        val aim = result.aimAngleDeg
        assertTrue("aim should sit near 0 deg (got $aim)", aim <= 15.0 || aim >= 345.0)
    }

    @Test
    fun demoSceneRunsThroughTheSamePipeline() {
        // The Demo table button's fixed scene must be detectable by the same detector:
        // quad + 16 balls + white cue + a readable power bar.
        val buf = DemoScene.render(imgW, imgH)
        val result = Detector().detect(buf, imgW, imgH, 0L)
        assertNotNull("demo scene must yield a quad", result.quad)
        assertEquals("expected 16 balls in the demo scene, got ${result.balls.size}", 16, result.balls.size)
        val cue = result.cue
        assertNotNull("demo scene must pick the white cue", cue)
        assertEquals("cue", cue!!.label)
        assertTrue(cue.isCue)
        // The demo power bar sits outside the right cushion at ~60% fill.
        assertNotNull("demo power bar should be read", result.power)
        assertTrue("demo power near 0.6, got ${result.power}", result.power!! >= 0.3 && result.power!! <= 0.9)
    }

    @Test
    fun orangeFeltTableIsAlsoDetected() {
        // Real 8 Ball Pool tables are not always green: an orange/gold theme must still
        // yield quad + balls + white cue through the adaptive felt match.
        val buf = renderFeltFrame(intArrayOf(200, 120, 30))
        drawBallScaled(buf, Pt(500.0, 500.0), TableGeometry.BALL_R, 250, 250, 250) // white cue
        drawBallScaled(buf, Pt(900.0, 400.0), TableGeometry.BALL_R, 220, 40, 45)   // red
        drawBallScaled(buf, Pt(1200.0, 600.0), TableGeometry.BALL_R, 40, 70, 220)  // blue
        val result = Detector().detect(buf, imgW, imgH, 0L)
        assertNotNull("orange felt must yield a quad", result.quad)
        assertEquals("expected 3 balls, got ${result.balls.size}", 3, result.balls.size)
        val cue = result.cue
        assertNotNull(cue)
        assertEquals(500.0, cue!!.x, 50.0)
        assertEquals(500.0, cue.y, 50.0)
    }

    @Test
    fun edgePowerSliderIsReadAsDraggedStrength() {
        // 8 Ball Pool's strength slider is a vertical bar at the screen's left edge,
        // outside the table: grey track on top, bright fill below -> power ~0.5.
        val buf = renderFeltFrame()
        val barX0 = (0.045 * imgW).toInt()
        val barX1 = (0.068 * imgW).toInt()
        val y0 = (0.35 * imgH).toInt()
        val yMid = (0.55 * imgH).toInt()
        val y1 = (0.75 * imgH).toInt()
        for (y in y0 until y1) {
            val c = if (y < yMid) 140 else 235 // track vs filled
            for (x in barX0 until barX1) setPx(buf, x, y, c, c, c)
        }
        val result = Detector().detect(buf, imgW, imgH, 0L)
        assertNotNull("edge slider should be read as power", result.power)
        assertTrue("edge power near 0.5, got ${result.power}", result.power!! >= 0.3 && result.power!! <= 0.7)
    }
}
