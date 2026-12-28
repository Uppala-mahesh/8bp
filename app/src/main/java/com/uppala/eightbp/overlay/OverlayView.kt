package com.uppala.eightbp.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.util.Log
import android.view.View
import com.uppala.eightbp.AppSettings
import com.uppala.eightbp.geometry.Pt
import com.uppala.eightbp.geometry.TableGeometry
import kotlin.math.hypot

/**
 * Transparent touch-through overlay. Every pixel it draws is magenta #FF00FF with
 * anti-aliasing off; the power sweep uses an alpha ramp of the same colour, the
 * potting power drawn fully opaque.
 */
class OverlayView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private val strokePaint = Paint().apply {
        color = OVERLAY_COLOR
        isAntiAlias = false
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val thinPaint = Paint().apply {
        color = OVERLAY_COLOR
        isAntiAlias = false
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
    }
    private val cuePaint = Paint().apply {
        color = OVERLAY_COLOR
        isAntiAlias = false
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
    }
    private val fillPaint = Paint().apply {
        color = OVERLAY_COLOR
        isAntiAlias = false
        style = Paint.Style.FILL
    }
    private val dashedPaint = Paint().apply {
        color = OVERLAY_COLOR
        isAntiAlias = false
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        pathEffect = DashPathEffect(floatArrayOf(8f * density, 6f * density), 0f)
    }
    private val textPaint = Paint().apply {
        color = OVERLAY_COLOR
        isAntiAlias = false
        textSize = 11f * density
        style = Paint.Style.FILL
    }
    private val sweepPaint = Paint().apply {
        color = OVERLAY_COLOR
        isAntiAlias = false
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
    }
    private var sceneBitmap: Bitmap? = null
    private var sceneKey: Pair<Int, Int>? = null

    private val invalidateRunnable = object : Runnable {
        override fun run() {
            try {
                invalidate()
            } catch (t: Throwable) {
                Log.e("8BP", "overlay invalidate crashed", t)
            }
            postDelayed(this, 50L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(invalidateRunnable)
        postDelayed(invalidateRunnable, 50L)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(invalidateRunnable)
        super.onDetachedFromWindow()
    }

    /** Single place that maps table-space coordinates to view pixels. */
    private fun tableToView(corners: DoubleArray, viewW: Int, viewH: Int): DoubleArray {
        val dst = DoubleArray(8)
        for (i in 0 until 4) {
            dst[i * 2] = corners[i * 2] * viewW
            dst[i * 2 + 1] = corners[i * 2 + 1] * viewH
        }
        return TableGeometry.homography(TableGeometry.tableCorners, dst)
    }

    private fun pt(h: DoubleArray, x: Double, y: Double): Pt = TableGeometry.apply(h, x, y)

    private fun mappedRadius(h: DoubleArray, x: Double, y: Double): Float {
        val c = pt(h, x, y)
        val ex = pt(h, x + TableGeometry.BALL_R, y)
        val ey = pt(h, x, y + TableGeometry.BALL_R)
        return (0.5 * (hypot(ex.x - c.x, ex.y - c.y) + hypot(ey.x - c.x, ey.y - c.y))).toFloat()
    }

    private fun polyline(h: DoubleArray, points: List<Pt>): Path {
        val path = Path()
        var first = true
        for (p in points) {
            val v = pt(h, p.x, p.y)
            if (first) {
                path.moveTo(v.x.toFloat(), v.y.toFloat())
                first = false
            } else {
                path.lineTo(v.x.toFloat(), v.y.toFloat())
            }
        }
        return path
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val snap = OverlayState.snapshot ?: return
        val now = System.currentTimeMillis()
        if (now - snap.timestampMs > 500L) return
        if (width == 0 || height == 0) return

        // Demo-table fallback: draw the synthetic scene behind the overlay elements.
        val scene = snap.scene
        if (scene != null) {
            val key = snap.frameWidth to snap.frameHeight
            var bmp = sceneBitmap
            if (bmp == null || sceneKey != key) {
                bmp = Bitmap.createBitmap(scene, snap.frameWidth, snap.frameHeight, Bitmap.Config.ARGB_8888)
                sceneBitmap = bmp
                sceneKey = key
            }
            canvas.drawBitmap(bmp, null, android.graphics.Rect(0, 0, width, height), null)
        }

        // Capture-alive indicator: magenta dot + ticking frame counter.
        val dotR = 7f * density
        canvas.drawCircle(width * 0.5f, height * 0.4f, dotR, fillPaint)
        canvas.drawText(
            "F ${OverlayState.frameCount} ${snap.frameWidth}x${snap.frameHeight}",
            12f * density,
            28f * density,
            textPaint
        )
        if (snap.corners.size != 8) return
        val h = tableToView(snap.corners, width, height)
        val layers = AppSettings.layers(context)

        // Table quad outline.
        if (layers.showTable) {
            val outline = Path()
            for (i in 0 until 4) {
                val x = (snap.corners[i * 2] * width).toFloat()
                val y = (snap.corners[i * 2 + 1] * height).toFloat()
                if (i == 0) outline.moveTo(x, y) else outline.lineTo(x, y)
            }
            outline.close()
            canvas.drawPath(outline, strokePaint)
        }

        // Six computed pockets, ringed at ~55 table units.
        if (layers.showTable) {
            for (pocket in TableGeometry.pockets) {
                val v = pt(h, pocket.x, pocket.y)
                val r = mappedRadiusUnits(h, 55.0)
                canvas.drawCircle(v.x.toFloat(), v.y.toFloat(), r, strokePaint)
            }
        }

        // Ball rings: 2 dp, cue ball 4 dp + cross, with the detected label.
        if (layers.showDetection) {
            for (ball in snap.balls) {
                val c = pt(h, ball.x, ball.y)
                val r = mappedRadius(h, ball.x, ball.y)
                val cx = c.x.toFloat()
                val cy = c.y.toFloat()
                canvas.drawCircle(cx, cy, r, if (ball.cue) cuePaint else strokePaint)
                if (ball.cue) {
                    val tick = r + 4f * density
                    canvas.drawLine(cx - tick, cy, cx + tick, cy, thinPaint)
                    canvas.drawLine(cx, cy - tick, cx, cy + tick, thinPaint)
                }
                if (ball.label.isNotEmpty()) {
                    canvas.drawText(
                        ball.label,
                        cx + r + 2f * density,
                        cy - r - 2f * density,
                        textPaint
                    )
                }
            }
        }

        val pred = snap.prediction ?: return

        // Power sweep: same shot at 10 powers, alpha ramp, potting power highlighted.
        if (layers.showSweep && pred.sweep.isNotEmpty()) {
            val originTable = pred.sweepOrigin
            val o = pt(h, originTable.x, originTable.y)
            val potting = pred.sweep.firstOrNull { it.pots }
            val fallback = pred.sweep.minByOrNull { kotlin.math.abs(it.power - pred.power) }
            for ((idx, line) in pred.sweep.withIndex()) {
                sweepPaint.alpha = if (line === potting) 255 else (200 - idx * 16).coerceAtLeast(90)
                val len = 120.0 + 600.0 * line.power
                val endTable = Pt(
                    originTable.x + line.dirX * len,
                    originTable.y + line.dirY * len
                )
                val e = pt(h, endTable.x, endTable.y)
                canvas.drawLine(o.x.toFloat(), o.y.toFloat(), e.x.toFloat(), e.y.toFloat(), sweepPaint)
                if (line === potting || line === fallback) {
                    canvas.drawText(
                        line.power.toString(),
                        e.x.toFloat() + 3f * density,
                        e.y.toFloat(),
                        textPaint
                    )
                }
            }
            sweepPaint.alpha = 255
        }

        // Object ball paths: dashed.
        if (layers.showObjectPaths) {
            for (obj in pred.objectPaths) {
                if (obj.points.size < 2) continue
                canvas.drawPath(polyline(h, obj.points), dashedPaint)
            }
        }

        // Cue ball path: solid.
        if (layers.showCuePath && pred.cuePath.size >= 2) {
            canvas.drawPath(polyline(h, pred.cuePath), strokePaint)
        }

        // Cushion bounce dots.
        if (layers.showBounce) {
            for (bounce in pred.bouncePoints) {
                val b = pt(h, bounce.x, bounce.y)
                canvas.drawCircle(b.x.toFloat(), b.y.toFloat(), 3.2f * density, fillPaint)
            }
        }

        // Chain contact numbers.
        if (layers.showChain) {
            for (contact in pred.chainContacts) {
                val c = pt(h, contact.x, contact.y)
                canvas.drawText(
                    contact.order.toString(),
                    c.x.toFloat() + 4f * density,
                    c.y.toFloat() - 4f * density,
                    textPaint
                )
            }
        }

        // Ghost ball at first contact + cross.
        val ghost = if (layers.showGhost) pred.ghost else null
        if (ghost != null) {
            val g = pt(h, ghost.x, ghost.y)
            val gr = mappedRadius(h, ghost.x, ghost.y)
            canvas.drawCircle(g.x.toFloat(), g.y.toFloat(), gr, strokePaint)
            val tick = 6f * density
            canvas.drawLine(g.x.toFloat() - tick, g.y.toFloat(), g.x.toFloat() + tick, g.y.toFloat(), thinPaint)
            canvas.drawLine(g.x.toFloat(), g.y.toFloat() - tick, g.x.toFloat(), g.y.toFloat() + tick, thinPaint)
        }

        // Rest markers: filled dot + label.
        if (layers.showRest) for (fb in pred.finalBalls) {
            if (!fb.alive) continue
            val v = pt(h, fb.x, fb.y)
            val vx = v.x.toFloat()
            val vy = v.y.toFloat()
            if (vx < -20f || vy < -20f || vx > width + 20f || vy > height + 20f) continue
            canvas.drawCircle(vx, vy, 4f * density, fillPaint)
            val label = if (fb.isCue) "cue" else Integer.toHexString(fb.id).take(1).uppercase()
            val lx = vx + 5f * density
            val ly = vy - 5f * density
            if (lx > 0f && ly > textPaint.textSize && lx < width - textPaint.textSize && ly < height) {
                canvas.drawText(label, lx, ly, textPaint)
            }
        }

        // Tick marks every 0.5 table lengths along the cue path + total distance.
        if (layers.showCuePath && pred.cuePath.size >= 2) {
            var acc = 0.0
            var next = 500.0
            for (i in 1 until pred.cuePath.size) {
                val a = pred.cuePath[i - 1]
                val b = pred.cuePath[i]
                val dx = b.x - a.x
                val dy = b.y - a.y
                val seg = hypot(dx, dy)
                if (seg < 1e-9) continue
                while (acc + seg >= next) {
                    val f = (next - acc) / seg
                    val v = pt(h, a.x + dx * f, a.y + dy * f)
                    // Perpendicular tick across the path.
                    val nx = -dy / seg
                    val ny = dx / seg
                    val tx = 6f * density
                    canvas.drawLine(
                        (v.x - tx * nx).toFloat(),
                        (v.y - tx * ny).toFloat(),
                        (v.x + tx * nx).toFloat(),
                        (v.y + tx * ny).toFloat(),
                        thinPaint
                    )
                    next += 500.0
                }
                acc += seg
            }
            val end = pred.cuePath[pred.cuePath.size - 1]
            val ev = pt(h, end.x, end.y)
            canvas.drawText(
                String.format(java.util.Locale.US, "%.1fL", pred.totalDistanceL),
                ev.x.toFloat() + 4f * density,
                ev.y.toFloat() + 12f * density,
                textPaint
            )
        }

        // Status line.
        val powerText = if (pred.powerExact) {
            String.format(java.util.Locale.US, "power=%.2f", pred.power)
        } else {
            String.format(java.util.Locale.US, "power~%.2f", pred.power)
        }
        canvas.drawText(
            "$powerText  dist=" + String.format(java.util.Locale.US, "%.1fL", pred.totalDistanceL) +
                "  pot=" + pred.potLabel,
            12f * density,
            (height - 12f * density),
            textPaint
        )
    }

    private fun mappedRadiusUnits(h: DoubleArray, units: Double): Float {
        val c = pt(h, 1000.0, 500.0)
        val e = pt(h, 1000.0 + units, 500.0)
        return hypot(e.x - c.x, e.y - c.y).toFloat()
    }

    companion object {
        const val OVERLAY_COLOR: Int = 0xFFFF00FF.toInt() // Color.MAGENTA
    }
}