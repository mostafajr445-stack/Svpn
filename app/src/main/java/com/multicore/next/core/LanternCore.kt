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
 * Neither `listening` nor `proxy ok` means the tunnel carries anything — the box opens its port
 * once an outbound is chosen, before a single byte flows — so [awaitListening] decides, with the
 * same [Proof] the other cores use. Its stdin is held open (`-control`): when it closes, the core
 * exits by itself, so a killed app never leaves a core holding the port.
 */
class LanternCore(
    private val ctx: Context,
    private val onLine: (String) -> Unit,
    /** A full handshake came back through the port: the tunnel carries traffic. */
    private val onConnected: () -> Unit,
    private val onExit: (Int) -> Unit,
) : SocksCore {

    @Volatile private var proc: Process? = null
    @Volatile private var stdin: OutputStream? = null
    @Volatile private var stopping = false
    @Volatile private var listening = false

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

    /**
     * The TUN waits for this, and this waits for proof: the port opening says only that an
     * outbound was chosen. Meanwhile the phone keeps its ordinary connection — there is no
     * window in which every app sits inside a tunnel that carries nothing.
     */
    override fun awaitListening(timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (!alive) return false
            if (listening || accepting(SOCKS_PORT)) break
            Thread.sleep(200)
        }
        if (!alive || !(listening || accepting(SOCKS_PORT))) return false
        onLine("» پورت محلی باز شد؛ آزمون ترافیک واقعی از میان تونل…")
        var tries = 0
        while (System.currentTimeMillis() < end && !stopping && alive) {
            if (Proof.carries(SOCKS_PORT, PROBE_HOST_MS)) {
                onConnected()
                return true
            }
            tries++
            if (tries % 3 == 0) onLine("» تونل هنوز ترافیک حمل نمی‌کند (آزمون $tries)")
            runCatching { Thread.sleep(1_500) }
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
                }
            }
        }
        val code = runCatching { p.waitFor() }.getOrDefault(-1)
        if (!stopping) onExit(code)
    }

    private fun accepting(p: Int) = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", p), 300) }
    }.isSuccess

    private companion object {
        const val LIB = "liblantern.so"
        const val SOCKS_PORT = 20840
        const val HTTP_PORT = 20841
        /** Budget for one handshake attempt through the port; a live tunnel answers well inside it. */
        const val PROBE_HOST_MS = 6_000L
        val CONTRACT = Regex("^\\[lantern]\\s*(.*)$")
    }
}
