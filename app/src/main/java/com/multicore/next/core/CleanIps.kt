package com.multicore.next.core

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * «IP تمیز» of Psiphon: clean CDN edge addresses for the fronted rung, found and proved on this
 * phone's own line, then handed to the official core through
 * `DNSResolverPreresolvedIPAddressCIDRs` so it dials OUR addresses instead of whatever the
 * operator's DNS answers for Psiphon's fronting names.
 *
 * What it rests on (measured on the reference implementation's line): Psiphon's fronted protocols
 * dial a CDN edge — Akamai for 10 of the 11 fronted entries shipped, Fastly for one — at whatever
 * address DNS gives for a generated name like `a1014.na.akamai.net`, with a random SNI. On a line
 * where that resolution is hijacked or slow, a clean edge connected in 2.5 s where DNS took 8.
 *
 * The pipeline is deliberately the cheap half of the reference implementation — it needs no
 * second Psiphon running in a second process:
 *  1. **candidates**: the fronting names Psiphon itself dials, resolved here (each address brings
 *     its neighbours — the /24, or the last 256 of an IPv6), plus random addresses from the
 *     providers' own ranges — which of those sources, which providers, which families and how many
 *     is the page's «تنظیمات اسکن» ([ScanOptions]);
 *  2. **TLS**: straight to `ip:443` with a random SNI, and the certificate has to be the
 *     provider's — a hijacker cannot present an Akamai certificate, which is what makes this
 *     filter honest;
 *  3. **the data pre-check**: one request through the edge whose Host is one of Psiphon's own
 *     meek fronts. Psiphon's meek server answers a cookieless request with Go's
 *     `404 page not found`, so that answer proves data crosses; an edge that completes TLS and
 *     then says nothing at all is settled as dead here — that is exactly how the IPv4 edges that
 *     "answer TLS and carry nothing" are weeded out;
 *  4. **the real test** ([realTest] / [CleanProbe]): a throwaway Psiphon given only the address,
 *     on its own port and a fresh folder — the best of what just passed get it automatically
 *     ([ScanOptions.realTop]), and the page can ask for it again on any selection. What comes back
 *     is the tunnel's up-time and the ping of a whole request through it.
 *
 * The list keeps everything: what survived, with its ping, tappable to **choose** ([togglePin]) —
 * and chosen addresses are all the clean rung is given ([cidrsOf]).
 */
object CleanIps {

    private const val FILE = "psiphon/clean-ips.json"
    private const val MAX_KEEP = 200
    /** Budget for one TLS dial. */
    private const val TLS_MS = 3_000
    /** Total budget for the data pre-check of one address. An answering edge takes 0.5–2 s. */
    private const val EDGE_MS = 10_000
    /** How many of the TLS-passing addresses get the data pre-check, fastest first. */
    private const val PRECHECK_TOP = 40
    private const val TLS_WORKERS = 24
    private const val EDGE_WORKERS = 16
    private const val HARVEST_WORKERS = 16

    /** Where candidates may come from. */
    private val SOURCES = setOf("names", "around", "ranges")
    /** The choices the page offers for the two counts. */
    val MAX_CHOICES = listOf(250, 500, 1000)
    val REAL_CHOICES = listOf(0, 4, 6)

    class Provider(
        val key: String,
        /** Psiphon's own id for the CDN: the key of `DNSResolverPreresolvedIPAddressCIDRs`. */
        val id: String,
        val certRe: Regex,
        val names: (Int) -> List<String>,
        val ranges: List<String>,
    )

    private val rnd = SecureRandom()

    val PROVIDERS: Map<String, Provider> = linkedMapOf(
        "akamai" to Provider(
            "akamai", "BACEC04E64813F2B", Regex("akamai", RegexOption.IGNORE_CASE),
            // Psiphon's own fronting names: a(1xx..19xx).(dsc)?(b|d|g|g2|na|r|w7).akamai.net
            names = { n ->
                val parts = listOf("b", "d", "g", "g2", "na", "r", "w7")
                val out = LinkedHashSet<String>()
                var guard = 0
                while (out.size < n && guard++ < n * 4) {
                    out += "a${100 + rnd.nextInt(1900)}.${if (rnd.nextBoolean()) "dsc" else ""}${parts[rnd.nextInt(parts.size)]}.akamai.net"
                }
                out.toList()
            },
            ranges = listOf(
                "2.16.0.0/13", "23.0.0.0/12", "23.32.0.0/11", "23.192.0.0/11",
                "95.100.0.0/15", "184.24.0.0/13", "104.64.0.0/10",
            ),
        ),
        "fastly" to Provider(
            "fastly", "089D05B86ACE8D3B", Regex("fastly", RegexOption.IGNORE_CASE),
            names = { listOf("j.sni.global.fastly.net", "k.sni.global.fastly.net", "l.sni.global.fastly.net", "m.sni.global.fastly.net") },
            ranges = listOf("151.101.0.0/16", "146.75.0.0/16", "199.232.0.0/16"),
        ),
    )

    // ── what the page asks for ──────────────────────────────────────────────────────────────────

    /**
     * One run's settings — the page's «تنظیمات اسکن», kept between runs. The defaults are what this
     * app did before the settings existed, so an untouched page scans exactly as it used to.
     */
    data class ScanOptions(
        /** Which CDNs' edges to look for. */
        val providers: Set<String> = setOf("akamai", "fastly"),
        /** Which address families to keep: the found names resolve to both. */
        val families: Set<String> = setOf("v6", "v4"),
        /** Where candidates come from: the resolved edge names, their neighbours, the providers' ranges. */
        val sources: Set<String> = setOf("names", "around", "ranges"),
        /** The most candidates one run may dial. */
        val maxIps: Int = 500,
        /** How many of the best get the real test right after the scan; 0 for none. */
        val realTop: Int = 4,
    )

    @Volatile private var opts: ScanOptions? = null

    fun options(ctx: Context): ScanOptions {
        opts?.let { return it }
        val p = ctx.applicationContext.getSharedPreferences("psiphon", Context.MODE_PRIVATE)
        fun set(key: String, def: String) =
            p.getString(key, def).orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val o = ScanOptions(
            providers = set("clean_providers", "akamai,fastly").filter { it in PROVIDERS }.toSet()
                .takeIf { it.isNotEmpty() } ?: setOf("akamai"),
            families = set("clean_families", "v6,v4").filter { it == "v4" || it == "v6" }.toSet()
                .takeIf { it.isNotEmpty() } ?: setOf("v4", "v6"),
            sources = set("clean_sources", "names,around,ranges").filter { it in SOURCES }.toSet()
                .takeIf { it.isNotEmpty() } ?: setOf("names"),
            maxIps = p.getInt("clean_max", 500).takeIf { it in MAX_CHOICES } ?: 500,
            realTop = p.getInt("clean_real", 4).takeIf { it in REAL_CHOICES } ?: 4,
        )
        opts = o
        return o
    }

    fun setOptions(ctx: Context, o: ScanOptions) {
        opts = o
        ctx.applicationContext.getSharedPreferences("psiphon", Context.MODE_PRIVATE).edit()
            .putString("clean_providers", o.providers.joinToString(","))
            .putString("clean_families", o.families.joinToString(","))
            .putString("clean_sources", o.sources.joinToString(","))
            .putInt("clean_max", o.maxIps)
            .putInt("clean_real", o.realTop)
            .apply()
    }

    /** One toggle of a chip: [v] in or out, and never the last one of a group. */
    fun toggleSet(cur: Set<String>, v: String): Set<String> =
        if (v in cur) cur - v else cur + v

    // ── the list ────────────────────────────────────────────────────────────────────────────────

    /**
     * One address. [ok]: answered TLS with the provider's certificate. [edge]: what the data
     * pre-check said — `""` not run, `origin` Psiphon's own meek server answered (data crosses),
     * `other` something answered, `silent` TLS completed and nothing came back at all. [pin]: chosen
     * by hand. [real]: the throwaway Psiphon's verdict — `null` not tested, `"ok"`, `"fail"` — with
     * how long it took and the ping of a whole request through it.
     */
    data class Entry(
        val ip: String,
        val provider: String,
        val addedAt: Long,
        val ok: Boolean = false,
        val tlsMs: Long? = null,
        val edge: String = "",
        val edgeMs: Long? = null,
        val testedAt: Long = 0L,
        val pin: Boolean = false,
        val real: String? = null,
        val realMs: Long? = null,
        val ping: Long? = null,
        val egress: String? = null,
    ) {
        val v6: Boolean get() = ip.contains(':')
    }

    /** The user's own address lines: added untested — only a test or a «انتخاب» puts one forward. */
    data class AddResult(val added: Int, val bad: List<String>)

    /** What a scan or a real test is doing, for the page. */
    data class Job(
        val running: Boolean = false,
        /** harvest | tls | edge | real | done */
        val stage: String = "",
        val startedAt: Long = 0L,
        val endedAt: Long = 0L,
        val done: Int = 0,
        val total: Int = 0,
        val ok: Int = 0,
        val edgeDone: Int = 0,
        val origin: Int = 0,
        val silent: Int = 0,
        /** The real test's own counts and the address it is on right now. */
        val realDone: Int = 0,
        val realTotal: Int = 0,
        val realOk: Int = 0,
        val current: String = "",
        val currentSince: Long = 0L,
        val note: String = "",
    )

    data class State(val list: List<Entry> = emptyList(), val job: Job = Job())

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> get() = _state

    private val lock = Any()
    @Volatile private var gen = 0
    private fun mine(my: Int) = my == gen

    private val runner = Executors.newSingleThreadExecutor { Thread(it, "clean-ips-scan").apply { isDaemon = true } }
    private val work = Executors.newFixedThreadPool(TLS_WORKERS) { Thread(it, "clean-ips").apply { isDaemon = true } }

    /** The sockets in flight: «توقف» closes them, since a blocked read never notices a flag. */
    private val live: MutableSet<Socket> =
        Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Socket, Boolean>())

    // ── reading and writing ─────────────────────────────────────────────────────────────────────

    private fun file(ctx: Context) = File(ctx.filesDir, FILE)

    /** The list on disk, as written — no sorting, no state. */
    private fun read(ctx: Context): List<Entry> =
        runCatching { parse(JSONArray(file(ctx).readText())) }.getOrDefault(emptyList())

    /** Read the list in once, for the page. */
    fun load(ctx: Context) {
        synchronized(lock) {
            if (_state.value.list.isNotEmpty()) return
            _state.value = _state.value.copy(list = sorted(read(ctx)))
        }
    }

    /** The list on disk is the truth: the VPN process reads what this one's scan wrote. */
    private fun reload(ctx: Context): List<Entry> {
        val ordered = sorted(read(ctx))
        _state.value = _state.value.copy(list = ordered)
        return ordered
    }

    private fun save(ctx: Context, list: List<Entry>) {
        synchronized(lock) {
            runCatching {
                val f = file(ctx)
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeText(JSONArray().apply { list.forEach { put(toJson(it)) } }.toString())
                if (!tmp.renameTo(f)) f.writeText(tmp.readText())
            }
        }
    }

    private fun toJson(e: Entry) = JSONObject().apply {
        put("ip", e.ip); put("provider", e.provider); put("addedAt", e.addedAt)
        put("ok", e.ok); put("tlsMs", e.tlsMs ?: -1); put("edge", e.edge)
        put("edgeMs", e.edgeMs ?: -1); put("testedAt", e.testedAt)
        if (e.pin) put("pin", true)
        e.real?.let { put("real", it) }
        put("realMs", e.realMs ?: -1); put("ping", e.ping ?: -1)
        e.egress?.let { put("egress", it) }
    }

    private fun parse(a: JSONArray): List<Entry> {
        val out = ArrayList<Entry>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val ip = o.optString("ip")
            if (ip.isEmpty() || !isIp(ip)) continue
            out += Entry(
                ip = ip,
                provider = o.optString("provider", "akamai"),
                addedAt = o.optLong("addedAt"),
                ok = o.optBoolean("ok"),
                tlsMs = o.optLong("tlsMs", -1).takeIf { it >= 0 },
                edge = o.optString("edge"),
                edgeMs = o.optLong("edgeMs", -1).takeIf { it >= 0 },
                testedAt = o.optLong("testedAt"),
                pin = o.optBoolean("pin"),
                real = o.optString("real").takeIf { it.isNotEmpty() },
                realMs = o.optLong("realMs", -1).takeIf { it >= 0 },
                ping = o.optLong("ping", -1).takeIf { it >= 0 },
                egress = o.optString("egress").takeIf { it.isNotEmpty() },
            )
        }
        return out
    }

    /**
     * Chosen first (they are what the rung will get), then what is known to work through the
     * address — a whole tunnel, then carried data, then TLS — then the quickest of those.
     */
    private fun sorted(list: List<Entry>): List<Entry> = list.sortedWith(
        compareByDescending<Entry> { it.pin }
            .thenByDescending { rank(it) }
            .thenBy { it.ping ?: Long.MAX_VALUE }
            .thenBy { it.tlsMs ?: Long.MAX_VALUE }
            .thenByDescending { it.addedAt },
    )

    private fun rank(e: Entry) = when {
        e.real == "ok" -> 5
        e.edge == "origin" -> 4
        e.real == "fail" -> 1
        e.edge == "other" && e.ok -> 3
        e.ok && e.edge != "silent" -> 2
        else -> 0
    }

    // ── what Psiphon is given ───────────────────────────────────────────────────────────────────

    /**
     * Rung E's `DNSResolverPreresolvedIPAddressCIDRs`: the addresses chosen by hand when there are
     * any — they alone are what the rung gets, because the user asked for them — otherwise the best
     * [max] that are not known dead, a whole tunnel or the pre-check's winners first (the quickest
     * of those first). Empty when there is nothing — and then the clean-IP rung is not in the
     * ladder at all.
     */
    fun configCidrs(ctx: Context, max: Int = 8): Map<String, List<String>> = cidrsOf(reload(ctx), max)

    /** The same, from a list already on the page — no second read of the file. */
    fun cidrsOf(all: List<Entry>, max: Int = 8): Map<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>()
        fun cidr(e: Entry) = e.ip + if (e.v6) "/128" else "/32"
        val pinned = all.filter { it.pin }
        val good = if (pinned.isNotEmpty()) pinned else {
            val proven = all.filter { it.real == "ok" || it.edge == "origin" }
            // Two proven addresses stand on their own. Until then TLS-only answers fill in — but an
            // address the pre-check called silent never does: that is the IPv4 "carries nothing" case.
            if (proven.size >= 2) proven else all.filter { it.ok && it.edge != "silent" }
        }
        for ((key, p) in PROVIDERS) {
            val here = good.filter { it.provider == key }
            if (here.isEmpty()) continue
            // A hand-picked set is taken whole; an automatic one is bounded to the fastest [max].
            val use = if (pinned.isNotEmpty()) here
            else here.sortedWith(compareBy<Entry> { it.ping ?: Long.MAX_VALUE }.thenBy { it.tlsMs ?: Long.MAX_VALUE }).take(max)
            out[p.id] = use.map(::cidr)
        }
        return out
    }

    fun usableCount(ctx: Context): Int = configCidrs(ctx).values.sumOf { it.size }

    /** How many addresses the ladder would actually be given, from the list the page already holds. */
    fun usableCount(all: List<Entry>): Int = cidrsOf(all).values.sumOf { it.size }

    // ── choosing and adding ─────────────────────────────────────────────────────────────────────

    /** «انتخاب» on a row: chosen addresses are all the clean rung gets, until they are let go. */
    fun togglePin(ctx: Context, ip: String) {
        val app = ctx.applicationContext
        synchronized(lock) {
            val list = read(app)
            val i = list.indexOfFirst { it.ip == ip }
            if (i < 0) return
            val out = ArrayList(list)
            out[i] = out[i].copy(pin = !out[i].pin)
            save(app, out)
            _state.value = _state.value.copy(list = sorted(out))
        }
    }

    fun clearPins(ctx: Context) {
        val app = ctx.applicationContext
        synchronized(lock) {
            val list = read(app)
            if (list.none { it.pin }) return
            val out = list.map { it.copy(pin = false) }
            save(app, out)
            _state.value = _state.value.copy(list = sorted(out))
        }
    }

    /** The user's own addresses, one per line: they join the list untested, provider of their row's. */
    fun addUser(ctx: Context, text: String, provider: String): AddResult {
        val app = ctx.applicationContext
        val key = if (provider in PROVIDERS) provider else PROVIDERS.keys.first()
        val now = System.currentTimeMillis()
        val good = LinkedHashSet<String>()
        val bad = ArrayList<String>()
        for (line in text.lineSequence()) {
            val s = line.trim().trim(',', ';')
            if (s.isEmpty()) continue
            val c = canonical(s)
            if (c == null || isBogon(c)) { bad += s; continue }
            good += c
        }
        if (good.isEmpty()) return AddResult(0, bad)
        synchronized(lock) {
            val out = ArrayList(read(app))
            for (ip in good) if (out.none { it.ip == ip }) out += Entry(ip, key, now)
            save(app, out)
            _state.value = _state.value.copy(list = sorted(out))
        }
        return AddResult(good.size, bad)
    }

    /** What the shipped entries say about one fronting provider: its Host headers and its entries. */
    class Fronted(val hosts: List<String>, val entries: List<String>)

    @Volatile private var frontedCache: Map<String, Fronted>? = null

    /**
     * One reading of the 1.3 MB list for every provider at once, whoever asks first: the pre-check's
     * workers and the real test all ask, and each would otherwise parse its own copy. Keyed by
     * Psiphon's own `frontingProviderID`.
     */
    fun fronted(ctx: Context): Map<String, Fronted> {
        frontedCache?.let { return it }
        synchronized(lock) {
            frontedCache?.let { return it }
            val hosts = LinkedHashMap<String, LinkedHashSet<String>>()
            val entries = LinkedHashMap<String, ArrayList<String>>()
            runCatching {
                val text = ctx.assets.open("server_entries.txt").bufferedReader().use { it.readText() }
                for (line in text.lineSequence()) {
                    val hex = line.trim()
                    if (hex.isEmpty()) continue
                    val json = decodeEntry(hex) ?: continue
                    val pid = json.optString("frontingProviderID")
                    if (pid.isEmpty()) continue
                    val caps = json.optJSONArray("capabilities") ?: continue
                    if ((0 until caps.length()).none { caps.optString(it) == "FRONTED-MEEK" }) continue
                    entries.getOrPut(pid) { ArrayList() } += hex
                    val h = hosts.getOrPut(pid) { LinkedHashSet() }
                    val many = json.optJSONArray("meekFrontingHosts")
                    if (many != null && many.length() > 0) {
                        for (i in 0 until many.length()) many.optString(i).takeIf { it.isNotBlank() }?.let { h += it }
                    } else {
                        json.optString("meekFrontingHost").takeIf { it.isNotBlank() }?.let { h += it }
                    }
                }
            }
            val res = hosts.keys.union(entries.keys).associateWith { pid ->
                Fronted(hosts[pid]?.toList() ?: emptyList(), entries[pid]?.toList() ?: emptyList())
            }
            frontedCache = res
            return res
        }
    }

    /** The Host headers Psiphon sends through each provider's edges, from the shipped entries. */
    fun frontingHosts(ctx: Context): Map<String, List<String>> = fronted(ctx).mapValues { it.value.hosts }

    /** The shipped entries of one provider, hex lines: what a real test of its addresses is given. */
    fun frontedEntries(ctx: Context, providerId: String): List<String> =
        fronted(ctx)[providerId]?.entries ?: emptyList()

    /** One line of server_entries.txt: hex of "ip port secret certificate {json}". */
    private fun decodeEntry(hex: String): JSONObject? {
        if (hex.length % 2 != 0) return null
        val bytes = ByteArray(hex.length / 2)
        for (i in bytes.indices) {
            val hi = Character.digit(hex[2 * i], 16)
            val lo = Character.digit(hex[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            bytes[i] = ((hi shl 4) or lo).toByte()
        }
        val s = String(bytes, Charsets.UTF_8)
        val at = s.indexOf('{')
        if (at < 0) return null
        return runCatching { JSONObject(s.substring(at)) }.getOrNull()
    }

    // ── addresses ───────────────────────────────────────────────────────────────────────────────

    private val V4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    private fun isV4(s: String): Boolean =
        V4.find(s)?.groupValues?.drop(1)?.all { (it.toIntOrNull() ?: 999) <= 255 } == true

    private fun isIp(s: String) = isV4(s) || (s.contains(':') && canonical(s) != null)

    /** An IP written the one way the list compares it: IPv4 as is, IPv6 compressed (RFC 5952). */
    internal fun canonical(s: String): String? {
        val t = s.trim()
        if (isV4(t)) return t.split('.').joinToString(".") { it.toInt().toString() }
        if (!t.contains(':') || !Regex("^[0-9A-Fa-f:.]+$").matches(t)) return null
        val groups = ipv6Groups(t) ?: return null
        return compactV6(groups)
    }

    /** The eight 16-bit groups of an IPv6 literal, or null. No DNS: a literal only. */
    private fun ipv6Groups(s: String): IntArray? {
        if (s.count { it == ':' } < 2 || s.contains(":::")) return null
        val parts = s.split("::")
        if (parts.size > 2) return null
        fun groups(x: String): List<Int>? = if (x.isEmpty()) emptyList() else x.split(':').map { g ->
            if (g.isEmpty() || g.length > 4) return null
            g.toIntOrNull(16) ?: return null
        }
        val left = groups(parts[0]) ?: return null
        val right = if (parts.size == 2) groups(parts[1]) ?: return null else emptyList()
        val fill = 8 - left.size - right.size
        if (parts.size == 1 && fill != 0) return null
        if (parts.size == 2 && fill < 1) return null
        return (left + List(if (parts.size == 2) fill else 0) { 0 } + right).toIntArray()
    }

    private fun compactV6(g: IntArray): String {
        var bestAt = -1
        var bestLen = 0
        var i = 0
        while (i < 8) {
            if (g[i] == 0) {
                var j = i
                while (j < 8 && g[j] == 0) j++
                if (j - i > bestLen && j - i >= 2) { bestAt = i; bestLen = j - i }
                i = j
            } else i++
        }
        if (bestAt < 0) return g.joinToString(":") { Integer.toHexString(it) }
        val head = (0 until bestAt).joinToString(":") { Integer.toHexString(g[it]) }
        val tail = (bestAt + bestLen until 8).joinToString(":") { Integer.toHexString(g[it]) }
        return "$head::$tail"
    }

    private fun isBogon(ip: String): Boolean = if (isV4(ip)) {
        Regex("""^(0|10|127)\.|^169\.254\.|^172\.(1[6-9]|2\d|3[01])\.|^192\.168\.|^100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7])\.""").containsMatchIn(ip)
    } else {
        Regex("^(::|fe80:|fc|fd)", RegexOption.IGNORE_CASE).containsMatchIn(ip) || ip == "::1"
    }

    private fun v4ToInt(ip: String): Long = ip.split('.').fold(0L) { a, b -> a * 256 + b.toLong() }
    private fun intToV4(n: Long) = "${(n shr 24) and 255}.${(n shr 16) and 255}.${(n shr 8) and 255}.${n and 255}"

    /** Every host address of [ip]'s /[bits] (no .0, no .255). */
    private fun expandV4(ip: String, bits: Int): List<String> {
        val size = 1L shl (32 - bits)
        val base = (v4ToInt(ip) / size) * size
        return (0 until size).mapNotNull { k ->
            (base + k).takeIf { (it and 255L) != 0L && (it and 255L) != 255L }?.let(::intToV4)
        }
    }

    /** The 256 neighbours in the same edge cluster: the last group's low byte. */
    private fun expandV6(ip: String): List<String> {
        val g = ipv6Groups(ip) ?: return emptyList()
        val hi = g[7] and 0xff00
        return (0 until 256).map { k -> compactV6(g.copyOf().also { it[7] = hi + k }) }
    }

    private fun sampleRanges(p: Provider, n: Int): List<String> {
        val out = LinkedHashSet<String>()
        var k = 0
        while (k++ < n * 3 && out.size < n) {
            val (base, bits) = p.ranges[rnd.nextInt(p.ranges.size)].split('/')
            val size = 1L shl (32 - bits.toInt())
            val v = v4ToInt(base) + (rnd.nextLong() and Long.MAX_VALUE) % size
            if ((v and 255L) != 0L && (v and 255L) != 255L) out += intToV4(v)
        }
        return out.toList()
    }

    /** The edges this phone's DNS maps Psiphon's own fronting names to. */
    private fun harvest(p: Provider, count: Int, my: Int): List<String> {
        val names = p.names(count)
        if (names.isEmpty()) return emptyList()
        val found = Collections.synchronizedSet(LinkedHashSet<String>())
        val next = AtomicInteger()
        val latch = CountDownLatch(minOf(HARVEST_WORKERS, names.size))
        repeat(minOf(HARVEST_WORKERS, names.size)) {
            work.execute {
                try {
                    while (mine(my)) {
                        val i = next.getAndIncrement()
                        if (i >= names.size) break
                        runCatching { InetAddress.getAllByName(names[i]) }.getOrNull()?.forEach { a ->
                            canonical(a.hostAddress.orEmpty().substringBefore('%'))
                                ?.takeIf { !isBogon(it) }?.let { found += it }
                        }
                    }
                } finally { latch.countDown() }
            }
        }
        latch.await()
        return found.toList()
    }

    // ── the tests ───────────────────────────────────────────────────────────────────────────────

    private fun randomSni(): String {
        val a = "abcdefghijklmnopqrstuvwxyz"
        val n = 4 + rnd.nextInt(2)
        return (0 until n).map { a[rnd.nextInt(26)] }.joinToString("") +
            listOf(".com", ".org", ".net")[rnd.nextInt(3)]
    }

    /** Any certificate: what is checked is whose it is, not whether this phone trusts it. */
    private val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }
    private val tlsFactory by lazy {
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAll), rnd) }.socketFactory
    }

    private fun isProviders(s: SSLSocket, p: Provider): Boolean {
        val cert = s.session.peerCertificates.firstOrNull() as? X509Certificate
        val names = (cert?.subjectX500Principal?.name.orEmpty()) + " " +
            runCatching {
                cert?.subjectAlternativeNames?.joinToString(" ") { it.getOrNull(1)?.toString().orEmpty() }
            }.getOrNull().orEmpty()
        return p.certRe.containsMatchIn(names)
    }

    private data class Tls(val ok: Boolean, val ms: Long?)

    /** TLS straight to ip:443 with a random SNI; ok only when the certificate is the provider's. */
    private fun tlsTest(ip: String, p: Provider): Tls {
        val t0 = System.nanoTime()
        val raw = Socket(Proxy.NO_PROXY)
        live += raw
        return try {
            raw.use {
                raw.connect(InetSocketAddress(InetAddress.getByName(ip), 443), TLS_MS)
                raw.soTimeout = TLS_MS
                val sni = randomSni()
                // SNI travels as this socket's peer host (createSocket's `host` argument), which is
                // what the platform's Conscrypt sends in the ClientHello.
                (tlsFactory.createSocket(raw, sni, 443, true) as SSLSocket).use { s ->
                    s.startHandshake()
                    if (isProviders(s, p)) Tls(true, (System.nanoTime() - t0) / 1_000_000) else Tls(false, null)
                }
            }
        } catch (e: Exception) {
            Tls(false, null)
        } finally {
            live -= raw
        }
    }

    private enum class Edge { ORIGIN, OTHER, SILENT, NOTLS }

    /** What a whole answer says: the meek server's own 404, or anything else. */
    private fun edgeAnswer(head: String): Edge {
        val status = head.substringBefore("\r\n")
        val body = head.substringAfter("\r\n\r\n", "")
        return if (status.startsWith("HTTP/1.") && status.contains(" 404") && body.startsWith("404 page not found")) {
            Edge.ORIGIN
        } else Edge.OTHER
    }

    private fun edgeTry(ip: String, p: Provider, host: String, deadline: Long): Edge {
        fun left() = (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(1L).toInt()
        val raw = Socket(Proxy.NO_PROXY)
        live += raw
        var tls = false
        var got = 0
        return try {
            raw.connect(InetSocketAddress(InetAddress.getByName(ip), 443), minOf(5_000, left()))
            raw.soTimeout = left()
            val sni = randomSni()
            val s = tlsFactory.createSocket(raw, sni, 443, true) as SSLSocket
            s.startHandshake()
            if (!isProviders(s, p)) return Edge.NOTLS
            tls = true
            s.outputStream.write(
                ("GET / HTTP/1.1\r\nHost: $host\r\nUser-Agent: Mozilla/5.0\r\nAccept: */*\r\nConnection: close\r\n\r\n")
                    .toByteArray(Charsets.US_ASCII),
            )
            s.outputStream.flush()
            val buf = ByteArray(2048)
            val sb = StringBuilder()
            while (sb.length < 4096) {
                s.soTimeout = left()
                val n = s.inputStream.read(buf)
                if (n < 0) break
                got += n
                sb.append(String(buf, 0, n, Charsets.ISO_8859_1))
                if (sb.contains("\r\n\r\n") && edgeAnswer(sb.toString()) == Edge.ORIGIN) break
            }
            if (got == 0) Edge.SILENT else edgeAnswer(sb.toString())
        } catch (e: Exception) {
            when {
                !tls -> Edge.NOTLS
                got == 0 -> Edge.SILENT
                else -> Edge.OTHER
            }
        } finally {
            runCatching { raw.close() }
            live -= raw
        }
    }

    private fun weight(e: Edge) = when (e) {
        Edge.ORIGIN -> 3; Edge.OTHER -> 2; Edge.SILENT -> 1; Edge.NOTLS -> 0
    }

    /** OTHER over SILENT over NOTLS: any answer at all means data crossed. */
    private fun combine(a: Edge?, b: Edge): Edge = when {
        a == null -> b
        weight(b) > weight(a) -> b
        else -> a
    }

    /**
     * The data pre-check: one request through the edge whose Host is one of Psiphon's own meek
     * fronts for this provider, two fronts tried against one shared deadline. Psiphon's meek
     * server answers a cookieless request with Go's `404 page not found` — that answer is what
     * "data crosses" means here.
     */
    private fun edgeCheck(ip: String, p: Provider, hosts: List<String>, my: Int): Edge {
        if (hosts.isEmpty()) return Edge.OTHER
        val start = SystemClock.elapsedRealtime()
        val shuffledHosts = hosts.toMutableList().also { Collections.shuffle(it, rnd) }
        val picks = shuffledHosts.let { if (it.size >= 2) it.take(2) else listOf(it[0]) }
        var best: Edge? = null
        for (h in picks) {
            if (!mine(my)) break
            val deadline = start + if (best == null) EDGE_MS / 2 else EDGE_MS
            val r = edgeTry(ip, p, h, deadline)
            best = combine(best, r)
            if (r == Edge.ORIGIN) break
        }
        return best ?: Edge.NOTLS
    }

    // ── the scan ────────────────────────────────────────────────────────────────────────────────

    fun scan(ctx: Context) {
        val app = ctx.applicationContext
        synchronized(lock) { if (_state.value.job.running) return }
        val my = ++gen
        _state.value = _state.value.copy(
            job = Job(running = true, stage = "harvest", startedAt = System.currentTimeMillis()),
        )
        runner.execute {
            try {
                runScan(app, my)
            } catch (t: Throwable) {
                if (mine(my)) publish { it.copy(note = t.message ?: t.javaClass.simpleName) }
            } finally {
                if (mine(my)) {
                    publish {
                        it.copy(running = false, stage = "done", endedAt = System.currentTimeMillis())
                    }
                }
            }
        }
    }

    /** «توقف»: the run stops writing at once, and whatever is in flight is closed. */
    fun cancel() {
        gen++
        live.toList().forEach { runCatching { it.close() } }
        val j = _state.value.job
        if (j.running) {
            _state.value = _state.value.copy(
                job = j.copy(running = false, stage = "done", endedAt = System.currentTimeMillis(), current = ""),
            )
        }
    }

    private fun publish(change: (Job) -> Job) {
        val my = gen
        _state.value = if (my == gen) _state.value.copy(job = change(_state.value.job)) else _state.value
    }

    private fun runScan(app: Context, my: Int) {
        val opts = options(app)
        val all = reload(app)
        val seen = all.mapTo(HashSet<String>()) { it.ip }
        val cand = ArrayList<Pair<String, String>>()
        for (key in opts.providers) {
            val p = PROVIDERS[key] ?: continue
            // The neighbours hang off the found names, so the names are resolved either way when
            // either of the two is on; only «نام‌ها» itself puts the found addresses in the list.
            val needSeeds = "names" in opts.sources || "around" in opts.sources
            val seeds = if (needSeeds) harvest(p, if (key == "akamai") 200 else 4, my) else emptyList()
            if (!mine(my)) return
            val around = ArrayList<String>()
            if ("around" in opts.sources) {
                for (ip in seeds) {
                    if (ip.contains(':')) { if ("v6" in opts.families) around += expandV6(ip) }
                    else if ("v4" in opts.families) around += expandV4(ip, 24)
                }
            }
            val ranges = if ("ranges" in opts.sources && "v4" in opts.families) {
                sampleRanges(p, opts.maxIps / 3)
            } else emptyList()
            val own = if ("names" in opts.sources) {
                seeds.filter { if (it.contains(':')) "v6" in opts.families else "v4" in opts.families }
            } else emptyList()
            // The found edges themselves first, then their own ranges, then neighbours shuffled so
            // one cluster does not take the whole budget.
            val aroundShuffled = around.toMutableList().also { Collections.shuffle(it, rnd) }
            val order = own + ranges + aroundShuffled
            for (ip in order) if (ip !in seen && !isBogon(ip)) { seen += ip; cand += ip to key }
        }
        if (!mine(my)) return
        val list = cand.take(opts.maxIps)
        publish {
            it.copy(
                stage = "tls", total = list.size, done = 0, ok = 0, edgeDone = 0, origin = 0, silent = 0,
                realDone = 0, realTotal = 0, realOk = 0, current = "",
                note = if (list.isEmpty()) {
                    "هیچ آدرسی پیدا نشد؛ منبع یا خانوادهٔ دیگری را هم انتخاب کنید، یا DNS این گوشی را بررسی کنید."
                } else "",
            )
        }
        if (list.isEmpty()) return

        // ── stage 1: TLS with the provider's certificate required ──
        val found = Collections.synchronizedList(ArrayList<Triple<String, String, Long>>())
        val next = AtomicInteger()
        runWorkers(minOf(TLS_WORKERS, list.size), my) {
            while (mine(my)) {
                val i = next.getAndIncrement()
                if (i >= list.size) break
                val (ip, key) = list[i]
                val r = tlsTest(ip, PROVIDERS.getValue(key))
                if (!mine(my)) break
                synchronized(found) { if (r.ok) found += Triple(ip, key, r.ms ?: 0L) }
                publish {
                    val d = it.done + 1
                    it.copy(done = d, ok = found.size)
                }
            }
        }
        if (!mine(my)) return
        val now = System.currentTimeMillis()
        val fresh = found.toList()
        // Re-read at the write: a «انتخاب» tapped while the scan ran must not be written over.
        save(app, merge(reload(app), fresh, now))
        if (fresh.isEmpty()) return

        // ── stage 2: the data pre-check on the fastest of each family ──
        val ranked = sorted(reload(app)).filter { e -> fresh.any { it.first == e.ip } }
        val pick = ranked.filter { it.v6 }.take((PRECHECK_TOP + 1) / 2) +
            ranked.filter { !it.v6 }.take(PRECHECK_TOP / 2)
        if (pick.isEmpty()) return
        publish { it.copy(stage = "edge", total = pick.size, done = 0) }
        val hosts = frontingHosts(app)
        val verdicts = java.util.concurrent.ConcurrentHashMap<String, String>()
        val eNext = AtomicInteger()
        runWorkers(minOf(EDGE_WORKERS, pick.size), my) {
            while (mine(my)) {
                val i = eNext.getAndIncrement()
                if (i >= pick.size) break
                val e = pick[i]
                val p = PROVIDERS.getValue(e.provider)
                val v = edgeCheck(e.ip, p, hosts[p.id].orEmpty(), my)
                if (!mine(my)) break
                verdicts[e.ip] = when (v) {
                    Edge.ORIGIN -> "origin"; Edge.SILENT -> "silent"; Edge.NOTLS -> "notls"; Edge.OTHER -> "other"
                }
                publish {
                    val d = it.edgeDone + 1
                    it.copy(
                        edgeDone = d,
                        origin = verdicts.values.count { v -> v == "origin" },
                        silent = verdicts.values.count { v -> v == "silent" },
                    )
                }
            }
        }
        if (!mine(my)) return
        save(app, applyEdges(reload(app), verdicts, System.currentTimeMillis()))

        // ── stage 3: «سنجش واقعی» — the best of what just passed get a throwaway Psiphon ──
        if (opts.realTop <= 0) return
        val freshIps = fresh.mapTo(HashSet()) { it.first }
        val best = sorted(reload(app)).filter { it.ip in freshIps && it.ok }
        val realPick = best.filter { it.v6 }.take((opts.realTop + 1) / 2) +
            best.filter { !it.v6 }.take(opts.realTop / 2)
        if (realPick.isEmpty()) return
        runReal(app, my, realPick.map { it.ip })
    }

    /**
     * «سنجش واقعی» of [ips], one after another: each gets a throwaway Psiphon of its own — its own
     * port, a fresh folder, only that address. The list keeps every verdict with its ping.
     */
    fun realTest(ctx: Context, ips: List<String>) {
        val app = ctx.applicationContext
        if (ips.isEmpty()) return
        synchronized(lock) { if (_state.value.job.running) return }
        val my = ++gen
        _state.value = _state.value.copy(
            job = Job(running = true, stage = "real", startedAt = System.currentTimeMillis(), realTotal = ips.size),
        )
        runner.execute {
            try {
                runReal(app, my, ips)
            } catch (t: Throwable) {
                if (mine(my)) publish { it.copy(note = t.message ?: t.javaClass.simpleName) }
            } finally {
                if (mine(my)) {
                    publish {
                        it.copy(running = false, stage = "done", endedAt = System.currentTimeMillis(), current = "")
                    }
                }
            }
        }
    }

    /** One test after another; every write checks the run is still the current one. */
    private fun runReal(app: Context, my: Int, ips: List<String>) {
        publish { it.copy(stage = "real", realTotal = ips.size, realDone = 0, realOk = 0, current = "") }
        var done = 0
        var ok = 0
        for (ip in ips) {
            if (!mine(my)) return
            val entry = read(app).firstOrNull { it.ip == ip }
            val provider = entry?.let { PROVIDERS[it.provider] }
            if (entry == null || provider == null) {
                done++
                publish { it.copy(realDone = done, realOk = ok) }
                continue
            }
            publish {
                it.copy(current = ip, currentSince = System.currentTimeMillis(), realDone = done, realOk = ok)
            }
            val r = CleanProbe.test(app, ip, provider.id) { mine(my) }
            if (!mine(my)) return
            done++
            if (r.ok) ok++
            save(app, applyReal(read(app), ip, r, System.currentTimeMillis()))
            publish { it.copy(realDone = done, realOk = ok, current = "") }
        }
    }

    /** Writes the real test's verdict into one row; a fresh verdict replaces the old one. */
    private fun applyReal(all: List<Entry>, ip: String, r: CleanProbe.Outcome, now: Long): List<Entry> {
        val i = all.indexOfFirst { it.ip == ip }
        if (i < 0) return all
        val out = ArrayList(all)
        out[i] = out[i].copy(
            real = if (r.ok) "ok" else "fail",
            realMs = r.ms,
            ping = if (r.ok) r.pingMs else null,
            egress = if (r.ok) r.egress else null,
            testedAt = now,
        )
        return sorted(out)
    }

    /** Writes the TLS results into the list, bounded to [MAX_KEEP]. */
    private fun merge(all: List<Entry>, fresh: List<Triple<String, String, Long>>, now: Long): List<Entry> {
        val out = ArrayList(all)
        for ((ip, key, ms) in fresh) {
            val i = out.indexOfFirst { it.ip == ip }
            val e = if (i >= 0) out[i] else Entry(ip, key, now)
            val upd = e.copy(ok = true, tlsMs = ms, testedAt = now)
            if (i >= 0) out[i] = upd else out += upd
        }
        return sorted(out).take(MAX_KEEP)
    }

    private fun applyEdges(all: List<Entry>, verdicts: Map<String, String>, now: Long): List<Entry> {
        if (verdicts.isEmpty()) return all
        val out = ArrayList(all)
        for (i in out.indices) {
            val v = verdicts[out[i].ip] ?: continue
            out[i] = out[i].copy(edge = v, edgeMs = out[i].edgeMs, testedAt = now)
        }
        return sorted(out)
    }

    /** [count] workers pulling from one index; each returns when the work is gone or the run is. */
    private fun runWorkers(count: Int, my: Int, body: () -> Unit) {
        val latch = CountDownLatch(count)
        repeat(count) {
            work.execute {
                try {
                    body()
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await()
    }
}
