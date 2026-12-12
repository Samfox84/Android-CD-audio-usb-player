package uk.samfox.fiestaprobe

import android.content.Context
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/** Who is talking to the internet: reads the kernel's connection tables and names the app behind each one. */
object Net {
    data class Conn(val proto: String, val local: String, val remote: String, val remoteIp: String, val state: String, val uid: Int, val app: String) {
        val public get() = !isPrivate(remoteIp)
        override fun toString() = "%-4s %-12s %-26s uid %-6d %s".format(proto, state, remote, uid, app) + if (public) "   <- INTERNET" else ""
    }

    private val states = mapOf("01" to "ESTABLISHED", "02" to "SYN_SENT", "03" to "SYN_RECV", "04" to "FIN_WAIT1", "05" to "FIN_WAIT2",
        "06" to "TIME_WAIT", "07" to "CLOSE", "08" to "CLOSE_WAIT", "09" to "LAST_ACK", "0A" to "LISTEN", "0B" to "CLOSING")

    fun portOpen(port: Int): Boolean = runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 700) }; true }.getOrDefault(false)

    fun isPrivate(ip: String): Boolean = ip.startsWith("10.") || ip.startsWith("192.168.") || ip.startsWith("127.") ||
        ip.startsWith("0.") || ip.startsWith("169.254.") || ip == "::" || ip.startsWith("::1") || ip.startsWith("fe80") ||
        Regex("^172\\.(1[6-9]|2[0-9]|3[01])\\.").containsMatchIn(ip) || ip.startsWith("224.") || ip.startsWith("239.") || ip.startsWith("255.")

    private fun hexIp(h: String): String = if (h.length == 8) {
        (0..3).map { h.substring(6 - it * 2, 8 - it * 2).toInt(16) }.joinToString(".")
    } else {
        // IPv6 in 4 little-endian 32-bit words; show IPv4-mapped addresses as IPv4
        val words = (0..3).map { w -> h.substring(w * 8, w * 8 + 8).chunked(2).reversed().joinToString("") }
        if (words[0] == "00000000" && words[1] == "00000000" && words[2].equals("0000FFFF", true)) {
            words[3].chunked(2).joinToString(".") { it.toInt(16).toString() }
        } else words.joinToString(":") { it.chunked(4).joinToString(":") }.lowercase()
    }

    fun snapshot(ctx: Context): List<Conn> {
        val pm = ctx.packageManager
        val names = HashMap<Int, String>()
        fun app(uid: Int) = names.getOrPut(uid) {
            when (uid) { 0 -> "root"; 1000 -> "system"; 1013 -> "media"; 1021 -> "gps"; 1051 -> "dns (netd)"
                else -> pm.getPackagesForUid(uid)?.joinToString(",") ?: pm.getNameForUid(uid) ?: "uid$uid" }
        }
        val out = ArrayList<Conn>()
        for (proto in listOf("tcp", "tcp6", "udp", "udp6")) {
            val lines = runCatching { File("/proc/net/$proto").readLines() }.getOrElse {
                Vlog.fail("can't read /proc/net/$proto: ${Vlog.why(it)}"); emptyList()
            }
            for (l in lines.drop(1)) {
                val f = l.trim().split(Regex("\\s+"))
                if (f.size < 8) continue
                val (lip, lport) = f[1].split(":")
                val (rip, rport) = f[2].split(":")
                val ip = runCatching { hexIp(rip) }.getOrDefault(rip)
                if (ip == "0.0.0.0" || ip.all { it == '0' || it == ':' || it == '.' }) continue
                val uid = f[7].toIntOrNull() ?: -1
                out.add(Conn(proto, "${runCatching { hexIp(lip) }.getOrDefault(lip)}:${lport.toInt(16)}", "$ip:${rport.toInt(16)}", ip,
                    states[f[3]] ?: f[3], uid, app(uid)))
            }
        }
        return out.sortedWith(compareBy({ !it.public }, { it.app }))
    }

    private val dns = HashMap<String, String>()
    /** Reverse-looks-up an IP once (cached), so you can see names like *.baidu.com. */
    fun name(ip: String): String = dns.getOrPut(ip) { runCatching { InetAddress.getByName(ip).canonicalHostName }.getOrDefault(ip) }
}
