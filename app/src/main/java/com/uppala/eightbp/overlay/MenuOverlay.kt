package com.uppala.eightbp.overlay

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.uppala.eightbp.AppSettings
import com.uppala.eightbp.capture.CaptureService
import java.util.Locale
import kotlin.math.hypot

/**
 * Floating "8BP" bubble over the game. Drag it anywhere; tap it to open a modern dark-glass
 * panel with pill toggles for the overlay layers and tinted sliders for power/spin. Everything
 * is ON by default, so the assistant is ready the moment capture starts — no manual selection
 * required. The panel writes straight into AppSettings, which the overlay re-reads every frame.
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
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextSize(13f)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    orientation = GradientDrawable.Orientation.TL_BR
                    colors = intArrayOf(ACCENT, 0xFFB400FF.toInt())
                    setStroke((2 * density).toInt(), 0xFFFFFFFF.toInt())
                }
            }
            val size = (56 * density).toInt()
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
                    (16 * density).toInt(),
                    (14 * density).toInt(),
                    (16 * density).toInt(),
                    (14 * density).toInt()
                )
                background = GradientDrawable().apply {
                    cornerRadius = 20 * density
                    setColor(PANEL_BG)
                    setStroke((1 * density).toInt(), 0x66FF00FF)
                }
            }

            // Header.
            root.addView(
                TextView(context).apply {
                    text = "8BP AIM ASSISTANT"
                    setTextColor(ACCENT)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextSize(16f)
                    setPadding(0, 0, 0, (2 * density).toInt())
                }
            )
            root.addView(
                TextView(context).apply {
                    text = "fully automatic · tap a row to toggle"
                    setTextColor(SUB_TEXT)
                    setTextSize(11f)
                    setPadding(0, 0, 0, (10 * density).toInt())
                }
            )

            // Layer toggles as pill rows.
            root.addView(sectionLabel("LAYERS"))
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
                root.addView(pillRow(label, prefs.getBoolean(key, true)) { on ->
                    prefs.edit().putBoolean(key, on).apply()
                    Log.i(TAG, "layer $key=$on")
                })
            }

            // Shot controls.
            root.addView(sectionLabel("SHOT"))
            root.addView(sliderRow("Power", String.format(Locale.US, "%.2f", AppSettings.power(context))) { p ->
                prefs.edit().putFloat(AppSettings.KEY_POWER, p.toFloat()).apply()
                String.format(Locale.US, "%.2f", p)
            })
            root.addView(sliderRow("Top / back spin", String.format(Locale.US, "%+.2f", AppSettings.topSpin(context))) { s ->
                prefs.edit().putFloat(AppSettings.KEY_TOP_SPIN, s.toFloat()).apply()
                String.format(Locale.US, "%+.2f", s)
            })
            root.addView(sliderRow("Side spin", String.format(Locale.US, "%+.2f", AppSettings.sideSpin(context))) { s ->
                prefs.edit().putFloat(AppSettings.KEY_SIDE_SPIN, s.toFloat()).apply()
                String.format(Locale.US, "%+.2f", s)
            })

            // Actions.
            val buttons = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (12 * density).toInt(), 0, 0)
            }
            buttons.addView(
                TextView(context).apply {
                    text = "STOP CAPTURE"
                    setTextColor(Color.WHITE)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextSize(13f)
                    gravity = Gravity.CENTER
                    setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 24 * density
                        setColor(ACCENT)
                    }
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
                TextView(context).apply {
                    text = "DONE"
                    setTextColor(ACCENT)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextSize(13f)
                    gravity = Gravity.CENTER
                    setPadding((12 * density).toInt(), (10 * density).toInt(), (12 * density).toInt(), (10 * density).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 24 * density
                        setColor(PANEL_BG)
                        setStroke((1 * density).toInt(), ACCENT)
                    }
                    setOnClickListener { closePanel() }
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            root.addView(buttons)

            val screenH = screenMetrics().second
            val panelH = minOf((640 * density).toInt(), (screenH * 0.78).toInt())
            val view = ScrollView(context).apply { addView(root) }
            val ip = iconParams
            val panelW = (288 * density).toInt()
            val params = WindowManager.LayoutParams(
                panelW,
                panelH,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = (ip?.x ?: (16 * density).toInt()).coerceIn(0, maxOf(0, screenMetrics().first - panelW))
                y = ((ip?.y ?: 0) + (64 * density).toInt()).coerceIn(0, maxOf(0, screenH - panelH))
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

    private fun sectionLabel(title: String) = TextView(context).apply {
        text = title
        setTextColor(SUB_TEXT)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextSize(11f)
        setPadding(0, (10 * density).toInt(), 0, (4 * density).toInt())
    }

    /** One toggle row: label on the left, magenta pill switch on the right. */
    private fun pillRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (5 * density).toInt(), 0, (5 * density).toInt())
        }
        row.addView(
            TextView(context).apply {
                text = label
                setTextColor(Color.WHITE)
                setTextSize(13f)
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val pill = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                (46 * density).toInt(),
                (26 * density).toInt()
            )
        }
        val track = View(context)
        track.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        )
        val knob = View(context)
        val knobSize = (20 * density).toInt()
        knob.layoutParams = FrameLayout.LayoutParams(knobSize, knobSize).apply {
            gravity = Gravity.CENTER_VERTICAL or
                (if (checked) Gravity.END else Gravity.START)
            marginStart = (3 * density).toInt()
            marginEnd = (3 * density).toInt()
        }
        knob.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        fun paint(on: Boolean) {
            track.background = GradientDrawable().apply {
                cornerRadius = 13 * density
                setColor(if (on) ACCENT else 0xFF3A3A4A.toInt())
            }
            val lp = knob.layoutParams as FrameLayout.LayoutParams
            lp.gravity = Gravity.CENTER_VERTICAL or (if (on) Gravity.END else Gravity.START)
            knob.layoutParams = lp
        }
        paint(checked)
        pill.addView(track)
        pill.addView(knob)
        var on = checked
        row.setOnClickListener {
            on = !on
            paint(on)
            onChange(on)
        }
        row.addView(pill)
        return row
    }

    /** One slider row: label + live value on top, tinted SeekBar below. */
    private fun sliderRow(label: String, value: String, map: (Double) -> String): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (4 * density).toInt(), 0, (4 * density).toInt())
        }
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        head.addView(
            TextView(context).apply {
                text = label
                setTextColor(Color.WHITE)
                setTextSize(13f)
            },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        val valueView = TextView(context).apply {
            text = value
            setTextColor(ACCENT)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextSize(13f)
        }
        head.addView(valueView)
        col.addView(head)
        val seek = SeekBar(context).apply {
            thumbTintList = ColorStateList.valueOf(ACCENT)
            progressTintList = ColorStateList.valueOf(ACCENT)
            secondaryProgressTintList = ColorStateList.valueOf(0x40FF00FF)
        }
        val isPower = label == "Power"
        val key = when (label) {
            "Power" -> AppSettings.KEY_POWER
            "Top / back spin" -> AppSettings.KEY_TOP_SPIN
            else -> AppSettings.KEY_SIDE_SPIN
        }
        val initial = if (isPower) AppSettings.power(context)
        else if (label.contains("Top")) AppSettings.topSpin(context) else AppSettings.sideSpin(context)
        seek.max = if (isPower) 90 else 200
        seek.progress = (if (isPower) (initial * 100.0).toInt() - 10 else ((initial + 1.0) * 100.0).toInt())
            .coerceIn(0, seek.max)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val v = if (isPower) (progress + 10) / 100.0 else (progress - 100) / 100.0
                valueView.text = map(v)
                prefs.edit().putFloat(key, v.toFloat()).apply()
                Log.i(TAG, "$key=$v")
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        col.addView(seek)
        return col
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
        private val ACCENT = OverlayView.OVERLAY_COLOR
        private val PANEL_BG = 0xF214141C.toInt()
        private val SUB_TEXT = 0xFFB8B8C8.toInt()
    }
}