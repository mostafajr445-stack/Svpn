package com.multicore.next.core

import android.content.Context
import android.net.ConnectivityManager
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Lantern's client backend (liblantern.so, pure Go) as a child process: a local SOCKS5/HTTP proxy.
 * It prints its state as `[lantern] ...` lines: `listening`, `proxy ok`, `error ...`, `exit N`.
 * `proxy ok` only means the local port is open, so [startProbing] decides when the session is
 * really connected. Its stdin is held open (`-control`): when it closes, the core exits by itself,
 * so a killed app never leaves a core holding the port.
 */
class LanternCore(
    private val ctx: Context,
    private val onLine: (String) -> Unit,
    /** One real request came back through the port: the tunnel carries traffic. */
    private val onConnected: () -> Unit,
    private val onExit: (Int) -> Unit,
    /** The core is alive but carries nothing — the session must not stay "connected". */
    private val onFailed: (String) -> Unit = {},
) : SocksCore {

    @Volatile private var proc: Process? = null
    @Volatile private var stdin: OutputStream? = null
    @Volatile private var stopping = false
    @Volatile private var listening = false
    @Volatile private var probing = false

    override val port = SOCKS_PORT

    override val alive: Boolean
        get() = proc?.let { p -> runCatching { p.exitValue(); false }.getOrDefault(true) } ?: false

    override fun start() {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, LIB)
        if (!bin.exists()) error("هستهٔ Lantern (liblantern.so) در این نسخه نیست.")
        val dir = File(ctx.filesDir, "lantern").apply { mkdirs() }
        val tmp = File(ctx.cacheDir, "lantern-tmp").apply { mkdirs() }
        val dns = networkDns()
        val cmd = buildList {
            add(bin.absolutePath)
            add("-socks"); add("127.0.0.1:$SOCKS_PORT")
            add("-http"); add("127.0.0.1:$HTTP_PORT")
            add("-configdir"); add(dir.absolutePath)
            add("-control")
            // Part of the upstream flag set; svpnlantern's novpn box resolves through
            // radiance's own DNS servers, so these are only accepted, not applied.
            add("-sysdns"); add(dns.joinToString(","))
            add("-localdns"); add(dns.firstOrNull { !it.startsWith("[") } ?: dns.first())
        }
        val pb = ProcessBuilder(cmd).directory(dir).redirectErrorStream(true)
        pb.environment()["TMPDIR"] = tmp.absolutePath
        pb.environment()["HOME"] = ctx.filesDir.absolutePath
        // liblantern.so needs libc++_shared.so, which sits next to it in nativeLibraryDir.
        // The linker only looks there when the directory is on its search path.
        pb.environment()["LD_LIBRARY_PATH"] = ctx.applicationInfo.nativeLibraryDir
        val p = pb.start()
        stopping = false
        listening = false
        probing = false
        proc = p
        stdin = p.outputStream
        Thread({ read(p) }, "lantern-reader").apply { isDaemon = true }.start()
    }

    /** The resolvers of the network the phone is on right now, before the tunnel exists. */
    private fun networkDns(): List<String> {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val found = runCatching {
            cm.getLinkProperties(cm.activeNetwork)?.dnsServers.orEmpty().mapNotNull { it.hostAddress }
        }.getOrDefault(emptyList())
        return found.filter { !it.contains(':') }.ifEmpty { listOf("8.8.8.8", "1.1.1.1") }
    }

    override fun awaitListening(timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (!alive) return false
            if (listening || accepting(SOCKS_PORT)) {
                startProbing()
                return true
            }
            Thread.sleep(200)
        }
        return false
    }

    override fun stop() {
        val p = proc ?: return
        stopping = true
        proc = null
        runCatching { stdin?.close() }
        stdin = null
        if (!p.waitFor(1500, TimeUnit.MILLISECONDS)) {
            p.destroy()
            if (!p.waitFor(1000, TimeUnit.MILLISECONDS)) p.destroyForcibly()
        }
    }

    private fun read(p: Process) {
        runCatching {
            BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8)).use { r ->
                while (true) {
                    val line = r.readLine()?.trim() ?: break
                    if (line.isEmpty()) continue
                    onLine(line.take(400))
                    val ev = CONTRACT.find(line)?.groupValues?.get(1) ?: continue
                    if (ev.startsWith("listening")) listening = true
                    if (ev.startsWith("proxy ok")) startProbing()
                }
            }
        }
        val code = runCatching { p.waitFor() }.getOrDefault(-1)
        if (!stopping) onExit(code)
    }

    /**
     * The box starts listening once an outbound is chosen, not once bytes flow, so `proxy ok`
     * alone is what made a dead session look alive. Connected means one real request came back
     * through the port — a domain CONNECT, because fake-IP DNS hands every app a name, which is
     * exactly the path real traffic takes.
     */
    private fun startProbing() {
        if (probing || stopping) return
        probing = true
        Thread({
            onLine("» پورت محلی باز شد؛ در انتظار ترافیک واقعی…")
            var tries = 0
            var carried = false
            while (!stopping && alive && tries < PROBE_TRIES) {
                if (probeOnce()) {
                    carried = true
                    break
                }
                tries++
                if (tries % 10 == 0) onLine("» تونل هنوز ترافیک حمل نمی‌کند (تلاش $tries از $PROBE_TRIES)")
                runCatching { Thread.sleep(PROBE_EVERY_MS) }
            }
            when {
                carried -> if (!stopping) onConnected()
                !stopping && alive -> onFailed("هستهٔ Lantern نتوانست ترافیکی حمل کند؛ دوباره وصل شوید")
            }
        }, "lantern-probe").apply { isDaemon = true; start() }
    }

    /** One SOCKS5 handshake plus a domain CONNECT through it; true only when the tunnel carried it. */
    private fun probeOnce(): Boolean = runCatching {
        Socket().use { s ->
            s.soTimeout = 3_000
            s.connect(InetSocketAddress("127.0.0.1", SOCKS_PORT), 2_000)
            val out = s.getOutputStream()
            val inp = s.getInputStream()
            out.write(byteArrayOf(0x05, 0x01, 0x00))
            out.flush()
            val greet = exact(inp, 2)
            if (greet.size != 2 || greet[0] != 0x05.toByte() || greet[1] != 0x00.toByte()) return false
            val host = PROBE_HOST.toByteArray(Charsets.US_ASCII)
            val req = ByteArray(7 + host.size)
            req[0] = 0x05; req[1] = 0x01; req[2] = 0x00; req[3] = 0x03
            req[4] = host.size.toByte()
            host.copyInto(req, 5)
            req[req.size - 2] = 0x01; req[req.size - 1] = 0xBB.toByte()
            out.write(req)
            out.flush()
            val head = exact(inp, 4)
            head.size == 4 && head[0] == 0x05.toByte() && head[1] == 0x00.toByte()
        }
    }.getOrDefault(false)

    /** Exactly [n] bytes, or fewer when the other side hangs up first. */
    private fun exact(inp: java.io.InputStream, n: Int): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = inp.read(buf, off, n - off)
            if (r < 0) break
            off += r
        }
        return if (off == n) buf else ByteArray(0)
    }

    private fun accepting(p: Int) = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", p), 300) }
    }.isSuccess

    private companion object {
        const val LIB = "liblantern.so"
        const val SOCKS_PORT = 20840
        const val HTTP_PORT = 20841
        /** How long the session may stay "connecting" while the probe finds no working tunnel. */
        const val PROBE_TRIES = 40
        const val PROBE_EVERY_MS = 1_500L
        /** A name every exit must resolve and reach, so failure means the tunnel carries nothing. */
        const val PROBE_HOST = "www.gstatic.com"
        val CONTRACT = Regex("^\\[lantern]\\s*(.*)$")
    }
}
