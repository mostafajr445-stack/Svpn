package com.multicore.next.core

import android.content.Context
import android.os.Bundle
import java.io.File

/** What the user typed for Master DNS. Plain data: it travels to the VPN process inside an Intent. */
data class MdnsConfig(
    val domains: String = "",
    val key: String = "",
    val method: Int = 1,
    val resolvers: String = "",
    val socksPort: Int = 18000,
    val maxActive: Int = 15,
    val extras: Map<String, String> = emptyMap(),
) {
    /** One advanced client option: its TOML key, default and what it takes. */
    class Opt(val key: String, val def: String, val kind: Kind) { enum class Kind { INT, DECIMAL, BOOL } }

    // ── validation ──────────────────────────────────────────────────────────────────────────────

    fun domainList(): List<String> = domains.split(Regex("[,;\\s]+"))
        .map { it.trim().trim('.').lowercase() }
        .filter { it.isNotEmpty() && DOMAIN.matches(it) }
        .distinct()

    /**
     * The resolvers the client will actually be handed. One per line, but commas and spaces also
     * work. Accepts exactly what MasterDnsVPN itself accepts: `1.2.3.4`, `1.2.3.4:5353`,
     * `192.168.0.0/24`, `192.168.0.0/24:5353`, `2001:db8::1`, and `[2001:db8::1]:53`.
     */
    fun resolverList(): List<String> {
        val out = LinkedHashSet<String>()
        for (line in resolvers.lineSequence()) {
            val body = line.substringBefore('#').trim()
            for (tok in body.split(Regex("[,;\\s]+"))) {
                parseResolver(tok)?.let { out += it }
            }
        }
        return out.toList()
    }

    /** Non-empty tokens we could not read as a resolver, so the page can say they were skipped. */
    fun droppedResolvers(): Int {
        var n = 0
        for (line in resolvers.lineSequence()) {
            val body = line.substringBefore('#').trim()
            for (tok in body.split(Regex("[,;\\s]+"))) {
                if (tok.isNotEmpty() && parseResolver(tok) == null) n++
            }
        }
        return n
    }

    /** Why a session cannot start, or null. */
    fun problem(): String? = when {
        domainList().isEmpty() -> "دامنهٔ سرور را وارد کنید."
        method != 0 && key.isBlank() -> "کلید رمزنگاری را وارد کنید (باید با کلید سرور یکی باشد)."
        resolverList().isEmpty() ->
            if (resolvers.isBlank()) "فهرست resolverها خالی است."
            else "هیچ resolver معتبری نیست؛ هر خط یک آی‌پی مثل 8.8.8.8 یا 1.1.1.1:53."
        else -> null
    }

    private fun extra(o: Opt): String {
        val raw = (extras[o.key] ?: o.def).trim()
        val ok = when (o.kind) {
            Opt.Kind.INT -> Regex("^\\d{1,6}$").matches(raw)
            Opt.Kind.DECIMAL -> Regex("^\\d{1,4}(\\.\\d{1,3})?$").matches(raw)
            Opt.Kind.BOOL -> raw == "true" || raw == "false"
        }
        return if (ok) raw else o.def
    }

    /** Writes client_config.toml and client_resolvers.txt into [dir]; returns them. */
    fun writeFiles(dir: File, dnsPort: Int): Pair<File, File> {
        dir.mkdirs()
        val toml = buildString {
            append("DOMAINS = [").append(domainList().joinToString(", ") { quote(it) }).append("]\n")
            append("DATA_ENCRYPTION_METHOD = ").append(method).append('\n')
            append("ENCRYPTION_KEY = ").append(quote(key)).append('\n')
            append("PROTOCOL_TYPE = \"SOCKS5\"\n")
            append("LISTEN_IP = \"127.0.0.1\"\n")
            append("LISTEN_PORT = ").append(socksPort).append('\n')
            append("SOCKS5_AUTH = false\n")
            append("LOCAL_DNS_PORT = ").append(dnsPort).append('\n')
            for (o in OPTIONS) append(o.key).append(" = ").append(extra(o)).append('\n')
        }
        val cfg = File(dir, "client_config.toml").apply { writeText(toml) }
        val res = File(dir, "client_resolvers.txt").apply { writeText(resolverList().joinToString("\n", postfix = "\n")) }
        return cfg to res
    }

    // ── storage ─────────────────────────────────────────────────────────────────────────────────

    fun save(ctx: Context) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().apply {
            putString("domains", domains); putString("key", key); putInt("method", method)
            putString("resolvers", resolvers); putInt("port", socksPort); putInt("max", maxActive)
            OPTIONS.forEach { o -> extras[o.key]?.let { putString("x_${o.key}", it) } ?: remove("x_${o.key}") }
        }.commit()
    }

    fun toBundle(): Bundle = Bundle().apply {
        putString("domains", domains); putString("key", key); putInt("method", method)
        putString("resolvers", resolvers); putInt("port", socksPort); putInt("max", maxActive)
        putBundle("extras", Bundle().also { b -> extras.forEach { (k, v) -> b.putString(k, v) } })
    }

    companion object {
        private const val FILE = "masterdns"
        private val DOMAIN = Regex("^[a-z0-9]([a-z0-9._-]*[a-z0-9])?$")

        /** The token as the client should see it, or null when it is not a usable resolver. */
        private fun parseResolver(tok: String): String? {
            val t = tok.trim()
            if (t.isEmpty()) return null
            // A bare address or subnet (IPv4, IPv4/len, IPv6, IPv6/len): no port.
            if (isBare(t)) return t
            // [IPv6]:port and [IPv6/len]:port.
            if (t.startsWith("[")) {
                val end = t.indexOf(']')
                if (end <= 1) return null
                val host = t.substring(1, end)
                val tail = t.substring(end + 1)
                if (!isV6(host) || !tail.startsWith(":")) return null
                val p = tail.substring(1).toIntOrNull() ?: return null
                return if (p in 1..65535) "[$host]:$p" else null
            }
            // host:port, where host is IPv4 or an IPv4 subnet (a bare IPv6 parsed above).
            val i = t.lastIndexOf(':')
            if (i <= 0) return null
            val host = t.substring(0, i)
            val p = t.substring(i + 1).toIntOrNull() ?: return null
            if (p !in 1..65535 || !(isV4(host) || isV4Prefix(host))) return null
            return "$host:$p"
        }

        private fun isBare(s: String): Boolean =
            isV4(s) || isV4Prefix(s) || (s.contains(':') && isV6(s))

        private fun isV4(s: String): Boolean {
            val p = s.split('.')
            return p.size == 4 && p.all { it.isNotEmpty() && it.length <= 3 && it.all(Char::isDigit) && it.toInt() in 0..255 }
        }

        private fun isV4Prefix(s: String): Boolean {
            val i = s.indexOf('/')
            if (i <= 0) return false
            val bits = s.substring(i + 1).toIntOrNull() ?: return false
            return bits in 0..32 && isV4(s.substring(0, i))
        }

        /** Enough IPv6 checking to keep garbage out; the client validates the rest. */
        private fun isV6(s: String): Boolean {
            val slash = s.indexOf('/')
            val host = if (slash < 0) s else s.substring(0, slash)
            if (slash >= 0 && (s.substring(slash + 1).toIntOrNull() ?: -1) !in 0..128) return false
            if (!host.contains(':') || host.contains(":::")) return false
            val compressed = host.contains("::")
            if (compressed && host.split("::").size > 2) return false
            val groups = host.split(':').filter { it.isNotEmpty() }
            if (groups.any { g -> g.length > 4 || !g.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' } }) return false
            return if (compressed) groups.size <= 7 else groups.size == 8
        }

        val OPTIONS = listOf(
            Opt("RESOLVER_BALANCING_STRATEGY", "2", Opt.Kind.INT),
            Opt("PACKET_DUPLICATION_COUNT", "2", Opt.Kind.INT),
            Opt("SETUP_PACKET_DUPLICATION_COUNT", "2", Opt.Kind.INT),
            Opt("MIN_UPLOAD_MTU", "38", Opt.Kind.INT),
            Opt("MAX_UPLOAD_MTU", "150", Opt.Kind.INT),
            Opt("MIN_DOWNLOAD_MTU", "100", Opt.Kind.INT),
            Opt("MAX_DOWNLOAD_MTU", "500", Opt.Kind.INT),
            Opt("MTU_TEST_RETRIES", "2", Opt.Kind.INT),
            Opt("MTU_TEST_TIMEOUT", "2.0", Opt.Kind.DECIMAL),
            Opt("MTU_TEST_PARALLELISM", "16", Opt.Kind.INT),
            Opt("UPLOAD_COMPRESSION_TYPE", "0", Opt.Kind.INT),
            Opt("DOWNLOAD_COMPRESSION_TYPE", "0", Opt.Kind.INT),
            Opt("COMPRESSION_MIN_SIZE", "120", Opt.Kind.INT),
            Opt("BASE_ENCODE_DATA", "false", Opt.Kind.BOOL),
            Opt("RECHECK_INACTIVE_SERVERS_ENABLED", "true", Opt.Kind.BOOL),
            Opt("AUTO_DISABLE_TIMEOUT_SERVERS", "true", Opt.Kind.BOOL),
        )

        fun quote(s: String): String = buildString {
            append('"')
            for (c in s) when {
                c == '\\' -> append("\\\\")
                c == '"' -> append("\\\"")
                c.code < 0x20 || c.code == 0x7f -> Unit
                else -> append(c)
            }
            append('"')
        }

        fun load(ctx: Context): MdnsConfig {
            val p = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            return MdnsConfig(
                domains = p.getString("domains", "").orEmpty(),
                key = p.getString("key", "").orEmpty(),
                method = p.getInt("method", 1),
                resolvers = p.getString("resolvers", "").orEmpty(),
                socksPort = p.getInt("port", 18000),
                maxActive = p.getInt("max", 15),
                extras = OPTIONS.mapNotNull { o -> p.getString("x_${o.key}", null)?.let { o.key to it } }.toMap(),
            )
        }

        fun fromBundle(b: Bundle): MdnsConfig {
            val x = b.getBundle("extras")
            return MdnsConfig(
                domains = b.getString("domains", ""), key = b.getString("key", ""),
                method = b.getInt("method", 1), resolvers = b.getString("resolvers", ""),
                socksPort = b.getInt("port", 18000), maxActive = b.getInt("max", 15),
                extras = x?.keySet()?.associateWith { x.getString(it, "") } ?: emptyMap(),
            )
        }
    }
}
