package com.example.screen_cast

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs

class RemoteControlService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: RemoteControlService? = null
    }

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    @Suppress("DEPRECATION")
    private fun realMetrics(): DisplayMetrics {
        val m = DisplayMetrics()
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(m)
        return m
    }

    /** pts: [x(0..1), y(0..1), t(ms)] */
    fun gesture(pts: List<FloatArray>): Boolean {
        if (pts.isEmpty()) return false
        val m = realMetrics()
        val w = m.widthPixels.toFloat()
        val h = m.heightPixels.toFloat()
        fun px(v: Float) = v.coerceIn(0f, 1f) * (w - 2f) + 1f
        fun py(v: Float) = v.coerceIn(0f, 1f) * (h - 2f) + 1f

        val x0 = px(pts[0][0])
        val y0 = py(pts[0][1])
        var moved = false
        for (i in 1 until pts.size) {
            if (abs(px(pts[i][0]) - x0) > 12f || abs(py(pts[i][1]) - y0) > 12f) {
                moved = true
                break
            }
        }
        val path = Path()
        path.moveTo(x0, y0)
        if (moved) {
            for (i in 1 until pts.size) path.lineTo(px(pts[i][0]), py(pts[i][1]))
        }
        val rawDur = (pts.last()[2] - pts.first()[2]).toLong()
        val dur = if (moved) rawDur.coerceIn(80L, 5000L) else rawDur.coerceIn(50L, 3000L)

        Handler(Looper.getMainLooper()).post {
            try {
                val g = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, dur))
                    .build()
                dispatchGesture(g, null, null)
            } catch (e: Exception) {
            }
        }
        return true
    }

    fun act(a: String): Boolean = when (a) {
        "back" -> performGlobalAction(GLOBAL_ACTION_BACK)
        "home" -> performGlobalAction(GLOBAL_ACTION_HOME)
        "recents" -> performGlobalAction(GLOBAL_ACTION_RECENTS)
        else -> false
    }

    fun typeText(add: String, del: Boolean): Boolean {
        try {
            val root = rootInActiveWindow ?: return false
            val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
            var cur = node.text?.toString() ?: ""
            if (Build.VERSION.SDK_INT >= 26 && node.isShowingHintText) cur = ""
            val nt = if (del) cur.dropLast(1) else cur + add
            val args = Bundle()
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, nt)
            return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        } catch (e: Exception) {
            return false
        }
    }

    fun pressEnter(): Boolean {
        try {
            val root = rootInActiveWindow ?: return false
            val node = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
            if (Build.VERSION.SDK_INT >= 30 &&
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            ) return true
            if (node.isMultiLine) return typeText("\n", false)
            return false
        } catch (e: Exception) {
            return false
        }
    }
}
