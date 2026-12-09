package com.multicore.next.core

import android.content.Context
import android.os.Bundle
import ca.psiphon.PsiphonTunnel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What the user chose for Psiphon. */
data class PsiphonConfig(
    /** Exit country (EgressRegion), "" for the best one. */
    val region: String = "",
    /** Upstream proxies to try in turn, as `socks5://ip:port` / `http://ip:port`; empty = connect directly. */
    val proxies: List<String> = emptyList(),
) {
    fun toBundle() = Bundle().apply {
        putString("region", region)
        putStringArray("proxies", proxies.toTypedArray())
    }

    companion object {
        fun fromBundle(b: Bundle) = PsiphonConfig(
            b.getString("region", ""), b.getStringArray("proxies")?.toList().orEmpty(),
        )

        /** Countries Psiphon has servers in (the exit choice). Fallback only — see [shippedRegions]. */
        val REGIONS = listOf(
            "AT", "AU", "BE", "BG", "BR", "CA", "CH", "CZ", "DE", "DK", "EE", "ES", "FI", "FR", "GB", "HU",
            "ID", "IE", "IN", "IT", "JP", "LV", "NL", "NO", "PL", "RO", "RS", "SE", "SG", "SK", "US",
        )

        /** What the shipped entry list really carries: how many servers per exit country, decoded once. */
        data class Shipped(val servers: Int, val regions: List<Pair<String, Int>>)

        private var shippedCache: Shipped? = null

        fun shippedRegions(ctx: Context): Shipped {
            shippedCache?.let { return it }
            val counts = LinkedHashMap<String, Int>()
            var servers = 0
            runCatching {
                val text = ctx.assets.open("server_entries.txt").bufferedReader().use { it.readText() }
                val region = Regex("\"region\":\"([A-Z]{2})\"")
                for (token in text.split(WHITESPACE)) {
                    if (token.isEmpty()) continue
                    val entry = unhex(token) ?: continue
                    val found = region.find(entry) ?: continue
                    servers++
                    val cc = found.groupValues[1]
                    counts[cc] = (counts[cc] ?: 0) + 1
                }
            }
            val out = Shipped(servers, counts.entries.sortedByDescending { it.value }.map { it.key to it.value })
            shippedCache = out
            return out
        }

        /** Each line of the entries file is the hex of one server entry; null when it is not. */
        private fun unhex(s: String): String? {
            if (s.length % 2 != 0) return null
            val bytes = ByteArray(s.length / 2)
            for (i in bytes.indices) {
                val hi = Character.digit(s[i * 2], 16)
                val lo = Character.digit(s[i * 2 + 1], 16)
                if (hi < 0 || lo < 0) return null
                bytes[i] = ((hi shl 4) or lo).toByte()
            }
            return String(bytes, Charsets.UTF_8)
        }

        private val WHITESPACE = Regex("\\s+")
    }
}

/**
 * Psiphon's official tunnel-core, run in SOCKS mode: it offers a local SOCKS5 port, the VPN
 * service bridges the TUN to it. With upstream proxies the core is started once per proxy until
 * one carries a tunnel ("you → proxy → Psiphon server"), which is the way in when Psiphon's own
 * ways are blocked on the line.
 */
class PsiphonCore(
    private val ctx: Context,
    private val cfg: PsiphonConfig,
    private val protect: (Int) -> Boolean,
    private val onLine: (String) -> Unit,
    private val onConnected: () -> Unit,
    private val onExit: (Int) -> Unit,
) : SocksCore {

    @Volatile private var tunnel: PsiphonTunnel? = null
    @Volatile private var stopping = false
    @Volatile private var connected = false
    @Volatile private var attemptEnded = false
    private var driver: Thread? = null

    override val port = SOCKS_PORT

    override val alive: Boolean get() = driver?.isAlive == true && !stopping

    override fun start() {
        val entries = runCatching {
            ctx.assets.open("server_entries.txt").bufferedReader().use { it.readText().trim() }
        }.getOrDefault("")
        stopping = false
        connected = false
        driver = Thread({ drive(entries) }, "psiphon-driver").also { it.start() }
    }

    /** The SOCKS port is fixed, so the TUN can be built straight away; traffic flows once a tunnel is up. */
    override fun awaitListening(timeoutMs: Long): Boolean = alive || connected

    override fun stop() {
        stopping = true
        val t = tunnel
        tunnel = null
        // Stopping waits for the Go controller to unwind: never on the caller's thread.
        if (t != null) Thread({ runCatching { t.stop() } }, "psiphon-stop").start()
    }

    // ── the attempts ────────────────────────────────────────────────────────────────────────────

    private fun drive(entries: String) {
        val attempts: List<String?> = if (cfg.proxies.isEmpty()) listOf(null) else cfg.proxies.take(MAX_PROXIES)
        for ((i, proxy) in attempts.withIndex()) {
            if (stopping) return
            onLine(
                if (proxy == null) "» اتصال مستقیم به Psiphon"
                else "» پروکسی ${i + 1} از ${attempts.size}: ${proxy.substringAfter("://")}",
            )
            val budget = if (proxy == null) DIRECT_SECS else PROXY_SECS
            if (attempt(entries, proxy, budget)) {
                // Connected: stay until stopped or the controller exits by itself.
                while (!stopping && !attemptEnded) Thread.sleep(500)
                if (!stopping) onExit(0)
                return
            }
        }
        if (!stopping) {
            onLine("» هیچ‌کدام از مسیرها وصل نشد")
            onExit(-1)
        }
    }

    /** One start of the core; true when it connected within [seconds]. */
    private fun attempt(entries: String, proxy: String?, seconds: Int): Boolean {
        connected = false
        attemptEnded = false
        val t = PsiphonTunnel.newPsiphonTunnel(Host(config(proxy, seconds)))
        t.setVpnMode(false)
        tunnel = t
        try {
            t.startTunneling(entries)
        } catch (e: Exception) {
            onLine("» شروع نشد: ${e.message}")
            return false
        }
        val end = System.currentTimeMillis() + (seconds + 8) * 1000L
        while (System.currentTimeMillis() < end && !stopping) {
            if (connected) { onConnected(); return true }
            if (attemptEnded) break
            Thread.sleep(300)
        }
        if (!stopping) {
            tunnel = null
            // Stopping first, and waiting: the next attempt reuses the port and the data folder.
            runCatching { t.stop() }
        }
        return false
    }

    private fun config(proxy: String?, seconds: Int): String = JSONObject().apply {
        put("PropagationChannelId", "FFFFFFFFFFFFFFFF")
        put("SponsorId", "1111111111111111")
        put("EgressRegion", cfg.region)
        put("EstablishTunnelTimeoutSeconds", seconds)
        put("DataDirectory", File(ctx.filesDir, "psiphon").apply { mkdirs() }.absolutePath)
        put("ClientVersion", "1")
        put("TunnelProtocol", "")
        put("LocalSocksProxyPort", SOCKS_PORT)
        // The server list Psiphon keeps fresh, instead of living on the entries compiled into the APK.
        put("RemoteServerListURLs", urls(REMOTE_LIST))
        put("RemoteServerListDownloadFilename", File(ctx.filesDir, "psiphon_remote_server_list").absolutePath)
        put("ObfuscatedServerListRootURLs", urls(OSL))
        put("ObfuscatedServerListDownloadDirectory", File(ctx.filesDir, "psiphon_osl").apply { mkdirs() }.absolutePath)
        put("RemoteServerListSignaturePublicKey", RSL_KEY)
        put("ServerEntrySignaturePublicKey", ENTRY_KEY)
        put("ExchangeObfuscationKey", EXCHANGE_KEY)
        // Iran's own tactics (protocol choice, padding, server priority) are downloaded when the region is known.
        put("DeviceRegion", "IR")
        put("ConnectionWorkerPoolSize", 12)
        put("EmitDiagnosticNotices", true)
        // A resolver the operator does not intercept, tried before the system's.
        put("DNSResolverPreferredAlternateServers", JSONArray(listOf("208.67.222.222:5353", "9.9.9.9:9953", "208.67.220.220:5353")))
        put("DNSResolverPreferAlternateServerProbability", 1.0)
        put("DNSResolverAttemptsPerPreferredServer", 2)
        if (proxy != null) put("UpstreamProxyURL", proxy)
    }.toString()

    private fun urls(list: List<Triple<String, Int, Boolean>>) = JSONArray().apply {
        list.forEach { (url, after, skip) ->
            put(
                JSONObject()
                    .put("URL", android.util.Base64.encodeToString(url.toByteArray(), android.util.Base64.NO_WRAP))
                    .put("OnlyAfterAttempts", after)
                    .put("SkipVerify", skip),
            )
        }
    }

    private inner class Host(private val json: String) : PsiphonTunnel.HostService {
        override fun getContext(): Context = ctx
        override fun getPsiphonConfig(): String = json
        override fun bindToDevice(fd: Long) {
            if (!protect(fd.toInt())) throw PsiphonTunnel.Exception("protect(fd=$fd) failed")
        }
        override fun onConnected() { connected = true }
        override fun onConnecting() { onLine("» Psiphon: در حال اتصال…") }
        override fun onUpstreamProxyError(message: String?) { onLine("» خطای پروکسی: ${message.orEmpty().take(160)}") }
        override fun onExiting() { attemptEnded = true }
        override fun onConnectedServerRegion(region: String?) { onLine("» سرور Psiphon: $region") }
        override fun onClientRegion(region: String?) { onLine("» کشور شما از دید Psiphon: $region") }
        override fun onDiagnosticMessage(message: String) {
            val m = message.take(220)
            if (INTERESTING.containsMatchIn(m)) onLine(m)
        }
    }

    private companion object {
        const val SOCKS_PORT = 20830
        const val MAX_PROXIES = 8
        const val DIRECT_SECS = 120
        const val PROXY_SECS = 40
        val INTERESTING = Regex("(?i)error|fail|connected|tunnel|server list|upstream|region")

        val REMOTE_LIST = listOf(
            Triple("https://s3.amazonaws.com/psiphon/web/iohq-waa4-q4dt/server_list_compressed", 0, false),
            Triple("https://www.gpallthingsnumberweather.com/web/iohq-waa4-q4dt/server_list_compressed", 2, true),
            Triple("https://www.storagejsstrategiesfabulous.com/web/iohq-waa4-q4dt/server_list_compressed", 2, true),
            Triple("https://www.diamondberlingamerplanet.com/web/iohq-waa4-q4dt/server_list_compressed", 2, true),
        )
        val OSL = listOf(
            Triple("https://s3.amazonaws.com/psiphon/web/iohq-waa4-q4dt/osl", 0, false),
            Triple("https://www.gpallthingsnumberweather.com/web/iohq-waa4-q4dt/osl", 2, true),
            Triple("https://www.storagejsstrategiesfabulous.com/web/iohq-waa4-q4dt/osl", 2, true),
            Triple("https://www.diamondberlingamerplanet.com/web/iohq-waa4-q4dt/osl", 2, true),
        )
        const val RSL_KEY = "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM="
        const val ENTRY_KEY = "sHuUVTWaRyh5pZwy4UguSgkwmBe0EHtJJkoF5WrxmvA="
        const val EXCHANGE_KEY = "DpXzloJk1Hw6aSzmKKky0xcahsEHubch81Mi6K0XMlU="
    }
}
