package com.example.screen_cast

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.FileProvider
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.net.Inet4Address
import java.net.NetworkInterface

class MainActivity : FlutterActivity() {
    private var pending: MethodChannel.Result? = null

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "screencast")
            .setMethodCallHandler { call, result ->
                when (call.method) {
                    "start" -> {
                        if (MirrorService.running) {
                            result.success(true)
                            return@setMethodCallHandler
                        }
                        pending = result
                        // إذن الميكروفون لازم لالتقاط صوت الجهاز (أندرويد 10+)، والعرض بيشتغل حتى لو رفضته
                        if (Build.VERSION.SDK_INT >= 29 &&
                            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                        ) {
                            try {
                                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1002)
                            } catch (e: Exception) {
                                launchProjection()
                            }
                        } else {
                            launchProjection()
                        }
                    }
                    "getCreds" -> {
                        val sp = getSharedPreferences("auth", Context.MODE_PRIVATE)
                        result.success(
                            mapOf(
                                "user" to (sp.getString("u", "") ?: ""),
                                "pass" to (sp.getString("p", "") ?: ""),
                                "http" to sp.getBoolean("http", false),
                                "cast" to sp.getBoolean("cast", false)
                            )
                        )
                    }
                    "setHttp" -> {
                        val on = call.argument<Boolean>("on") ?: false
                        getSharedPreferences("auth", Context.MODE_PRIVATE).edit().putBoolean("http", on).apply()
                        result.success(true)
                    }
                    "setCast" -> {
                        val on = call.argument<Boolean>("on") ?: false
                        getSharedPreferences("auth", Context.MODE_PRIVATE).edit().putBoolean("cast", on).apply()
                        MirrorService.castHome = on
                        result.success(true)
                    }
                    "setCreds" -> {
                        val u = (call.argument<String>("user") ?: "").trim()
                        val p = call.argument<String>("pass") ?: ""
                        if (u.isEmpty() || u.contains(":") || p.length < 6) {
                            result.error("CREDS", "invalid", null)
                        } else {
                            getSharedPreferences("auth", Context.MODE_PRIVATE)
                                .edit().putString("u", u).putString("p", p).apply()
                            MirrorService.authUser = u
                            MirrorService.authPass = p
                            result.success(true)
                        }
                    }
                    "stop" -> {
                        stopService(Intent(this, MirrorService::class.java))
                        result.success(true)
                    }
                    "status" -> result.success(
                        mapOf(
                            "running" to MirrorService.running,
                            "clients" to MirrorService.clients.get(),
                            "pin" to MirrorService.pin,
                            "control" to (RemoteControlService.instance != null),
                            "ip" to localIp(),
                            "ips" to allIps(),
                            "cast" to MirrorService.castHome,
                            "port" to MirrorService.TLS_PORT,
                            "fp" to MirrorService.fp,
                            "audio" to MirrorService.audioOn,
                            "http" to MirrorService.httpMode,
                            "err" to MirrorService.err,
                            "ftp" to FtpServer.running,
                            "ftpClients" to FtpServer.clients.get(),
                            "ftpPort" to FtpServer.port,
                            "ftpErr" to FtpServer.err,
                            "ftpWrite" to FtpServer.allowWrite,
                            "storage" to hasStorageAccess()
                        )
                    )
                    "openCast" -> {
                        var ok = false
                        val actions = listOf(
                            "android.settings.CAST_SETTINGS",
                            Settings.ACTION_DISPLAY_SETTINGS,
                            Settings.ACTION_SETTINGS
                        )
                        for (a in actions) {
                            try {
                                startActivity(Intent(a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                ok = true
                                break
                            } catch (e: Exception) {
                            }
                        }
                        result.success(ok)
                    }
                    "version" -> {
                        try {
                            @Suppress("DEPRECATION")
                            val pi = packageManager.getPackageInfo(packageName, 0)
                            @Suppress("DEPRECATION")
                            val code = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode.toInt() else pi.versionCode
                            result.success(mapOf("code" to code, "name" to (pi.versionName ?: "")))
                        } catch (e: Exception) {
                            result.success(mapOf("code" to 0, "name" to ""))
                        }
                    }
                    "cacheDir" -> result.success(cacheDir.absolutePath)
                    "install" -> {
                        try {
                            val path = call.argument<String>("path") ?: throw IllegalArgumentException("no path")
                            if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                                startActivity(
                                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                                )
                                result.success("permission")
                            } else {
                                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", File(path))
                                val i = Intent(Intent.ACTION_VIEW)
                                    .setDataAndType(uri, "application/vnd.android.package-archive")
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                                startActivity(i)
                                result.success("ok")
                            }
                        } catch (e: Exception) {
                            result.error("INSTALL", e.message, null)
                        }
                    }
                    "ftpStart" -> {
                        val sp = getSharedPreferences("auth", Context.MODE_PRIVATE)
                        val u = sp.getString("u", "") ?: ""
                        val p = sp.getString("p", "") ?: ""
                        if (u.isEmpty() || p.length < 6) {
                            result.success("creds")
                        } else if (!hasStorageAccess()) {
                            askStorageAccess()
                            result.success("perm")
                        } else {
                            val port = sp.getInt("ftpPort", 2121)
                            FtpServer.user = u
                            FtpServer.pass = p
                            FtpServer.port = port
                            FtpServer.allowWrite = sp.getBoolean("ftpWrite", true)
                            FtpServer.root = Environment.getExternalStorageDirectory()
                            FtpServer.err = ""
                            val i = Intent(this, FtpService::class.java)
                            try {
                                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
                                result.success("ok")
                            } catch (e: Exception) {
                                result.success("error:" + (e.message ?: ""))
                            }
                        }
                    }
                    "ftpStop" -> {
                        stopService(Intent(this, FtpService::class.java))
                        FtpServer.stop()
                        result.success(true)
                    }
                    "setFtpWrite" -> {
                        val on = call.argument<Boolean>("on") ?: true
                        getSharedPreferences("auth", Context.MODE_PRIVATE).edit().putBoolean("ftpWrite", on).apply()
                        FtpServer.allowWrite = on
                        result.success(true)
                    }
                    "setFtpPort" -> {
                        val port = call.argument<Int>("port") ?: 2121
                        if (port < 1024 || port > 65535) {
                            result.error("PORT", "invalid", null)
                        } else {
                            getSharedPreferences("auth", Context.MODE_PRIVATE).edit().putInt("ftpPort", port).apply()
                            result.success(true)
                        }
                    }
                    "getFtpPrefs" -> {
                        val sp = getSharedPreferences("auth", Context.MODE_PRIVATE)
                        result.success(
                            mapOf(
                                "port" to sp.getInt("ftpPort", 2121),
                                "write" to sp.getBoolean("ftpWrite", true)
                            )
                        )
                    }
                    "openStorageAccess" -> {
                        askStorageAccess()
                        result.success(true)
                    }
                    "openAccessibility" -> {
                        try {
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            result.success(true)
                        } catch (e: Exception) {
                            result.success(false)
                        }
                    }
                    "openAppInfo" -> {
                        try {
                            startActivity(
                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                            result.success(true)
                        } catch (e: Exception) {
                            result.success(false)
                        }
                    }
                    else -> result.notImplemented()
                }
            }
    }

    private fun hasStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= 30) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun askStorageAccess() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))
                    )
                } catch (e: Exception) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            } else {
                requestPermissions(
                    arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE),
                    1003
                )
            }
        } catch (e: Exception) {
        }
    }

    private fun launchProjection() {
        val r = pending ?: return
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            @Suppress("DEPRECATION")
            startActivityForResult(mpm.createScreenCaptureIntent(), 1001)
        } catch (e: Exception) {
            pending = null
            r.error("START", e.message, null)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 1002) launchProjection()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode == 1001) {
            val r = pending
            pending = null
            if (resultCode == Activity.RESULT_OK && data != null) {
                val i = Intent(this, MirrorService::class.java)
                    .putExtra("code", resultCode)
                    .putExtra("data", data)
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
                r?.success(true)
            } else {
                r?.success(false)
            }
        } else {
            super.onActivityResult(requestCode, resultCode, data)
        }
    }

    /** كل عناوين الشبكة المحلية (واي فاي / هوت سبوت / إيثرنت) عشان تجرب غيرها لو الأول مفتحش. */
    private fun allIps(): List<String> {
        val out = ArrayList<String>()
        try {
            val en = NetworkInterface.getNetworkInterfaces() ?: return out
            for (ni in en) {
                if (!ni.isUp || ni.isLoopback) continue
                val n = ni.name
                if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun") || n.startsWith("dummy")) continue
                for (a in ni.inetAddresses) {
                    if (a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) {
                        out.add(a.hostAddress ?: continue)
                    }
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    private fun localIp(): String? {
        try {
            val en = NetworkInterface.getNetworkInterfaces() ?: return null
            var fallback: String? = null
            for (ni in en) {
                if (!ni.isUp || ni.isLoopback) continue
                val n = ni.name
                if (n.startsWith("rmnet") || n.startsWith("ccmni") || n.startsWith("tun") || n.startsWith("dummy")) continue
                for (a in ni.inetAddresses) {
                    if (a is Inet4Address && !a.isLoopbackAddress && a.isSiteLocalAddress) {
                        if (n.startsWith("wlan") || n.startsWith("ap") || n.startsWith("eth") || n.startsWith("swlan")) {
                            return a.hostAddress
                        }
                        if (fallback == null) fallback = a.hostAddress
                    }
                }
            }
            return fallback
        } catch (e: Exception) {
            return null
        }
    }
}
