package com.uppala.eightbp.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import com.uppala.eightbp.geometry.TableGeometry
import kotlin.math.hypot

/**
 * Transparent touch-through overlay. Every pixel it draws is exactly 0xFFFF00FF (magenta).
 * The detector masks that colour out of the captured frame before looking for balls.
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
    private val cuePaint = Paint().apply {
        color = OVERLAY_COLOR
        isAntiAlias = false
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val det = OverlayState.detection ?: return
        if (System.currentTimeMillis() - det.timestampMs > 500L) return
        if (det.corners.size != 8 || width == 0 || height == 0) return
        val h = tableToView(det.corners, width, height)
        // Debug rings around every detected ball (M2). Later milestones add prediction layers.
        for (ball in det.balls) {
            val c = TableGeometry.apply(h, ball.x, ball.y)
            val ex = TableGeometry.apply(h, ball.x + TableGeometry.BALL_R, ball.y)
            val ey = TableGeometry.apply(h, ball.x, ball.y + TableGeometry.BALL_R)
            val r = 0.5 * (hypot(ex.x - c.x, ex.y - c.y) + hypot(ey.x - c.x, ey.y - c.y))
            canvas.drawCircle(c.x.toFloat(), c.y.toFloat(), r.toFloat(), if (ball.cue) cuePaint else strokePaint)
        }
    }

    companion object {
        const val OVERLAY_COLOR: Int = 0xFFFF00FF.toInt() // Color.MAGENTA
    }
}
