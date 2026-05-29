package com.myphone.dashboard

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.view.accessibility.AccessibilityEvent
import com.google.firebase.database.*

class TouchAccessibilityService : AccessibilityService() {

    private val phoneRef = FirebaseDatabase.getInstance().getReference("phone")
    private var touchListener: ValueEventListener? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        phoneRef.child("touch_status").setValue("connected")
        listenForTouchCommands()
    }

    private fun listenForTouchCommands() {
        touchListener = object : ValueEventListener {
            override fun onDataChange(snap: DataSnapshot) {
                val x     = snap.child("x").getValue(Float::class.java) ?: return
                val y     = snap.child("y").getValue(Float::class.java) ?: return
                val type  = snap.child("type").getValue(String::class.java) ?: "tap"
                val x2    = snap.child("x2").getValue(Float::class.java)
                val y2    = snap.child("y2").getValue(Float::class.java)

                when (type) {
                    "tap"    -> performTap(x, y)
                    "swipe"  -> if (x2 != null && y2 != null) performSwipe(x, y, x2, y2)
                    "back"   -> performGlobalAction(GLOBAL_ACTION_BACK)
                    "home"   -> performGlobalAction(GLOBAL_ACTION_HOME)
                    "recent" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
                }
                // Clear after executing
                snap.ref.removeValue()
            }
            override fun onCancelled(e: DatabaseError) {}
        }
        phoneRef.child("touch_cmd").addValueEventListener(touchListener!!)
    }

    private fun performTap(x: Float, y: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val path = Path().apply { moveTo(x, y) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 100)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        }
    }

    private fun performSwipe(x1: Float, y1: Float, x2: Float, y2: Float) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            val path = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
            val stroke = GestureDescription.StrokeDescription(path, 0, 300)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        touchListener?.let { phoneRef.child("touch_cmd").removeEventListener(it) }
        phoneRef.child("touch_status").setValue("disconnected")
    }
}
