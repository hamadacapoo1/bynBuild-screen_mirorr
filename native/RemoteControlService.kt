package com.example.screen_cast

import android.accessibilityservice.AccessibilityService
import android.annotation.TargetApi
import android.os.SystemClock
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

    private fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean =
        gesture(listOf(floatArrayOf(x1, y1, 0f), floatArrayOf(x2, y2, ms.toFloat())))

    private fun moveCursor(k: String): Boolean {
        return try {
            val node = findInput() ?: return false
            var cur = node.text?.toString() ?: ""
            if (Build.VERSION.SDK_INT >= 26 && node.isShowingHintText) cur = ""
            var e = node.textSelectionEnd
            if (e < 0 || e > cur.length) e = cur.length
            val np = when (k) {
                "l" -> (e - 1).coerceAtLeast(0)
                "r" -> (e + 1).coerceAtMost(cur.length)
                "h" -> 0
                else -> cur.length
            }
            val b = Bundle()
            b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, np)
            b.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, np)
            node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, b)
        } catch (x: Exception) {
            false
        }
    }

    /**
     * أسهم/Page/Home/End من كيبورد التلفزيون:
     * جوه خانة كتابة (يمين/شمال/Home/End) بتحرّك المؤشر، وغير كده بتعمل تمرير للشاشة.
     */
    fun arrowKey(k: String): Boolean {
        val horizontal = k == "l" || k == "r" || k == "h" || k == "e"
        if (horizontal && findInput() != null) return moveCursor(k)
        return when (k) {
            "u" -> swipe(0.5f, 0.35f, 0.5f, 0.65f, 220L)
            "d" -> swipe(0.5f, 0.65f, 0.5f, 0.35f, 220L)
            "U" -> swipe(0.5f, 0.2f, 0.5f, 0.8f, 260L)
            "D" -> swipe(0.5f, 0.8f, 0.5f, 0.2f, 260L)
            "l" -> swipe(0.35f, 0.5f, 0.65f, 0.5f, 220L)
            "r" -> swipe(0.65f, 0.5f, 0.35f, 0.5f, 220L)
            else -> true
        }
    }

    /** ضغطة مطولة (بتفتح القوايم/الخيارات) عند أول نقطة في pts. */
    fun longPress(pts: List<FloatArray>): Boolean {
        if (pts.isEmpty()) return false
        val m = realMetrics()
        val x = pts[0][0].coerceIn(0f, 1f) * (m.widthPixels - 2f) + 1f
        val y = pts[0][1].coerceIn(0f, 1f) * (m.heightPixels - 2f) + 1f
        val path = Path()
        path.moveTo(x, y)
        Handler(Looper.getMainLooper()).post {
            try {
                val g = GestureDescription.Builder()
                    .addStroke(GestureDescription.StrokeDescription(path, 0L, 750L))
                    .build()
                dispatchGesture(g, null, null)
            } catch (e: Exception) {
            }
        }
        return true
    }

    // ---- ضغط مطول ثم سحب في نفس الحركة (إصبع واحد بيفضل لامس الشاشة بحركات متصلة) ----
    private val main = Handler(Looper.getMainLooper())
    private var hStroke: GestureDescription.StrokeDescription? = null
    private var hGen = 0
    private var hX = 0f
    private var hY = 0f
    private var hTX = 0f
    private var hTY = 0f
    private var hHasT = false
    private var hEnd = false
    private var hFlight = false
    private var hUntil = 0L
    private var hLast = 0L

    private fun pxPt(p: FloatArray): FloatArray {
        val m = realMetrics()
        return floatArrayOf(
            p[0].coerceIn(0f, 1f) * (m.widthPixels - 2f) + 1f,
            p[1].coerceIn(0f, 1f) * (m.heightPixels - 2f) + 1f
        )
    }

    /** بداية الضغط: الإصبع بينزل ويثبت مكانه لحد ما القايمة/الخيار يتفعل، وبعدها يتحرك مع المؤشر. */
    @TargetApi(26)
    fun holdStart(pts: List<FloatArray>): Boolean {
        if (pts.isEmpty()) return false
        if (Build.VERSION.SDK_INT < 26) return longPress(pts)
        val pt = pxPt(pts[0])
        main.post {
            val gen = ++hGen
            val now = SystemClock.uptimeMillis()
            hX = pt[0]; hY = pt[1]
            hHasT = false; hEnd = false
            hUntil = now + 600L
            hLast = now
            hFlight = false
            hStroke = null
            try {
                val path = Path()
                path.moveTo(pt[0], pt[1])
                val st = GestureDescription.StrokeDescription(path, 0L, 100L, true)
                hStroke = st
                hFlight = true
                val ok = dispatchGesture(
                    GestureDescription.Builder().addStroke(st).build(),
                    holdCb(gen, false), main
                )
                if (!ok) {
                    hFlight = false
                    hStroke = null
                }
            } catch (e: Exception) {
                hFlight = false
                hStroke = null
            }
        }
        return true
    }

    fun holdMove(pts: List<FloatArray>): Boolean {
        if (pts.isEmpty()) return false
        val pt = pxPt(pts[0])
        main.post {
            if (hStroke == null) return@post
            hTX = pt[0]; hTY = pt[1]
            hHasT = true
            hLast = SystemClock.uptimeMillis()
        }
        return true
    }

    @TargetApi(26)
    fun holdEnd(pts: List<FloatArray>): Boolean {
        val pt = if (pts.isEmpty()) null else pxPt(pts[0])
        main.post {
            if (hStroke == null) return@post
            if (pt != null) {
                hTX = pt[0]; hTY = pt[1]
                hHasT = true
            }
            hEnd = true
            hLast = SystemClock.uptimeMillis()
            if (!hFlight) holdPump(hGen)
        }
        return true
    }

    private fun holdCb(gen: Int, finishing: Boolean) = object : AccessibilityService.GestureResultCallback() {
        @TargetApi(26)
        override fun onCompleted(gestureDescription: GestureDescription?) {
            if (gen != hGen) return
            hFlight = false
            if (finishing) hStroke = null else holdPump(gen)
        }

        override fun onCancelled(gestureDescription: GestureDescription?) {
            if (gen != hGen) return
            hFlight = false
            hStroke = null
        }
    }

    /** بيكمّل الحركة بقطعة قصيرة جديدة: ثابت أثناء مهلة الضغط المطول، وبعدها بيتحرك للمكان المطلوب. */
    @TargetApi(26)
    private fun holdPump(gen: Int) {
        if (gen != hGen || hFlight) return
        val st = hStroke ?: return
        val now = SystemClock.uptimeMillis()
        val inHold = now < hUntil
        val idle = now - hLast > 20000L
        val finishing = (hEnd && !inHold) || idle
        var nx = hX
        var ny = hY
        if (hHasT && !inHold) {
            nx = hTX
            ny = hTY
            hHasT = false
        }
        val path = Path()
        path.moveTo(hX, hY)
        if (abs(nx - hX) > 0.5f || abs(ny - hY) > 0.5f) path.lineTo(nx, ny)
        val dur = if (finishing) 40L else if (inHold) (hUntil - now).coerceIn(30L, 100L) else 60L
        val next = try {
            st.continueStroke(path, 0L, dur, !finishing)
        } catch (e: Exception) {
            hStroke = null
            return
        }
        hStroke = next
        hX = nx
        hY = ny
        hFlight = true
        val ok = try {
            dispatchGesture(GestureDescription.Builder().addStroke(next).build(), holdCb(gen, finishing), main)
        } catch (e: Exception) {
            false
        }
        if (!ok) {
            hFlight = false
            hStroke = null
        }
    }

    fun act(a: String): Boolean = when (a) {
        "notif" -> performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
        "qs" -> performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)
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

    fun setClip(t: String): Boolean = try {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("t", t))
        true
    } catch (e: Exception) {
        false
    }

    /** قراءة الحافظة ممكن تتقيّد من أندرويد 10+ لو التطبيق مش في الواجهة؛ بترجع نص فاضي في الحالة دي. */
    fun getClip(): String? = try {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val c = cm.primaryClip
        if (c != null && c.itemCount > 0) c.getItemAt(0).coerceToText(this).toString() else ""
    } catch (e: Exception) {
        null
    }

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
