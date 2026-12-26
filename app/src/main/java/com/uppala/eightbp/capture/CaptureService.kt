package com.uppala.eightbp.capture

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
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
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import com.uppala.eightbp.MainActivity
import com.uppala.eightbp.overlay.OverlayState
import com.uppala.eightbp.overlay.OverlayView

/**
 * Foreground service that mirrors the display through MediaProjection, decodes frames from
 * an ImageReader, and keeps a full-screen touch-through overlay alive.
 */
class CaptureService : Service() {

    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var overlayView: OverlayView? = null
    private var overlayParams: WindowManager.LayoutParams? = null

    @Volatile private var running = false
    @Volatile private var frameWidth = 0
    @Volatile private var frameHeight = 0
    private var latestFrame: IntArray? = null
    @Volatile private var latestFrameStamp = 0L
    private var frameCount = 0L

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TAG, "projection stopped")
            stopSelf()
        }
    }

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                startForegroundCompat()
                startCapture(intent.getIntExtra(EXTRA_RESULT_CODE, 0), intent)
            }
            ACTION_STOP -> {
                stopCapture()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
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
        val token = data.getParcelableExtra<Intent>(EXTRA_RESULT_DATA) ?: data.getParcelableExtra(EXTRA_RESULT_DATA)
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

        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        val dpi = resources.displayMetrics.densityDpi
        frameWidth = w
        frameHeight = h

        addOverlay(w, h)
        createReaderAndDisplay(projection, w, h, dpi)
        running = true
        Log.i(TAG, "capture started ${w}x${h}")
    }

    private fun createReaderAndDisplay(projection: MediaProjection, w: Int, h: Int, dpi: Int) {
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ r ->
            val frame = readLatestFrame(r) ?: return@setOnImageAvailableListener
            onFrame(frame.pixels, frame.width, frame.height)
        }, captureHandler)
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

    private data class Frame(val pixels: IntArray, val width: Int, val height: Int)

    /**
     * Converts the newest RGBA_8888 Image to ARGB IntArray, copying row by row so rowStride
     * padding is skipped.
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
            val rowBytes = w * pixelStride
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
                if (rowBytes <= 0) break
            }
            return Frame(out, w, h)
        } catch (e: Exception) {
            Log.w(TAG, "frame read failed: ${e.message}")
            return null
        } finally {
            image?.close()
        }
    }

    private fun onFrame(pixels: IntArray, w: Int, h: Int) {
        latestFrame = pixels
        latestFrameStamp = System.currentTimeMillis()
        frameWidth = w
        frameHeight = h
        frameCount++
        OverlayState.frameCount = frameCount
        if (frameCount <= 3L || frameCount % 60L == 0L) {
            Log.i(TAG, "frames=$frameCount ${w}x${h}")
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
        windowManager.addView(view, params)
        overlayView = view
        overlayParams = params
    }

    private fun stopCapture() {
        if (!running && virtualDisplay == null && imageReader == null && overlayView == null) return
        running = false
        imageReader?.setOnImageAvailableListener(null, null)
        virtualDisplay?.release()
        virtualDisplay = null
        imageReader?.close()
        imageReader = null
        mediaProjection?.unregisterCallback(projectionCallback)
        mediaProjection?.stop()
        mediaProjection = null
        overlayView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Exception) {
            }
        }
        overlayView = null
        overlayParams = null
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
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
    }
}
