package com.multicore.next.core.windscribe

import android.content.Context
import android.os.Bundle
import com.multicore.next.core.AetherConfig
import com.multicore.next.core.AetherCore
import com.multicore.next.core.SocksCore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit

/** What the VPN service needs to bring one Windscribe node up. Built on the screen, never persisted raw. */
data class WindscribeConfig(
    val endpoint: String,
    val port: Int,
    val publicKey: String,
    val presharedKey: String,
    val privateKey: String,
    val address: String,
    val dns: String,
    val viaCloudflare: Boolean,
    val label: String,
) {
    fun toBundle() = Bundle().apply {
        putString("endpoint", endpoint)
        putInt("port", port)
        putString("pub", publicKey)
        putString("psk", presharedKey)
        putString("key", privateKey)
        putString("addr", address)
        putString("dns", dns)
        putBoolean("cf", viaCloudflare)
        putString("label", label)
    }

    companion object {
        fun fromBundle(b: Bundle) = WindscribeConfig(
            endpoint = b.getString("endpoint", "").orEmpty(),
            port = b.getInt("port", WindscribeApi.WG_PORT),
            publicKey = b.getString("pub", "").orEmpty(),
            presharedKey = b.getString("psk", "").orEmpty(),
            privateKey = b.getString("key", "").orEmpty(),
            address = b.getString("addr", "").orEmpty(),
            dns = b.getString("dns", "").orEmpty(),
            viaCloudflare = b.getBoolean("cf", true),
            label = b.getString("label", "").orEmpty(),
        )
    }
}

/**
 * Windscribe as a [SocksCore]: a WireGuard session held by an Xray core that offers a local SOCKS5
 * port, so the rest of the app does not need to know which provider is on the other end.
 *
 * On a line that blackholes Windscribe's addresses, the same WireGuard packets ride Cloudflare:
 * a WARP core (the Aether binary already in this APK) opens a SOCKS5 port with UDP, Xray's
 * WireGuard outbound sends its datagrams to a loopback door, and that door hands them to WARP.
 * WireGuard stays end to end with Windscribe; WARP only carries it.
 */
class WindscribeCore(
    private val ctx: Context,
    private val cfg: WindscribeConfig,
    private val onLine: (String) -> Unit,
    private val onConnected: () -> Unit,
    private val onExit: (Int) -> Unit,
) : SocksCore {

    @Volatile private var proc: Process? = null
    @Volatile private var warp: AetherCore? = null
    @Volatile private var stopping = false

    var socksPort: Int = 0
        private set

    override val port: Int get() = socksPort

    override val alive: Boolean
        get() = proc?.let { p -> runCatching { p.exitValue(); false }.getOrDefault(true) } ?: false

    override fun start() {
        val bin = File(ctx.applicationInfo.nativeLibraryDir, LIB)
        if (!bin.exists()) error("هستهٔ Xray (libxray.so) در این نسخه نیست.")
        if (cfg.endpoint.isBlank() || !WsKeys.isKey(cfg.publicKey) || !WsKeys.isKey(cfg.privateKey)) {
            error("کانفیگ Wireguard ناقص است؛ دوباره وارد شوید.")
        }

        socksPort = freePort()
        val doorPort = freePort()
        var warpPort: Int? = null

        if (cfg.viaCloudflare) {
            onLine("» روشن کردن تونل WARP برای عبور از کلادفلر…")
            val core = AetherCore(
                ctx,
                AetherConfig(protocol = "wg", scan = "turbo", ip = "v4", noize = "balanced", logLevel = "info"),
                { line -> onLine(line) },
                onConnected = {},
                onExit = { code -> if (!stopping) onLine("» WARP بسته شد (کد $code)") },
            )
            warp = core
            core.start()
            warpPort = core.port
        }

        val dir = File(ctx.filesDir, "windscribe").apply { mkdirs() }
        val file = File(dir, "core.json")
        file.writeText(configJson(doorPort, warpPort), Charsets.UTF_8)
        onLine("» اجرای WireGuard روی ${cfg.label.ifBlank { cfg.endpoint }}")

        val pb = ProcessBuilder(bin.absolutePath, "run", "-c", file.absolutePath)
            .directory(dir)
            .redirectErrorStream(true)
        pb.environment().apply {
            put("TMPDIR", ctx.cacheDir.absolutePath)
            put("HOME", dir.absolutePath)
            put("XRAY_LOCATION_ASSET", dir.absolutePath)
        }
        val p = pb.start()
        stopping = false
        proc = p
        Thread({ read(p) }, "windscribe-reader").apply { isDaemon = true }.start()
    }

    /**
     * Waits for the core to really carry traffic: WARP first (when used), then the WireGuard
     * handshake proved by an HTTP request through the SOCKS port. The TUN is built only after this.
     */
    override fun awaitListening(timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs

        warp?.let { w ->
            onLine("» جست‌وجوی لبهٔ سالم WARP…")
            if (!w.awaitListening(minOf(90_000L, timeoutMs))) {
                onLine("» WARP از این خط ترافیک نبرد")
                return false
            }
            onLine("» WARP بالا آمد؛ حالا WireGuard از داخل آن…")
        }

        // The listener may come up before the peer answers: a real request decides.
        var tries = 0
        while (System.currentTimeMillis() < end && !stopping) {
            if (!alive) return false
            if (probeOnce()) {
                onConnected()
                return true
            }
            tries++
            if (tries % 5 == 0) onLine("» WireGuard هنوز جواب نداده (آزمون $tries)")
            runCatching { Thread.sleep(1_200) }
        }
        return false
    }

    override fun stop() {
        stopping = true
        proc?.let { p ->
            proc = null
            p.destroy()
            if (!p.waitFor(1_500, TimeUnit.MILLISECONDS)) p.destroyForcibly()
        }
        warp?.stop()
        warp = null
    }

    // ── config ─────────────────────────────────────────────────────────────────────────────────

    private fun configJson(doorPort: Int, warpPort: Int?): String {
        val inbounds = JSONArray().put(
            JSONObject()
                .put("tag", IN_TAG)
                .put("listen", "127.0.0.1")
                .put("port", socksPort)
                .put("protocol", "socks")
                .put("settings", JSONObject().put("auth", "noauth").put("udp", true)),
        )
        if (warpPort != null) {
            inbounds.put(
                JSONObject()
                    .put("tag", DOOR_TAG)
                    .put("listen", "127.0.0.1")
                    .put("port", doorPort)
                    .put("protocol", "dokodemo-door")
                    .put("settings", JSONObject()
                        .put("address", cfg.endpoint)
                        .put("port", cfg.port)
                        .put("network", "udp")),
            )
        }

        val peers = JSONArray().put(
            JSONObject()
                .put("publicKey", cfg.publicKey)
                .put("preSharedKey", cfg.presharedKey)
                .put("endpoint", if (warpPort != null) "127.0.0.1:$doorPort" else "${cfg.endpoint}:${cfg.port}")
                .put("allowedIPs", JSONArray().put("0.0.0.0/0"))
                .put("keepAlive", 25),
        )
        val outbounds = JSONArray().put(
            JSONObject()
                .put("tag", PROXY_TAG)
                .put("protocol", "wireguard")
                .put("settings", JSONObject()
                    .put("secretKey", cfg.privateKey)
                    .put("address", JSONArray().put(withPrefix(cfg.address)))
                    .put("peers", peers)
                    .put("mtu", 1280)),
        )
        if (warpPort != null) {
            outbounds.put(
                JSONObject()
                    .put("tag", WARP_TAG)
                    .put("protocol", "socks")
                    .put("settings", JSONObject().put("servers", JSONArray().put(
                        JSONObject().put("address", "127.0.0.1").put("port", warpPort)
                    ))),
            )
        }
        outbounds.put(JSONObject().put("tag", "direct").put("protocol", "freedom"))

        val rules = JSONArray()
        if (warpPort != null) {
            rules.put(JSONObject().put("type", "field")
                .put("inboundTag", JSONArray().put(DOOR_TAG))
                .put("outboundTag", WARP_TAG))
        }
        rules.put(JSONObject().put("type", "field")
            .put("network", "tcp,udp")
            .put("outboundTag", PROXY_TAG))

        return JSONObject()
            .put("log", JSONObject().put("loglevel", "warning"))
            .put("inbounds", inbounds)
            .put("outbounds", outbounds)
            .put("routing", JSONObject().put("domainStrategy", "AsIs").put("rules", rules))
            .toString()
    }

    private fun withPrefix(address: String): String {
        val a = address.trim()
        return if (a.contains('/')) a else "$a/32"
    }

    // ── process ────────────────────────────────────────────────────────────────────────────────

    private fun read(p: Process) {
        runCatching {
            BufferedReader(InputStreamReader(p.inputStream, Charsets.UTF_8)).use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    val t = ANSI.replace(line, "").trim()
                    if (t.isEmpty()) continue
                    // Xray's own start-up chatter is not worth the user's log; failures and
                    // warnings are.
                    if (t.contains("[Warning]") || t.contains("[Error]") || t.contains("failed", true)) {
                        onLine(t.take(260))
                    }
                }
            }
        }
        val code = runCatching { p.waitFor() }.getOrDefault(-1)
        if (!stopping) onExit(code)
    }

    /**
     * SOCKS5 CONNECT to a real HTTP endpoint; true only when a response came back. The address is
     * an IP literal on purpose: the core can then be proved without relying on a Go resolver that
     * may have no `/etc/resolv.conf` in an Android app sandbox.
     */
    private fun probeOnce(): Boolean = runCatching {
        Socket().use { s ->
            s.soTimeout = 6_000
            s.connect(InetSocketAddress("127.0.0.1", socksPort), 1_500)
            val out = s.getOutputStream()
            val inp = s.getInputStream()
            out.write(byteArrayOf(0x05, 0x01, 0x00)); out.flush()
            if (!exact(inp, 2).contentEquals(byteArrayOf(0x05, 0x00))) return false

            val host = "one.one.one.one"
            // ATYP 0x01, 1.1.1.1, port 80. A plain HTTP answer proves the tunnel carries packets.
            out.write(byteArrayOf(0x05, 0x01, 0x00, 0x01, 1, 1, 1, 1, 0x00, 0x50))
            out.flush()
            val head = exact(inp, 4)
            if (head.size != 4 || head[1] != 0x00.toByte()) return false
            val atyp = head[3].toInt() and 0xFF
            val skip = when (atyp) {
                0x01 -> 4
                0x04 -> 16
                0x03 -> (exact(inp, 1).firstOrNull()?.toInt() ?: return false) and 0xFF
                else -> return false
            }
            if (exact(inp, skip + 2).isEmpty()) return false

            out.write("GET / HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            val status = BufferedReader(InputStreamReader(inp, Charsets.US_ASCII)).readLine().orEmpty()
            status.startsWith("HTTP/") &&
                (status.contains(" 200") || status.contains(" 204") || status.contains(" 301") ||
                    status.contains(" 302") || status.contains(" 308"))
        }
    }.getOrDefault(false)

    private fun exact(inp: java.io.InputStream, n: Int): ByteArray {
        if (n <= 0) return ByteArray(0)
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = inp.read(buf, off, n - off)
            if (r < 0) break
            off += r
        }
        return if (off == n) buf else ByteArray(0)
    }

    private fun freePort(): Int = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1")).use { it.localPort }

    private companion object {
        const val LIB = "libxray.so"
        const val IN_TAG = "in"
        const val DOOR_TAG = "door"
        const val PROXY_TAG = "proxy"
        const val WARP_TAG = "warp"
        val ANSI = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]")
    }
}
