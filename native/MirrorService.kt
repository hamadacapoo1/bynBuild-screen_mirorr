package com.example.screen_cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.view.Display
import android.view.WindowManager
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.max

class MirrorService : Service() {

    companion object {
        @Volatile
        var running = false
        val clients = AtomicInteger(0)
        const val PORT = 8080

        const val PAGE = """<!DOCTYPE html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Screen</title><style>html,body{margin:0;height:100%;background:#000;overflow:hidden}img{width:100vw;height:100vh;object-fit:contain;display:block}</style></head><body><img id="v" src="/stream"><script>var v=document.getElementById('v');v.onerror=function(){setTimeout(function(){v.src='/stream?'+Date.now()},1500)};document.onclick=function(){var e=document.documentElement;if(e.requestFullscreen){e.requestFullscreen()}}</script></body></html>"""
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var server: ServerSocket? = null
    private var ht: HandlerThread? = null
    private var handler: Handler? = null
    private var dm: DisplayManager? = null

    @Volatile private var latest: ByteArray? = null
    @Volatile private var frameId = 0L
    @Volatile private var alive = true
    private var curW = 0
    private var curH = 0

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) configure()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("DEPRECATION")
    private fun readData(i: Intent?): Intent? =
        if (Build.VERSION.SDK_INT >= 33) i?.getParcelableExtra("data", Intent::class.java)
        else i?.getParcelableExtra<Intent>("data")

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startFg()
        if (running) return START_NOT_STICKY
        val data = readData(intent)
        val code = intent?.getIntExtra("code", 0) ?: 0
        if (data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            alive = true
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val p = mpm.getMediaProjection(code, data)
            projection = p
            ht = HandlerThread("mirror").also { it.start() }
            handler = Handler(ht!!.looper)
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    stopSelf()
                }
            }, handler)
            configure()
            dm = getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            dm?.registerDisplayListener(listener, handler)
            startServer()
            running = true
        } catch (e: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startFg() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel("cast", "Screen cast", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        @Suppress("DEPRECATION")
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "cast") else Notification.Builder(this)
        val n = b.setContentTitle("عرض الشاشة يعمل")
            .setContentText("افتح العنوان في متصفح التلفزيون")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    @Suppress("DEPRECATION")
    private fun realMetrics(): DisplayMetrics {
        val m = DisplayMetrics()
        (getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(m)
        return m
    }

    @Synchronized
    private fun configure() {
        val proj = projection ?: return
        val m = realMetrics()
        val longEdge = max(m.widthPixels, m.heightPixels)
        val s = if (longEdge > 1280) 1280f / longEdge else 1f
        val w = (m.widthPixels * s).toInt() and 1.inv()
        val h = (m.heightPixels * s).toInt() and 1.inv()
        if (display != null && w == curW && h == curH) return
        curW = w
        curH = h
        val old = reader
        val r = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener({ onImage(it) }, handler)
        reader = r
        val d = display
        if (d == null) {
            display = proj.createVirtualDisplay(
                "cast", w, h, m.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface, null, handler
            )
        } else {
            d.resize(w, h, m.densityDpi)
            d.surface = r.surface
        }
        old?.close()
    }

    private fun onImage(r: ImageReader) {
        var img: Image? = null
        try {
            img = r.acquireLatestImage() ?: return
            val p = img.planes[0]
            val rowPixels = p.rowStride / p.pixelStride
            val full = Bitmap.createBitmap(rowPixels, img.height, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(p.buffer)
            val bmp = if (rowPixels != img.width) Bitmap.createBitmap(full, 0, 0, img.width, img.height) else full
            val out = ByteArrayOutputStream(64 * 1024)
            bmp.compress(Bitmap.CompressFormat.JPEG, 60, out)
            latest = out.toByteArray()
            frameId++
            if (bmp !== full) bmp.recycle()
            full.recycle()
        } catch (e: Exception) {
        } finally {
            img?.close()
        }
    }

    private fun startServer() {
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(PORT))
        server = ss
        thread(isDaemon = true) {
            while (!ss.isClosed) {
                try {
                    val s = ss.accept()
                    thread(isDaemon = true) { handle(s) }
                } catch (e: Exception) {
                    break
                }
            }
        }
    }

    private fun handle(s: Socket) {
        try {
            s.tcpNoDelay = true
            val ins = s.getInputStream().bufferedReader()
            val first = ins.readLine() ?: return
            while (true) {
                val l = ins.readLine() ?: break
                if (l.isEmpty()) break
            }
            val path = first.split(" ").getOrNull(1) ?: "/"
            val os = BufferedOutputStream(s.getOutputStream())
            if (path.startsWith("/stream")) {
                stream(os)
            } else {
                val body = PAGE.toByteArray()
                os.write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " +
                        body.size + "\r\nConnection: close\r\n\r\n").toByteArray()
                )
                os.write(body)
                os.flush()
            }
        } catch (e: Exception) {
        } finally {
            try {
                s.close()
            } catch (e: Exception) {
            }
        }
    }

    private fun stream(os: BufferedOutputStream) {
        clients.incrementAndGet()
        try {
            os.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace; boundary=frame\r\n" +
                    "Cache-Control: no-cache, no-store\r\nPragma: no-cache\r\nConnection: close\r\n\r\n").toByteArray()
            )
            os.flush()
            var seen = -1L
            var lastSend = 0L
            while (alive) {
                val f = latest
                val id = frameId
                val now = System.currentTimeMillis()
                if (f != null && (id != seen || now - lastSend > 1000)) {
                    seen = id
                    lastSend = now
                    os.write(
                        ("--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + f.size + "\r\n\r\n").toByteArray()
                    )
                    os.write(f)
                    os.write("\r\n".toByteArray())
                    os.flush()
                } else {
                    Thread.sleep(25)
                }
            }
        } catch (e: Exception) {
        } finally {
            clients.decrementAndGet()
        }
    }

    override fun onDestroy() {
        alive = false
        running = false
        try { dm?.unregisterDisplayListener(listener) } catch (e: Exception) {}
        try { server?.close() } catch (e: Exception) {}
        try { display?.release() } catch (e: Exception) {}
        try { reader?.close() } catch (e: Exception) {}
        try { projection?.stop() } catch (e: Exception) {}
        ht?.quitSafely()
        display = null
        reader = null
        projection = null
        latest = null
        clients.set(0)
        super.onDestroy()
    }
}
