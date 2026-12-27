package com.uppala.eightbp.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import com.uppala.eightbp.AppSettings
import com.uppala.eightbp.geometry.Pt
import com.uppala.eightbp.geometry.TableGeometry
import kotlin.math.hypot

/**
 * Transparent touch-through overlay. Every pixel it draws is exactly 0xFFFF00FF (magenta).
 * Anti-aliasing is always off so no blended second colour is ever produced.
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
        strokeWidth = 3f * density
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
        strokeWidth = 1.2f * density
    }
    private val sweepHighlightPaint = Paint().apply {
        color = OVERLAY_COLOR
        isAntiAlias = false
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
    }
    private val invalidateRunnable = object : Runnable {
        override fun run() {
            invalidate()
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

        // STEP 1 content: magenta dot + ticking frame counter, shown while capturing.
        val dotR = 7f * density
        val dotX = width * 0.5f
        val dotY = height * 0.4f
        canvas.drawCircle(dotX, dotY, dotR, fillPaint)
        canvas.drawText(
            "F ${OverlayState.frameCount} ${snap.frameWidth}x${snap.frameHeight}",
            12f * density,
            28f * density,
            textPaint
        )
        if (snap.corners.size != 8) return
        val h = tableToView(snap.corners, width, height)
        val layers = AppSettings.layers(context)

        // Table outline (2 dp) from the calibrated corners.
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

        // Detection rings around every detected ball.
        if (layers.showDetection) {
            for (ball in snap.balls) {
                val c = pt(h, ball.x, ball.y)
                val r = mappedRadius(h, ball.x, ball.y)
                canvas.drawCircle(c.x.toFloat(), c.y.toFloat(), r, if (ball.cue) cuePaint else strokePaint)
            }
        }

        val pred = snap.prediction ?: return

        // Power sweep: ten radial ticks of increasing length from the ghost/contact origin.
        if (layers.showSweep && pred.sweep.isNotEmpty()) {
            val originTable = pred.sweepOrigin
            val o = pt(h, originTable.x, originTable.y)
            val current = pred.sweep.minByOrNull { kotlin.math.abs(it.power - pred.power) }
            for (line in pred.sweep) {
                val len = 120.0 + 600.0 * line.power
                val endTable = Pt(
                    originTable.x + line.dirX * len,
                    originTable.y + line.dirY * len
                )
                val e = pt(h, endTable.x, endTable.y)
                val paint = if (line === current) sweepHighlightPaint else sweepPaint
                canvas.drawLine(o.x.toFloat(), o.y.toFloat(), e.x.toFloat(), e.y.toFloat(), paint)
            }
        }

        // Object ball paths: dashed, from contact onwards.
        if (layers.showObjectPaths) {
            for (obj in pred.objectPaths) {
                if (obj.points.size < 2) continue
                canvas.drawPath(polyline(h, obj.points), dashedPaint)
            }
        }

        // Cue ball path: solid polyline through event points.
        if (layers.showCuePath && pred.cuePath.size >= 2) {
            canvas.drawPath(polyline(h, pred.cuePath), strokePaint)
        }

        // Cushion bounce markers: small filled circles at every cushion contact.
        if (layers.showBounce) {
            for (bounce in pred.bouncePoints) {
                val b = pt(h, bounce.x, bounce.y)
                canvas.drawCircle(b.x.toFloat(), b.y.toFloat(), 3.2f * density, fillPaint)
            }
        }

        // Chain contact order numbers at every ball-ball contact.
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

        // Ghost ball at first contact + tick at its centre.
        val ghost = if (layers.showGhost) pred.ghost else null
        if (ghost != null) {
            val g = pt(h, ghost.x, ghost.y)
            val gr = mappedRadius(h, ghost.x, ghost.y)
            canvas.drawCircle(g.x.toFloat(), g.y.toFloat(), gr, strokePaint)
            val tick = 6f * density
            canvas.drawLine(g.x.toFloat() - tick, g.y.toFloat(), g.x.toFloat() + tick, g.y.toFloat(), thinPaint)
            canvas.drawLine(g.x.toFloat(), g.y.toFloat() - tick, g.x.toFloat(), g.y.toFloat() + tick, thinPaint)
        }

        // Rest markers: filled dot + 1-char label when there is room.
        if (layers.showRest) for (fb in pred.finalBalls) {
            if (!fb.alive) continue
            val v = pt(h, fb.x, fb.y)
            val vx = v.x.toFloat()
            val vy = v.y.toFloat()
            if (vx < -20f || vy < -20f || vx > width + 20f || vy > height + 20f) continue
            canvas.drawCircle(vx, vy, 4f * density, fillPaint)
            val label = if (fb.isCue) "C" else Integer.toHexString(fb.id).take(1).uppercase()
            val lx = vx + 5f * density
            val ly = vy - 5f * density
            if (lx > 0f && ly > textPaint.textSize && lx < width - textPaint.textSize && ly < height) {
                canvas.drawText(label, lx, ly, textPaint)
            }
        }
    }

    companion object {
        const val OVERLAY_COLOR: Int = 0xFFFF00FF.toInt() // Color.MAGENTA
    }
}
