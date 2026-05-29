package com.myphone.dashboard

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import android.util.Base64
import android.util.DisplayMetrics
import android.view.WindowManager
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream

class ScreenshotService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var job: Job? = null
    private var deviceId = "device1"
    private var lastFrameHash = 0

    companion object {
        const val ACTION_START = "START_SCREENSHOT"
        const val ACTION_STOP  = "STOP_SCREENSHOT"
        const val EXTRA_CODE   = "result_code"
        const val EXTRA_DATA   = "result_data"
        var isRunning = false
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(2001, Notification.Builder(this, "screen")
            .setContentTitle("Phone Dashboard")
            .setContentText("Screen mirror active")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                deviceId = intent.getStringExtra("device_id") ?: "device1"
                val code = intent.getIntExtra(EXTRA_CODE, -1)
                val data = intent.getParcelableExtra<Intent>(EXTRA_DATA)
                if (code != -1 && data != null) startCapture(code, data)
            }
            ACTION_STOP -> { stopCapture(); stopSelf() }
        }
        return START_NOT_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        isRunning = true
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpm.getMediaProjection(resultCode, data)

        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getMetrics(metrics)

        // Small size = fast transfer
        val width  = metrics.widthPixels / 3
        val height = metrics.heightPixels / 3

        // ImageReader with more buffer for speed
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "Capture", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface, null, null
        )

        job = CoroutineScope(Dispatchers.IO).launch {
            while (isRunning) {
                takeScreenshot()
                delay(100) // 100ms = ~10 frames per second
            }
        }
    }

    private fun takeScreenshot() {
        try {
            val image = imageReader?.acquireLatestImage() ?: return
            val planes = image.planes
            val buffer = planes[0].buffer
            val rowPadding = planes[0].rowStride - planes[0].pixelStride * image.width

            val bitmap = Bitmap.createBitmap(
                image.width + rowPadding / planes[0].pixelStride,
                image.height, Bitmap.Config.ARGB_8888
            )
            bitmap.copyPixelsFromBuffer(buffer)
            image.close()

            // Check if frame changed (skip duplicate frames)
            val frameHash = bitmap.hashCode()
            if (frameHash == lastFrameHash) {
                bitmap.recycle()
                return
            }
            lastFrameHash = frameHash

            // Low quality = fast upload
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 25, out)
            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            bitmap.recycle()

            // Firebase mein bhejo
            FirebaseDatabase.getInstance()
                .getReference("devices/$deviceId/screenshot")
                .setValue(mapOf(
                    "data" to b64,
                    "ts"   to System.currentTimeMillis() / 1000,
                    "w"    to image.width,
                    "h"    to image.height
                ))

        } catch (e: Exception) { /* ignore */ }
    }

    private fun stopCapture() {
        isRunning = false
        job?.cancel()
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        FirebaseDatabase.getInstance()
            .getReference("devices/$deviceId/screenshot")
            .removeValue()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(
                    "screen", "Screen Mirror", NotificationManager.IMPORTANCE_LOW))
        }
    }

    override fun onBind(intent: Intent?) = null
    override fun onDestroy() { super.onDestroy(); stopCapture() }
}
