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

    fun resolverList(): List<String> {
        val out = LinkedHashSet<String>()
        for (line in resolvers.lineSequence()) {
            val body = line.substringBefore('#').trim()
            for (tok in body.split(Regex("[,;\\s]+"))) {
                if (tok.isNotEmpty() && (IPV4.matches(tok) || (tok.contains(':') && IPV6.matches(tok)))) out += tok
            }
        }
        return out.toList()
    }

    /** Why a session cannot start, or null. */
    fun problem(): String? = when {
        domainList().isEmpty() -> "دامنهٔ سرور را وارد کنید."
        method != 0 && key.isBlank() -> "کلید رمزنگاری را وارد کنید (باید با کلید سرور یکی باشد)."
        resolverList().isEmpty() -> "فهرست resolverها خالی است."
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
        private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}(/\\d{1,2}|:\\d{1,5})?$")
        private val IPV6 = Regex("^\\[?[0-9a-fA-F:.]+]?(:\\d{1,5})?$")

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
