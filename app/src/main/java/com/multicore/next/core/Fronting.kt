package com.multicore.next.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * The CDN fronts the shipped entries dial through, and the two expert overrides the Psiphon page
 * offers for them — both official core configuration, no fork:
 *
 *  * **edge addresses** reach the core as `DNSResolverPreresolvedIPAddressCIDRs`, keyed by Psiphon's
 *    own `frontingProviderID`, so a fronted dial gets the addresses the user gave instead of
 *    whatever the operator's DNS answers for the fronting name;
 *  * **fronting names** replace the entry's own `meekFrontingAddressesRegex`: the name becomes the
 *    dial address and — being a name and not an IP — the TLS SNI as well, while the entry's
 *    `meekFrontingHost` keeps the Host header the CDN routes on.
 *
 * The entry's `signature` is dropped along with the fields it covered: it is an Ed25519 signature
 * over every field of the entry, so a signature that no longer matches makes the core throw the
 * entry away instead of dialling it. These entries are imported from the app's own assets, not
 * from the network, so nothing is lost by not carrying one — an entry with no signature at all is
 * simply read as it stands.
 */
object Fronting {

    /** One CDN the shipped entries front through: Psiphon's own id for it, and how the page says it. */
    data class Cdn(val id: String, val label: String)

    /** Every CDN the shipped list fronts through — the page offers exactly these, no more. */
    val CDNS = listOf(
        Cdn("BACEC04E64813F2B", "Akamai"),
        Cdn("089D05B86ACE8D3B", "Fastly"),
    )

    // ── edge addresses ──────────────────────────────────────────────────────────────────────────

    /** What one address box held: the usable CIDRs, and the entries that had to be thrown away. */
    data class Parsed(val cidrs: List<String>, val bad: List<String>)

    /**
     * One address box of the page: every line (or comma-separated item) may be a plain address or a
     * small block — a plain address becomes a /32 or a /128, a block may be no wider than a /24 or a
     * /120 — and anything malformed, private or loopback comes back in [Parsed.bad].
     */
    fun parse(text: String): Parsed {
        val cidrs = ArrayList<String>()
        val bad = ArrayList<String>()
        for (raw in text.split(DELIMITERS)) {
            val item = raw.trim()
            if (item.isEmpty()) continue
            val cidr = cidrOf(item)
            if (cidr == null) bad += item else if (cidr !in cidrs) cidrs += cidr
        }
        return Parsed(cidrs, bad)
    }

    /**
     * `DNSResolverPreresolvedIPAddressCIDRs` as the core reads it — [boxes] is the page's JSON of
     * provider id to address box — or null when no box holds an address, and then the config key is
     * left out of the session entirely.
     */
    fun preresolved(boxes: String): JSONObject? {
        val map = runCatching { JSONObject(boxes) }.getOrNull() ?: return null
        val out = JSONObject()
        for (cdn in CDNS) {
            val cidrs = parse(map.optString(cdn.id)).cidrs
            if (cidrs.isNotEmpty()) out.put(cdn.id, JSONArray(cidrs))
        }
        return if (out.length() == 0) null else out
    }

    /** One item in the core's CIDR spelling, or null when it is not a dialable address. */
    private fun cidrOf(item: String): String? {
        val slash = item.indexOf('/')
        if (slash < 0) {
            val ip = address(item) ?: return null
            return ip + if (isV4(ip)) "/32" else "/128"
        }
        val ip = address(item.substring(0, slash)) ?: return null
        val bits = item.substring(slash + 1).toIntOrNull() ?: return null
        val v4 = isV4(ip)
        // A wider block would have the core dialling addresses nobody meant to hand it.
        val smallest = if (v4) 24 else 120
        if (bits < smallest || bits > (if (v4) 32 else 128)) return null
        return "$ip/$bits"
    }

    /** A plain address, or null: not an address at all, or a private one no CDN edge answers on. */
    fun address(s: String): String? {
        val t = s.trim()
        if (isV4(t)) return if (privateV4(t)) null else t
        if (isV6(t)) return if (privateV6(t)) null else t.lowercase()
        return null
    }

    // ── fronting names ──────────────────────────────────────────────────────────────────────────

    /**
     * The page's SNI box: one name per line or comma, lower-cased, de-duplicated and kept only when
     * it is a name an SNI field can carry. An address literal is not one: the core dials an address
     * as given and never sends it as a name, which is the whole point of the box.
     */
    fun names(text: String): List<String> {
        val out = LinkedHashSet<String>()
        for (raw in text.split(DELIMITERS)) {
            val name = raw.trim().trim('.').lowercase()
            if (name.length < 1 || name.length > 253) continue
            if (isV4(name) || isV6(name)) continue
            if (!HOST.matches(name)) continue
            out += name
        }
        return out.toList()
    }

    /**
     * The shipped list with every fronting entry rewritten to dial [names]: the regex that used to
     * generate a fresh fronting name each attempt is dropped for this fixed list, and the signature
     * goes with it. Entries that do not front are returned untouched, signatures and all.
     */
    fun rename(list: String, names: List<String>): String {
        if (names.isEmpty()) return list
        val out = ArrayList<String>()
        for (line in list.lineSequence()) {
            val hex = line.trim()
            if (hex.isEmpty()) continue
            out += fronted(hex, names) ?: hex
        }
        return out.joinToString("\n")
    }

    /** One shipped entry rewritten, or null when it is not a fronting entry. */
    private fun fronted(hex: String, names: List<String>): String? {
        val decoded = unhex(hex) ?: return null
        // The legacy envelope is four space-separated fields in front of the JSON; it is kept as-is.
        val at = decoded.indexOf('{')
        if (at < 0) return null
        val json = runCatching { JSONObject(decoded.substring(at)) }.getOrNull() ?: return null
        if (json.optString("frontingProviderID").isEmpty()) return null
        val caps = json.optJSONArray("capabilities") ?: return null
        if ((0 until caps.length()).none { caps.optString(it) == "FRONTED-MEEK" }) return null
        json.remove("signature")
        json.remove("meekFrontingAddressesRegex")
        json.put("meekFrontingAddresses", JSONArray(names))
        return hexOf((decoded.substring(0, at) + json.toString()).toByteArray(Charsets.UTF_8))
    }

    // ── addresses: the parsing itself ───────────────────────────────────────────────────────────

    private val DELIMITERS = Regex("""[\s,;]+""")
    private val V4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
    private val HEX = "0123456789abcdef"
    private val HOST = Regex("""^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$""")

    private fun isV4(s: String): Boolean =
        V4.matches(s) && s.split('.').all { it.toInt() <= 255 }

    private fun isV6(s: String): Boolean {
        val zone = s.substringBefore('%')
        if (!zone.contains(':')) return false
        val halves = zone.split("::")
        if (halves.size > 2) return false
        val groups = halves.flatMap { if (it.isEmpty()) emptyList() else it.split(':') }
        if (groups.any { it.isEmpty() || it.length > 4 || it.any { c -> c !in HEX } }) return false
        return if (halves.size == 2) groups.size < 8 else groups.size == 8
    }

    private fun privateV4(ip: String): Boolean {
        val p = ip.split('.').map { it.toInt() }
        return p[0] == 0 || p[0] == 10 || p[0] == 127 || p[0] >= 224 ||
            (p[0] == 100 && p[1] in 64..127) ||
            (p[0] == 169 && p[1] == 254) ||
            (p[0] == 172 && p[1] in 16..31) ||
            (p[0] == 192 && p[1] == 168) ||
            (p[0] == 198 && (p[1] == 18 || p[1] == 19))
    }

    private fun privateV6(ip: String): Boolean {
        val s = ip.lowercase()
        return s == "::" || s == "::1" || s.startsWith("fc") || s.startsWith("fd") ||
            s.startsWith("ff") || s.startsWith("fe8") || s.startsWith("fe9") ||
            s.startsWith("fea") || s.startsWith("feb")
    }

    /** One line of server_entries.txt: hex of "ip port secret certificate {json}". */
    private fun unhex(s: String): String? {
        if (s.length % 2 != 0) return null
        val bytes = ByteArray(s.length / 2)
        for (i in bytes.indices) {
            val hi = Character.digit(s[2 * i], 16)
            val lo = Character.digit(s[2 * i + 1], 16)
            if (hi < 0 || lo < 0) return null
            bytes[i] = ((hi shl 4) or lo).toByte()
        }
        return String(bytes, Charsets.UTF_8)
    }

    /** Lower-case hex, written out rather than formatted so no locale can touch the digits. */
    private fun hexOf(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            sb.append(HEX[v shr 4]).append(HEX[v and 0xf])
        }
        return sb.toString()
    }
}
