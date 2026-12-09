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
    val ech: String = "",              // "" = off | auto | require — Encrypted Client Hello
    val echDns: String = "",           // resolver for the ECH key: udp://, tcp:// or https://
    val echDomain: String = "",        // domain whose HTTPS record holds the ECH key
    val masqueSni: String = "",        // server name the MASQUE handshake wears; blank = engine's own choice
) {
    fun toBundle() = Bundle().apply {
        putString("protocol", protocol); putString("scan", scan)
        putBoolean("h2", h2); putBoolean("fragment", fragment)
        putString("ip", ip); putString("noize", noize); putString("logLevel", logLevel)
        putBoolean("viaProxy", viaProxy); putString("upstream", upstream)
        putString("ech", ech); putString("echDns", echDns); putString("echDomain", echDomain)
        putString("masqueSni", masqueSni)
    }

    fun save(ctx: Context) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString("protocol", protocol).putString("scan", scan)
            .putBoolean("h2", h2).putBoolean("fragment", fragment)
            .putString("ip", ip).putString("noize", noize).putString("logLevel", logLevel)
            .putBoolean("viaProxy", viaProxy)
            .putString("ech", ech).putString("echDns", echDns).putString("echDomain", echDomain)
            .putString("masqueSni", masqueSni).commit()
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

        /** Encrypted Client Hello (`--ech`): off, asked for, or demanded. */
        val ECHS = listOf("" to "خاموش", "auto" to "خودکار", "require" to "سخت‌گیرانه")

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
                ech = p.getString("ech", "").orEmpty(),
                echDns = p.getString("echDns", "").orEmpty(),
                echDomain = p.getString("echDomain", "").orEmpty(),
                masqueSni = p.getString("masqueSni", "").orEmpty(),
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
            ech = b.getString("ech", "").orEmpty(),
            echDns = b.getString("echDns", "").orEmpty(),
            echDomain = b.getString("echDomain", "").orEmpty(),
            masqueSni = b.getString("masqueSni", "").orEmpty(),
        )
    }
}

/**
 * Aether (Cloudflare WARP over MASQUE / WireGuard / WARP-in-WARP) as a child process,
 * configured through AETHER_* environment variables, offering a local SOCKS5 port. The
 * port is open before the tunnel carries anything, so [startProbing] decides when the
 * session is really connected.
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
    @Volatile private var probing = false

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
            // Encrypted Client Hello: blank = off, otherwise "auto" (ask, carry on) or "require" (refuse cleartext SNI).
            if (cfg.ech.isNotBlank()) put("AETHER_ECH", cfg.ech)
            if (cfg.echDns.isNotBlank()) put("AETHER_ECH_DNS", cfg.echDns.trim())
            if (cfg.echDomain.isNotBlank()) put("AETHER_ECH_DOMAIN", cfg.echDomain.trim())
            // The server name the MASQUE handshake wears; blank leaves the choice to the engine.
            if (cfg.masqueSni.isNotBlank()) put("AETHER_MASQUE_SNI", cfg.masqueSni.trim())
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
        probing = false
        proc = p
        Thread({ read(p) }, "aether-reader").apply { isDaemon = true }.start()
    }

    override fun awaitListening(timeoutMs: Long): Boolean {
        // The SOCKS port opens early in some modes; the TUN may be built as soon as the core is alive.
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (!alive) return false
            if (listening || accepting()) {
                startProbing()
                return true
            }
            Thread.sleep(200)
        }
        return alive
    }

    /**
     * The listener coming up says nothing about the tunnel — it is bound before WARP carries a
     * single byte, and reporting "connected" there is what made a dead session look alive. So
     * connected means one real request came back through the port: a SOCKS CONNECT to 1.1.1.1:443,
     * a target every WARP exit has to be able to reach.
     */
    private fun startProbing() {
        if (probing || stopping) return
        probing = true
        Thread({
            onLine("» پورت محلی باز شد؛ در انتظار تونل WARP…")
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
                !stopping && alive -> onLine(
                    "» تونل WARP برقرار نشد؛ سطح گزارش را روی «اشکال‌زدایی» بگذارید و دوباره وصل شوید",
                )
            }
        }, "aether-probe").apply { isDaemon = true; start() }
    }

    /** One SOCKS5 handshake plus a CONNECT through it; true only when the tunnel carried it. */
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
            out.write(byteArrayOf(0x05, 0x01, 0x00, 0x01, 1, 1, 1, 1, 0x01, 0xBB.toByte()))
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
                        startProbing()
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
        /** How long the session may stay "connecting" while the probe finds no working tunnel. */
        const val PROBE_TRIES = 80
        const val PROBE_EVERY_MS = 1_500L
        val ANSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
        val LISTEN = Regex("socks5 (server )?listening on", RegexOption.IGNORE_CASE)
        val NOISE = Regex(
            "\\] (junk(\\[\\d+]|_after\\[\\d+])? sent|signature i\\d sent|sending \\d+ junk|obfuscation pre-handshake complete|verify recv \\d+ bytes|recv \\d+ bytes (from|type=)|tls verification: )",
        )
    }
}
