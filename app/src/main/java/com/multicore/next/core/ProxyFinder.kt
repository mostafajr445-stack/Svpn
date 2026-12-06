package com.multicore.next.core

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** A free proxy that answered a real relay test from THIS phone's line. kind: "s" = SOCKS5, "h" = HTTP. */
data class FoundProxy(val ip: String, val port: Int, val kind: String, val ms: Int, val cc: String) {
    val url: String get() = (if (kind == "s") "socks5://" else "http://") + "$ip:$port"
}

data class FinderState(
    val running: Boolean = false,
    val phase: String = "",
    val tested: Int = 0,
    val total: Int = 0,
    val ok: Int = 0,
    val found: List<FoundProxy> = emptyList(),
    val updatedAt: Long = 0L,
)

/**
 * Collects free proxies from public lists, keeps those that really relay, and groups them by
 * country: the work the GitHub workflow used to do, now on the phone. The test runs from the
 * phone's own line, so what survives is what THIS network can reach.
 *
 * A test is a real handshake to 1.1.1.1:443 through the proxy (SOCKS5 CONNECT, or HTTP CONNECT),
 * not just an open port. The country comes from the offline table in assets (`geoip`).
 */
object ProxyFinder {

    private val _state = MutableStateFlow(FinderState())
    val state: StateFlow<FinderState> get() = _state

    private val pool = Executors.newFixedThreadPool(96) { r -> Thread(r, "proxy-test").apply { isDaemon = true } }
    private val scope = CoroutineScope(SupervisorJob() + pool.asCoroutineDispatcher())
    private var job: Job? = null

    private const val MAX_CANDIDATES = 3000
    private const val KEEP_PER_COUNTRY = 40
    private const val R = "https://raw.githubusercontent.com"

    /** (kind, url): "s" SOCKS5, "h" HTTP. SOCKS4 is left out: Psiphon's upstream cannot use it. */
    private val SOURCES = listOf(
        "s" to "$R/proxifly/free-proxy-list/HEAD/proxies/protocols/socks5/data.txt",
        "h" to "$R/proxifly/free-proxy-list/HEAD/proxies/protocols/http/data.txt",
        "s" to "$R/TheSpeedX/PROXY-List/HEAD/socks5.txt",
        "h" to "$R/TheSpeedX/PROXY-List/HEAD/http.txt",
        "s" to "$R/monosans/proxy-list/HEAD/proxies/socks5.txt",
        "h" to "$R/monosans/proxy-list/HEAD/proxies/http.txt",
        "s" to "$R/hookzof/socks5_list/HEAD/proxy.txt",
        "s" to "$R/ShiftyTR/Proxy-List/HEAD/socks5.txt",
        "h" to "$R/ShiftyTR/Proxy-List/HEAD/http.txt",
        "s" to "$R/jetkai/proxy-list/HEAD/online-proxies/txt/proxies-socks5.txt",
        "h" to "$R/jetkai/proxy-list/HEAD/online-proxies/txt/proxies-http.txt",
        "s" to "$R/mmpx12/proxy-list/HEAD/socks5.txt",
        "h" to "$R/mmpx12/proxy-list/HEAD/http.txt",
        "s" to "$R/Zaeem20/FREE_PROXIES_LIST/HEAD/socks5.txt",
        "h" to "$R/Zaeem20/FREE_PROXIES_LIST/HEAD/http.txt",
        "s" to "$R/vakhov/fresh-proxy-list/HEAD/socks5.txt",
        "h" to "$R/vakhov/fresh-proxy-list/HEAD/http.txt",
    )

    private val LINE = Regex("^(?:(socks5h?|socks4a?|https?)://)?(\\d{1,3}(?:\\.\\d{1,3}){3}):(\\d{1,5})\\b", RegexOption.IGNORE_CASE)

    // ── public ──────────────────────────────────────────────────────────────────────────────────

    /** Loads what an earlier run found (once per process). */
    fun load(ctx: Context) {
        if (_state.value.found.isNotEmpty() || _state.value.running) return
        val f = File(ctx.filesDir, "proxies.json")
        if (!f.exists()) return
        runCatching {
            val a = JSONArray(f.readText())
            val list = (0 until a.length()).map {
                val r = a.getJSONArray(it)
                FoundProxy(r.getString(0), r.getInt(1), r.getString(2), r.getInt(3), r.getString(4))
            }
            _state.update { it.copy(found = list, ok = list.size, updatedAt = f.lastModified()) }
        }
    }

    fun byCountry(list: List<FoundProxy>): Map<String, List<FoundProxy>> =
        list.groupBy { it.cc }.mapValues { (_, v) -> v.sortedBy { it.ms } }

    /** The fastest proxies of [cc] (or of any country when null), as URLs for the core. */
    fun urls(cc: String?, n: Int = 8): List<String> {
        val all = _state.value.found
        val pick = if (cc == null) all.sortedBy { it.ms } else all.filter { it.cc == cc }.sortedBy { it.ms }
        return pick.take(n).map { it.url }
    }

    fun cancel() { job?.cancel() }

    fun start(ctx: Context) {
        if (_state.value.running) return
        val app = ctx.applicationContext
        _state.update { it.copy(running = true, phase = "دریافت فهرست‌ها", tested = 0, total = 0, ok = 0) }
        job = scope.launch {
            try { run(app) } finally { _state.update { it.copy(running = false) } }
        }
    }

    // ── the run ─────────────────────────────────────────────────────────────────────────────────

    private suspend fun run(ctx: Context) {
        val geo = Geo.load(ctx)
        val seen = HashSet<String>()
        val cand = ArrayList<Triple<String, Int, String>>()

        // Proxies that worked last time are tested first: they are the likeliest to still work.
        _state.value.found.forEach { if (seen.add("${it.ip}:${it.port}")) cand += Triple(it.ip, it.port, it.kind) }

        val fetched = SOURCES.map { (kind, url) -> scope.async { fetch(url)?.let { kind to it } } }.awaitAll().filterNotNull()
        val fresh = ArrayList<Triple<String, Int, String>>()
        for ((kind, text) in fetched) for (line in text.lineSequence()) {
            val m = LINE.find(line.trim()) ?: continue
            val scheme = m.groupValues[1].lowercase()
            if (scheme.startsWith("socks4")) continue
            val k = if (scheme.startsWith("socks5")) "s" else if (scheme.startsWith("http")) "h" else kind
            val port = m.groupValues[3].toIntOrNull()?.takeIf { it in 1..65535 } ?: continue
            val ip = m.groupValues[2]
            if (!publicIp(ip) || !seen.add("$ip:$port")) continue
            fresh += Triple(ip, port, k)
        }
        fresh.shuffle()
        cand += fresh.take(MAX_CANDIDATES - cand.size.coerceAtMost(MAX_CANDIDATES))
        if (cand.isEmpty()) {
            _state.update { it.copy(phase = "فهرستی دریافت نشد؛ اینترنت را بررسی کنید") }
            return
        }

        _state.update { it.copy(phase = "آزمایش از روی خط شما", total = cand.size) }
        val done = AtomicInteger(0)
        val okList = java.util.Collections.synchronizedList(ArrayList<FoundProxy>())
        val gate = Semaphore(96)
        kotlinx.coroutines.coroutineScope {
            cand.map { (ip, port, kind) ->
                async {
                    gate.withPermit {
                        if (isActive) {
                            val ms = relayMs(ip, port, kind)
                            val cc = if (ms != null) geo.ccOf(ip) else null
                            if (ms != null && cc != null) okList += FoundProxy(ip, port, kind, ms, cc)
                        }
                        val d = done.incrementAndGet()
                        if (d % 25 == 0 || d == cand.size) _state.update { it.copy(tested = d, ok = okList.size) }
                    }
                }
            }.awaitAll()
        }
        val kept = okList.groupBy { it.cc }.flatMap { (_, v) -> v.sortedBy { it.ms }.take(KEEP_PER_COUNTRY) }
        save(ctx, kept)
        _state.update { it.copy(found = kept, ok = kept.size, tested = cand.size, phase = "تمام شد", updatedAt = System.currentTimeMillis()) }
    }

    private fun save(ctx: Context, list: List<FoundProxy>) {
        val a = JSONArray()
        list.forEach { a.put(JSONArray().put(it.ip).put(it.port).put(it.kind).put(it.ms).put(it.cc)) }
        runCatching { File(ctx.filesDir, "proxies.json").writeText(a.toString()) }
    }

    private fun fetch(url: String): String? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 15_000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 11)")
        c.inputStream.use { it.readBytes().take(4_000_000).toByteArray().toString(Charsets.UTF_8) }
    }.getOrNull()

    private fun publicIp(ip: String): Boolean {
        val p = ip.split('.').map { it.toIntOrNull() ?: return false }
        if (p.size != 4 || p.any { it !in 0..255 }) return false
        return when {
            p[0] == 10 || p[0] == 127 || p[0] == 0 || p[0] >= 224 -> false
            p[0] == 172 && p[1] in 16..31 -> false
            p[0] == 192 && p[1] == 168 -> false
            p[0] == 169 && p[1] == 254 -> false
            p[0] == 100 && p[1] in 64..127 -> false
            else -> true
        }
    }

    /** A real relay handshake to 1.1.1.1:443; the time it took in ms, or null. */
    private fun relayMs(ip: String, port: Int, kind: String): Int? = runCatching {
        val t0 = System.nanoTime()
        Socket().use { s ->
            s.connect(InetSocketAddress(ip, port), 3_000)
            s.soTimeout = 4_000
            val out = s.getOutputStream()
            val inp = s.getInputStream()
            if (kind == "s") {
                out.write(byteArrayOf(5, 1, 0)); out.flush()
                val g = ByteArray(2); if (inp.readFully(g) != 2 || g[0] != 5.toByte() || g[1] != 0.toByte()) return null
                out.write(byteArrayOf(5, 1, 0, 1, 1, 1, 1, 1, 0x01, 0xBB.toByte())); out.flush()
                val r = ByteArray(10); if (inp.readFully(r) < 4 || r[0] != 5.toByte() || r[1] != 0.toByte()) return null
            } else {
                out.write("CONNECT 1.1.1.1:443 HTTP/1.1\r\nHost: 1.1.1.1:443\r\n\r\n".toByteArray()); out.flush()
                val b = ByteArray(32); val n = inp.read(b); if (n < 12) return null
                val head = String(b, 0, n)
                if (!head.startsWith("HTTP/1.") || !head.substring(8).trimStart().startsWith("200")) return null
            }
        }
        ((System.nanoTime() - t0) / 1_000_000).toInt()
    }.getOrNull()

    private fun java.io.InputStream.readFully(b: ByteArray): Int {
        var n = 0
        while (n < b.size) { val r = read(b, n, b.size - n); if (r < 0) break; n += r }
        return n
    }

    // ── offline IP → country ────────────────────────────────────────────────────────────────────

    /** `start,end,CC` lines (the table Tor uses); IPv4 only. */
    private class Geo(private val s: LongArray, private val e: LongArray, private val c: Array<String>) {
        fun ccOf(ip: String): String? {
            val p = ip.split('.'); if (p.size != 4) return null
            var v = 0L
            for (x in p) v = v * 256 + (x.toIntOrNull() ?: return null)
            var lo = 0; var hi = s.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (v < s[mid]) hi = mid - 1 else if (v > e[mid]) lo = mid + 1 else return c[mid]
            }
            return null
        }

        companion object {
            @Volatile private var cached: Geo? = null

            fun load(ctx: Context): Geo = cached ?: synchronized(this) {
                cached ?: parse(ctx).also { cached = it }
            }

            private fun parse(ctx: Context): Geo {
                val st = ArrayList<Long>(300_000); val en = ArrayList<Long>(300_000); val cc = ArrayList<String>(300_000)
                ctx.assets.open("geoip").bufferedReader().useLines { lines ->
                    for (l in lines) {
                        if (l.isEmpty() || l[0] == '#') continue
                        val a = l.indexOf(','); val b = l.indexOf(',', a + 1)
                        if (a < 0 || b < 0) continue
                        val code = l.substring(b + 1).trim().uppercase()
                        if (code.length != 2) continue
                        st += l.substring(0, a).toLongOrNull() ?: continue
                        en += l.substring(a + 1, b).toLongOrNull() ?: continue
                        cc += code
                    }
                }
                val order = st.indices.sortedBy { st[it] }
                return Geo(LongArray(order.size) { st[order[it]] }, LongArray(order.size) { en[order[it]] }, Array(order.size) { cc[order[it]] })
            }
        }
    }
}
