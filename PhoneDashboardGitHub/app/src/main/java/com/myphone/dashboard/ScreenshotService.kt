package com.myphone.dashboard

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.*
import android.util.Base64
import android.util.DisplayMetrics
import android.view.WindowManager
import com.google.firebase.database.FirebaseDatabase
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream

class ScreenshotService : Service() {

    private var imageReader: ImageReader? = null
    private var job: Job? = null

    companion object {
        const val ACTION_START        = "START_SCREENSHOT"
        const val ACTION_START_DIRECT = "START_SCREENSHOT_DIRECT"
        const val ACTION_STOP         = "STOP_SCREENSHOT"
        const val EXTRA_CODE          = "result_code"
        const val EXTRA_DATA          = "result_data"
        var isRunning = false

        // MediaProjection passed directly from MainActivity
        var pendingProjection: MediaProjection? = null
        var pendingDeviceId: String = "device1"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        val notif = Notification.Builder(this, "screen")
            .setContentTitle("Phone Dashboard")
            .setContentText("Screen mirror active")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(2001, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(2001, notif)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_DIRECT -> {
                // Use the projection that was set in MainActivity.onActivityResult
                val projection = pendingProjection
                val deviceId   = pendingDeviceId
                if (projection != null) {
                    pendingProjection = null
                    startCapture(projection, deviceId)
                } else {
                    stopSelf()
                }
            }
            ACTION_STOP -> {
                stopCapture()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startCapture(projection: MediaProjection, deviceId: String) {
        try {
            isRunning = true

            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager)
                .defaultDisplay.getMetrics(metrics)

            val w = metrics.widthPixels / 3
            val h = metrics.heightPixels / 3

            imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)

            projection.createVirtualDisplay(
                "ScreenCapture", w, h, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader!!.surface, null, null
            )

            job = CoroutineScope(Dispatchers.IO).launch {
                delay(300)
                while (isRunning) {
                    sendFrame(deviceId)
                    delay(200)
                }
            }
        } catch (e: Exception) {
            isRunning = false
        }
    }

    private fun sendFrame(deviceId: String) {
        try {
            val img = imageReader?.acquireLatestImage() ?: return
            val p   = img.planes[0]
            val pad = p.rowStride - p.pixelStride * img.width
            val bmp = Bitmap.createBitmap(
                img.width + pad / p.pixelStride, img.height, Bitmap.Config.ARGB_8888
            )
            bmp.copyPixelsFromBuffer(p.buffer)
            img.close()

            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 30, out)
            bmp.recycle()

            FirebaseDatabase.getInstance()
                .getReference("devices/$deviceId/screenshot")
                .setValue(mapOf(
                    "data" to Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP),
                    "ts"   to System.currentTimeMillis() / 1000
                ))
        } catch (e: Exception) {}
    }

    private fun stopCapture() {
        isRunning = false
        job?.cancel()
        try { imageReader?.close() } catch (e: Exception) {}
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
