package com.myphone.dashboard

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.media.projection.MediaProjectionManager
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
    private var deviceId = "device1"
    private lateinit var errorRef: com.google.firebase.database.DatabaseReference

    companion object {
        const val ACTION_START = "START_SCREENSHOT"
        const val ACTION_STOP  = "STOP_SCREENSHOT"
        const val EXTRA_CODE   = "result_code"
        const val EXTRA_DATA   = "result_data"
        var isRunning = false
    }

    private fun reportError(msg: String) {
        try {
            errorRef.setValue(mapOf("error" to msg, "ts" to System.currentTimeMillis() / 1000))
        } catch (e: Exception) {}
    }

    private fun reportStatus(msg: String) {
        try {
            errorRef.setValue(mapOf("status" to msg, "ts" to System.currentTimeMillis() / 1000))
        } catch (e: Exception) {}
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        
        val notif = Notification.Builder(this, "screen")
            .setContentTitle("Phone Dashboard")
            .setContentText("Screen mirror active")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(2001, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            } else {
                startForeground(2001, notif)
            }
        } catch (e: Exception) {
            try { startForeground(2001, notif) } catch (e2: Exception) {}
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        deviceId = intent?.getStringExtra("device_id") ?: "device1"
        errorRef = FirebaseDatabase.getInstance().getReference("devices/$deviceId/mirror_log")

        if (intent?.action == ACTION_START) {
            val code = intent.getIntExtra(EXTRA_CODE, -1)
            @Suppress("DEPRECATION")
            val data: Intent? = intent.getParcelableExtra(EXTRA_DATA)

            if (code == -1) { reportError("❌ Result code invalid: $code"); stopSelf(); return START_NOT_STICKY }
            if (data == null) { reportError("❌ Intent data null hai"); stopSelf(); return START_NOT_STICKY }

            reportStatus("⏳ Service shuru ho rahi hai...")
            startCapture(code, data)

        } else if (intent?.action == ACTION_STOP) {
            stopCapture(); stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        try {
            reportStatus("⏳ MediaProjection le raha hai...")
            isRunning = true

            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpm.getMediaProjection(resultCode, data)

            if (projection == null) {
                reportError("❌ MediaProjection null — permission deny hui ya token expire hua")
                isRunning = false; return
            }

            reportStatus("⏳ VirtualDisplay bana raha hai...")

            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getMetrics(metrics)

            val w = metrics.widthPixels / 3
            val h = metrics.heightPixels / 3

            imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
            projection.createVirtualDisplay("SC", w, h, metrics.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader!!.surface, null, null)

            reportStatus("✅ Capture shuru! Frames aa rahe hain...")

            job = CoroutineScope(Dispatchers.IO).launch {
                delay(500)
                var frameCount = 0
                while (isRunning) {
                    val sent = sendFrame()
                    if (sent) {
                        frameCount++
                        if (frameCount == 1) reportStatus("✅ Pehla frame bheja! Screen dikh rahi hai.")
                    }
                    delay(200)
                }
            }
        } catch (e: Exception) {
            reportError("❌ Crash: ${e.javaClass.simpleName}: ${e.message}")
            isRunning = false
        }
    }

    private fun sendFrame(): Boolean {
        return try {
            val img = imageReader?.acquireLatestImage() ?: return false
            val p = img.planes[0]
            val pad = p.rowStride - p.pixelStride * img.width
            val bmp = Bitmap.createBitmap(img.width + pad / p.pixelStride, img.height, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(p.buffer)
            img.close()
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 30, out)
            bmp.recycle()
            FirebaseDatabase.getInstance().getReference("devices/$deviceId/screenshot")
                .setValue(mapOf("data" to Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP),
                    "ts" to System.currentTimeMillis() / 1000))
            true
        } catch (e: Exception) { false }
    }

    private fun stopCapture() {
        isRunning = false; job?.cancel()
        try { imageReader?.close() } catch (e: Exception) {}
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel("screen", "Screen Mirror", NotificationManager.IMPORTANCE_LOW))
    }

    override fun onBind(intent: Intent?) = null
    override fun onDestroy() { super.onDestroy(); stopCapture() }
}
