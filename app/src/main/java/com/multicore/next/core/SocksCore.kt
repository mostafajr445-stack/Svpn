package com.multicore.next.core

/** A core that offers a local SOCKS5 port; the VPN service bridges the TUN to it with tun2proxy. */
interface SocksCore {
    val port: Int
    val alive: Boolean

    /** Starts the core; throws with a message for the user when it cannot. */
    fun start()

    /**
     * Waits until the core has proved it carries traffic — not merely until the port is open.
     * The VPN service builds the TUN only after this returns true, so the phone keeps its
     * ordinary connection for as long as the core is still looking for a way out.
     */
    fun awaitListening(timeoutMs: Long): Boolean

    fun stop()
}

/** The ids the UI, the service and the bus use for the cores. */
object CoreKind {
    const val MASTERDNS = "masterdns"
    const val LANTERN = "lantern"
    const val PSIPHON = "psiphon"
    const val AETHER = "aether"
    const val WINDSCRIBE = "windscribe"

    fun title(kind: String) = when (kind) {
        MASTERDNS -> "Master DNS"; LANTERN -> "Lantern"; PSIPHON -> "Psiphon"; AETHER -> "Aether"
        WINDSCRIBE -> "Windscribe"; else -> kind
    }
}
