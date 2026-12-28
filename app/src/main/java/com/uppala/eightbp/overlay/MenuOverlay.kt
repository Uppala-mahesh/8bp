package com.uppala.eightbp.overlay

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.uppala.eightbp.AppSettings
import com.uppala.eightbp.capture.CaptureService
import java.util.Locale
import kotlin.math.hypot

/**
 * Small floating "8BP" icon kept over the game. Drag it anywhere; tap it to open a compact
 * menu panel with the line toggles ("lines") and power/spin sliders ("hacks"). The panel
 * writes straight into AppSettings, which the overlay re-reads every frame, so changes are
 * instant with zero interruption of the capture.
 */
class MenuOverlay(private val context: Context) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = context.resources.displayMetrics.density
    private val prefs = context.getSharedPreferences(AppSettings.PREFS, Context.MODE_PRIVATE)

    private var icon: TextView? = null
    private var iconParams: WindowManager.LayoutParams? = null
    private var panel: View? = null
    private var panelOpen = false

    // Drag bookkeeping.
    private var downRawX = 0f
    private var downRawY = 0f
    private var startX = 0
    private var startY = 0
    private var moved = false

    /** Adds the icon window. Safe to call repeatedly. */
    fun show() {
        if (icon != null) return
        try {
            val v = TextView(context).apply {
                text = "8BP"
                setTextColor(Color.WHITE)
                setTextSize(12f)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(OverlayView.OVERLAY_COLOR)
                    setStroke((2 * density).toInt(), Color.WHITE)
                }
            }
            val size = (52 * density).toInt()
            val params = WindowManager.LayoutParams(
                size,
                size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (16 * density).toInt()
                y = (120 * density).toInt()
            }
            v.setOnTouchListener(iconTouch())
            wm.addView(v, params)
            icon = v
            iconParams = params
            Log.i(TAG, "menu icon shown at (${params.x},${params.y})")
        } catch (t: Throwable) {
            Log.e(TAG, "menu icon show failed (overlay permission?)", t)
        }
    }

    /** Removes both windows. Safe to call when nothing is shown. */
    fun hide() {
        closePanel()
        icon?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        icon = null
        iconParams = null
    }

    private fun iconTouch(): View.OnTouchListener = View.OnTouchListener { _, ev ->
        val p = iconParams ?: return@OnTouchListener false
        val v = icon ?: return@OnTouchListener false
        try {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    startX = p.x
                    startY = p.y
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - downRawX
                    val dy = ev.rawY - downRawY
                    if (hypot(dx.toDouble(), dy.toDouble()) > 8.0 * density) moved = true
                    if (moved) {
                        p.x = (startX + dx).toInt()
                        p.y = (startY + dy).toInt()
                        wm.updateViewLayout(v, p)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        Log.i(TAG, "menu icon tapped, panelOpen=$panelOpen")
                        if (panelOpen) closePanel() else openPanel()
                    }
                    true
                }
                else -> false
            }
        } catch (t: Throwable) {
            Log.e(TAG, "menu icon touch crashed", t)
            false
        }
    }

    private fun openPanel() {
        if (panel != null) return
        try {
            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(
                    (12 * density).toInt(),
                    (10 * density).toInt(),
                    (12 * density).toInt(),
                    (10 * density).toInt()
                )
                background = GradientDrawable().apply {
                    cornerRadius = 14 * density
                    setColor(0xE6121218.toInt())
                    setStroke((1 * density).toInt(), OverlayView.OVERLAY_COLOR)
                }
            }
            root.addView(header("8BP aim menu"))

            // "Lines": overlay layer toggles.
            val toggles = listOf(
                AppSettings.SHOW_TABLE to "Table outline",
                AppSettings.SHOW_DETECTION to "Ball rings + labels",
                AppSettings.SHOW_GHOST to "Ghost ball",
                AppSettings.SHOW_CUE_PATH to "Cue path + ticks",
                AppSettings.SHOW_OBJECT_PATHS to "Object ball paths",
                AppSettings.SHOW_BOUNCE to "Bounce dots",
                AppSettings.SHOW_REST to "Rest markers",
                AppSettings.SHOW_CHAIN to "Chain numbers",
                AppSettings.SHOW_SWEEP to "Power sweep fan"
            )
            for ((key, label) in toggles) {
                root.addView(switchRow(label, prefs.getBoolean(key, true)) { on ->
                    prefs.edit().putBoolean(key, on).apply()
                    Log.i(TAG, "layer $key=$on")
                })
            }

            // "Hacks": power and spin sliders.
            root.addView(header("Power"))
            val powerLabel = valueLabel(String.format(Locale.US, "%.2f", AppSettings.power(context)))
            val powerBar = SeekBar(context).apply {
                max = 90
                progress = ((AppSettings.power(context) * 100.0).toInt() - 10).coerceIn(0, 90)
            }
            powerBar.setOnSeekBarChangeListener(simpleSeek { prog ->
                val p = (prog + 10) / 100.0
                prefs.edit().putFloat(AppSettings.KEY_POWER, p.toFloat()).apply()
                powerLabel.text = String.format(Locale.US, "%.2f", p)
            })
            root.addView(powerLabel)
            root.addView(powerBar)

            root.addView(header("Top / back spin (-1 draw … +1 follow)"))
            val topLabel = valueLabel(String.format(Locale.US, "%+.2f", AppSettings.topSpin(context)))
            val topBar = SeekBar(context).apply {
                max = 200
                progress = ((AppSettings.topSpin(context) + 1.0) * 100.0).toInt().coerceIn(0, 200)
            }
            topBar.setOnSeekBarChangeListener(simpleSeek { prog ->
                val s = (prog - 100) / 100.0
                prefs.edit().putFloat(AppSettings.KEY_TOP_SPIN, s.toFloat()).apply()
                topLabel.text = String.format(Locale.US, "%+.2f", s)
            })
            root.addView(topLabel)
            root.addView(topBar)

            root.addView(header("Side spin (-1 … +1)"))
            val sideLabel = valueLabel(String.format(Locale.US, "%+.2f", AppSettings.sideSpin(context)))
            val sideBar = SeekBar(context).apply {
                max = 200
                progress = ((AppSettings.sideSpin(context) + 1.0) * 100.0).toInt().coerceIn(0, 200)
            }
            sideBar.setOnSeekBarChangeListener(simpleSeek { prog ->
                val s = (prog - 100) / 100.0
                prefs.edit().putFloat(AppSettings.KEY_SIDE_SPIN, s.toFloat()).apply()
                sideLabel.text = String.format(Locale.US, "%+.2f", s)
            })
            root.addView(sideLabel)
            root.addView(sideBar)

            // Actions.
            val buttons = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            buttons.addView(
                Button(context).apply {
                    text = "Stop capture"
                    setOnClickListener {
                        try {
                            Log.i(TAG, "menu stop pressed")
                            context.startService(
                                Intent(context, CaptureService::class.java)
                                    .setAction(CaptureService.ACTION_STOP)
                            )
                        } catch (t: Throwable) {
                            Log.e(TAG, "menu stop failed", t)
                        }
                        closePanel()
                    }
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            buttons.addView(
                Button(context).apply {
                    text = "Done"
                    setOnClickListener { closePanel() }
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            root.addView(buttons)

            val screenH = screenMetrics().second
            val panelH = minOf((620 * density).toInt(), (screenH * 0.78).toInt())
            val view = ScrollView(context).apply { addView(root) }
            val ip = iconParams
            val params = WindowManager.LayoutParams(
                (264 * density).toInt(),
                panelH,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (ip?.x ?: (16 * density).toInt()).coerceIn(0, maxOf(0, screenMetrics().first - (264 * density).toInt()))
                y = ((ip?.y ?: 0) + (60 * density).toInt()).coerceIn(0, maxOf(0, screenH - panelH))
            }
            wm.addView(view, params)
            panel = view
            panelOpen = true
            Log.i(TAG, "menu panel opened ${params.width}x${params.height} at (${params.x},${params.y})")
        } catch (t: Throwable) {
            Log.e(TAG, "menu panel open failed", t)
            panel = null
            panelOpen = false
        }
    }

    private fun closePanel() {
        panel?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        panel = null
        panelOpen = false
    }

    private fun header(title: String) = TextView(context).apply {
        text = title
        setTextColor(OverlayView.OVERLAY_COLOR)
        setTextSize(15f)
        setPadding(0, (8 * density).toInt(), 0, (2 * density).toInt())
    }

    private fun valueLabel(text: String) = TextView(context).apply {
        this.text = text
        setTextColor(Color.WHITE)
        setTextSize(12f)
    }

    private fun switchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit): Switch {
        return Switch(context).apply {
            this.text = label
            setTextColor(Color.WHITE)
            setTextSize(13f)
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }
    }

    private fun simpleSeek(onChange: (Int) -> Unit) = object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
            if (fromUser) onChange(progress)
        }

        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
        override fun onStopTrackingTouch(seekBar: SeekBar?) {}
    }

    /** Real screen size in px, preferring the modern window metrics API. */
    private fun screenMetrics(): Pair<Int, Int> {
        return try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val b = wm.currentWindowMetrics.bounds
                b.width() to b.height()
            } else {
                val dm = android.util.DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(dm)
                dm.widthPixels to dm.heightPixels
            }
        } catch (t: Throwable) {
            Log.e(TAG, "screen metrics failed, using defaults", t)
            (1080 * density).toInt() to (1920 * density).toInt()
        }
    }

    companion object {
        private const val TAG = "8BP"
    }
}
