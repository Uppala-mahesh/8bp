package com.uppala.eightbp

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.uppala.eightbp.capture.CaptureService
import com.uppala.eightbp.overlay.OverlayState

/**
 * Launcher. One tap on Start drives the whole flow by itself:
 * overlay permission (settings page, auto-continued in onResume) ->
 * notification permission (API 33+, inline) -> MediaProjection "start screen share"
 * consent -> CaptureService -> 8 Ball Pool launches automatically, where the assistant
 * detects the table, balls, aim and power with zero further input and draws predictions.
 * A small floating 8BP icon (drag to move, tap for the lines/hacks menu) stays over the
 * game. Every branch logs under tag 8BP and every callback catches Throwable so a crash
 * prints instead of vanishing.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var statusText: TextView

    /** True while the overlay-permission settings page is the pending step. */
    private var pendingAfterOverlay = false

    private val projectionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        try {
            if (result.resultCode == RESULT_OK && result.data != null) {
                Log.i(TAG, "consent ok")
                val intent = Intent(this, CaptureService::class.java).apply {
                    action = CaptureService.ACTION_START
                    putExtra(CaptureService.EXTRA_RESULT_CODE, result.resultCode)
                    putExtra(CaptureService.EXTRA_RESULT_DATA, result.data)
                }
                ContextCompat.startForegroundService(this, intent)
                Log.i(TAG, "service started")
                statusText.text = "Capture service starting"
                toast("Capture starting — opening 8 Ball Pool")
                launchGame()
            } else {
                Log.i(TAG, "consent denied code=${result.resultCode}")
                toast("Screen capture permission denied")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "projection callback crashed", t)
            toast("Start failed: ${t.message}")
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        try {
            Log.i(TAG, "notif permission result granted=$granted (continuing to consent anyway)")
            launchProjectionConsent()
        } catch (t: Throwable) {
            Log.e(TAG, "notification callback crashed", t)
            toast("Start failed: ${t.message}")
        }
    }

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
            setOnClickListener { startFlow() }
        }
        val demo = Button(this).apply {
            text = "Demo table"
            setOnClickListener {
                try {
                    Log.i(TAG, "demo clicked")
                    val intent = Intent(this@MainActivity, CaptureService::class.java).apply {
                        action = CaptureService.ACTION_DEMO
                    }
                    ContextCompat.startForegroundService(this@MainActivity, intent)
                    statusText.text = "Demo table running"
                    toast("Demo table — same detection + prediction pipeline, fixed scene")
                } catch (t: Throwable) {
                    Log.e(TAG, "demo failed", t)
                    toast("Demo failed: ${t.message}")
                }
            }
        }
        val stop = Button(this).apply {
            text = "Stop"
            setOnClickListener {
                try {
                    Log.i(TAG, "stop clicked")
                    startService(Intent(this@MainActivity, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
                    statusText.text = "Capture stopped"
                } catch (t: Throwable) {
                    Log.e(TAG, "stop failed", t)
                }
            }
        }
        val saveFrame = Button(this).apply {
            text = "Save frame"
            setOnClickListener {
                try {
                    if (!OverlayState.serviceRunning) {
                        toast("Start capture first")
                        return@setOnClickListener
                    }
                    val intent = Intent(this@MainActivity, CaptureService::class.java).apply {
                        action = CaptureService.ACTION_SAVE_FRAME
                        putExtra(CaptureService.EXTRA_DELAY_MS, 5000L)
                    }
                    startService(intent)
                    Log.i(TAG, "save frame requested delay=5000")
                    toast("Switch to 8 Ball Pool — saving a frame in 5 s")
                } catch (t: Throwable) {
                    Log.e(TAG, "save frame failed", t)
                }
            }
        }
        val settings = Button(this).apply {
            text = "Settings"
            setOnClickListener {
                try {
                    startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
                } catch (t: Throwable) {
                    Log.e(TAG, "settings failed", t)
                }
            }
        }

        layout.addView(title)
        layout.addView(statusText)
        layout.addView(start)
        layout.addView(demo)
        layout.addView(stop)
        layout.addView(saveFrame)
        layout.addView(settings)
        setContentView(layout)
    }

    override fun onResume() {
        super.onResume()
        try {
            if (pendingAfterOverlay) {
                pendingAfterOverlay = false
                val overlay = canDrawOverlays()
                Log.i(TAG, "resume after overlay settings page granted=$overlay")
                if (overlay) {
                    continueFlow()
                } else {
                    Log.i(TAG, "overlay permission still missing after returning")
                    toast("Overlay permission still missing — tap Start again")
                }
            }
            statusText.text = when {
                !canDrawOverlays() -> "Overlay permission required (tap Start to grant)"
                OverlayState.serviceRunning -> "Capture running — frames: ${OverlayState.frameCount}"
                else -> "Ready"
            }
        } catch (t: Throwable) {
            Log.e(TAG, "onResume crashed", t)
        }
    }

    /** Start tap: log the gates, then drive the flow. */
    private fun startFlow() {
        try {
            val notifGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            Log.i(TAG, "click overlay=" + canDrawOverlays() + " notif=" + notifGranted)
            continueFlow()
        } catch (t: Throwable) {
            Log.e(TAG, "start failed", t)
            toast("Start failed: ${t.message}")
        }
    }

    /** Continues the one-tap flow from whichever step is outstanding. */
    private fun continueFlow() {
        if (!canDrawOverlays()) {
            pendingAfterOverlay = true
            Log.i(TAG, "no overlay permission -> opening settings page, will auto-continue in onResume")
            startActivity(
                Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            )
            return
        }
        Log.i(TAG, "overlay permission ok")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            Log.i(TAG, "no notification permission -> requesting inline (API 33+)")
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        Log.i(TAG, "notification permission ok or not needed")
        launchProjectionConsent()
    }

    private fun launchProjectionConsent() {
        Log.i(TAG, "launching MediaProjection consent")
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projectionLauncher.launch(mgr.createScreenCaptureIntent())
    }

    /** Opens 8 Ball Pool right after capture starts, so detection begins with no extra taps. */
    private fun launchGame() {
        try {
            val launch = packageManager.getLaunchIntentForPackage(GAME_PACKAGE)
            if (launch != null) {
                Log.i(TAG, "launching ${GAME_PACKAGE}")
                startActivity(launch)
            } else {
                Log.i(TAG, "8 Ball Pool package not installed; user must open it manually")
                toast("Open 8 Ball Pool — the assistant detects everything automatically")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "game launch failed", t)
            toast("Open 8 Ball Pool manually")
        }
    }

    private fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(this)

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val TAG = "8BP"

        /** Miniclip's 8 Ball Pool application id, launched automatically after consent. */
        private const val GAME_PACKAGE = "com.miniclip.eightballpool"
    }
}