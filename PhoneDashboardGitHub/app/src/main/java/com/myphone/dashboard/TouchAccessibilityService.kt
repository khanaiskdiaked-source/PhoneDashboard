package com.myphone.dashboard

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import com.google.firebase.database.*

class TouchAccessibilityService : AccessibilityService() {

    private var touchListener: ValueEventListener? = null
    private var touchRef: DatabaseReference? = null
    private var statusRef: DatabaseReference? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        val prefs = getSharedPreferences("dashboard", Context.MODE_PRIVATE)
        val deviceId = prefs.getString("device_id", null) ?: return

        statusRef = FirebaseDatabase.getInstance()
            .getReference("devices/$deviceId/touch_status")
        statusRef?.setValue("connected")

        touchRef = FirebaseDatabase.getInstance()
            .getReference("devices/$deviceId/touch_cmd")

        touchListener = object : ValueEventListener {
            override fun onDataChange(snap: DataSnapshot) {
                val type   = snap.child("type").getValue(String::class.java) ?: return
                val x      = snap.child("x").getValue(Double::class.java)?.toFloat() ?: 0f
                val y      = snap.child("y").getValue(Double::class.java)?.toFloat() ?: 0f
                val x2     = snap.child("x2").getValue(Double::class.java)?.toFloat()
                val y2     = snap.child("y2").getValue(Double::class.java)?.toFloat()
                val action = snap.child("action").getValue(String::class.java)

                when (type) {
                    "tap"    -> performTap(x, y)
                    "swipe"  -> if (x2 != null && y2 != null) performSwipe(x, y, x2, y2)
                    "global" -> when (action) {
                        "back"   -> performGlobalAction(GLOBAL_ACTION_BACK)
                        "home"   -> performGlobalAction(GLOBAL_ACTION_HOME)
                        "recent" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                    }
                }
                snap.ref.removeValue()
            }
            override fun onCancelled(e: DatabaseError) {}
        }
        touchRef?.addValueEventListener(touchListener!!)
    }

    private fun performTap(x: Float, y: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 100)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }
    }

    private fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 400)
            dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        touchListener?.let { touchRef?.removeEventListener(it) }
        statusRef?.setValue("disconnected")
    }
}
