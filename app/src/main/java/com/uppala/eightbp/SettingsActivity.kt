package com.uppala.eightbp

import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.uppala.eightbp.capture.CaptureService
import com.uppala.eightbp.overlay.OverlayState
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

/** Layer toggles, power/spin controls, recalibration and on-demand debug frame capture. */
class SettingsActivity : AppCompatActivity() {
    private val prefs by lazy { getSharedPreferences(AppSettings.PREFS, MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 64, 48, 64)
        }
        root.addView(TextView(this).apply {
            text = "Settings"
            textSize = 24f
        })

        root.addView(sectionHeader("Overlay layers"))
        val toggles = listOf(
            Triple(AppSettings.SHOW_TABLE, "Table outline", true),
            Triple(AppSettings.SHOW_DETECTION, "Detected ball rings", true),
            Triple(AppSettings.SHOW_GHOST, "Ghost ball", true),
            Triple(AppSettings.SHOW_CUE_PATH, "Cue ball path", true),
            Triple(AppSettings.SHOW_OBJECT_PATHS, "Object ball paths", true),
            Triple(AppSettings.SHOW_BOUNCE, "Cushion bounce markers", true),
            Triple(AppSettings.SHOW_REST, "Rest markers + labels", true),
            Triple(AppSettings.SHOW_CHAIN, "Chain contact numbers", true),
            Triple(AppSettings.SHOW_SWEEP, "Power sweep fan", true)
        )
        for ((key, label, default) in toggles) {
            val sw = SwitchCompat(this).apply {
                text = label
                isChecked = prefs.getBoolean(key, default)
                setOnCheckedChangeListener { _, checked ->
                    prefs.edit().putBoolean(key, checked).apply()
                    OverlayState.snapshot?.let { /* overlay reloads prefs next frame */ }
                }
            }
            root.addView(sw)
        }

        root.addView(sectionHeader("Shot power and spin"))
        root.addView(TextView(this).apply { text = "Power (used for the main prediction)" })
        val powerLabel = TextView(this)
        val powerBar = SeekBar(this).apply {
            max = 90
            progress = (AppSettings.power(this@SettingsActivity) * 100.0).roundToInt().minus(10).coerceIn(0, 90)
        }
        fun updatePowerLabel() {
            val p = (powerBar.progress + 10) / 100.0
            powerLabel.text = String.format(Locale.US, "%.2f", p)
        }
        updatePowerLabel()
        powerBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                prefs.edit().putFloat(AppSettings.KEY_POWER, (progress + 10) / 100f).apply()
                updatePowerLabel()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        root.addView(powerLabel)
        root.addView(powerBar)

        root.addView(TextView(this).apply { text = "Top / back spin (-1 draw … +1 follow)" })
        val topLabel = TextView(this)
        val topBar = SeekBar(this).apply {
            max = 200
            progress = ((AppSettings.topSpin(this@SettingsActivity) + 1.0) * 100.0).roundToInt().coerceIn(0, 200)
        }
        fun updateTopLabel() {
            topLabel.text = String.format(Locale.US, "%+.2f", (topBar.progress - 100) / 100.0)
        }
        updateTopLabel()
        topBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                prefs.edit().putFloat(AppSettings.KEY_TOP_SPIN, (progress - 100) / 100f).apply()
                updateTopLabel()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        root.addView(topLabel)
        root.addView(topBar)

        root.addView(TextView(this).apply { text = "Side spin (-1 … +1)" })
        val sideLabel = TextView(this)
        val sideBar = SeekBar(this).apply {
            max = 200
            progress = ((AppSettings.sideSpin(this@SettingsActivity) + 1.0) * 100.0).roundToInt().coerceIn(0, 200)
        }
        fun updateSideLabel() {
            sideLabel.text = String.format(Locale.US, "%+.2f", (sideBar.progress - 100) / 100.0)
        }
        updateSideLabel()
        sideBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                prefs.edit().putFloat(AppSettings.KEY_SIDE_SPIN, (progress - 100) / 100f).apply()
                updateSideLabel()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        root.addView(sideLabel)
        root.addView(sideBar)

        root.addView(sectionHeader("Calibration and diagnostics"))
        val recalibrate = Button(this).apply {
            text = "Recalibrate"
            setOnClickListener {
                if (!File(filesDir, "calib.png").exists()) {
                    toast("No calib.png yet — use 'Save frame' on the main screen first")
                } else {
                    startActivity(Intent(this@SettingsActivity, CalibrationActivity::class.java))
                }
            }
        }
        root.addView(recalibrate)
        val saveDebug = Button(this).apply {
            text = "Save debug frame"
            setOnClickListener {
                if (!OverlayState.serviceRunning) {
                    toast("Start capture first")
                } else {
                    startService(
                        Intent(this@SettingsActivity, CaptureService::class.java)
                            .setAction(CaptureService.ACTION_SAVE_DEBUG_FRAME)
                    )
                    toast("Saving annotated debug frame to app files/detect_debug.png")
                }
            }
        }
        root.addView(saveDebug)
        val done = Button(this).apply {
            text = "Done"
            setOnClickListener { finish() }
        }
        root.addView(done)

        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun sectionHeader(title: String) = TextView(this).apply {
        text = title
        textSize = 16f
        setPadding(0, 32, 0, 8)
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
