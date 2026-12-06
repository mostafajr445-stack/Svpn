package com.multicore.next.core

import android.content.Context
import android.os.Bundle
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

/** What the user chose for Aether. Small enough to ride in an Intent. */
data class AetherConfig(
    val protocol: String = "masque",   // masque | wg | gool
    val scan: String = "turbo",        // turbo | balanced | thorough | stealth | ironclad
    val h2: Boolean = false,           // MASQUE over HTTP/2 instead of HTTP/3
    val fragment: Boolean = false,     // HTTP/2 fragmenting
) {
    fun toBundle() = Bundle().apply {
        putString("protocol", protocol); putString("scan", scan)
        putBoolean("h2", h2); putBoolean("fragment", fragment)
    }

    fun save(ctx: Context) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString("protocol", protocol).putString("scan", scan)
            .putBoolean("h2", h2).putBoolean("fragment", fragment).commit()
    }

    companion object {
        private const val FILE = "aether"
        val PROTOCOLS = listOf("masque" to "MASQUE", "wg" to "WireGuard", "gool" to "WARP-in-WARP")
        val SCANS = listOf(
            "turbo" to "توربو", "balanced" to "متعادل", "thorough" to "کامل",
            "stealth" to "مخفی", "ironclad" to "تضمینی",
        )

        fun load(ctx: Context): AetherConfig {
            val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            return AetherConfig(
                p.getString("protocol", "masque").orEmpty(), p.getString("scan", "turbo").orEmpty(),
                p.getBoolean("h2", false), p.getBoolean("fragment", false),
            )
        }

        fun fromBundle(b: Bundle) = AetherConfig(
            b.getString("protocol", "masque"), b.getString("scan", "turbo"),
            b.getBoolean("h2", false), b.getBoolean("fragment", false),
        )
    }
}

/**
 * Aether (Cloudflare WARP over MASQUE / WireGuard / WARP-in-WARP) as a child process,
 * configured through AETHER_* environment variables, offering a local SOCKS5 port. It
 * logs `socks5 server listening on 127.0.0.1:PORT` once a tunnel is really up.
 */
class AetherCore(
    private val ctx: Context,
    private val cfg: AetherConfig,
    private val onLine: (String) -> Unit,
    private val onConnected: () -> Unit,
    private val onExit: (Int) -> Unit,
) : SocksCore {

    @Volatile private var proc: Process? = null
    @Volatile private var stopping = false
    @Volatile private var listening = false

    override val port = SOCKS_PORT

    override val alive: Boolean
        get() = proc?.let { p -> runCatching { p.exitValue(); false }.getOrDefault(true) } ?: false

    override fun start() {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, LIB)
        if (!bin.exists()) error("هستهٔ Aether (libaether.so) در این نسخه نیست.")
        val dir = File(ctx.filesDir, "aether/data").apply { mkdirs() }
        val pb = ProcessBuilder(bin.absolutePath).directory(dir).redirectErrorStream(true)
        pb.environment().apply {
            put("RUST_BACKTRACE", "1")
            put("RUST_LOG", "info")
            put("AETHER_SOCKS", "127.0.0.1:$SOCKS_PORT")
            put("AETHER_PROTOCOL", cfg.protocol)
            put("AETHER_SCAN", cfg.scan)
            put("AETHER_IP", "v4")
            put("AETHER_QUICK_RECONNECT", if (cfg.protocol == "wg") "0" else "1")
            put("AETHER_CONFIG", File(dir, "aether.toml").absolutePath)
            put("AETHER_NOIZE", if (cfg.protocol == "masque") "firewall" else "balanced")
            if (cfg.protocol == "masque" || cfg.protocol == "gool") {
                put("AETHER_MASQUE_HTTP2", if (cfg.h2) "1" else "0")
                put("AETHER_MASQUE_H2_FRAGMENT", if (cfg.fragment) "1" else "0")
            }
            if (cfg.protocol == "wg" || cfg.protocol == "gool") {
                // A WireGuard keepalive draws no reply: the default 10 s "stale" limit kills healthy idle tunnels.
                put("AETHER_WG_KEEPALIVE", "5")
                put("AETHER_WG_STALE_SECS", "120")
            }
            put("TMPDIR", ctx.cacheDir.absolutePath)
            put("HOME", dir.absolutePath)
        }
        val p = pb.start()
        stopping = false
        listening = false
        proc = p
        Thread({ read(p) }, "aether-reader").apply { isDaemon = true }.start()
    }

    override fun awaitListening(timeoutMs: Long): Boolean {
        // The SOCKS port opens early in some modes; the TUN may be built as soon as the core is alive.
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (!alive) return false
            if (listening || accepting()) return true
            Thread.sleep(200)
        }
        return alive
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
                    val line = r.readLine() ?: break
                    val t = ANSI.replace(line, "").trim()
                    if (t.isEmpty() || NOISE.containsMatchIn(t)) continue
                    onLine(t.take(300))
                    // Only OUR port counts: gool opens a throw-away SOCKS listener of its own first.
                    if (LISTEN.containsMatchIn(t) && t.contains(":$SOCKS_PORT")) {
                        listening = true
                        onConnected()
                    }
                }
            }
        }
        val code = runCatching { p.waitFor() }.getOrDefault(-1)
        if (!stopping) onExit(code)
    }

    private fun accepting() = runCatching {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", SOCKS_PORT), 250) }
    }.isSuccess

    private companion object {
        const val LIB = "libaether.so"
        const val SOCKS_PORT = 20810
        val ANSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
        val LISTEN = Regex("socks5 (server )?listening on", RegexOption.IGNORE_CASE)
        val NOISE = Regex(
            "\\] (junk(\\[\\d+]|_after\\[\\d+])? sent|signature i\\d sent|sending \\d+ junk|obfuscation pre-handshake complete|verify recv \\d+ bytes|recv \\d+ bytes (from|type=)|tls verification: )",
        )
    }
}
