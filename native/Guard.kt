package com.example.screen_cast

import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** سجل الأجهزة المتصلة (عرض + FTP) مع الطرد والحظر المؤقت للـ IP. */
object Guard {
    class Conn(val id: Int, val kind: String, val ip: String, val since: Long, val sock: Socket)

    private val conns = ConcurrentHashMap<Int, Conn>()
    private val ids = AtomicInteger(0)
    private val bans = ConcurrentHashMap<String, Long>()
    private val fails = ConcurrentHashMap<String, Int>()

    private const val BAN_MS = 15L * 60 * 1000
    private const val MAX_FAILS = 8

    fun ipOf(s: Socket): String = s.inetAddress?.hostAddress ?: ""

    fun register(kind: String, s: Socket): Int {
        val id = ids.incrementAndGet()
        conns[id] = Conn(id, kind, ipOf(s), System.currentTimeMillis(), s)
        return id
    }

    fun unregister(id: Int) {
        conns.remove(id)
    }

    fun list(): List<Map<String, Any>> =
        conns.values.sortedBy { it.id }.map {
            mapOf<String, Any>("id" to it.id, "kind" to it.kind, "ip" to it.ip, "since" to it.since)
        }

    fun kick(id: Int, ban: Boolean) {
        val c = conns[id] ?: return
        if (ban) {
            ban(c.ip, BAN_MS)
            for (o in conns.values) {
                if (o.ip == c.ip) {
                    try { o.sock.close() } catch (e: Exception) {}
                }
            }
        } else {
            try { c.sock.close() } catch (e: Exception) {}
        }
    }

    fun ban(ip: String, ms: Long) {
        if (ip.isNotEmpty()) bans[ip] = System.currentTimeMillis() + ms
    }

    fun isBanned(ip: String): Boolean {
        val until = bans[ip] ?: return false
        if (System.currentTimeMillis() > until) {
            bans.remove(ip)
            return false
        }
        return true
    }

    /** بيسجل محاولة دخول غلط. بيرجع true لو الـ IP اتحظر بسببها. */
    fun fail(ip: String): Boolean {
        if (ip.isEmpty()) return false
        val n = (fails[ip] ?: 0) + 1
        if (n >= MAX_FAILS) {
            fails.remove(ip)
            ban(ip, BAN_MS)
            return true
        }
        fails[ip] = n
        return false
    }

    fun ok(ip: String) {
        fails.remove(ip)
    }

    fun clearBans() {
        bans.clear()
        fails.clear()
    }
}
