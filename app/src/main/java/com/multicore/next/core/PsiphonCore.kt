package com.multicore.next.core

import android.content.Context
import android.os.Bundle
import ca.psiphon.PsiphonTunnel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** What the user chose for Psiphon. */
data class PsiphonConfig(
    /** Exit country (EgressRegion); "" for the best one Psiphon can actually reach. */
    val region: String = "",
) {
    fun toBundle() = Bundle().apply {
        putString("region", region)
    }

    companion object {
        fun fromBundle(b: Bundle) = PsiphonConfig(b.getString("region", ""))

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

/** The ordinary data folder; the clean-IP rung gets its own so replay cannot pin a stale answer onto it. */
private const val PSIPHON_DIR = "psiphon"
private const val CLEAN_DIR = "psiphon-clean"

private const val RSL_KEY = "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM="
private const val ENTRY_KEY = "sHuUVTWaRyh5pZwy4UguSgkwmBe0EHtJJkoF5WrxmvA="
private const val EXCHANGE_KEY = "DpXzloJk1Hw6aSzmKKky0xcahsEHubch81Mi6K0XMlU="

private val REMOTE_LIST = listOf(
    Triple("https://s3.amazonaws.com/psiphon/web/iohq-waa4-q4dt/server_list_compressed", 0, false),
    Triple("https://www.gpallthingsnumberweather.com/web/iohq-waa4-q4dt/server_list_compressed", 2, true),
    Triple("https://www.storagejsstrategiesfabulous.com/web/iohq-waa4-q4dt/server_list_compressed", 2, true),
    Triple("https://www.diamondberlingamerplanet.com/web/iohq-waa4-q4dt/server_list_compressed", 2, true),
)
private val OSL = listOf(
    Triple("https://s3.amazonaws.com/psiphon/web/iohq-waa4-q4dt/osl", 0, false),
    Triple("https://www.gpallthingsnumberweather.com/web/iohq-waa4-q4dt/osl", 2, true),
    Triple("https://www.storagejsstrategiesfabulous.com/web/iohq-waa4-q4dt/osl", 2, true),
    Triple("https://www.diamondberlingamerplanet.com/web/iohq-waa4-q4dt/osl", 2, true),
)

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

/**
 * The config every Psiphon start in this app shares: the shipped sponsor ids, the keys the entry
 * list is signed with, an alternate resolver the operator does not intercept, and Iran as the
 * device region (its tactics are downloaded when the region is known).
 *
 * [probe] is the clean-IP real test's variant: a test lasts seconds, so it fetches no server list —
 * a fetched list would bring in servers of other providers, and the address under test has to get
 * the credit alone.
 */
internal fun psiphonBaseConfig(
    ctx: Context,
    socksPort: Int,
    dataDir: File,
    seconds: Int,
    region: String,
    probe: Boolean = false,
): JSONObject = JSONObject().apply {
    put("PropagationChannelId", "FFFFFFFFFFFFFFFF")
    put("SponsorId", "1111111111111111")
    put("EgressRegion", region)
    put("EstablishTunnelTimeoutSeconds", seconds)
    put("DataDirectory", dataDir.absolutePath)
    put("ClientVersion", "1")
    put("TunnelProtocol", "")
    put("LocalSocksProxyPort", socksPort)
    if (probe) {
        put("DisableRemoteServerListFetcher", true)
    } else {
        put("RemoteServerListURLs", urls(REMOTE_LIST))
        put("RemoteServerListDownloadFilename", File(ctx.filesDir, "psiphon_remote_server_list").absolutePath)
        put("ObfuscatedServerListRootURLs", urls(OSL))
        put("ObfuscatedServerListDownloadDirectory", File(ctx.filesDir, "psiphon_osl").apply { mkdirs() }.absolutePath)
    }
    put("RemoteServerListSignaturePublicKey", RSL_KEY)
    put("ServerEntrySignaturePublicKey", ENTRY_KEY)
    put("ExchangeObfuscationKey", EXCHANGE_KEY)
    put("DeviceRegion", "IR")
    put("EmitDiagnosticNotices", true)
    // A resolver the operator does not intercept, tried before the system's.
    put("DNSResolverPreferredAlternateServers", JSONArray(listOf("208.67.222.222:5353", "9.9.9.9:9953", "208.67.220.220:5353")))
    put("DNSResolverPreferAlternateServerProbability", 1.0)
    put("DNSResolverAttemptsPerPreferredServer", 2)
}

/**
 * Psiphon's official tunnel-core in SOCKS mode, driven the way it has to be driven on Iran's
 * networks: the carrier null-routes Psiphon's own server addresses, so a plain run spends its
 * whole budget dialling addresses that never answer. The session is therefore a short ladder —
 * CDN-fronted first, then fronted-preferred, then everything — each rung with its own budget and
 * its own tactics, and a rung only counts when a full TLS handshake comes back through its SOCKS
 * port. The controller reporting "connected" is not that proof: a tunnel that carries nothing is
 * a failure, not a connection.
 *
 * The VPN service builds the TUN only after that proof, so the phone keeps its ordinary
 * connection while Psiphon is still looking for a way out.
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
    /** A rung proved it carries: this, not the port, is what the TUN waits for. */
    @Volatile private var proved = false
    private var driver: Thread? = null

    override val port = SOCKS_PORT

    override val alive: Boolean get() = driver?.isAlive == true && !stopping

    override fun start() {
        val entries = runCatching {
            ctx.assets.open("server_entries.txt").bufferedReader().use { it.readText().trim() }
        }.getOrDefault("")
        stopping = false
        connected = false
        proved = false
        driver = Thread({ drive(entries) }, "psiphon-driver").also { it.start() }
    }

    /** The TUN waits for a rung to prove it carries traffic — never for the port alone. */
    override fun awaitListening(timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (!proved && alive && System.currentTimeMillis() < end) Thread.sleep(200)
        return proved
    }

    override fun stop() {
        stopping = true
        val t = tunnel
        tunnel = null
        // Stopping waits for the Go controller to unwind: never on the caller's thread.
        if (t != null) Thread({ runCatching { t.stop() } }, "psiphon-stop").start()
    }

    // ── the ladder ──────────────────────────────────────────────────────────────────────────────

    private fun drive(entries: String) {
        var countryDropped = false
        for (rung in rungs()) {
            if (stopping) return
            if (!rung.keepsCountry && cfg.region.isNotEmpty() && !countryDropped) {
                countryDropped = true
                onLine("» کشور ${cfg.region} وصل نشد؛ ادامه با بهترین کشور در دسترس")
            }
            onLine("» ${rung.label}")
            if (attempt(entries, rung)) {
                // Connected: stay until stopped or the controller exits by itself.
                while (!stopping && !attemptEnded) Thread.sleep(500)
                if (!stopping) onExit(0)
                return
            }
            if (stopping) return
            onLine("» ${rung.label} جواب نداد")
            // Replay pins the address that just failed; forget it before the next rung dials.
            runCatching { File(dataDir(rung.dir), "datastore").deleteRecursively() }
        }
        if (!stopping) {
            onLine("» هیچ‌کدام از راه‌ها وصل نشد")
            onExit(-1)
        }
    }

    /** One rung of the ladder: a budget, a label, and the config it adds to the common base. */
    private class Rung(
        val label: String,
        val seconds: Int,
        val keepsCountry: Boolean,
        /** Its own data folder when the rung must not inherit the previous rung's replayed answer. */
        val dir: String,
        val configure: (JSONObject) -> Unit,
    )

    /** What a rung wants to be, before it is numbered: description, budget, and its config. */
    private class Spec(
        val desc: String,
        val seconds: Int,
        val keeps: Boolean,
        val dir: String = PSIPHON_DIR,
        val configure: (JSONObject) -> Unit,
    )

    private fun rungs(): List<Rung> {
        // Fronted protocols terminate on an Amazon/Cloudflare edge address, never on a Psiphon-owned
        // IP, so a carrier IP blocklist cannot see them. Only a handful of the shipped entries
        // advertise them, which is why a fronted connection usually lands in one country.
        val fronted = JSONArray(FRONTED)
        val specs = ArrayList<Spec>()

        // «آی‌پی تمیز» first, when this phone has found some: the same fronted path, dialled at
        // edge addresses proved on this line instead of whatever the operator's DNS answers for
        // Psiphon's fronting names. Official config, not a fork — the core is told the addresses
        // through DNSResolverPreresolvedIPAddressCIDRs at probability 1.0. FRONTED-MEEK-OSSH alone:
        // the HTTP variant dials port 80 (the scan measures 443) and QUIC never carried.
        val cidrs: Map<String, List<String>> = runCatching { CleanIps.configCidrs(ctx) }.getOrNull() ?: emptyMap()
        if (cidrs.isNotEmpty()) {
            val n = cidrs.values.sumOf { it.size }
            specs += Spec("آی‌پی تمیزِ اسکن‌شده ($n آدرس)", 45, true, dir = CLEAN_DIR) { c ->
                c.put("InitialLimitTunnelProtocols", JSONArray(listOf("FRONTED-MEEK-OSSH")))
                c.put("InitialLimitTunnelProtocolsCandidateCount", 30)
                c.put("LimitTunnelProtocols", JSONArray(listOf("FRONTED-MEEK-OSSH")))
                c.put(
                    "DNSResolverPreresolvedIPAddressCIDRs",
                    JSONObject().apply { cidrs.forEach { e -> put(e.key, JSONArray(e.value)) } },
                )
                c.put("DNSResolverPreresolvedIPAddressProbability", 1.0)
                c.put("ConnectionWorkerPoolSize", 8)
                c.put("NetworkLatencyMultiplier", 1.5)
                tacticsOff(c)
            }
        }

        specs += Spec("فقط از راه CDN (مقاوم‌ترین راه در برابر فیلتر)", 40, true) { c ->
            c.put("InitialLimitTunnelProtocols", fronted)
            c.put("InitialLimitTunnelProtocolsCandidateCount", 30)
            // A HARD limit as well as the initial preference, so the whole budget is spent on
            // fronted candidates instead of lapsing back to the direct entries that are
            // null-routed on this carrier.
            c.put("LimitTunnelProtocols", fronted)
            c.put("ConnectionWorkerPoolSize", 12)
            // CDN paths are legitimately slower than a direct dial; without this Psiphon
            // abandons them as if they were dead.
            c.put("NetworkLatencyMultiplier", 2.0)
            tacticsOff(c)
        }
        specs += Spec("اول CDN، بعد بقیهٔ راه‌ها", 50, true) { c ->
            c.put("InitialLimitTunnelProtocols", fronted)
            c.put("InitialLimitTunnelProtocolsCandidateCount", 30)
            c.put("ConnectionWorkerPoolSize", 12)
            c.put("NetworkLatencyMultiplier", 1.5)
            tacticsOff(c)
        }
        // The only rung with tactics on: Iran's own protocol order and padding, downloaded by
        // Psiphon when it knows the device region.
        specs += Spec("همهٔ راه‌ها با تاکتیک‌های ایران", 60, false) { c ->
            c.put("ConnectionWorkerPoolSize", 12)
            c.put("NetworkLatencyMultiplier", 1.5)
        }
        return specs.mapIndexed { i, s -> Rung("راه ${i + 1}: ${s.desc}", s.seconds, s.keeps, s.dir, s.configure) }
    }

    /** With tactics off Psiphon uses this app's own protocol order, and in-proxy stops eating slots. */
    private fun tacticsOff(c: JSONObject) {
        c.put("DisableTactics", true)
        c.put("InproxyEnabled", false)
        c.put("InproxyAllowClient", false)
    }

    // ── one rung ────────────────────────────────────────────────────────────────────────────────

    /** One start of the core; true when it both connected and proved it carried traffic. */
    private fun attempt(entries: String, rung: Rung): Boolean {
        connected = false
        attemptEnded = false
        val t = PsiphonTunnel.newPsiphonTunnel(Host(config(rung)))
        t.setVpnMode(false)
        tunnel = t
        try {
            t.startTunneling(entries)
        } catch (e: Exception) {
            onLine("» شروع نشد: ${e.message}")
            return false
        }
        val end = System.currentTimeMillis() + (rung.seconds + 8) * 1000L
        var proofs = 0
        while (System.currentTimeMillis() < end && !stopping) {
            if (connected) {
                val left = end - System.currentTimeMillis()
                if (left < 4_000) break
                proofs++
                val perHost = (left / 2).coerceIn(2_000L, 8_000L)
                if (Proof.carries(SOCKS_PORT, perHost)) {
                    proved = true
                    onConnected()
                    return true
                }
                onLine("» سرور وصل شد اما ترافیکی حمل نمی‌کند (آزمون $proofs از 3)")
                if (proofs >= 3) break
                continue
            }
            if (attemptEnded) break
            Thread.sleep(300)
        }
        if (!stopping) {
            tunnel = null
            // Stopping first, and waiting: the next rung reuses the port and the data folder.
            runCatching { t.stop() }
            runCatching { Thread.sleep(400) }
        }
        return false
    }

    private fun dataDir(name: String = PSIPHON_DIR): File = File(ctx.filesDir, name).apply { mkdirs() }

    private fun config(rung: Rung): String = psiphonBaseConfig(
        ctx, SOCKS_PORT, dataDir(rung.dir), rung.seconds,
        // A country the user picked gets the clean rung and the two cheap ones. Pinning the whole
        // session to a country with no reachable server buys nothing, so the last rung lets
        // Psiphon choose.
        if (rung.keepsCountry) cfg.region else "",
    ).apply { rung.configure(this) }.toString()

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
        val INTERESTING = Regex("(?i)error|fail|connected|tunnel|server list|upstream|region")

        /** The protocols that end on a CDN edge instead of a Psiphon address the carrier can block. */
        val FRONTED = listOf("FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH", "FRONTED-MEEK-QUIC-OSSH")
    }
}
