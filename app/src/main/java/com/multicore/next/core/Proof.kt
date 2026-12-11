package com.multicore.next.core

import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket

/**
 * Proving that a local SOCKS5 port really carries traffic.
 *
 * A listener is not a connection, and a SOCKS reply is not one either: a proxy may answer
 * "success" before it has dialled anything. So the test is a FULL TLS handshake through the
 * port, aimed at names this line cannot resolve honestly — in Iran each of them is a local
 * sinkhole, so a completed handshake means the name travelled to the exit and the bytes came
 * back. The certificate chain is validated by the platform as well, which is what makes a local
 * answerer unable to pass.
 */
object Proof {

    /** Poisoned on the local line; a handshake with one of these can only have been answered abroad. */
    val HOSTS = listOf("www.youtube.com", "www.instagram.com")

    /** True when the port carries a full handshake to at least one of [HOSTS]. */
    fun carries(port: Int, perHostMs: Long): Boolean = HOSTS.any { handshake(port, it, perHostMs) }

    /** One handshake to [host]:443 through the SOCKS5 port on loopback. */
    fun handshake(port: Int, host: String, timeoutMs: Long): Boolean {
        val ms = timeoutMs.coerceIn(2_000L, 30_000L).toInt()
        return runCatching {
            Socket().use { raw ->
                raw.tcpNoDelay = true
                raw.soTimeout = ms
                raw.connect(InetSocketAddress("127.0.0.1", port), 4_000)
                if (!connectThrough(raw, host, 443)) return false
                val ctx = javax.net.ssl.SSLContext.getDefault()
                ctx.socketFactory.createSocket(raw, host, 443, true).use { tls ->
                    (tls as SSLSocket).startHandshake()
                    tls.session.isValid
                }
            }
        }.getOrDefault(false)
    }

    /**
     * SOCKS5 CONNECT by domain name; true only when the proxy reports the connection made. Public
     * because the clean-IP real test sends its measured request through the same handshake.
     */
    fun connectThrough(s: Socket, host: String, port: Int): Boolean {
        val out = s.getOutputStream()
        val inp = s.getInputStream()
        out.write(byteArrayOf(0x05, 0x01, 0x00))
        out.flush()
        val greet = exact(inp, 2)
        if (greet.size != 2 || greet[0] != 0x05.toByte() || greet[1] != 0x00.toByte()) return false
        val name = host.toByteArray(Charsets.US_ASCII)
        val req = ByteArray(7 + name.size)
        req[0] = 0x05; req[1] = 0x01; req[2] = 0x00; req[3] = 0x03
        req[4] = name.size.toByte()
        name.copyInto(req, 5)
        req[req.size - 2] = (port shr 8).toByte()
        req[req.size - 1] = port.toByte()
        out.write(req)
        out.flush()
        val head = exact(inp, 4)
        if (head.size != 4 || head[0] != 0x05.toByte() || head[1] != 0x00.toByte()) return false
        // The bound address and port follow the reply; they must be read or TLS reads stale bytes.
        val rest = when (head[3].toInt() and 0xFF) {
            0x01 -> 6
            0x03 -> {
                val n = exact(inp, 1)
                if (n.isEmpty()) return false
                (n[0].toInt() and 0xFF) + 4
            }
            0x04 -> 18
            else -> return false
        }
        return exact(inp, rest).size == rest
    }

    /** Exactly [n] bytes, or fewer when the other side hangs up first. */
    private fun exact(inp: InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = inp.read(buf, off, n - off)
            if (r < 0) break
            off += r
        }
        return if (off == n) buf else ByteArray(0)
    }
}
