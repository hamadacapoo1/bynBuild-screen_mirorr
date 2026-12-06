package com.example.screen_cast

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class RemoteControlService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: RemoteControlService? = null

        /** auto | land | port */
        @Volatile
        var rotMode = "auto"
    }

    override fun onServiceConnected() {
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        try { applyOrientation("auto") } catch (e: Exception) {}
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        try { applyOrientation("auto") } catch (e: Exception) {}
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

    private fun searchEditable(n: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
        if (n == null || depth > 40) return null
        if (n.isEditable && (n.isFocused || n.isAccessibilityFocused)) return n
        for (i in 0 until n.childCount) {
            val c = searchEditable(n.getChild(i), depth + 1)
            if (c != null) return c
        }
        return null
    }

    /** Finds the text field that currently has input focus, trying several ways. */
    private fun findInput(): AccessibilityNodeInfo? {
        try {
            val f = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (f != null) return f
        } catch (e: Exception) {
        }
        try {
            for (w in windows) {
                val f = w.root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                if (f != null) return f
            }
        } catch (e: Exception) {
        }
        try {
            val r = rootInActiveWindow
            if (r != null) return searchEditable(r, 0)
        } catch (e: Exception) {
        }
        return null
    }

    fun hasInput(): Boolean = findInput() != null

    private fun pasteFallback(node: AccessibilityNodeInfo, add: String): Boolean {
        return try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("t", add))
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        } catch (e: Exception) {
            false
        }
    }

    /** Types [add] at the cursor, or deletes the character before the cursor / the selection. */
    fun typeText(add: String, del: Boolean): Boolean {
        try {
            val node = findInput() ?: return false
            var cur = node.text?.toString() ?: ""
            if (Build.VERSION.SDK_INT >= 26 && node.isShowingHintText) cur = ""
            var s = node.textSelectionStart
            var e = node.textSelectionEnd
            if (s < 0 || e < 0 || s > cur.length || e > cur.length) {
                s = cur.length
                e = cur.length
            }
            if (s > e) {
                val t = s
                s = e
                e = t
            }
            val nt: String
            val pos: Int
            if (del) {
                if (s != e) {
                    nt = cur.substring(0, s) + cur.substring(e)
                    pos = s
                } else if (s > 0) {
                    val n = if (s >= 2 && Character.isLowSurrogate(cur[s - 1]) &&
                        Character.isHighSurrogate(cur[s - 2])) 2 else 1
                    nt = cur.substring(0, s - n) + cur.substring(e)
                    pos = s - n
                } else {
                    return true
                }
            } else {
                nt = cur.substring(0, s) + add + cur.substring(e)
                pos = s + add.length
            }
            val args = Bundle()
            args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, nt)
            var ok = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            if (ok) {
                try {
                    val sel = Bundle()
                    sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, pos)
                    sel.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, pos)
                    node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, sel)
                } catch (x: Exception) {
                }
            } else if (!del) {
                ok = pasteFallback(node, add)
            }
            return ok
        } catch (e: Exception) {
            return false
        }
    }

    fun pressEnter(): Boolean {
        try {
            val node = findInput() ?: return false
            if (Build.VERSION.SDK_INT >= 30 &&
                node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
            ) return true
            if (node.isMultiLine) return typeText("\n", false)
            return false
        } catch (e: Exception) {
            return false
        }
    }

    // ---- screen rotation: a tiny invisible overlay that forces the orientation ----
    private var orientationOverlay: View? = null

    private fun applyOrientation(mode: String): Boolean {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val old = orientationOverlay
        if (old != null) {
            try { wm.removeView(old) } catch (e: Exception) {}
            orientationOverlay = null
        }
        rotMode = "auto"
        if (mode != "land" && mode != "port") return true
        val lp = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.screenOrientation = if (mode == "land")
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        else
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val v = View(this)
        wm.addView(v, lp)
        orientationOverlay = v
        rotMode = mode
        return true
    }

    /** mode: "land", "port" or "auto" (release the lock). */
    fun setOrientation(mode: String): Boolean {
        var ok = false
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                ok = applyOrientation(mode)
            } catch (e: Exception) {
                ok = false
            }
            latch.countDown()
        }
        latch.await(1500L, TimeUnit.MILLISECONDS)
        return ok
    }
}
