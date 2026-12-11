package com.multicore.next.core

import android.content.Context
import android.os.SystemClock
import ca.psiphon.PsiphonTunnel
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket

/**
 * «سنجش واقعی» for «آی‌پی تمیز»: a throwaway Psiphon given ONE way in — a single clean edge address,
 * and the shipped entries of its own provider only — on a port of its own and a data folder fresh
 * for every test, so nothing left over can stand in for what is under test.
 *
 * «وصل شد» means a tunnel came up **and** a whole HTTPS request crossed it; the ping the page shows
 * is that request's time (the first request pays the setup, the second is the number). A tunnel the
 * core reports at some other address does not count for the one under test — when the core says
 * which address it dialled, it is checked.
 *
 * It runs here, in the app's own process, one test at a time: this process carries no other Go
 * runtime — the live tunnel, when there is one, lives in the VPN process — and the app sits outside
 * its own tunnel (`addDisallowedApplication`), so every dial here leaves on the phone's own line
 * and measures what a later connection would actually meet. It never touches the user's engine, its
 * port, or its data folder.
 */
object CleanProbe {

    /** A clean address's time: a tunnel through a good edge is up in 2–5 s; 25 s is what the desktop gives. */
    const val CLEAN_MS = 25_000

    /** One HTTPS request through the tunnel: setup included, which is what makes it a number to feel. */
    private const val TRACE_MS = 12_000L
    private const val TRACE_HOST = "www.cloudflare.com"

    data class Outcome(
        val ok: Boolean,
        /** How long the tunnel took to come up. */
        val ms: Long? = null,
        /** A whole request through it — the ping; only when [ok]. */
        val pingMs: Long? = null,
        /** The exit country the trace reported. */
        val egress: String? = null,
        val error: String = "",
    )

    /** What the callbacks saw of one test. */
    private class Seen {
        @Volatile var connected = false
        @Volatile var exited = false
        @Volatile var dialed = ""
    }

    /**
     * One address, tested. Blocking; [cancelled] is asked between phases, so «توقف» ends the run
     * at the next check instead of waiting out a whole budget.
     */
    fun test(ctx: Context, ip: String, providerId: String, cancelled: () -> Boolean): Outcome {
        val app = ctx.applicationContext
        // Only this provider's entries: with all of them Psiphon also dialled another provider's
        // server by DNS, and a tunnel that came up that way would be credited to the address here.
        val own = CleanIps.frontedEntries(app, providerId)
        val entries = if (own.isNotEmpty()) own.joinToString("\n") else runCatching {
            app.assets.open("server_entries.txt").bufferedReader().use { it.readText().trim() }
        }.getOrDefault("")
        if (entries.isBlank()) return Outcome(false, error = "فهرست سرورها خوانده نشد")

        val dir = File(app.filesDir, "psiphon-probe").apply { deleteRecursively(); mkdirs() }
        val port = freePort() ?: run {
            dir.deleteRecursively()
            return Outcome(false, error = "پورت آزادی پیدا نشد")
        }
        val seen = Seen()
        val config = config(app, port, dir, providerId, ip + if (ip.contains(':')) "/128" else "/32")
        val tunnel = try {
            PsiphonTunnel.newPsiphonTunnel(Host(app, config, seen))
        } catch (t: Throwable) {
            dir.deleteRecursively()
            return Outcome(false, error = "هستهٔ سایفون ساخته نشد: ${t.message}")
        }
        try {
            tunnel.setVpnMode(false)
            tunnel.startTunneling(entries)
            val t0 = SystemClock.elapsedRealtime()
            while (!seen.connected && !seen.exited && !cancelled()) {
                if (SystemClock.elapsedRealtime() - t0 > CLEAN_MS) break
                Thread.sleep(250)
            }
            if (cancelled()) return Outcome(false, error = "متوقف شد")
            if (!seen.connected) {
                return Outcome(
                    false,
                    error = if (seen.exited) "هستهٔ سایفون بسته شد" else "در ${CLEAN_MS / 1000} ثانیه وصل نشد",
                )
            }
            val ms = SystemClock.elapsedRealtime() - t0

            // The tunnel must be the one under test: when the core names the address it dialled,
            // anything else is a failure, not a result.
            val dialed = seen.dialed
            if (dialed.isNotBlank()) {
                val want = CleanIps.canonical(ip)
                val got = CleanIps.canonical(dialed.replace("\\", "").removePrefix("[").substringBefore("]"))
                if (want != null && got != null && want != got) {
                    return Outcome(false, ms = ms, error = "تونل از آدرس دیگری ساخته شد ($got)")
                }
            }
            if (cancelled()) return Outcome(false, ms = ms, error = "متوقف شد")
            if (!waitListening(port, 5_000)) return Outcome(false, ms = ms, error = "پورت SOCKS بالا نیامد")

            // The ping a page will feel: a whole HTTPS request through this tunnel, twice — the
            // first pays the setup. A tunnel that carries nothing is not a result.
            val warm = trace(port, TRACE_MS)
            if (cancelled()) return Outcome(false, ms = ms, error = "متوقف شد")
            val t = trace(port, TRACE_MS)
            val good = if (t.ok) t else warm
            return if (good.ok) Outcome(true, ms, good.rttMs, good.loc)
            else Outcome(false, ms = ms, error = "تونل ساخته شد ولی هیچ داده‌ای رد نکرد")
        } catch (t: Throwable) {
            return Outcome(false, error = t.message ?: t.javaClass.simpleName)
        } finally {
            // Stopping waits for the Go controller to unwind: bounded, never on a caller that is
            // already waiting for the next test. The next address then finds a quiet process —
            // the reference implementation sleeps the same way between two tests in one process.
            val th = Thread({ runCatching { tunnel.stop() } }, "clean-probe-stop").apply { isDaemon = true }
            th.start()
            runCatching { th.join(4_000) }
            runCatching { Thread.sleep(300) }
            runCatching { dir.deleteRecursively() }
        }
    }

    /** The probe's config: the shared base, then the one clean address and nothing else. */
    private fun config(ctx: Context, port: Int, dir: File, providerId: String, cidr: String): String =
        psiphonBaseConfig(ctx, port, dir, CLEAN_MS / 1000 + 10, region = "", probe = true).apply {
            // Only FRONTED-MEEK-OSSH: the HTTP variant dials port 80 (the scan measured 443) and
            // the QUIC one never carried.
            put("InitialLimitTunnelProtocols", JSONArray(listOf("FRONTED-MEEK-OSSH")))
            put("InitialLimitTunnelProtocolsCandidateCount", 30)
            put("LimitTunnelProtocols", JSONArray(listOf("FRONTED-MEEK-OSSH")))
            put("DNSResolverPreresolvedIPAddressCIDRs", JSONObject().put(providerId, JSONArray(listOf(cidr))))
            put("DNSResolverPreresolvedIPAddressProbability", 1.0)
            // ConnectedServer then names the address the tunnel was dialled at (meekResolvedIPAddress).
            put("EmitDiagnosticNetworkParameters", true)
            put("ConnectionWorkerPoolSize", 8)
            put("NetworkLatencyMultiplier", 1.5)
            put("DisableTactics", true)
            put("InproxyEnabled", false)
            put("InproxyAllowClient", false)
        }.toString()

    private fun freePort(): Int? = runCatching {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
    }.getOrNull()

    /** The local proxy takes a moment after the tunnel is up; a dial into a closed port means nothing. */
    private fun waitListening(port: Int, timeoutMs: Long): Boolean {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            val up = runCatching {
                Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 400) }
            }.isSuccess
            if (up) return true
            Thread.sleep(200)
        }
        return false
    }

    private data class Trace(val ok: Boolean, val rttMs: Long, val loc: String?)

    /**
     * One whole request through the SOCKS port: CONNECT, a platform-validated TLS handshake (a local
     * answerer cannot pass it), `GET /cdn-cgi/trace`, and the time it took. The trace's `loc` is the
     * exit country the page shows next to the ping.
     */
    private fun trace(port: Int, timeoutMs: Long): Trace {
        val t0 = System.nanoTime()
        fun elapsed() = (System.nanoTime() - t0) / 1_000_000
        return runCatching {
            Socket(Proxy.NO_PROXY).use { raw ->
                raw.tcpNoDelay = true
                raw.soTimeout = timeoutMs.toInt()
                raw.connect(InetSocketAddress("127.0.0.1", port), 4_000)
                if (!Proof.connectThrough(raw, TRACE_HOST, 443)) return Trace(false, elapsed(), null)
                val ctx = SSLContext.getDefault()
                ctx.socketFactory.createSocket(raw, TRACE_HOST, 443, true).use { tls ->
                    (tls as SSLSocket).startHandshake()
                    tls.outputStream.write(
                        ("GET /cdn-cgi/trace HTTP/1.1\r\n" +
                            "Host: $TRACE_HOST\r\n" +
                            "User-Agent: Svpn\r\n" +
                            "Accept: */*\r\n" +
                            "Connection: close\r\n\r\n").toByteArray(Charsets.US_ASCII),
                    )
                    tls.outputStream.flush()
                    val sb = StringBuilder()
                    val buf = ByteArray(2048)
                    while (sb.length < 8192) {
                        val n = tls.inputStream.read(buf)
                        if (n < 0) break
                        sb.append(String(buf, 0, n, Charsets.ISO_8859_1))
                        if (sb.contains("\r\n\r\n") && sb.contains("loc=")) break
                    }
                    val text = sb.toString()
                    val ok = text.startsWith("HTTP/1.") && text.contains(" 200") && text.contains("loc=")
                    val loc = text.lineSequence().firstOrNull { it.startsWith("loc=") }
                        ?.substringAfter('=')?.trim()?.uppercase(Locale.US)
                    Trace(ok, elapsed(), if (ok) loc else null)
                }
            }
        }.getOrElse { Trace(false, elapsed(), null) }
    }

    /** The callbacks, in the app's own process: nothing to protect — the app is outside the tunnel. */
    private class Host(
        private val ctx: Context,
        private val json: String,
        private val seen: Seen,
    ) : PsiphonTunnel.HostService {
        override fun getContext(): Context = ctx
        override fun getPsiphonConfig(): String = json
        override fun bindToDevice(fd: Long) {
            // addDisallowedApplication keeps this app out of its own TUN, so these sockets already
            // leave on the phone's line; there is nothing to protect them from.
        }
        override fun onConnected() { seen.connected = true }
        override fun onConnecting() {}
        override fun onUpstreamProxyError(message: String?) {}
        override fun onExiting() { seen.exited = true }
        override fun onConnectedServerRegion(region: String?) {}
        override fun onClientRegion(region: String?) {}
        override fun onDiagnosticMessage(message: String) {
            if (seen.dialed.isEmpty()) {
                Regex("\"meekResolvedIPAddress\":\"([^\"]*)\"").find(message)
                    ?.groupValues?.get(1)?.takeIf { it.isNotBlank() }?.let { seen.dialed = it }
            }
        }
    }
}
