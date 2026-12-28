package com.uppala.eightbp

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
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
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        // Dark charcoal-green page like the reference aim assistants, fully free branding.
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(48), dp(24), dp(32))
            background = GradientDrawable().apply {
                orientation = GradientDrawable.Orientation.TL_BR
                colors = intArrayOf(0xFF1A2320.toInt(), 0xFF0D1411.toInt())
            }
        }
        val scroll = ScrollView(this).apply { addView(layout) }

        // Brand header: red 8-ball badge + title + "all free" subtitle.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(28))
        }
        val badge = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(72), dp(72))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(0xFFC62828.toInt())
            }
        }
        val ball = TextView(this).apply {
            text = "8"
            setTextColor(Color.WHITE)
            setTypeface(typeface, Typeface.BOLD)
            textSize = 22f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xFF111111.toInt())
                setStroke(dp(3), Color.WHITE)
            }
            layoutParams = FrameLayout.LayoutParams(dp(44), dp(44)).apply {
                gravity = Gravity.CENTER
            }
        }
        badge.addView(ball)
        header.addView(badge)
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, 0, 0)
        }
        titleCol.addView(
            TextView(this).apply {
                text = getString(R.string.app_name)
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                textSize = 24f
            }
        )
        titleCol.addView(
            TextView(this).apply {
                text = "100% free · no subscriptions · fully automatic"
                setTextColor(0xFFB8C4BE.toInt())
                textSize = 13f
            }
        )
        header.addView(
            titleCol,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        )
        layout.addView(header)

        // Big light START pill (the reference's signature button).
        statusText = TextView(this).apply {
            setTextColor(0xFF9FB0A8.toInt())
            textSize = 12f
            setPadding(dp(4), 0, dp(4), dp(14))
        }
        val start = android.widget.Button(this).apply {
            text = "START"
            setTextColor(0xFF1A2320.toInt())
            setTypeface(typeface, Typeface.BOLD)
            textSize = 18f
            setAllCaps(false)
            background = GradientDrawable().apply {
                cornerRadius = dp(32).toFloat()
                setColor(0xFFE9EDE9.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(64)
            ).apply { setMargins(0, 0, 0, dp(14)) }
            setOnClickListener { startFlow() }
        }
        layout.addView(start)

        // Secondary actions as outline chips.
        val chips = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        fun chip(label: String, onClick: () -> Unit): android.widget.TextView =
            android.widget.TextView(this@MainActivity).apply {
                text = label
                setTextColor(Color.WHITE)
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp(10), dp(10), dp(10), dp(10))
                background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(0x00000000)
                    setStroke(dp(1), 0xFF3A4A42.toInt())
                }
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { setMargins(dp(3), 0, dp(3), 0) }
                setOnClickListener { onClick() }
            }
        chips.addView(chip("Demo table") {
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
        })
        chips.addView(chip("Save frame") {
            try {
                if (!OverlayState.serviceRunning) {
                    toast("Start capture first")
                    return@chip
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
        })
        chips.addView(chip("Stop") {
            try {
                Log.i(TAG, "stop clicked")
                startService(Intent(this@MainActivity, CaptureService::class.java).setAction(CaptureService.ACTION_STOP))
                statusText.text = "Capture stopped"
            } catch (t: Throwable) {
                Log.e(TAG, "stop failed", t)
            }
        })
        chips.addView(chip("Settings") {
            try {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            } catch (t: Throwable) {
                Log.e(TAG, "settings failed", t)
            }
        })
        val chipsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(chips, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            setPadding(0, 0, 0, dp(20))
        }
        layout.addView(chipsRow)

        // Feature card: gold bullets, everything free (the reference's premium list, unbilled).
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(0xFF223029.toInt())
            }
        }
        card.addView(
            TextView(this).apply {
                text = "WHAT YOU GET — ALL FREE"
                setTextColor(Color.WHITE)
                setTypeface(typeface, Typeface.BOLD)
                textSize = 14f
                setPadding(0, 0, 0, dp(10))
            }
        )
        val features = listOf(
            "Auto-detects the table, all 6 pockets, stripes & solids",
            "Considers aiming options for your next shot",
            "Explores cushion and combo shot paths",
            "Shows estimates of shot power and stopping positions",
            "Predicts the path for the strength you drag — no taps needed",
            "No subscription, no ads, no paywall — everything unlocked"
        )
        for (f in features) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), 0, dp(5))
            }
            val dot = android.view.View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(8), dp(8)).apply { setMargins(0, 0, dp(12), 0) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(0xFFE8C15A.toInt())
                }
            }
            row.addView(dot)
            row.addView(
                TextView(this).apply {
                    text = f
                    setTextColor(0xFFD8E2DC.toInt())
                    textSize = 13f
                },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            card.addView(row)
        }
        layout.addView(card)

        layout.addView(
            statusText,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(dp(4), dp(16), 0, 0) }
        )
        setContentView(scroll)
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