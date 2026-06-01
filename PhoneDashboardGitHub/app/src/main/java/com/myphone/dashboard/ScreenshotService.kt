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
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream

class ScreenshotService : Service() {

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var job: Job? = null
    private var deviceId = "device1"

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
        val notif = Notification.Builder(this, "screen")
            .setContentTitle("Phone Dashboard")
            .setContentText("Screen mirror active")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .build()
        startForeground(2001, notif)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                deviceId = intent.getStringExtra("device_id") ?: "device1"
                val code = intent.getIntExtra(EXTRA_CODE, -1)
                val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                else
                    @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DATA)

                if (code != -1 && data != null) {
                    Handler(Looper.getMainLooper()).post {
                        startCapture(code, data)
                    }
                }
            }
            ACTION_STOP -> {
                stopCapture()
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent) {
        try {
            isRunning = true

            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            mediaProjection = mpm.getMediaProjection(resultCode, data)

            if (mediaProjection == null) {
                isRunning = false
                logError("mediaProjection null — getMediaProjection failed. resultCode=$resultCode")
                return
            }

            // Register callback to handle projection stop (Android 14+)
            if (Build.VERSION.SDK_INT >= 34) {
                mediaProjection?.registerCallback(object : MediaProjection.Callback() {
                    override fun onStop() {
                        stopCapture()
                    }
                }, Handler(Looper.getMainLooper()))
            }

            val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val metrics = DisplayMetrics()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = wm.currentWindowMetrics.bounds
                metrics.widthPixels  = bounds.width()
                metrics.heightPixels = bounds.height()
                metrics.densityDpi   = resources.displayMetrics.densityDpi
            } else {
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getMetrics(metrics)
            }

            val width  = metrics.widthPixels / 2
            val height = metrics.heightPixels / 2
            val dpi    = metrics.densityDpi

            imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 3)

            virtualDisplay = mediaProjection?.createVirtualDisplay(
                "ScreenCapture", width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface, null, null
            )

            // Start sending frames
            job = CoroutineScope(Dispatchers.IO).launch {
                delay(500) // Wait for first frame
                while (isRunning) {
                    takeScreenshot()
                    delay(200)
                }
            }

        } catch (e: Exception) {
            isRunning = false
            logError("startCapture: ${e.javaClass.simpleName} — ${e.message}")
        }
    }

    private fun takeScreenshot() {
        try {
            val image = imageReader?.acquireLatestImage() ?: return
            val planes = image.planes
            val buffer = planes[0].buffer
            val pixelStride = planes[0].pixelStride
            val rowStride   = planes[0].rowStride
            val rowPadding  = rowStride - pixelStride * image.width

            val w = image.width + rowPadding / pixelStride
            val h = image.height

            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bitmap.copyPixelsFromBuffer(buffer)
            image.close()

            // Crop extra row padding — warna black strip aata hai right side mein
            val cropped = if (w > image.width)
                Bitmap.createBitmap(bitmap, 0, 0, image.width, image.height)
            else bitmap

            val out = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, 45, out)
            if (cropped != bitmap) cropped.recycle()
            bitmap.recycle()

            val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)

            FirebaseDatabase.getInstance()
                .getReference("devices/$deviceId/screenshot")
                .setValue(mapOf(
                    "data" to b64,
                    "ts"   to System.currentTimeMillis() / 1000
                ))

        } catch (e: Exception) {
            logError("takeScreenshot: ${e.javaClass.simpleName} — ${e.message}")
        }
    }

    private fun stopCapture() {
        isRunning = false
        job?.cancel()
        try { virtualDisplay?.release() } catch (e: Exception) {}
        try { imageReader?.close() }      catch (e: Exception) {}
        try { mediaProjection?.stop() }   catch (e: Exception) {}
        FirebaseDatabase.getInstance()
            .getReference("devices/$deviceId/screenshot")
            .removeValue()
    }

    private fun logError(msg: String) {
        FirebaseDatabase.getInstance()
            .getReference("devices/$deviceId/mirror_error")
            .setValue(mapOf(
                "msg" to msg,
                "ts"  to System.currentTimeMillis() / 1000
            ))
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(
                "screen", "Screen Mirror", NotificationManager.IMPORTANCE_LOW))
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onDestroy() {
        super.onDestroy()
        stopCapture()
    }
}
