package com.uppala.eightbp.detection

import com.uppala.eightbp.geometry.Pt
import com.uppala.eightbp.geometry.TableGeometry
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * A fixed demo table scene, rendered in pure Kotlin as an ARGB pixel buffer.
 * The "Demo table" button feeds this buffer through the exact same
 * detector -> predictor -> overlay pipeline as a live screen capture, so the
 * whole assistant can be verified without launching 8 Ball Pool.
 *
 * Scene contents: wood cushion background, a green felt quad kept at 2:1 for
 * any display aspect, six dark pockets, a white cue ball, eight solid balls,
 * seven striped balls (white base + coloured middle band), a white aim guide
 * line from the cue ball towards +x, and an orange power bar just outside the
 * right cushion filled to ~60%.
 */
object DemoScene {

    /** Cue ball position in table space. */
    val cueBall = Pt(400.0, 500.0)

    /** Object balls: table-space position, body colour (RGB), striped flag. */
    val objectBalls = listOf(
        Triple(Pt(900.0, 350.0), intArrayOf(240, 210, 30), false),   // 1 yellow
        Triple(Pt(950.0, 650.0), intArrayOf(40, 70, 220), false),    // 2 blue
        Triple(Pt(1200.0, 400.0), intArrayOf(220, 40, 45), false),   // 3 red
        Triple(Pt(1250.0, 700.0), intArrayOf(130, 50, 170), false),  // 4 purple
        Triple(Pt(1450.0, 300.0), intArrayOf(240, 130, 30), false),  // 5 orange
        Triple(Pt(1500.0, 650.0), intArrayOf(120, 180, 40), false),  // 6 green (hue ~86, clear of felt)
        Triple(Pt(1650.0, 400.0), intArrayOf(120, 30, 40), false),   // 7 maroon
        Triple(Pt(1700.0, 600.0), intArrayOf(15, 15, 15), false),    // 8 black
        Triple(Pt(900.0, 500.0), intArrayOf(240, 210, 30), true),    // 9 yellow stripe
        Triple(Pt(1100.0, 550.0), intArrayOf(40, 70, 220), true),    // 10 blue stripe
        Triple(Pt(1300.0, 500.0), intArrayOf(220, 40, 45), true),    // 11 red stripe
        Triple(Pt(1500.0, 500.0), intArrayOf(130, 50, 170), true),   // 12 purple stripe
        Triple(Pt(1600.0, 550.0), intArrayOf(240, 130, 30), true),   // 13 orange stripe
        Triple(Pt(1750.0, 500.0), intArrayOf(120, 180, 40), true),   // 14 green stripe
        Triple(Pt(1850.0, 550.0), intArrayOf(120, 30, 40), true)     // 15 maroon stripe
    )

    /** Renders the demo scene into an ARGB int array of the given size. */
    fun render(width: Int, height: Int): IntArray {
        require(width >= 160 && height >= 160) { "demo scene needs at least 160x160, got ${width}x${height}" }
        val buf = IntArray(width * height)
        fill(buf, 60, 40, 25) // wood cushion background

        // Keep the table at 2:1 so balls stay circular whatever the display aspect.
        val marginX = 0.05 * width
        val marginY = 0.05 * height
        val quadW = min(width - 2 * marginX, (height - 2 * marginY) * 2.0)
        val quadH = quadW / 2.0
        val x0 = (width - quadW) / 2.0
        val y0 = (height - quadH) / 2.0
        val cornersPx = doubleArrayOf(
            x0, y0,
            x0 + quadW, y0,
            x0 + quadW, y0 + quadH,
            x0, y0 + quadH
        )
        val hTableToPx = TableGeometry.homography(TableGeometry.tableCorners, cornersPx)
        val hPxToTable = TableGeometry.invert(hTableToPx)

        // Felt inside the quad.
        val feltPx = argb(20, 130, 75)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val p = TableGeometry.apply(hPxToTable, x + 0.5, y + 0.5)
                if (p.x >= 0.0 && p.x <= TableGeometry.TABLE_W && p.y >= 0.0 && p.y <= TableGeometry.TABLE_H) {
                    buf[y * width + x] = feltPx
                }
            }
        }

        // Six dark pockets at the fixed table pocket centres.
        val pocketPx = argb(15, 15, 15)
        for (pocket in TableGeometry.pockets) {
            val rpx = tableToPxRadius(hTableToPx, pocket.x, pocket.y, TableGeometry.POCKET_R)
            drawDisc(buf, width, height, pocket, hTableToPx, rpx, pocketPx)
        }

        // Cue ball: plain white disc.
        drawDisc(buf, width, height, cueBall, hTableToPx, ballRadiusPx(hTableToPx), argb(250, 250, 250))

        // Object balls: solids are plain discs; stripes get a white base plus a coloured band.
        val rpx = ballRadiusPx(hTableToPx)
        for ((pt, color, striped) in objectBalls) {
            val base = if (striped) argb(250, 250, 250) else argb(color[0], color[1], color[2])
            drawDisc(buf, width, height, pt, hTableToPx, rpx, base)
            if (striped) {
                drawBand(buf, width, height, pt, hTableToPx, rpx, argb(color[0], color[1], color[2]))
            }
        }

        // White aim guide line from the cue ball towards +x (the detector's aim ray).
        drawAimLine(buf, width, height, cueBall, Pt(700.0, 500.0), hTableToPx, argb(245, 245, 245))

        // Orange power bar straddling the detector's scan band just outside the right
        // cushion (the band sits at detected-right-edge + ~2% of table width, and the
        // detected quad runs a little narrow because the pocket discs clip the corners).
        val rightX = x0 + quadW
        val barX0 = max(0, (rightX - 12).toInt())
        val barX1 = min(width - 1, (rightX + 16).toInt())
        val barY0 = max(0, (y0 + 0.6 * quadH).toInt())
        val barY1 = min(height - 1, (y0 + 0.9 * quadH).toInt())
        val barPx = argb(255, 140, 0)
        for (y in barY0..barY1) {
            for (x in barX0..barX1) {
                buf[y * width + x] = barPx
            }
        }
        return buf
    }

    private fun argb(r: Int, g: Int, b: Int): Int = (0xFF shl 24) or (r shl 16) or (g shl 8) or b

    private fun fill(buf: IntArray, r: Int, g: Int, b: Int) {
        java.util.Arrays.fill(buf, argb(r, g, b))
    }

    /** Ball radius in frame px, via the homography scale at the ball centre. */
    private fun ballRadiusPx(hTableToPx: DoubleArray): Double =
        tableToPxRadius(hTableToPx, 1000.0, 500.0, TableGeometry.BALL_R)

    /** Maps a table-space distance to average frame px using the homography. */
    private fun tableToPxRadius(h: DoubleArray, x: Double, y: Double, tableDist: Double): Double {
        val o = TableGeometry.apply(h, x, y)
        val e = TableGeometry.apply(h, x + tableDist, y)
        return hypot(e.x - o.x, e.y - o.y)
    }

    private fun drawDisc(
        buf: IntArray,
        w: Int,
        h: Int,
        centerTable: Pt,
        hTableToPx: DoubleArray,
        rpx: Double,
        color: Int
    ) {
        val c = TableGeometry.apply(hTableToPx, centerTable.x, centerTable.y)
        val x0 = max(0, (c.x - rpx - 1).toInt())
        val x1 = min(w - 1, (c.x + rpx + 1).toInt())
        val y0 = max(0, (c.y - rpx - 1).toInt())
        val y1 = min(h - 1, (c.y + rpx + 1).toInt())
        val rr = rpx * rpx
        for (y in y0..y1) {
            for (x in x0..x1) {
                val dx = x + 0.5 - c.x
                val dy = y + 0.5 - c.y
                if (dx * dx + dy * dy <= rr) buf[y * w + x] = color
            }
        }
    }

    /** Coloured horizontal band across the middle 110% of a stripe ball's height. */
    private fun drawBand(
        buf: IntArray,
        w: Int,
        h: Int,
        centerTable: Pt,
        hTableToPx: DoubleArray,
        rpx: Double,
        color: Int
    ) {
        val c = TableGeometry.apply(hTableToPx, centerTable.x, centerTable.y)
        val bandH = 0.55 * rpx
        val y0 = max(0, (c.y - bandH).toInt())
        val y1 = min(h - 1, (c.y + bandH).toInt())
        val x0 = max(0, (c.x - rpx).toInt())
        val x1 = min(w - 1, (c.x + rpx).toInt())
        for (y in y0..y1) {
            for (x in x0..x1) {
                val dx = x + 0.5 - c.x
                val dy = y + 0.5 - c.y
                if (dx * dx + dy * dy <= rpx * rpx) buf[y * w + x] = color
            }
        }
    }

    /** 3 px thick white guide line between two table-space points. */
    private fun drawAimLine(
        buf: IntArray,
        w: Int,
        h: Int,
        from: Pt,
        to: Pt,
        hTableToPx: DoubleArray,
        color: Int
    ) {
        val a = TableGeometry.apply(hTableToPx, from.x, from.y)
        val b = TableGeometry.apply(hTableToPx, to.x, to.y)
        val steps = max(2, (hypot(b.x - a.x, b.y - a.y) * 2).toInt())
        for (i in 0..steps) {
            val t = i.toDouble() / steps
            val x = a.x + (b.x - a.x) * t
            val y = a.y + (b.y - a.y) * t
            for (dy in -1..1) {
                val xi = x.toInt()
                val yi = (y + dy).toInt()
                if (xi in 0 until w && yi in 0 until h) buf[yi * w + xi] = color
            }
        }
    }
}