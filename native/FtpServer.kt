package com.example.screen_cast

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import javax.net.ssl.SSLSocket
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

/** سيرفر FTP بسيط (بدون مكتبات خارجية) بيشارك ذاكرة الجهاز على الشبكة المحلية. */
object FtpServer {
    @Volatile var running = false
    @Volatile var err = ""
    @Volatile var port = 2121
    @Volatile var user = ""
    @Volatile var pass = ""
    @Volatile var allowWrite = true
    @Volatile var root: File = File("/storage/emulated/0")
    @Volatile var roUser = ""
    @Volatile var roPass = ""
    @Volatile var ftps = false
    @Volatile var ftpsRequire = false
    @Volatile var idleMinutes = 0
    @Volatile var storageOk = false
    val clients = AtomicInteger(0)

    private var server: ServerSocket? = null
    private val sessions = Collections.synchronizedSet(HashSet<Socket>())

    @Synchronized
    fun start(): Boolean {
        if (running) return true
        return try {
            val ss = ServerSocket()
            ss.reuseAddress = true
            ss.bind(InetSocketAddress(port))
            server = ss
            running = true
            err = ""
            Thread({ acceptLoop(ss) }, "ftp-accept").start()
            true
        } catch (e: Exception) {
            err = e.message ?: "ftp error"
            running = false
            false
        }
    }

    @Synchronized
    fun stop() {
        running = false
        try { server?.close() } catch (e: Exception) {}
        server = null
        val copy = synchronized(sessions) { ArrayList(sessions) }
        for (s in copy) try { s.close() } catch (e: Exception) {}
        sessions.clear()
        clients.set(0)
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (running) {
            val s = try { ss.accept() } catch (e: Exception) { break }
            if (Guard.isBanned(Guard.ipOf(s))) {
                try { s.close() } catch (e: Exception) {}
                continue
            }
            if (sessions.size >= 8) {
                try {
                    s.getOutputStream().write("421 Too many connections\r\n".toByteArray())
                    s.close()
                } catch (e: Exception) {}
                continue
            }
            Thread(Session(s), "ftp-session").start()
        }
    }

    private class Session(private val raw: Socket) : Runnable {
        private var ctl: Socket = raw
        private var out = raw.getOutputStream()
        private var inp = BufferedReader(InputStreamReader(raw.getInputStream(), Charsets.UTF_8))
        private var tlsOn = false
        private var protP = false
        private var roSession = false
        private var connId = 0
        private var cwd = "/"
        private var gotUser = false
        private var authed = false
        private var pasv: ServerSocket? = null
        private var active: InetSocketAddress? = null
        private var rest = 0L
        private var renameFrom: File? = null
        private var fails = 0

        private fun reply(s: String) {
            out.write((s + "\r\n").toByteArray(Charsets.UTF_8))
            out.flush()
        }

        private fun vpath(arg: String): String {
            val base = if (arg.startsWith("/")) arg else "$cwd/$arg"
            val parts = ArrayList<String>()
            for (p in base.split("/")) {
                when (p) {
                    "", "." -> {}
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts.add(p)
                }
            }
            return "/" + parts.joinToString("/")
        }

        private fun fileOf(v: String): File = if (v == "/") root else File(root, v.substring(1))

        private fun safe(f: File): Boolean = try {
            val c = f.canonicalPath
            val r = root.canonicalPath
            c == r || c.startsWith("$r/")
        } catch (e: Exception) {
            false
        }

        private fun closePasv() {
            try { pasv?.close() } catch (e: Exception) {}
            pasv = null
        }

        private fun openData(): Socket? {
            val ps = pasv
            val aa = active
            pasv = null
            active = null
            return try {
                var s: Socket
                if (ps != null) {
                    ps.soTimeout = 30000
                    s = ps.accept()
                } else if (aa != null) {
                    s = Socket()
                    s.connect(aa, 15000)
                } else return null
                s.soTimeout = 60000
                if (tlsOn && protP) {
                    val ssl = FtpTls.context().socketFactory.createSocket(s, s.inetAddress.hostAddress, s.port, true) as SSLSocket
                    ssl.useClientMode = false
                    ssl.startHandshake()
                    s = ssl
                }
                s
            } catch (e: Exception) {
                null
            } finally {
                try { ps?.close() } catch (e: Exception) {}
            }
        }

        private fun transfer(block: (Socket) -> Unit) {
            if (pasv == null && active == null) {
                reply("425 Use PASV or EPSV first")
                return
            }
            if (ftpsRequire && !protP) {
                reply("522 Use PROT P (TLS required)")
                closePasv()
                active = null
                return
            }
            reply("150 Opening data connection")
            val d = openData()
            if (d == null) {
                reply("425 Can't open data connection")
                return
            }
            try {
                d.use { block(it) }
                reply("226 Transfer complete")
            } catch (e: Exception) {
                reply("426 Transfer aborted")
            }
        }

        private val monFmt get() = SimpleDateFormat("MMM dd HH:mm", Locale.US)
        private val oldFmt get() = SimpleDateFormat("MMM dd  yyyy", Locale.US)

        private fun lsLine(f: File): String {
            val now = System.currentTimeMillis()
            val m = f.lastModified()
            val date = if (Math.abs(now - m) < 180L * 24 * 3600 * 1000) monFmt.format(Date(m)) else oldFmt.format(Date(m))
            val perm = (if (f.isDirectory) "d" else "-") + (if (f.canRead()) "r" else "-") +
                (if (f.canWrite() && allowWrite && !roSession) "w" else "-") + (if (f.isDirectory) "x" else "-") + "r--r--"
            val size = if (f.isDirectory) 4096L else f.length()
            return "$perm   1 ftp ftp ${size.toString().padStart(12)} $date ${f.name}"
        }

        private fun mlsLine(f: File): String {
            val fmt = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            val type = if (f.isDirectory) "dir" else "file"
            return "type=$type;size=${if (f.isDirectory) 0 else f.length()};modify=${fmt.format(Date(f.lastModified()))}; ${f.name}"
        }

        private fun writeLines(d: Socket, lines: List<String>) {
            val o = d.getOutputStream()
            for (l in lines) o.write((l + "\r\n").toByteArray(Charsets.UTF_8))
            o.flush()
        }

        private fun list(cmd: String, argIn: String) {
            var arg = argIn
            while (arg.startsWith("-")) arg = arg.substringAfter(" ", "").trim()
            val v = if (arg.isEmpty()) cwd else vpath(arg)
            val f = fileOf(v)
            if (!f.exists() || !safe(f)) {
                reply("550 Not found")
                return
            }
            val items: List<File> = if (f.isDirectory) {
                (f.listFiles() ?: emptyArray()).sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            } else listOf(f)
            transfer { d ->
                writeLines(d, items.map {
                    when (cmd) {
                        "NLST" -> it.name
                        "MLSD" -> mlsLine(it)
                        else -> lsLine(it)
                    }
                })
            }
        }

        private fun readOnly(): Boolean {
            if (!allowWrite || roSession) {
                reply("550 Read-only mode")
                return true
            }
            return false
        }

        override fun run() {
            sessions.add(raw)
            clients.incrementAndGet()
            connId = Guard.register("FTP", raw)
            try {
                raw.soTimeout = 300000
                reply("220 Screen Cast FTP ready")
                while (running) {
                    val line = inp.readLine() ?: break
                    val sp = line.indexOf(' ')
                    val cmd = (if (sp < 0) line else line.substring(0, sp)).uppercase()
                    val arg = if (sp < 0) "" else line.substring(sp + 1).trim()
                    if (cmd == "QUIT") {
                        reply("221 Bye")
                        break
                    }
                    try {
                        if (!handle(cmd, arg)) break
                    } catch (e: Exception) {
                        try { reply("451 Error: ${e.message}") } catch (x: Exception) { break }
                    }
                }
            } catch (e: Exception) {
            } finally {
                closePasv()
                sessions.remove(raw)
                Guard.unregister(connId)
                clients.decrementAndGet()
                try { ctl.close() } catch (e: Exception) {}
                try { raw.close() } catch (e: Exception) {}
            }
        }

        /** يرجع false لو لازم تتقفل الجلسة */
        private fun handle(cmd: String, arg: String): Boolean {
            when (cmd) {
                "AUTH" -> {
                    val a = arg.uppercase()
                    if (!ftps) {
                        reply("502 TLS not enabled")
                    } else if (a != "TLS" && a != "TLS-C" && a != "SSL") {
                        reply("504 Unsupported")
                    } else if (tlsOn) {
                        reply("503 Already secured")
                    } else {
                        try {
                            val ctx = FtpTls.context()
                            reply("234 Proceed with negotiation")
                            val ssl = ctx.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
                            ssl.useClientMode = false
                            ssl.startHandshake()
                            ctl = ssl
                            out = ssl.getOutputStream()
                            inp = BufferedReader(InputStreamReader(ssl.getInputStream(), Charsets.UTF_8))
                            tlsOn = true
                        } catch (e: Exception) {
                            return false
                        }
                    }
                    return true
                }
                "PBSZ" -> {
                    if (tlsOn) reply("200 PBSZ=0") else reply("503 Use AUTH TLS first")
                    return true
                }
                "PROT" -> {
                    if (!tlsOn) {
                        reply("503 Use AUTH TLS first")
                    } else if (arg.uppercase() == "P") {
                        protP = true
                        reply("200 Protection level set to Private")
                    } else if (arg.uppercase() == "C") {
                        protP = false
                        reply("200 Protection level set to Clear")
                    } else reply("504 Unsupported")
                    return true
                }
                "USER" -> {
                    if (ftpsRequire && !tlsOn) {
                        reply("534 Use AUTH TLS first")
                        return true
                    }
                    gotUser = true
                    authed = false
                    userTry = arg
                    reply("331 Password required")
                    return true
                }
                "PASS" -> {
                    val ip = Guard.ipOf(raw)
                    val okMain = gotUser && user.isNotEmpty() && userTry == user && arg == pass
                    val okRo = gotUser && !okMain && roUser.isNotEmpty() && userTry == roUser && arg == roPass
                    if (okMain || okRo) {
                        authed = true
                        roSession = okRo
                        Guard.ok(ip)
                        reply(if (okRo) "230 Logged in (read-only)" else "230 Logged in")
                    } else {
                        fails++
                        val banned = Guard.fail(ip)
                        Thread.sleep(1000)
                        reply("530 Login incorrect")
                        if (fails >= 5 || banned) return false
                    }
                    return true
                }
                "FEAT" -> {
                    reply("211-Features:\r\n" + (if (ftps) " AUTH TLS\r\n PBSZ\r\n PROT\r\n" else "") + " UTF8\r\n SIZE\r\n MDTM\r\n REST STREAM\r\n EPSV\r\n MLST type*;size*;modify*;\r\n211 End")
                    return true
                }
                "OPTS" -> { reply("200 OK"); return true }
                "SYST" -> { reply("215 UNIX Type: L8"); return true }
                "NOOP" -> { reply("200 OK"); return true }
            }
            if (!authed) {
                reply("530 Please login first")
                return true
            }
            when (cmd) {
                "PWD", "XPWD" -> reply("257 \"$cwd\" is current directory")
                "CWD", "XCWD", "CDUP", "XCUP" -> {
                    val v = if (cmd.endsWith("UP")) vpath("..") else vpath(arg)
                    val f = fileOf(v)
                    if (f.isDirectory && safe(f)) {
                        cwd = v
                        reply("250 OK")
                    } else reply("550 No such directory")
                }
                "TYPE" -> reply("200 Type set")
                "MODE", "STRU" -> reply("200 OK")
                "PASV" -> {
                    closePasv()
                    active = null
                    val ss = ServerSocket(0, 1, ctl.localAddress)
                    pasv = ss
                    val ip = (ctl.localAddress.hostAddress ?: "0.0.0.0").replace('.', ',')
                    val p = ss.localPort
                    reply("227 Entering Passive Mode ($ip,${p shr 8},${p and 255})")
                }
                "EPSV" -> {
                    closePasv()
                    active = null
                    val ss = ServerSocket(0, 1, ctl.localAddress)
                    pasv = ss
                    reply("229 Entering Extended Passive Mode (|||${ss.localPort}|)")
                }
                "PORT" -> {
                    val n = arg.split(",").mapNotNull { it.trim().toIntOrNull() }
                    if (n.size != 6) {
                        reply("501 Bad PORT")
                    } else {
                        val host = "${n[0]}.${n[1]}.${n[2]}.${n[3]}"
                        if (host != ctl.inetAddress.hostAddress) {
                            reply("501 Address must match the control connection")
                        } else {
                            closePasv()
                            active = InetSocketAddress(host, n[4] * 256 + n[5])
                            reply("200 PORT OK")
                        }
                    }
                }
                "LIST", "NLST", "MLSD" -> list(cmd, arg)
                "MLST" -> {
                    val f = fileOf(if (arg.isEmpty()) cwd else vpath(arg))
                    if (f.exists() && safe(f)) reply("250-Listing\r\n ${mlsLine(f)}\r\n250 End") else reply("550 Not found")
                }
                "SIZE" -> {
                    val f = fileOf(vpath(arg))
                    if (f.isFile && safe(f)) reply("213 ${f.length()}") else reply("550 Not a file")
                }
                "MDTM" -> {
                    val f = fileOf(vpath(arg))
                    if (f.exists() && safe(f)) {
                        val fmt = SimpleDateFormat("yyyyMMddHHmmss", Locale.US)
                        fmt.timeZone = TimeZone.getTimeZone("UTC")
                        reply("213 ${fmt.format(Date(f.lastModified()))}")
                    } else reply("550 Not found")
                }
                "REST" -> {
                    rest = arg.toLongOrNull() ?: 0L
                    reply("350 Restarting at $rest")
                }
                "RETR" -> {
                    val f = fileOf(vpath(arg))
                    if (!f.isFile || !safe(f) || !f.canRead()) {
                        reply("550 File not available")
                    } else {
                        val off = rest
                        rest = 0
                        transfer { d ->
                            RandomAccessFile(f, "r").use { raf ->
                                raf.seek(off)
                                val o = d.getOutputStream()
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = raf.read(buf)
                                    if (n < 0) break
                                    o.write(buf, 0, n)
                                }
                                o.flush()
                            }
                        }
                    }
                }
                "STOR", "APPE" -> {
                    if (readOnly()) return true
                    val f = fileOf(vpath(arg))
                    val parent = f.parentFile
                    if (parent == null || !parent.isDirectory || !safe(parent) || f.isDirectory) {
                        reply("550 Can't write there")
                    } else {
                        val off = if (cmd == "APPE") f.length() else rest
                        rest = 0
                        transfer { d ->
                            RandomAccessFile(f, "rw").use { raf ->
                                if (cmd == "STOR" && off == 0L) raf.setLength(0)
                                raf.seek(off)
                                val i = d.getInputStream()
                                val buf = ByteArray(64 * 1024)
                                while (true) {
                                    val n = i.read(buf)
                                    if (n < 0) break
                                    raf.write(buf, 0, n)
                                }
                            }
                        }
                    }
                }
                "DELE" -> {
                    if (readOnly()) return true
                    val f = fileOf(vpath(arg))
                    if (f.isFile && safe(f) && f.delete()) reply("250 Deleted") else reply("550 Can't delete")
                }
                "MKD", "XMKD" -> {
                    if (readOnly()) return true
                    val v = vpath(arg)
                    val f = fileOf(v)
                    val parent = f.parentFile
                    if (parent != null && safe(parent) && f.mkdir()) reply("257 \"$v\" created") else reply("550 Can't create directory")
                }
                "RMD", "XRMD" -> {
                    if (readOnly()) return true
                    val f = fileOf(vpath(arg))
                    if (f != root && f.isDirectory && safe(f) && f.delete()) reply("250 Removed") else reply("550 Can't remove (not empty?)")
                }
                "RNFR" -> {
                    if (readOnly()) return true
                    val f = fileOf(vpath(arg))
                    if (f.exists() && f != root && safe(f)) {
                        renameFrom = f
                        reply("350 Ready for RNTO")
                    } else reply("550 Not found")
                }
                "RNTO" -> {
                    if (readOnly()) return true
                    val from = renameFrom
                    renameFrom = null
                    val to = fileOf(vpath(arg))
                    val parent = to.parentFile
                    if (from != null && parent != null && safe(parent) && !to.exists() && from.renameTo(to)) reply("250 Renamed")
                    else reply("550 Rename failed")
                }
                "ABOR" -> reply("226 OK")
                else -> reply("502 Command not implemented")
            }
            return true
        }

        private var userTry = ""
    }
}
