package com.multicore.next.vpn

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

enum class Status { IDLE, CONNECTING, CONNECTED, ERROR }

data class UiState(
    val status: Status = Status.IDLE,
    val detail: String = "",
    /** Lower-case core name from [com.multicore.next.core.CoreKind], empty while no session is live. */
    val core: String = "",
    val upResolvers: Int = 0,
    val downResolvers: Int = 0,
    val log: List<String> = emptyList(),
)

/**
 * The tunnel runs in the `:vpn` process, the screens in the main one; this carries its state across
 * as broadcasts. The service repeats its state every 2 s, so a screen opened late catches up and a
 * dead service is noticed ([checkAlive]).
 */
object VpnBus {
    private const val ACTION = "com.multicore.next.BUS"
    private const val MAX_LOG = 300

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> get() = _state
    @Volatile private var lastBeat = 0L
    private var registered = false

    // ── VPN process ─────────────────────────────────────────────────────────────────────────────

    fun publish(ctx: Context, s: Status, detail: String, core: String, up: Int, down: Int, lines: List<String> = emptyList()) {
        ctx.sendBroadcast(
            Intent(ACTION).setPackage(ctx.packageName)
                .putExtra("s", s.name).putExtra("d", detail).putExtra("k", core)
                .putExtra("u", up).putExtra("w", down)
                .putExtra("l", lines.toTypedArray()),
        )
    }

    // ── main process ────────────────────────────────────────────────────────────────────────────

    fun register(ctx: Context) {
        if (registered) return
        registered = true
        ContextCompat.registerReceiver(ctx.applicationContext, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val st = runCatching { Status.valueOf(i.getStringExtra("s") ?: "IDLE") }.getOrDefault(Status.IDLE)
                val lines = i.getStringArrayExtra("l")?.toList().orEmpty()
                lastBeat = SystemClock.elapsedRealtime()
                _state.update {
                    it.copy(
                        status = st, detail = i.getStringExtra("d").orEmpty(),
                        core = i.getStringExtra("k").orEmpty(),
                        upResolvers = i.getIntExtra("u", 0), downResolvers = i.getIntExtra("w", 0),
                        log = (it.log + lines).takeLast(MAX_LOG),
                    )
                }
            }
        }, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** No sign of the service for 7 s while the page thinks it is running: it died. */
    fun checkAlive() {
        val s = _state.value
        if (s.status != Status.IDLE && s.status != Status.ERROR && SystemClock.elapsedRealtime() - lastBeat > 7_000) {
            _state.update { it.copy(status = Status.IDLE, detail = "", core = "") }
        }
    }

    /** The user pressed connect: the page shows it at once, before the service has said anything. */
    fun begin(core: String = "") {
        lastBeat = SystemClock.elapsedRealtime()
        _state.value = UiState(status = Status.CONNECTING, detail = "\u0622\u0645\u0627\u062f\u0647\u200c\u0633\u0627\u0632\u06cc\u2026", core = core)
    }

    fun clearLog() = _state.update { it.copy(log = emptyList()) }

    /** The page's own note (a refusal before anything started). */
    fun local(s: Status, detail: String) = _state.update { it.copy(status = s, detail = detail) }
}
