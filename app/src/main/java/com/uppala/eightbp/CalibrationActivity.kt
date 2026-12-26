package com.uppala.eightbp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File

/**
 * Shows filesDir/calib.png fit-centred on black. Four taps in order TL, TR, BR, BL store the
 * playable rectangle as fractions of the image size; long-press clears stored calibration.
 */
class CalibrationActivity : AppCompatActivity() {
    private var bitmap: Bitmap? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val file = File(filesDir, "calib.png")
        bitmap = if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null
        val bmp = bitmap
        if (bmp == null) {
            Toast.makeText(this, "No calib.png yet — use Save frame first", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        setContentView(CalibView(this, bmp))
    }

    override fun onDestroy() {
        super.onDestroy()
        bitmap?.recycle()
        bitmap = null
    }

    private inner class CalibView(context: Context, private val bmp: Bitmap) : View(context) {
        private val points = ArrayList<Pair<Float, Float>>() // image pixel coordinates
        private val fit = RectF()
        private val scaleHolder = FloatArray(1)

        private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.RED
            style = Paint.Style.FILL
        }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2f * resources.displayMetrics.density
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 16f * resources.displayMetrics.density
            textAlign = Paint.Align.CENTER
        }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.CYAN
            style = Paint.Style.STROKE
            strokeWidth = 2f * resources.displayMetrics.density
        }

        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var longPressFired = false
        private val longPressRunnable = Runnable {
            longPressFired = true
            points.clear()
            CalibStore.clearAll(context)
            Toast.makeText(context, "Stored calibration cleared", Toast.LENGTH_SHORT).show()
            invalidate()
        }

        private fun updateFit() {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val s = minOf(w / bmp.width, h / bmp.height)
            scaleHolder[0] = s
            val dw = bmp.width * s
            val dh = bmp.height * s
            val left = (w - dw) / 2f
            val top = (h - dh) / 2f
            fit.set(left, top, left + dw, top + dh)
        }

        override fun onDraw(canvas: Canvas) {
            canvas.drawColor(Color.BLACK)
            updateFit()
            canvas.drawBitmap(bmp, null, fit, bitmapPaint)
            // Existing points and connecting lines.
            for (i in 1 until points.size) {
                val a = points[i - 1]
                val b = points[i]
                canvas.drawLine(fit.left + a.first * scaleHolder[0], fit.top + a.second * scaleHolder[0],
                    fit.left + b.first * scaleHolder[0], fit.top + b.second * scaleHolder[0], linePaint)
            }
            val r = 9f * resources.displayMetrics.density
            for (i in points.indices) {
                val p = points[i]
                val x = fit.left + p.first * scaleHolder[0]
                val y = fit.top + p.second * scaleHolder[0]
                canvas.drawCircle(x, y, r, dotPaint)
                canvas.drawCircle(x, y, r, ringPaint)
                canvas.drawText((i + 1).toString(), x, y - r - 4f * resources.displayMetrics.density, textPaint)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    longPressFired = false
                    removeCallbacks(longPressRunnable)
                    postDelayed(longPressRunnable, 650L)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (Math.hypot((event.x - downX).toDouble(), (event.y - downY).toDouble()) > touchSlop) {
                        removeCallbacks(longPressRunnable)
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    removeCallbacks(longPressRunnable)
                    if (longPressFired) {
                        longPressFired = false
                        return true
                    }
                    handleTap(event.x, event.y)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(longPressRunnable)
                    return true
                }
            }
            return super.onTouchEvent(event)
        }

        private fun handleTap(vx: Float, vy: Float) {
            updateFit()
            if (!fit.contains(vx, vy)) return
            val s = scaleHolder[0]
            if (s <= 0f) return
            val ix = ((vx - fit.left) / s).coerceIn(0f, bmp.width.toFloat())
            val iy = ((vy - fit.top) / s).coerceIn(0f, bmp.height.toFloat())
            points.add(ix to iy)
            invalidate()
            if (points.size == 4) {
                val corners = DoubleArray(8)
                for (i in 0 until 4) {
                    corners[i * 2] = (points[i].first / bmp.width).toDouble()
                    corners[i * 2 + 1] = (points[i].second / bmp.height).toDouble()
                }
                CalibStore.saveByImageSize(context, bmp.width, bmp.height, corners)
                Toast.makeText(context, "Calibration saved", Toast.LENGTH_SHORT).show()
                (context as? android.app.Activity)?.finish()
            }
        }
    }
}
