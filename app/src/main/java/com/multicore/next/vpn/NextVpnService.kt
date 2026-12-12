package com.multicore.next.vpn

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.github.shadowsocks.bg.Tun2proxy
import com.multicore.next.core.AetherConfig
import com.multicore.next.core.AetherCore
import com.multicore.next.core.CoreKind
import com.multicore.next.core.PsiphonConfig
import com.multicore.next.core.PsiphonCore
import com.multicore.next.core.LanternCore
import com.multicore.next.core.MasterDnsRunner
import com.multicore.next.core.SocksCore
import com.multicore.next.core.MdnsConfig

/**
 * The one VPN service. A core (today Master DNS) offers a local SOCKS5 port; the TUN is bridged to
 * it by tun2proxy, so the whole phone goes through the core. Runs in the `:vpn` process.
 */
class NextVpnService : VpnService() {

    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private var runner: SocksCore? = null
    private var tun: ParcelFileDescriptor? = null
    private var worker: Thread? = null
    @Volatile private var generation = 0
    @Volatile private var stopping = false

    private var status = Status.IDLE
    private var detail = ""
    private var core = ""
    private var up = 0
    private var down = 0
    private val pending = ArrayList<String>()
    private val beat = object : Runnable {
        override fun run() { flush(); main.postDelayed(this, 2_000) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> shutdown("")
            ACTION_START -> {
                val kind = intent.getStringExtra(EXTRA_CORE) ?: CoreKind.MASTERDNS
                val cfg = intent.getBundleExtra(EXTRA_CFG) ?: Bundle()
                startForegroundNow(kind)
                connect(kind, cfg)
            }
        }
        return START_NOT_STICKY
    }

    private fun startForegroundNow(kind: String) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "VPN", NotificationManager.IMPORTANCE_LOW))
        }
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle("Svpn")
            .setContentText(CoreKind.title(kind))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .build()
        ServiceCompat.startForeground(this, 1, n, 0x40000000 /* FOREGROUND_SERVICE_TYPE_SPECIAL_USE */)
        main.removeCallbacks(beat)
        main.post(beat)
    }

    // ── session ─────────────────────────────────────────────────────────────────────────────────

    private fun connect(kind: String, cfg: Bundle) {
        teardown()
        val gen = ++generation
        stopping = false
        core = kind
        set(Status.CONNECTING, "راه‌اندازی هسته…", 0, 0)
        worker = Thread({ session(kind, cfg, gen) }, "next-session").also { it.start() }
    }

    private fun live(gen: Int) = gen == generation && !stopping

    private fun session(kind: String, cfg: Bundle, gen: Int) {
        try {
            val onLine = { line: String -> synchronized(pending) { pending += line }; Unit }
            val name = CoreKind.title(kind)
            val connectedNow = { if (live(gen) && status != Status.CONNECTED) set(Status.CONNECTED, "", 0, 0) }
            val exited = { code: Int -> if (live(gen)) shutdown(if (code == -1 && kind == CoreKind.PSIPHON) "اتصال Psiphon برقرار نشد" else "هستهٔ $name با کد $code بسته شد") }
            val mdnsLast = java.util.concurrent.atomic.AtomicReference("")
            val r: SocksCore = when (kind) {
                CoreKind.LANTERN -> LanternCore(this, onLine, onConnected = connectedNow, onExit = exited)
                CoreKind.AETHER -> AetherCore(this, AetherConfig.fromBundle(cfg), onLine, onConnected = connectedNow, onExit = exited)
                CoreKind.PSIPHON -> PsiphonCore(this, PsiphonConfig.fromBundle(cfg), { fd -> protect(fd) }, onLine, onConnected = connectedNow, onExit = exited)
                else -> {
                    val m = MdnsConfig.fromBundle(cfg)
                    m.problem()?.let { error(it) }
                    MasterDnsRunner(
                        this, m,
                        onLine = { line ->
                            mdnsLast.set(line.take(200))
                            onLine(line)
                            if (live(gen) && status == Status.CONNECTING) {
                                val reason = line.substringAfter("reason=", "").substringBefore("|").trim()
                                val via = VIA.find(line)?.groupValues?.get(1)?.trim('[', ']')
                                when {
                                    reason.isNotEmpty() -> set(
                                        Status.CONNECTING,
                                        "resolver رد شد" + (via?.let { ": $it" } ?: "") + " · " + reasonFa(reason),
                                        up, down,
                                    )
                                    line.contains("Accepted", ignoreCase = true) -> set(
                                        Status.CONNECTING,
                                        "resolver سالم شد" + (via?.let { ": $it" } ?: "") + "؛ آماده‌سازی مسیر…",
                                        up, down,
                                    )
                                }
                            }
                        },
                        onResolvers = { u, d ->
                            if (live(gen)) {
                                up = u; down = d
                                if (u > 0 && status != Status.CONNECTED) set(Status.CONNECTED, "", u, d) else publishNow()
                            }
                        },
                        onLoaded = { n ->
                            if (live(gen) && status == Status.CONNECTING) {
                                set(Status.CONNECTING, "$n resolver خوانده شد؛ آزمایش دسترسی…", up, down)
                            }
                        },
                        onExit = exited,
                    )
                }
            }
            runner = r
            set(Status.CONNECTING, phase(kind), up, down)
            r.start()
            log("هسته اجرا شد · پورت محلی ${r.port}")
            // The TUN is built only after the core has PROVEN it carries traffic. Until that proof
            // the phone keeps its ordinary connection, so a core still looking for a way out never
            // strands every app inside a tunnel with nothing on the other end.
            if (!r.awaitListening(budget(kind))) {
                if (kind == CoreKind.MASTERDNS) {
                    val last = mdnsLast.get()
                    error(
                        "Master DNS در ${budget(kind) / 1000} ثانیه به هیچ resolverی نرسید؛ " +
                            "resolverها، دامنه و کلید سرور را بررسی کنید" +
                            if (last.isNotBlank()) " · $last" else "",
                    )
                }
                error("هستهٔ $name تونل را آماده نکرد؛ دوباره وصل شوید.")
            }
            if (!live(gen)) return
            log("تونل ترافیک را حمل می‌کند؛ ساخت مسیر دستگاه")

            val t = Builder()
                .setSession("Svpn")
                .setMtu(MTU)
                .addAddress("10.0.0.2", 32)
                .addRoute("0.0.0.0", 0)
                .addAddress("fd00:1:2:3:4:5:6:2", 128)
                .addRoute("::", 0)
                .addDnsServer("1.1.1.1")
                .addDisallowedApplication(packageName)
                .establish() ?: error("اندروید تونل VPN را نساخت (مجوز VPN داده شده؟)")
            tun = t
            if (!live(gen)) return
            // Routes cover0.0.0.0/0 and ::/0, so every app on the device is inside — not a per-app proxy.
            log("کل دستگاه (به‌جز خود اپ) از این لحظه داخل تونل است")
            // Most cores proved themselves before the TUN existed, so "connected" is already set;
            // pushing "connecting" back over it is what made a live session look like it regressed.
            if (status != Status.CONNECTED) set(Status.CONNECTING, phase(kind), up, down)

            val rc = Tun2proxy.run("socks5://127.0.0.1:${r.port}", t.fd, false, MTU.toChar(), 0, 0)
            log("tun2proxy تمام شد (کد $rc)")
            if (live(gen)) shutdown("تونل بسته شد (کد $rc)")
        } catch (e: Throwable) {
            if (live(gen)) shutdown(e.message ?: e.javaClass.simpleName)
        }
    }

    /** The client's rejection reasons, in the language of the page. */
    private fun reasonFa(reason: String): String = when {
        reason.contains("upload", ignoreCase = true) -> "کاوش آپلود MTU ناموفق"
        reason.contains("download", ignoreCase = true) -> "کاوش دانلود MTU ناموفق"
        else -> reason
    }

    /** What the user should be told the core is doing while it proves itself. */
    private fun phase(kind: String) = when (kind) {
        CoreKind.LANTERN -> "دریافت فهرست سرورها…"
        CoreKind.PSIPHON -> "پیدا کردن راه خروج از Psiphon…"
        CoreKind.AETHER -> "جست‌وجوی سرور WARP…"
        else -> "جست‌وجوی resolver سالم…"
    }

    /**
     * How long a core may take to prove it carries traffic. Psiphon gets the whole ladder — up to
     * three rungs in the automatic mode, each with its own timeout — because giving up early there
     * means giving up on a line where only a later way out works.
     */
    private fun budget(kind: String) = when (kind) {
        // Worst case is the automatic ladder: three rungs, each with its own budget and its 8 s of
        // grace — 48 + 58 + 68 = 174. A mode chosen on the page is a single 68 s rung.
        CoreKind.PSIPHON -> 240_000L
        CoreKind.LANTERN -> 90_000L
        // Aether's own probe used to be allowed ~2 minutes after the port opened; gating the TUN
        // on it must not make a slow-but-working WARP handshake look like a failure.
        CoreKind.AETHER -> 120_000L
        // Master DNS must test every resolver/domain pair (2 s per MTU probe, then micro-burst,
        // then a retry cycle). 30 s cut that off on real lines while the client was still working.
        CoreKind.MASTERDNS -> 90_000L
        else -> 60_000L
    }

    private fun shutdown(error: String) {
        stopping = true
        generation++
        teardown()
        if (error.isEmpty()) core = ""
        set(if (error.isEmpty()) Status.IDLE else Status.ERROR, error, 0, 0)
        flush()
        main.removeCallbacks(beat)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun teardown() = synchronized(lock) {
        runCatching { Tun2proxy.stop() }
        runner?.stop(); runner = null
        runCatching { tun?.close() }; tun = null
        up = 0; down = 0
    }

    // ── state out ───────────────────────────────────────────────────────────────────────────────

    private fun log(line: String) = synchronized(pending) { pending += "» $line" }

    private fun set(s: Status, d: String, u: Int, w: Int) {
        status = s; detail = d; up = u; down = w
        publishNow()
    }

    private fun publishNow() = flush()

    private fun flush() {
        val lines = synchronized(pending) { pending.toList().also { pending.clear() } }
        VpnBus.publish(this, status, detail, core, up, down, lines)
    }

    override fun onRevoke() = shutdown("")

    override fun onDestroy() {
        stopping = true
        teardown()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "com.multicore.next.START"
        const val ACTION_STOP = "com.multicore.next.STOP"
        const val EXTRA_CFG = "cfg"
        const val EXTRA_CORE = "core"
        private val VIA = Regex("(?i)\\bvia\\s+(\\[[0-9a-fA-F:.]+]|[0-9a-fA-F:.]+):(\\d{1,5})\\b")
        private const val CHANNEL = "vpn"
        private const val MTU = 1500

        fun start(ctx: Context, kind: String, cfg: Bundle) {
            ContextCompat.startForegroundService(
                ctx,
                Intent(ctx, NextVpnService::class.java).setAction(ACTION_START).putExtra(EXTRA_CORE, kind).putExtra(EXTRA_CFG, cfg),
            )
        }

        fun stop(ctx: Context) {
            ctx.startService(Intent(ctx, NextVpnService::class.java).setAction(ACTION_STOP))
        }
    }
}
