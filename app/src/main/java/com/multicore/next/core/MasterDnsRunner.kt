package com.multicore.next.core

import android.content.Context
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/**
 * Runs MasterDnsVPN's Linux ARM64 client (shipped as libmasterdns.so) as a child process: a local
 * SOCKS5 proxy that carries traffic through DNS queries. Lives in the VPN process.
 */
class MasterDnsRunner(
    private val ctx: Context,
    private val cfg: MdnsConfig,
    private val onLine: (String) -> Unit,
    private val onResolvers: (up: Int, down: Int) -> Unit,
    private val onLoaded: (Int) -> Unit,
    private val onExit: (Int) -> Unit,
) : SocksCore {
    @Volatile private var proc: Process? = null
    @Volatile private var stopping = false
    private val ups = HashSet<String>()
    private val downs = HashSet<String>()

    /** The local SOCKS port the client listens on. */
    override var port = 0
        private set

    override val alive: Boolean
        get() = proc?.let { p -> runCatching { p.exitValue(); false }.getOrDefault(true) } ?: false

    /** Starts the client; throws with a message for the user when it cannot. */
    override fun start() {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, LIB)
        if (!bin.exists()) error("هستهٔ Master DNS (libmasterdns.so) در این نسخه نیست.")
        port = freePort(cfg.socksPort, -1)
        val dns = freePort(18053, port)
        if (port < 0 || dns < 0) error("پورت آزاد برای پروکسی محلی پیدا نشد.")
        val dir = File(ctx.filesDir, "masterdns")
        val (toml, res) = cfg.copy(socksPort = port).writeFiles(dir, dns)
        val chosen = cfg.resolverList()
        onLine("resolverهای ورودی (${chosen.size}): ${chosen.take(10).joinToString(", ")}${if (chosen.size > 10) " …" else ""}")
        val tmp = File(ctx.cacheDir, "mdns-tmp").apply { mkdirs() }
        val cmd = listOf(
            bin.absolutePath,
            "-config", toml.absolutePath, "-resolvers", res.absolutePath,
            "-domains", cfg.domainList().joinToString(","),
            "-encryption-key", cfg.key,
            "-data-encryption-method", cfg.method.toString(),
            "-protocol-type", "SOCKS5",
            "-listen-ip", "127.0.0.1", "-listen-port", port.toString(),
            "-local-dns-port", dns.toString(),
            "-max-active-resolvers", cfg.maxActive.toString(),
            "-log-level", "INFO",
        )
        val pb = ProcessBuilder(cmd).directory(dir).redirectErrorStream(true)
        pb.environment()["TMPDIR"] = tmp.absolutePath
        pb.environment()["HOME"] = dir.absolutePath
        val p = pb.start()
        proc = p
        Thread({ read(p) }, "mdns-reader").apply { isDaemon = true }.start()
    }

    /** Waits until the SOCKS port accepts connections. */
    override fun awaitListening(timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (!alive) return false
            if (accepting(port)) return true
            Thread.sleep(250)
        }
        return false
    }

    override fun stop() {
        val p = proc ?: return
        stopping = true
        proc = null
        p.destroy()
        if (!p.waitFor(1500, TimeUnit.MILLISECONDS)) p.destroyForcibly()
    }

    private fun read(p: Process) {
        runCatching {
            BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8)).use { r ->
                while (true) {
                    val raw = r.readLine() ?: break
                    val line = ANSI.replace(raw, "").trim().replace(cfg.key.ifBlank { "\u0000" }, "***")
                    if (line.isNotEmpty()) { track(line); onLine(line.take(400)) }
                }
            }
        }
        val code = runCatching { p.waitFor() }.getOrDefault(-1)
        if (!stopping) onExit(code)
    }

    /** Counts the resolvers the client accepted or rejected. Handles both log formats:
     *  `Resolver 1.2.3.4 (domain) ... UP MTU` and the current
     *  `✅ Accepted ... via 1.2.3.4:53` / `❌ Rejected ... via 1.2.3.4:53`. */
    private fun track(line: String) {
        LOADED.find(line)?.let { m -> onLoaded(m.groupValues[1].toIntOrNull() ?: 0); return }
        val via = VIA.find(line)?.groupValues?.get(1)?.trim('[', ']')
        if (via != null) {
            val accepted = line.contains("accepted", ignoreCase = true)
            val rejected = line.contains("rejected", ignoreCase = true)
            if (accepted || rejected) {
                val (u, d) = synchronized(this) {
                    if (accepted) { downs.remove(via); ups.add(via) } else { ups.remove(via); downs.add(via) }
                    ups.size to downs.size
                }
                onResolvers(u, d)
            }
            return
        }
        val r = RESOLVER.find(line) ?: return
        val st = MTU.find(line)?.groupValues?.get(1)?.uppercase() ?: return
        val k = r.groupValues[1] + "|" + r.groupValues[2]
        val (u, d) = synchronized(this) {
            if (st == "UP") { downs.remove(k); ups.add(k) } else { ups.remove(k); downs.add(k) }
            ups.size to downs.size
        }
        onResolvers(u, d)
    }

    private fun accepting(p: Int) = p > 0 && runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", p), 400) }
    }.isSuccess

    private fun free(p: Int) = runCatching {
        ServerSocket().use { it.reuseAddress = true; it.bind(InetSocketAddress("127.0.0.1", p)) }
    }.isSuccess

    private fun freePort(pref: Int, avoid: Int): Int {
        for (i in 0 until 40) { val p = pref + i; if (p <= 65535 && p != avoid && free(p)) return p }
        return -1
    }

    private companion object {
        const val LIB = "libmasterdns.so"
        val ANSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
        val LOADED = Regex("(?i)Loaded Resolvers:\\s*(\\d+)")
        val VIA = Regex("(?i)\\bvia\\s+(\\[[0-9a-fA-F:.]+]|[0-9a-fA-F:.]+):(\\d{1,5})\\b")
        val RESOLVER = Regex("(?i)resolver\\s+(\\S+)\\s+\\(([^)]*)\\)")
        val MTU = Regex("(?i)\\b(UP|DOWN)\\s+MTU")
    }
}
