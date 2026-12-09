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
    val ip: String = "v4",             // v4 | v6 | both — which address family to scan and carry
    val noize: String = "",            // "" = the per-protocol default; else firewall|balanced|aggressive|light|off
    val logLevel: String = "info",     // info | debug | trace
    val viaProxy: Boolean = false,     // reach the WARP servers through a proxy found on this line
    /** Resolved at connect time from the finder, never persisted: it dies with the proxy. */
    val upstream: String = "",
) {
    fun toBundle() = Bundle().apply {
        putString("protocol", protocol); putString("scan", scan)
        putBoolean("h2", h2); putBoolean("fragment", fragment)
        putString("ip", ip); putString("noize", noize); putString("logLevel", logLevel)
        putBoolean("viaProxy", viaProxy); putString("upstream", upstream)
    }

    fun save(ctx: Context) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString("protocol", protocol).putString("scan", scan)
            .putBoolean("h2", h2).putBoolean("fragment", fragment)
            .putString("ip", ip).putString("noize", noize).putString("logLevel", logLevel)
            .putBoolean("viaProxy", viaProxy).commit()
    }

    companion object {
        private const val FILE = "aether"
        val PROTOCOLS = listOf("masque" to "MASQUE", "wg" to "WireGuard", "gool" to "WARP-in-WARP")
        val SCANS = listOf(
            "turbo" to "توربو", "balanced" to "متعادل", "thorough" to "کامل",
            "stealth" to "مخفی", "ironclad" to "تضمینی",
        )

        /** Which address families the endpoint scan asks for (`--ip`). */
        val IPS = listOf("v4" to "IPv4", "v6" to "IPv6", "both" to "دوگانه")

        /** How hard the handshake is dressed up (`--noize`); blank keeps the per-protocol default. */
        val NOIZES = listOf(
            "" to "خودکار", "firewall" to "فایروال", "balanced" to "متعادل",
            "aggressive" to "تهاجمی", "light" to "سبک", "off" to "خاموش",
        )

        /** How much the core writes to the log (`--log-level`). */
        val LOGS = listOf("info" to "عادی", "debug" to "اشکال‌زدایی", "trace" to "ردیابی")

        fun load(ctx: Context): AetherConfig {
            val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            return AetherConfig(
                protocol = p.getString("protocol", "masque").orEmpty(),
                scan = p.getString("scan", "turbo").orEmpty(),
                h2 = p.getBoolean("h2", false),
                fragment = p.getBoolean("fragment", false),
                ip = p.getString("ip", "v4").orEmpty(),
                noize = p.getString("noize", "").orEmpty(),
                logLevel = p.getString("logLevel", "info").orEmpty(),
                viaProxy = p.getBoolean("viaProxy", false),
            )
        }

        fun fromBundle(b: Bundle) = AetherConfig(
            protocol = b.getString("protocol", "masque").orEmpty(),
            scan = b.getString("scan", "turbo").orEmpty(),
            h2 = b.getBoolean("h2", false),
            fragment = b.getBoolean("fragment", false),
            ip = b.getString("ip", "v4").orEmpty(),
            noize = b.getString("noize", "").orEmpty(),
            logLevel = b.getString("logLevel", "info").orEmpty(),
            viaProxy = b.getBoolean("viaProxy", false),
            upstream = b.getString("upstream", "").orEmpty(),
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
            put("RUST_LOG", cfg.logLevel.ifBlank { "info" })
            put("AETHER_LOG_LEVEL", cfg.logLevel.ifBlank { "info" })
            put("AETHER_SOCKS", "127.0.0.1:$SOCKS_PORT")
            put("AETHER_PROTOCOL", cfg.protocol)
            put("AETHER_SCAN", cfg.scan)
            put("AETHER_IP", cfg.ip.ifBlank { "v4" })
            put("AETHER_QUICK_RECONNECT", if (cfg.protocol == "wg") "0" else "1")
            put("AETHER_CONFIG", File(dir, "aether.toml").absolutePath)
            put(
                "AETHER_NOIZE",
                cfg.noize.ifBlank { if (cfg.protocol == "masque") "firewall" else "balanced" },
            )
            // Reaching Cloudflare through a proxy this line can actually dial (found by ProxyFinder).
            if (cfg.upstream.isNotBlank()) put("AETHER_UPSTREAM", cfg.upstream)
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
