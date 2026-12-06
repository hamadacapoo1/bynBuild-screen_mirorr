package com.example.screen_cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import kotlin.concurrent.thread

/** خدمة أمامية بتخلي سيرفر الـ FTP شغال حتى لو التطبيق في الخلفية. */
class FtpService : Service() {
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel("ftp", "FTP", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "ftp") else Notification.Builder(this)
        val n = b.setContentTitle("سيرفر FTP شغال")
            .setContentText("ذاكرة الجهاز متاحة على الشبكة (بورت ${FtpServer.port})")
            .setSmallIcon(applicationInfo.icon)
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(2, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(2, n)
            }
        } catch (e: Exception) {
            FtpServer.err = e.message ?: "foreground"
            stopSelf()
            return START_NOT_STICKY
        }
        if (!FtpServer.start()) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            if (wifiLock == null) {
                @Suppress("DEPRECATION")
                val l = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "screencast:ftpwifi")
                l.setReferenceCounted(false)
                l.acquire()
                wifiLock = l
            }
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (wakeLock == null) {
                val w = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "screencast:ftpcpu")
                w.setReferenceCounted(false)
                w.acquire()
                wakeLock = w
            }
        } catch (e: Exception) {
        }
        if (!watching) {
            watching = true
            thread(isDaemon = true) {
                var idleSince = System.currentTimeMillis()
                while (FtpServer.running) {
                    try { Thread.sleep(10000) } catch (e: Exception) {}
                    val m = FtpServer.idleMinutes
                    if (m <= 0 || FtpServer.clients.get() > 0) {
                        idleSince = System.currentTimeMillis()
                        continue
                    }
                    if (System.currentTimeMillis() - idleSince > m * 60_000L) {
                        stopSelf()
                        break
                    }
                }
                watching = false
            }
        }
        return START_NOT_STICKY
    }

    @Volatile private var watching = false

    override fun onDestroy() {
        FtpServer.stop()
        try { wifiLock?.let { if (it.isHeld) it.release() } } catch (e: Exception) {}
        try { wakeLock?.let { if (it.isHeld) it.release() } } catch (e: Exception) {}
        wifiLock = null
        wakeLock = null
        super.onDestroy()
    }
}
