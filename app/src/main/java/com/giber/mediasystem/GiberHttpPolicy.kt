package com.giber.mediasystem

import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

/** Deliberately small HTTP/1.1 subset: origin-form GET/POST, no request bodies or upgrades. */
internal object GiberHttpPolicy {
    class Rejected(val status: String) : Exception()
    data class Request(val method: String, val path: String, val headers: Map<String, String>)
    private fun bad(): Nothing = throw Rejected("400 Bad Request")
    private val headerName = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
    private val target = Regex("/[A-Za-z0-9/._-]*")
    fun parse(input: InputStream): Request {
        var total = 0
        fun next(): Int {
            if (++total > 16384) throw Rejected("431 Request Header Fields Too Large")
            return input.read().also { if (it < 0) bad() }
        }
        fun line(): String {
            val out = StringBuilder()
            while (true) {
                val b = next()
                if (b == 13) { if (next() != 10) bad(); return out.toString() }
                if (b != 9 && (b < 32 || b == 127)) bad()
                if (out.length >= 4096) throw Rejected("431 Request Header Fields Too Large")
                out.append(b.toChar())
            }
        }
        val p = line().split(' ')
        if (p.size != 3 || p[2] != "HTTP/1.1" || !target.matches(p[1])) bad()
        if (p[0] !in setOf("GET", "POST")) throw Rejected("405 Method Not Allowed")
        val h = mutableMapOf<String, String>()
        var count = 0
        while (true) {
            val l = line(); if (l.isEmpty()) break
            if (++count > 64) throw Rejected("431 Request Header Fields Too Large")
            val i = l.indexOf(':'); if (i <= 0) bad()
            val raw = l.substring(0, i); if (!headerName.matches(raw)) bad()
            val key = raw.lowercase(Locale.ROOT)
            // Reject duplicates for security-sensitive framing and authority headers.
            if (key in h && key in setOf("host", "origin", "content-length", "transfer-encoding", "x-giber-control", "sec-fetch-site")) bad()
            h[key] = l.substring(i + 1).trim(' ', '\t')
        }
        if (h["host"].isNullOrEmpty() || "transfer-encoding" in h || "expect" in h || "upgrade" in h ||
            (h["content-length"] != null && h["content-length"] != "0")) bad()
        return Request(p[0], p[1], h)
    }
    fun authority(r: Request, ip: String, port: Int) {
        val host = r.headers["host"]?.lowercase(Locale.ROOT)
        if (host != "$ip:$port" && host != "giber.local:$port") throw Rejected("403 Forbidden")
        val origin = r.headers["origin"]
        if (origin != null && origin != "https://$host") throw Rejected("403 Forbidden")
        if (r.headers["sec-fetch-site"] == "cross-site" && r.path.count { it == '/' } > 1) throw Rejected("403 Forbidden")
    }
    fun command(path: String, token: String): String? {
        val first = path.substringAfter('/').substringBefore('/')
        if (first.length != 32 || !MessageDigest.isEqual(first.toByteArray(StandardCharsets.US_ASCII), token.toByteArray(StandardCharsets.US_ASCII))) return null
        return if (path == "/$first") "" else path.removePrefix("/$first/").takeIf { it.isNotEmpty() }
    }
}
