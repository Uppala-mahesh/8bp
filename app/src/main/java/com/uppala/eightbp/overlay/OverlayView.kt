package com.uppala.eightbp.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View

/**
 * Transparent touch-through overlay. Every pixel it draws is exactly 0xFFFF00FF (magenta).
 * The detector masks that colour out of the captured frame before looking for balls.
 */
class OverlayView(context: Context) : View(context) {
    private val paint = Paint().apply {
        color = OVERLAY_COLOR
        isAntiAlias = false
        style = Paint.Style.FILL
    }
    private val textPaint = Paint().apply {
        color = OVERLAY_COLOR
        isAntiAlias = false
        textSize = 14f * resources.displayMetrics.density
        style = Paint.Style.FILL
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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Transparent background: do not call drawColor with anything except transparent.
        val cx = width / 2f
        val cy = height / 2f
        val r = 8f * resources.displayMetrics.density
        canvas.drawCircle(cx, cy, r, paint)
        canvas.drawText("frames: ${OverlayState.frameCount}", 24f * resources.displayMetrics.density, 40f * resources.displayMetrics.density, textPaint)
    }

    companion object {
        const val OVERLAY_COLOR: Int = 0xFFFF00FF.toInt() // Color.MAGENTA
    }
}
