package com.multicore.next.core

import java.net.URLEncoder

/**
 * The page's proxy settings as the tunnel core reads them: `UpstreamProxyURL`, a URL carrying the
 * proxy's type, its address and — when the page asks for it — its credentials. The core sends every
 * outbound connection of the tunnel through it.
 *
 * That is also why the core only honours the proxy for server entries it may trust with it: an
 * upstream proxy could otherwise enumerate the servers a client knows. The shipped entries are
 * imported from this app's own assets, which the core counts as the *embedded* source — one of the
 * two sources it allows an upstream proxy for — so the setting reaches them without any exception
 * being made.
 */
object ProxyUrl {

    /**
     * The device's global proxy, as the platform publishes it: the default selector first (that is
     * where Android puts a proxy set for the current network), then the older system properties.
     * Null when the system defines none.
     */
    fun system(): Pair<String, Int>? {
        val picked = runCatching {
            val uri = java.net.URI.create("http://psiphon.invalid")
            val all = java.net.ProxySelector.getDefault()?.select(uri).orEmpty()
            all.asSequence()
                .filter { it.type() != java.net.Proxy.Type.DIRECT }
                .mapNotNull { p ->
                    val address = p.address() as? java.net.InetSocketAddress ?: return@mapNotNull null
                    val host = address.hostString?.trim().orEmpty()
                    val port = address.port
                    if (host.isEmpty() || port < 1 || port > 65535) null else host to port
                }
                .firstOrNull()
        }.getOrNull()
        if (picked != null) return picked

        val host = System.getProperty("http.proxyHost")?.trim().orEmpty()
        val port = System.getProperty("http.proxyPort")?.trim()?.toIntOrNull() ?: 0
        return if (host.isEmpty() || port < 1 || port > 65535) null else host to port
    }

    /**
     * Why these settings cannot make a proxy URL — in Persian, for the page and for the log — or
     * null when they can and [build] may be called.
     */
    fun refuse(source: String, host: String, port: String, auth: Boolean, user: String): String? {
        if (source == "system") {
            return if (system() == null) "سیستم هیچ پراکسی‌ای تنظیم نکرده است." else null
        }
        hostProblem(host)?.let { return it }
        val p = port.trim().toIntOrNull()
        if (p == null || p < 1 || p > 65535) return "پورت پراکسی باید میان 1 تا 65535 باشد."
        if (auth && user.trim().isEmpty()) return "نام کاربری پراکسی خالی است."
        return null
    }

    /** What is wrong with a host as part of a URL, or null when it can be put in one. */
    private fun hostProblem(raw: String): String? {
        val h = raw.trim()
        if (h.isEmpty()) return "آدرس میزبان پراکسی خالی است."
        if (h.any { it.isWhitespace() }) return "آدرس میزبان پراکسی نادرست است."
        // A URL has its own punctuation; a host carrying any of it would end the host early.
        if (h.any { it in "/@#?%" }) return "آدرس میزبان پراکسی نادرست است."
        // An IPv6 literal has to arrive already bracketed, or the port is read off its last group.
        if (h.contains(':') && !(h.startsWith("[") && h.endsWith("]"))) {
            return "برای IPv6 باید آدرس داخل براکت باشد؛ مثلاً [2001:db8::1]."
        }
        return null
    }

    /** The URL for the core; call it only after [refuse] has returned null. */
    fun build(
        source: String,
        host: String,
        port: String,
        auth: Boolean,
        user: String,
        pass: String,
        domain: String,
    ): String {
        val resolved: Pair<String, Int>? = if (source == "system") {
            system()
        } else {
            host.trim() to (port.trim().toIntOrNull() ?: 0)
        }
        val address = resolved?.first.orEmpty()
        val number = resolved?.second ?: 0
        val credentials = if (auth && user.isNotBlank()) {
            // A Windows-style domain is part of the user field when the proxy wants one.
            val who = (if (domain.isBlank()) "" else domain.trim() + "\\") + user.trim()
            "${encode(who)}:${encode(pass)}@"
        } else {
            ""
        }
        return "http://$credentials$address:$number"
    }

    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
}
