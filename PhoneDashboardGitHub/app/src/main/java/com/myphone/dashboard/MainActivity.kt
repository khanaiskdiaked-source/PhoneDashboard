package com.myphone.dashboard

import android.Manifest
import android.app.*
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageStatsManager
import android.content.*
import android.content.pm.PackageManager
import android.hardware.camera2.*
import android.location.*
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.*
import android.provider.*
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import com.google.firebase.database.*
import kotlinx.coroutines.*
import java.net.NetworkInterface
import java.text.SimpleDateFormat
import java.util.*

class MainActivity : AppCompatActivity() {

    private lateinit var phoneRef: DatabaseReference
    private var updateJob: Job? = null
    private lateinit var locationManager: LocationManager
    private val SCREEN_CAPTURE_REQUEST = 1001
    private lateinit var deviceId: String

    private val PERMISSIONS = arrayOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.READ_CALL_LOG,
        Manifest.permission.READ_SMS,
        Manifest.permission.SEND_SMS,
        Manifest.permission.READ_EXTERNAL_STORAGE,
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.ACCESS_WIFI_STATE,
        Manifest.permission.READ_PHONE_STATE
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // Auto generate unique device ID from model + android ID
        val androidId = android.provider.Settings.Secure.getString(
            contentResolver, android.provider.Settings.Secure.ANDROID_ID
        )
        deviceId = (Build.MODEL + "_" + androidId.take(6))
            .replace(" ", "_").replace("-", "_").lowercase()

        // Firebase path = /devices/DEVICE_ID
        phoneRef = FirebaseDatabase.getInstance()
            .getReference("devices/$deviceId")

        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager

        findViewById<TextView>(R.id.tvStatus).text = "✅ Connected"
        findViewById<TextView>(R.id.tvDevice).text = "📱 ${Build.MODEL}"

        // Show setup layout, hide running layout initially
        findViewById<android.view.View>(R.id.setupLayout).visibility = android.view.View.GONE
        findViewById<android.view.View>(R.id.runningLayout).visibility = android.view.View.VISIBLE

        ActivityCompat.requestPermissions(this, PERMISSIONS, 100)
        listenForCommands()

        updateJob = CoroutineScope(Dispatchers.IO).launch {
            while (true) { pushInfo(); delay(10_000) }
        }
    }

    private fun pushInfo() {
        phoneRef.child("info").setValue(mapOf(
            "device"    to Build.MODEL,
            "brand"     to Build.BRAND,
            "deviceId"  to deviceId,
            "ip"        to getIp(),
            "battery"   to getBattery(),
            "storage"   to getStorage(),
            "sims"      to getSimInfo(),
            "time"      to SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()),
            "date"      to SimpleDateFormat("dd MMMM yyyy", Locale.getDefault()).format(Date()),
            "online"    to true,
            "updated"   to System.currentTimeMillis() / 1000
        ))
    }

    private fun getBattery(): Map<String, Any> {
        val i = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val lvl = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) ?: 0
        val scl = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val st = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        return mapOf("level" to (lvl * 100 / scl),
            "status" to if (st == BatteryManager.BATTERY_STATUS_CHARGING ||
                st == BatteryManager.BATTERY_STATUS_FULL) "Charging" else "Discharging")
    }

    private fun getStorage(): Map<String, Any> {
        val s = StatFs(Environment.getExternalStorageDirectory().path)
        val total = s.totalBytes; val free = s.availableBytes; val used = total - free
        return mapOf("total_gb" to "%.1f".format(total/1e9).toDouble(),
            "used_gb" to "%.1f".format(used/1e9).toDouble(),
            "free_gb" to "%.1f".format(free/1e9).toDouble(),
            "percent" to "%.1f".format(used.toDouble()/total*100).toDouble())
    }

    private fun getSimInfo(): Map<String, Any> {
        return try {
            if (ActivityCompat.checkSelfPermission(this, Manifest.permission.READ_PHONE_STATE)
                != PackageManager.PERMISSION_GRANTED)
                return mapOf("sim1_op" to "SIM 1", "sim2_op" to "SIM 2")
            val sm = getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as SubscriptionManager
            val subs = sm.activeSubscriptionInfoList ?: emptyList()
            mapOf(
                "sim1_op"     to (subs.getOrNull(0)?.carrierName?.toString() ?: "No SIM"),
                "sim1_signal" to (if (subs.size >= 1) "Active" else "Empty"),
                "sim2_op"     to (subs.getOrNull(1)?.carrierName?.toString() ?: "No SIM"),
                "sim2_signal" to (if (subs.size >= 2) "Active" else "Empty"),
                "sim_count"   to subs.size
            )
        } catch (e: Exception) {
            mapOf("sim1_op" to "SIM 1", "sim2_op" to "SIM 2")
        }
    }

    private fun getIp(): String {
        try {
            for (intf in NetworkInterface.getNetworkInterfaces())
                for (addr in intf.inetAddresses)
                    if (!addr.isLoopbackAddress && addr is java.net.Inet4Address)
                        return addr.hostAddress ?: "unknown"
        } catch (e: Exception) {}
        return "unknown"
    }

    private fun getVolume(): Map<String, Any> {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        return mapOf("media" to am.getStreamVolume(AudioManager.STREAM_MUSIC),
            "max" to am.getStreamMaxVolume(AudioManager.STREAM_MUSIC))
    }

    private fun listenForCommands() {
        phoneRef.child("command").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snap: DataSnapshot) {
                val cmd = snap.child("type").getValue(String::class.java) ?: return
                val args = snap.child("args")
                when (cmd) {
                    "torch"         -> torch(args.child("state").getValue(String::class.java) ?: "on")
                    "clipboard"     -> clip(args.child("text").getValue(String::class.java) ?: "")
                    "notify"        -> notify(args.child("title").getValue(String::class.java) ?: "Dashboard",
                                             args.child("message").getValue(String::class.java) ?: "")
                    "files"         -> files(args.child("path").getValue(String::class.java) ?: "/sdcard")
                    "location"      -> getLocation()
                    "calllogs"      -> getCallLogs()
                    "sms"           -> getSms()
                    "sendsms"       -> sendSms(args.child("number").getValue(String::class.java) ?: "",
                                              args.child("message").getValue(String::class.java) ?: "")
                    "appusage"      -> getAppUsage()
                    "lockphone"     -> lockPhone()
                    "startmirror"   -> runOnUiThread {
                        // Clear command immediately to prevent re-trigger
                        phoneRef.child("command").removeValue()
                        requestScreenCapture()
                    }
                    "stopmirror"    -> stopScreenMirror()
                    "globalaction"  -> doGlobalAction(args.child("action").getValue(String::class.java) ?: "back")
                }
            }
            override fun onCancelled(e: DatabaseError) {}
        })
    }

    private fun requestScreenCapture() {
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            startActivityForResult(mpm.createScreenCaptureIntent(), SCREEN_CAPTURE_REQUEST)
        } catch (e: Exception) { respond(false, "Error: ${e.message}") }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == SCREEN_CAPTURE_REQUEST && resultCode == RESULT_OK && data != null) {
            // Android 14: MediaProjection token must be used IMMEDIATELY
            // Get projection here in onActivityResult, then pass to service
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
            val projection = mpm.getMediaProjection(resultCode, data)
            
            // Store projection in companion object for service to use
            ScreenshotService.pendingProjection = projection
            ScreenshotService.pendingDeviceId = deviceId
            
            val intent = Intent(this, ScreenshotService::class.java).apply {
                action = ScreenshotService.ACTION_START_DIRECT
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                startForegroundService(intent) else startService(intent)
            respond(true, "Screen mirror shuru!")
        }
    }

    private fun stopScreenMirror() {
        startService(Intent(this, ScreenshotService::class.java).apply {
            action = ScreenshotService.ACTION_STOP
        })
        respond(true, "Mirror band!")
    }

    private fun doGlobalAction(action: String) {
        phoneRef.child("touch_cmd").setValue(mapOf("type" to "global", "action" to action))
        respond(true, "Action: $action")
    }

    private fun getLocation() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
            != PackageManager.PERMISSION_GRANTED) { respond(false, "Location permission nahi"); return }
        try {
            val loc = locationManager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: locationManager.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            if (loc != null) {
                phoneRef.child("location").setValue(mapOf("lat" to loc.latitude, "lng" to loc.longitude,
                    "accuracy" to loc.accuracy, "time" to SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())))
                respond(true, "Location mili!")
            } else {
                locationManager.requestSingleUpdate(LocationManager.NETWORK_PROVIDER, object : LocationListener {
                    override fun onLocationChanged(l: Location) {
                        phoneRef.child("location").setValue(mapOf("lat" to l.latitude, "lng" to l.longitude,
                            "accuracy" to l.accuracy, "time" to SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())))
                        respond(true, "Location mili!")
                    }
                    override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
                }, null)
            }
        } catch (e: Exception) { respond(false, "Error: ${e.message}") }
    }

    private fun getCallLogs() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.READ_CALL_LOG)
            != PackageManager.PERMISSION_GRANTED) { respond(false, "Permission nahi"); return }
        try {
            val logs = mutableListOf<Map<String, Any>>()
            contentResolver.query(CallLog.Calls.CONTENT_URI, null, null, null,
                "${CallLog.Calls.DATE} DESC")?.use {
                var c = 0
                while (it.moveToNext() && c < 30) {
                    val type = when (it.getInt(it.getColumnIndexOrThrow(CallLog.Calls.TYPE))) {
                        CallLog.Calls.INCOMING_TYPE -> "Incoming"
                        CallLog.Calls.OUTGOING_TYPE -> "Outgoing"
                        CallLog.Calls.MISSED_TYPE -> "Missed"
                        else -> "Unknown"
                    }
                    logs.add(mapOf("number" to (it.getString(it.getColumnIndexOrThrow(CallLog.Calls.NUMBER)) ?: "Unknown"),
                        "type" to type, "duration" to "${it.getLong(it.getColumnIndexOrThrow(CallLog.Calls.DURATION))}s",
                        "date" to SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
                            .format(Date(it.getLong(it.getColumnIndexOrThrow(CallLog.Calls.DATE))))))
                    c++
                }
            }
            phoneRef.child("calllogs").setValue(logs)
            respond(true, "${logs.size} logs mili!")
        } catch (e: Exception) { respond(false, "Error: ${e.message}") }
    }

    private fun getSms() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.READ_SMS)
            != PackageManager.PERMISSION_GRANTED) { respond(false, "Permission nahi"); return }
        try {
            val list = mutableListOf<Map<String, Any>>()
            contentResolver.query(Uri.parse("content://sms/inbox"), null, null, null, "date DESC")?.use {
                var c = 0
                while (it.moveToNext() && c < 30) {
                    list.add(mapOf("from" to (it.getString(it.getColumnIndexOrThrow("address")) ?: "Unknown"),
                        "body" to (it.getString(it.getColumnIndexOrThrow("body")) ?: ""),
                        "date" to SimpleDateFormat("dd MMM, HH:mm", Locale.getDefault())
                            .format(Date(it.getLong(it.getColumnIndexOrThrow("date"))))))
                    c++
                }
            }
            phoneRef.child("sms").setValue(list)
            respond(true, "${list.size} SMS mili!")
        } catch (e: Exception) { respond(false, "Error: ${e.message}") }
    }

    private fun sendSms(number: String, message: String) {
        if (number.isEmpty() || message.isEmpty()) { respond(false, "Number ya message khali"); return }
        try {
            val smsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                getSystemService(SmsManager::class.java)
            else @Suppress("DEPRECATION") SmsManager.getDefault()
            smsManager.sendTextMessage(number, null, message, null, null)
            respond(true, "$number ko SMS bheja!")
        } catch (e: Exception) { respond(false, "Error: ${e.message}") }
    }

    private fun getAppUsage() {
        try {
            val usm = getSystemService("usagestats") as UsageStatsManager
            val end = System.currentTimeMillis(); val start = end - 24 * 60 * 60 * 1000L
            val pm = packageManager
            val list = usm.queryUsageStats(UsageStatsManager.INTERVAL_DAILY, start, end)
                .filter { it.totalTimeInForeground > 0 }
                .sortedByDescending { it.totalTimeInForeground }.take(15)
                .map { s ->
                    val name = try { pm.getApplicationLabel(pm.getApplicationInfo(s.packageName, 0)).toString() }
                               catch (e: Exception) { s.packageName }
                    mapOf("app" to name, "minutes" to s.totalTimeInForeground / 60000,
                          "display" to "${s.totalTimeInForeground / 60000}m")
                }
            phoneRef.child("appusage").setValue(list)
            respond(true, "App usage mili!")
        } catch (e: Exception) { respond(false, "Error: ${e.message}") }
    }

    private fun lockPhone() {
        try {
            val dpm = getSystemService(DEVICE_POLICY_SERVICE) as DevicePolicyManager
            val admin = ComponentName(this, DeviceAdminReceiver::class.java)
            if (dpm.isAdminActive(admin)) { dpm.lockNow(); respond(true, "Phone lock!") }
            else respond(false, "Device Admin enable karo")
        } catch (e: Exception) { respond(false, "Error: ${e.message}") }
    }

    private fun torch(state: String) {
        try {
            val cm = getSystemService(CAMERA_SERVICE) as CameraManager
            cm.setTorchMode(cm.cameraIdList[0], state == "on")
            respond(true, "Torch $state!")
        } catch (e: Exception) { respond(false, e.message ?: "Error") }
    }

    private fun clip(text: String) {
        runOnUiThread {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("dash", text))
            respond(true, "Clipboard set!")
        }
    }

    private fun notify(title: String, msg: String) {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            nm.createNotificationChannel(NotificationChannel("dash", "Dashboard", NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(1001, Notification.Builder(this, "dash").setContentTitle(title).setContentText(msg)
            .setSmallIcon(android.R.drawable.ic_dialog_info).build())
        respond(true, "Notification bheji!")
    }

    private fun files(path: String) {
        try {
            val list = java.io.File(path).listFiles()?.take(40)?.map {
                mapOf("name" to it.name, "type" to if (it.isDirectory) "folder" else "file",
                    "size_kb" to if (it.isFile) "%.1f".format(it.length()/1024.0).toDouble() else 0.0,
                    "modified" to SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(it.lastModified())))
            } ?: emptyList()
            phoneRef.child("files").setValue(mapOf("path" to path, "list" to list))
            respond(true, "Files bheji!")
        } catch (e: Exception) { respond(false, e.message ?: "Error") }
    }

    private fun respond(ok: Boolean, msg: String) {
        phoneRef.child("response").setValue(mapOf("success" to ok, "msg" to msg,
            "ts" to System.currentTimeMillis() / 1000))
        phoneRef.child("command").removeValue()
    }

    override fun onDestroy() {
        super.onDestroy()
        updateJob?.cancel()
        // Mark offline
        phoneRef.child("info/online").setValue(false)
    }
}
