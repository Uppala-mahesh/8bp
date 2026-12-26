package com.uppala.eightbp

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.uppala.eightbp.capture.CaptureService
import com.uppala.eightbp.overlay.OverlayState
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView

    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val intent = Intent(this, CaptureService::class.java).apply {
                action = CaptureService.ACTION_START
                putExtra(CaptureService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(CaptureService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, intent)
            toast("Capture starting — open 8 Ball Pool")
            statusText.text = "Capture service starting"
        } else {
            toast("Screen capture permission denied")
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 96, 48, 48)
        }
        val title = TextView(this).apply {
            text = getString(R.string.app_name)
            textSize = 24f
        }
        statusText = TextView(this).apply {
            setPadding(0, 24, 0, 24)
        }
        val start = Button(this).apply {
            text = "Start"
            setOnClickListener { startCapture() }
        }
        val stop = Button(this).apply {
            text = "Stop"
            setOnClickListener {
                startService(Intent(this@MainActivity, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
                statusText.text = "Capture stopped"
            }
        }
        val saveFrame = Button(this).apply {
            text = "Save frame"
            setOnClickListener {
                if (!OverlayState.serviceRunning) {
                    toast("Start capture first")
                    return@setOnClickListener
                }
                val intent = Intent(this@MainActivity, CaptureService::class.java).apply {
                    action = CaptureService.ACTION_SAVE_FRAME
                    putExtra(CaptureService.EXTRA_DELAY_MS, 5000L)
                }
                startService(intent)
                toast("Switch to 8 Ball Pool — saving a frame in 5 s")
            }
        }
        val calibrate = Button(this).apply {
            text = "Calibrate"
            setOnClickListener {
                if (!File(filesDir, "calib.png").exists()) {
                    toast("Use 'Save frame' first to capture calib.png")
                }
                startActivity(Intent(this@MainActivity, CalibrationActivity::class.java))
            }
        }
        val settings = Button(this).apply {
            text = "Settings"
            setOnClickListener {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
        }

        layout.addView(title)
        layout.addView(statusText)
        layout.addView(start)
        layout.addView(stop)
        layout.addView(saveFrame)
        layout.addView(calibrate)
        layout.addView(settings)
        setContentView(layout)
    }

    override fun onResume() {
        super.onResume()
        statusText.text = when {
            !canDrawOverlays() -> "Overlay permission required (tap Start to grant)"
            OverlayState.serviceRunning -> "Capture running — frames: ${OverlayState.frameCount}" +
                if (CalibStore.hasCalibration(this)) " — calibrated" else " — not calibrated"
            else -> "Ready"
        }
    }

    private fun startCapture() {
        if (!canDrawOverlays()) {
            toast("Grant 'Display over other apps' permission first")
            startActivity(
                Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName"))
            )
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mgr.createScreenCaptureIntent())
    }

    private fun canDrawOverlays(): Boolean = android.provider.Settings.canDrawOverlays(this)

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
