package com.uppala.eightbp.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.WindowManager
import com.uppala.eightbp.MainActivity
import com.uppala.eightbp.detection.DetectedBall
import com.uppala.eightbp.detection.DetectionResult
import com.uppala.eightbp.detection.Detector
import com.uppala.eightbp.detection.DemoScene
import com.uppala.eightbp.geometry.TableGeometry
import com.uppala.eightbp.overlay.MenuOverlay
import com.uppala.eightbp.overlay.OverlayBall
import com.uppala.eightbp.overlay.OverlaySnapshot
import com.uppala.eightbp.overlay.OverlayState
import com.uppala.eightbp.overlay.OverlayView
import com.uppala.eightbp.prediction.Prediction
import com.uppala.eightbp.prediction.Predictor
import com.uppala.eightbp.prediction.SweepLine
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Foreground service that mirrors the display through MediaProjection, decodes frames from
 * an ImageReader, runs detection at <= 10 Hz, and keeps a touch-through overlay alive.
 */
class CaptureService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var displayManager: DisplayManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var overlayView: OverlayView? = null
    private var overlayParams: WindowManager.LayoutParams? = null
    private var menu: MenuOverlay? = null

    private val detector = Detector()
    @Volatile private var running = false
    @Volatile private var demoMode = false
    private var demoTicker: Runnable? = null
    @Volatile private var frameWidth = 0
    @Volatile private var frameHeight = 0
    @Volatile private var latestFrame: Frame? = null
    @Volatile private var latestDetection: DetectionResult? = null
    @Volatile private var lastConvertMs = 0L
    private var frameCount = 0L
    private var processedFrames = 0L
    private var lastDetectionLogMs = 0L
    private var lastFrameLogMs = 0L

    private var sweepCacheBalls: List<DetectedBall> = emptyList()
    private var sweepCacheCueIndex = -1
    private var sweepCacheAimDeg = Double.NaN
    private var sweepCacheSideSpin = Double.NaN
    private var sweepCacheTopSpin = Double.NaN
    private var sweepCacheResult: List<SweepLine> = emptyList()

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            try {
                Log.i(TAG, "projection callback onStop")
                stopSelf()
            } catch (t: Throwable) {
                Log.e(TAG, "projection callback crashed", t)
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {
            Log.i(TAG, "display added id=$displayId")
        }

        override fun onDisplayRemoved(displayId: Int) {
            Log.i(TAG, "display removed id=$displayId")
        }

        override fun onDisplayChanged(displayId: Int) {
            try {
                if (displayId != Display.DEFAULT_DISPLAY || !running) return
                val (w, h) = currentDisplayBounds()
                Log.i(TAG, "display changed id=$displayId bounds=${w}x${h} current=${frameWidth}x${frameHeight}")
                if (w > 0 && h > 0 && (w != frameWidth || h != frameHeight)) {
                    rotateTo(w, h)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "display listener crashed", t)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        displayManager = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            when (intent?.action) {
                ACTION_START -> {
                    Log.i(TAG, "onStartCommand action=START code=${intent.getIntExtra(EXTRA_RESULT_CODE, 0)}")
                    startForegroundCompat()
                    startCapture(intent.getIntExtra(EXTRA_RESULT_CODE, 0), intent)
                }
                ACTION_SAVE_FRAME -> {
                    val delay = intent.getLongExtra(EXTRA_DELAY_MS, 0L)
                    Log.i(TAG, "onStartCommand action=SAVE_FRAME delay=$delay")
                    mainHandler.postDelayed({ saveCaptureFrame() }, delay)
                }
                ACTION_SAVE_DEBUG_FRAME -> {
                    val handler = captureHandler
                    Log.i(TAG, "onStartCommand action=SAVE_DEBUG_FRAME handler=${handler != null}")
                    if (handler != null) {
                        handler.post { saveDebugFrameNow() }
                    } else {
                        Log.w(TAG, "save debug frame requested but capture is not running")
                    }
                }
                ACTION_DEMO -> {
                    Log.i(TAG, "onStartCommand action=DEMO")
                    startForegroundCompat()
                    startDemo()
                }
                ACTION_STOP -> {
                    Log.i(TAG, "onStartCommand action=STOP")
                    stopCapture()
                    stopSelf()
                }
                else -> Log.i(TAG, "onStartCommand action=${intent?.action ?: "null"} (ignored)")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "onStartCommand crashed", t)
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        stopCapture()
        super.onDestroy()
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("8BP Aim Assistant")
            .setContentText("Screen capture running")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun createNotificationChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(CHANNEL_ID, "Screen capture", NotificationManager.IMPORTANCE_LOW)
        channel.description = "8BP capture service"
        nm.createNotificationChannel(channel)
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        if (running) return
        val code = data.getIntExtra(EXTRA_RESULT_CODE, resultCode)
        @Suppress("DEPRECATION")
        val token = data.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        if (token == null) {
            Log.e(TAG, "missing MediaProjection result data")
            stopSelf()
            return
        }
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val projection = try {
            mgr.getMediaProjection(code, token)
        } catch (e: Exception) {
            Log.e(TAG, "getMediaProjection failed", e)
            null
        }
        if (projection == null) {
            stopSelf()
            return
        }
        mediaProjection = projection
        projection.registerCallback(projectionCallback, mainHandler)

        val thread = HandlerThread("8bp-capture").also { it.start() }
        captureThread = thread
        captureHandler = Handler(thread.looper)

        val (w, h) = currentDisplayBounds()
        val dpi = resources.displayMetrics.densityDpi
        frameWidth = w
        frameHeight = h
        latestFrame = null
        latestDetection = null
        detector.reset()
        clearSweepCache()
        // STEP 1 overlay content: magenta dot + ticking frame counter until a table is found.
        OverlayState.snapshot = OverlaySnapshot(
            frameWidth = w,
            frameHeight = h,
            corners = DoubleArray(0),
            balls = emptyList(),
            cue = null,
            detectionTimestampMs = 0L,
            prediction = null,
            aimAngleDeg = 0.0,
            timestampMs = System.currentTimeMillis()
        )

        addOverlay(w, h)
        // Floating 8BP icon: drag to move, tap for the lines/hacks menu panel.
        menu = MenuOverlay(this).also { it.show() }
        running = true
        createReaderAndDisplay(projection, w, h, dpi)
        Log.i(TAG, "projection ready ${w}x${h} dpi=$dpi")
        displayManager.registerDisplayListener(displayListener, mainHandler)
        OverlayState.serviceRunning = true
        Log.i(TAG, "capture started ${w}x${h}")
    }

    /**
     * Demo mode: render the fixed [DemoScene] and push it through the exact same
     * detector -> predictor -> overlay pipeline as live capture, one frame per second,
     * so the whole assistant can be verified without launching 8 Ball Pool.
     */
    private fun startDemo() {
        if (running) return
        try {
            demoMode = true
            val (w, h) = currentDisplayBounds()
            frameWidth = w
            frameHeight = h
            latestFrame = null
            latestDetection = null
            frameCount = 0
            OverlayState.frameCount = 0
            detector.reset()
            clearSweepCache()
            val pixels = DemoScene.render(w, h)
            processDetection(Frame(pixels, w, h), System.currentTimeMillis())
            frameCount++
            OverlayState.frameCount = frameCount
            Log.i(TAG, "demo frame 1 processed ${w}x${h}")
            addOverlay(w, h)
            // Floating 8BP icon: same menu as live capture.
            menu = MenuOverlay(this).also { it.show() }
            running = true
            OverlayState.serviceRunning = true
            // Re-render once per second so the frame counter ticks like a live capture.
            val ticker = object : Runnable {
                override fun run() {
                    try {
                        if (!running || !demoMode) return
                        frameCount++
                        OverlayState.frameCount = frameCount
                        processDetection(
                            Frame(DemoScene.render(frameWidth, frameHeight), frameWidth, frameHeight),
                            System.currentTimeMillis()
                        )
                        mainHandler.postDelayed(this, 1000L)
                    } catch (t: Throwable) {
                        Log.e(TAG, "demo ticker crashed", t)
                    }
                }
            }
            demoTicker = ticker
            mainHandler.postDelayed(ticker, 1000L)
            Log.i(TAG, "demo started ${w}x${h}")
        } catch (t: Throwable) {
            Log.e(TAG, "demo start crashed", t)
            stopSelf()
        }
    }

    private fun currentDisplayBounds(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager.currentWindowMetrics.bounds
            return b.width() to b.height()
        }
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        displayManager.getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(dm)
        return dm.widthPixels to dm.heightPixels
    }

    private fun newReader(w: Int, h: Int): ImageReader {
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader.setOnImageAvailableListener({ r ->
            try {
                val now = System.currentTimeMillis()
                if (now - lastConvertMs < 100L) {
                    try {
                        r.acquireLatestImage()?.close()
                    } catch (t: Throwable) {
                        Log.w(TAG, "image skip failed: ${t.message}")
                    }
                    return@setOnImageAvailableListener
                }
                val frame = readLatestFrame(r) ?: return@setOnImageAvailableListener
                lastConvertMs = now
                onFrame(frame, now)
            } catch (t: Throwable) {
                Log.e(TAG, "image listener crashed", t)
            }
        }, captureHandler)
        return reader
    }

    private fun createReaderAndDisplay(projection: MediaProjection, w: Int, h: Int, dpi: Int) {
        val reader = newReader(w, h)
        imageReader = reader
        virtualDisplay = projection.createVirtualDisplay(
            "8BP",
            w,
            h,
            dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            captureHandler
        )
    }

    /**
     * Handles display rotation by rebuilding the ImageReader at the new bounds, resizing the
     * VirtualDisplay and swapping its surface; captured frames are always upright.
     */
    private fun rotateTo(w: Int, h: Int) {
        val vd = virtualDisplay ?: return
        if (captureHandler == null) return
        Log.i(TAG, "rotation -> ${w}x${h}")
        val old = imageReader
        val reader = try {
            newReader(w, h)
        } catch (e: Exception) {
            Log.e(TAG, "rotation reader create failed", e)
            return
        }
        try {
            vd.resize(w, h, resources.displayMetrics.densityDpi)
            vd.setSurface(reader.surface)
        } catch (e: Exception) {
            Log.e(TAG, "rotation resize failed", e)
            try {
                reader.close()
            } catch (_: Exception) {
            }
            return
        }
        imageReader = reader
        try {
            old?.setOnImageAvailableListener(null, null)
            old?.close()
        } catch (_: Exception) {
        }
        frameWidth = w
        frameHeight = h
        lastConvertMs = 0L
        detector.reset()
        clearSweepCache()
        latestFrame = null
        latestDetection = null
        OverlayState.snapshot = null
        updateOverlaySize(w, h)
    }

    private fun updateOverlaySize(w: Int, h: Int) {
        val view = overlayView ?: return
        val params = overlayParams ?: return
        params.width = w
        params.height = h
        try {
            windowManager.updateViewLayout(view, params)
        } catch (e: Exception) {
            Log.w(TAG, "overlay resize failed: ${e.message}")
        }
    }

    private data class Frame(val pixels: IntArray, val width: Int, val height: Int)

    /**
     * Converts the newest RGBA_8888 Image to an ARGB IntArray, copying row by row so that
     * rowStride padding is skipped.
     */
    private fun readLatestFrame(reader: ImageReader): Frame? {
        var image: Image? = null
        try {
            image = reader.acquireLatestImage() ?: return null
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val w = image.width
            val h = image.height
            val out = IntArray(w * h)
            for (y in 0 until h) {
                val rowStart = y * rowStride
                var outIndex = y * w
                if (pixelStride == 4) {
                    for (x in 0 until w) {
                        val p = buffer.getInt(rowStart + x * 4)
                        val r = p and 0xFF
                        val g = (p ushr 8) and 0xFF
                        val b = (p ushr 16) and 0xFF
                        val a = (p ushr 24) and 0xFF
                        out[outIndex++] = (a shl 24) or (r shl 16) or (g shl 8) or b
                    }
                } else {
                    for (x in 0 until w) {
                        val o = rowStart + x * pixelStride
                        val r = buffer.get(o).toInt() and 0xFF
                        val g = buffer.get(o + 1).toInt() and 0xFF
                        val b = buffer.get(o + 2).toInt() and 0xFF
                        val a = buffer.get(o + 3).toInt() and 0xFF
                        out[outIndex++] = (a shl 24) or (r shl 16) or (g shl 8) or b
                    }
                }
            }
            return Frame(out, w, h)
        } catch (e: Exception) {
            Log.w(TAG, "frame read failed: ${e.message}")
            return null
        } finally {
            try {
                image?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun onFrame(frame: Frame, now: Long) {
        try {
            if (!running) return
            if (frame.width != frameWidth || frame.height != frameHeight) return
            latestFrame = frame
            frameCount++
            OverlayState.frameCount = frameCount
            if (now - lastFrameLogMs >= 1000L) {
                lastFrameLogMs = now
                Log.i(TAG, "frames=$frameCount ${frame.width}x${frame.height}")
            }
            processDetection(frame, now)
        } catch (t: Throwable) {
            Log.e(TAG, "frame handler crashed", t)
        }
    }

    private fun processDetection(frame: Frame, now: Long) {
        val result = detector.detect(frame.pixels, frame.width, frame.height, now)
        processedFrames++
        latestDetection = result
        val quad = result.quad
        if (quad == null) {
            // No table and none seen in the last 3 s: dot + counter only.
            OverlayState.snapshot = OverlaySnapshot(
                frameWidth = frame.width,
                frameHeight = frame.height,
                corners = DoubleArray(0),
                balls = emptyList(),
                cue = null,
                detectionTimestampMs = 0L,
                prediction = null,
                aimAngleDeg = result.aimAngleDeg,
                timestampMs = now
            )
            if (processedFrames == 0L) {
                Log.i(TAG, "no table quad yet; waiting for one (${frame.width}x${frame.height})")
                processedFrames = 1
            }
            return
        }

        val cue = result.cue
        val cueIndex = if (cue == null) -1 else result.balls.indexOfFirst { it === cue }
        val settings = getSharedPreferences(SETTINGS_PREFS, MODE_PRIVATE)
        val sideSpin = settings.getFloat(PREF_SIDE_SPIN, 0.0f).toDouble()
        val topSpin = settings.getFloat(PREF_TOP_SPIN, 0.0f).toDouble()
        val powerExact = result.power != null
        val power = result.power ?: settings.getFloat(PREF_POWER, 0.65f).toDouble()
        val sweepLines = if (cueIndex >= 0 && !result.moving) {
            sweepCached(result.balls, cueIndex, result.aimAngleDeg, sideSpin, topSpin)
        } else {
            emptyList()
        }
        // No prediction while the balls are moving; resume 0.5 s after stillness.
        val prediction: Prediction? = if (cueIndex >= 0 && !result.moving) {
            Predictor.predict(
                result.balls,
                cueIndex,
                result.aimAngleDeg,
                power,
                sideSpin = sideSpin,
                topSpin = topSpin,
                sweep = sweepLines,
                powerExact = powerExact
            )
        } else {
            null
        }
        val overlayBalls = result.balls.map { b ->
            OverlayBall(b.x, b.y, b.isCue, b.label)
        }
        val overlayCue = cue?.let { OverlayBall(it.x, it.y, true, it.label) }
        OverlayState.snapshot = OverlaySnapshot(
            frameWidth = frame.width,
            frameHeight = frame.height,
            corners = quad.copyOf(),
            balls = overlayBalls,
            cue = overlayCue,
            detectionTimestampMs = now,
            prediction = prediction,
            aimAngleDeg = result.aimAngleDeg,
            timestampMs = now
        )

        if (now - lastDetectionLogMs >= 1000L) {
            lastDetectionLogMs = now
            val cueText = if (cue != null) {
                String.format(Locale.US, "(%.1f,%.1f)", cue.x, cue.y)
            } else {
                "none"
            }
            Log.i(
                TAG,
                "balls=${result.balls.size} cue=$cueText aim=" +
                    String.format(Locale.US, "%.1f", result.aimAngleDeg) +
                    " power=" + (result.power?.let { String.format(Locale.US, "%.2f", it) } ?: "sweep") +
                    " moving=${result.moving}"
            )
        }
        if (processedFrames % 30L == 0L) {
            writeDebugBitmap(frame, result)
        }
    }

    private fun sweepCached(
        balls: List<DetectedBall>,
        cueIndex: Int,
        aimDeg: Double,
        sideSpin: Double,
        topSpin: Double
    ): List<SweepLine> {
        var same = sweepCacheResult.isNotEmpty() &&
            sweepCacheCueIndex == cueIndex &&
            sweepCacheBalls.size == balls.size &&
            sweepCacheSideSpin == sideSpin &&
            sweepCacheTopSpin == topSpin &&
            abs(angleDeltaDeg(aimDeg, sweepCacheAimDeg)) < 1.0
        if (same) {
            for (i in balls.indices) {
                val old = sweepCacheBalls[i]
                val cur = balls[i]
                if (hypot(old.x - cur.x, old.y - cur.y) > 2.5) {
                    same = false
                    break
                }
            }
        }
        if (!same) {
            sweepCacheResult = Predictor.powerSweep(
                balls,
                cueIndex,
                aimDeg,
                sideSpin = sideSpin,
                topSpin = topSpin
            )
            sweepCacheBalls = balls.toList()
            sweepCacheCueIndex = cueIndex
            sweepCacheAimDeg = aimDeg
            sweepCacheSideSpin = sideSpin
            sweepCacheTopSpin = topSpin
        }
        return sweepCacheResult
    }

    private fun angleDeltaDeg(a: Double, b: Double): Double {
        if (b.isNaN()) return 999.0
        var d = (a - b) % 360.0
        if (d > 180.0) d -= 360.0
        if (d < -180.0) d += 360.0
        return d
    }

    private fun clearSweepCache() {
        sweepCacheBalls = emptyList()
        sweepCacheCueIndex = -1
        sweepCacheAimDeg = Double.NaN
        sweepCacheSideSpin = Double.NaN
        sweepCacheTopSpin = Double.NaN
        sweepCacheResult = emptyList()
    }

    private fun saveDebugFrameNow() {
        val frame = latestFrame
        if (frame == null) {
            Log.w(TAG, "save debug frame requested but no frame captured yet")
            return
        }
        val det = latestDetection
        if (det != null) {
            writeDebugBitmap(frame, det, logInfo = true)
            return
        }
        try {
            val bmp = Bitmap.createBitmap(frame.pixels, frame.width, frame.height, Bitmap.Config.ARGB_8888)
            val out = File(filesDir, "debug_frame.png")
            FileOutputStream(out).use { stream ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            bmp.recycle()
            Log.i(TAG, "saved debug_frame.png ${frame.width}x${frame.height}")
        } catch (e: Exception) {
            Log.e(TAG, "saving debug_frame.png failed", e)
        }
    }

    private fun writeDebugBitmap(frame: Frame, result: DetectionResult, logInfo: Boolean = false) {
        try {
            val bmp = Bitmap.createBitmap(frame.pixels, frame.width, frame.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            val density = resources.displayMetrics.density
            val keptPaint = Paint().apply {
                color = Color.GREEN
                style = Paint.Style.STROKE
                strokeWidth = 2f * density
                isAntiAlias = true
            }
            val textPaint = Paint().apply {
                color = Color.GREEN
                textSize = 12f * density
                isAntiAlias = true
            }
            // Expected ball radius in full-frame pixels from the quad height.
            val q = result.quad
            var ringPx = 8f * density
            if (q != null && q.size == 8) {
                val qwPx = 0.5 * (
                    hypot((q[2] - q[0]) * frame.width, (q[3] - q[1]) * frame.height) +
                        hypot((q[6] - q[4]) * frame.width, (q[7] - q[5]) * frame.height)
                    )
                val qhPx = 0.5 * (
                    hypot((q[6] - q[0]) * frame.width, (q[7] - q[1]) * frame.height) +
                        hypot((q[2] - q[4]) * frame.width, (q[3] - q[5]) * frame.height)
                    )
                ringPx = (22.5 * (qhPx / 1000.0)).toFloat()
            }
            for (ball in result.balls) {
                val cx = (ball.x / TableGeometry.TABLE_W * frame.width).toFloat()
                val cy = (ball.y / TableGeometry.TABLE_H * frame.height).toFloat()
                canvas.drawCircle(cx, cy, ringPx, keptPaint)
                canvas.drawText(ball.label, cx + ringPx + 2f, cy - ringPx, textPaint)
            }
            val out = File(filesDir, "detect_debug.png")
            FileOutputStream(out).use { stream ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            bmp.recycle()
            if (logInfo) {
                Log.i(TAG, "saved detect_debug.png ${frame.width}x${frame.height}")
            } else {
                Log.d(TAG, "saved detect_debug.png ${frame.width}x${frame.height}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "debug bitmap failed: ${e.message}")
        }
    }

    /** Saves the newest captured frame to filesDir/capture.png for on-device debugging. */
    private fun saveCaptureFrame() {
        val frame = latestFrame
        if (frame == null) {
            Log.w(TAG, "save frame requested but no frame captured yet")
            return
        }
        try {
            val bmp = Bitmap.createBitmap(frame.pixels, frame.width, frame.height, Bitmap.Config.ARGB_8888)
            val out = File(filesDir, "capture.png")
            FileOutputStream(out).use { stream ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            bmp.recycle()
            Log.i(TAG, "saved capture.png ${frame.width}x${frame.height}")
        } catch (e: Exception) {
            Log.e(TAG, "saving capture.png failed", e)
        }
    }

    private fun addOverlay(w: Int, h: Int) {
        if (overlayView != null) return
        val view = OverlayView(this)
        val params = WindowManager.LayoutParams(
            w,
            h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
        try {
            windowManager.addView(view, params)
            overlayView = view
            overlayParams = params
        } catch (e: Exception) {
            Log.e(TAG, "overlay add failed (missing overlay permission?)", e)
        }
    }

    private fun stopCapture() {
        demoTicker?.let { mainHandler.removeCallbacks(it) }
        demoTicker = null
        demoMode = false
        if (running) {
            displayManager.unregisterDisplayListener(displayListener)
        }
        running = false
        OverlayState.serviceRunning = false
        OverlayState.snapshot = null
        imageReader?.setOnImageAvailableListener(null, null)
        virtualDisplay?.release()
        virtualDisplay = null
        try {
            imageReader?.close()
        } catch (_: Exception) {
        }
        imageReader = null
        try {
            mediaProjection?.unregisterCallback(projectionCallback)
            mediaProjection?.stop()
        } catch (_: Exception) {
        }
        mediaProjection = null
        overlayView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        overlayView = null
        overlayParams = null
        try {
            menu?.hide()
        } catch (t: Throwable) {
            Log.w(TAG, "menu hide failed: ${t.message}")
        }
        menu = null
        captureThread?.quitSafely()
        captureThread = null
        captureHandler = null
        Log.i(TAG, "capture stopped")
    }

    companion object {
        private const val TAG = "8BP"
        private const val CHANNEL_ID = "8bp_capture"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_START = "com.uppala.eightbp.action.START"
        const val ACTION_STOP = "com.uppala.eightbp.action.STOP"
        const val ACTION_DEMO = "com.uppala.eightbp.action.DEMO"
        const val ACTION_SAVE_FRAME = "com.uppala.eightbp.action.SAVE_FRAME"
        const val ACTION_SAVE_DEBUG_FRAME = "com.uppala.eightbp.action.SAVE_DEBUG_FRAME"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        const val EXTRA_DELAY_MS = "delay_ms"
        private const val SETTINGS_PREFS = "8bp_settings"
        private const val PREF_POWER = "power"
        private const val PREF_SIDE_SPIN = "side_spin"
        private const val PREF_TOP_SPIN = "top_spin"
    }
}
