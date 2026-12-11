package com.multicore.next.core.windscribe

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID

/**
 * Windscribe's account and inventory API, spoken directly.
 *
 * The official apps reach it through a native library; the wire format below is the one the
 * open-source Windscribe clients use: two-step sign-in (`AuthToken/login` then `Session`), the
 * `serverlist/mob-v2` inventory, and `WgConfigs/init` + `WgConfigs/connect` for a WireGuard peer.
 * Every signed call carries `platform`, `app_version`, `time` and `client_auth_hash`; the session
 * itself travels as a bearer token.
 */

class WsApiException(val code: Int, val serverMessage: String) : Exception(serverMessage)

/** One datacenter as the inventory describes it: a WireGuard public key and its least-loaded node. */
data class WsLocation(
    val datacenterId: Int,
    val country: String,
    val region: String,
    val city: String,
    val nick: String,
    val wgPublicKey: String,
    val nodes: List<WsNode>,
) {
    val label: String get() = listOf(city, nick).filter { it.isNotBlank() }.joinToString(" ")
    val best: WsNode? get() = nodes.minByOrNull { it.health }
}

data class WsNode(val hostname: String, val ip: String, val health: Int)

data class WsAccount(
    val username: String,
    val session: String,
    val premium: Boolean,
    val status: Int,
    val used: Long,
    val max: Long,
    val locationHash: String,
    val email: String?,
) {
    val remaining: Long get() = if (max > 0) (max - used).coerceAtLeast(0) else 0
}

data class WsAuthToken(val token: String, val captcha: String?)

data class WsWgInit(val presharedKey: String, val allowedIps: String, val cidrs: List<String>)

data class WsWgAddress(val address: String, val dns: String)

object WindscribeApi {

    private const val PLATFORM = "android"
    private const val APP_VERSION = "4.4"
    private const val SESSION_TYPE_ID = "4"
    /** Published in the official clients' settings; it only salts the per-second request stamp. */
    private const val CLIENT_SECRET = "952b4412f002315aa50751032fcaab03"
    private const val USER_AGENT = "Windscribe/$APP_VERSION ($PLATFORM)"

    private const val API_HOST = "api.windscribe.com"
    private const val API_BACKUP = "api.totallyacdn.com"
    private const val ASSETS_HOST = "assets.windscribe.com"
    private const val ASSETS_BACKUP = "assets.totallyacdn.com"

    const val WG_PORT = 443
    private const val DEFAULT_DNS = "10.255.255.1"

    // ── sign-in ────────────────────────────────────────────────────────────────────────────────

    /** Stage one: the per-login token, and the ASCII challenge when this line looks suspicious. */
    fun authToken(username: String): WsAuthToken {
        val data = call(
            "POST", Kind.API, "AuthToken/login", null,
            listOf("username" to username.trim(), "captcha_type" to "ascii"),
        ).getJSONObject("data")
        val captcha = data.optJSONObject("captcha")?.optString("ascii_art")
            ?.takeIf { it.isNotBlank() }?.let(::decodeCaptchaArt)
        return WsAuthToken(data.optString("token"), captcha)
    }

    /** Stage two: credentials, optional 2FA and the answer to the challenge. */
    fun login(
        username: String,
        password: String,
        twoFa: String,
        secureToken: String,
        captchaAnswer: String,
    ): WsAccount {
        val p = mutableListOf(
            "username" to username.trim(),
            "password" to password,
            "session_type_id" to SESSION_TYPE_ID,
        )
        if (twoFa.isNotBlank()) p += "2fa_code" to twoFa.trim()
        if (secureToken.isNotEmpty()) {
            p += "secure_token" to secureToken
            p += "secure_token_sig" to sha256Hex(secureToken + SIGNATURE_TOKEN)
            p += "captcha_solution" to captchaAnswer.trim()
        }
        val data = call("POST", Kind.API, "Session", null, p).getJSONObject("data")
        return account(data)
    }

    fun session(token: String): WsAccount =
        account(call("GET", Kind.API, "Session", token, emptyList()).getJSONObject("data"))

    fun logout(token: String) {
        runCatching { call("DELETE", Kind.API, "Session", token, emptyList()) }
    }

    // ── inventory ──────────────────────────────────────────────────────────────────────────────

    fun locations(token: String, premium: Boolean, hash: String): List<WsLocation> {
        // The account inventory is richer — servers carry `ip3`, the address the official client
        // dials — but older accounts and the free tier still answer the public mobile list. Try the
        // account inventory first, then fall back to the list every build can read.
        val modern = runCatching { inventoryLocations(token, premium) }.getOrDefault(emptyList())
        if (modern.isNotEmpty()) return modern
        return mobV2(premium, hash)
    }

    private fun inventoryLocations(token: String, premium: Boolean): List<WsLocation> {
        // Locations carry the WireGuard public key; servers carry ip3. Joined by datacenter id.
        val locRoot = call("GET", Kind.API, "Inventory/locations", token, emptyList())
            .getJSONObject("data")
        val srvRoot = call("GET", Kind.API, "Inventory/servers", token, emptyList())
            .getJSONObject("data")

        val serversByDc = mutableMapOf<Int, MutableList<WsNode>>()
        val srvArr = srvRoot.optJSONArray("servers") ?: JSONArray()
        for (i in 0 until srvArr.length()) {
            val s = srvArr.optJSONObject(i) ?: continue
            if (num(s.opt("fd")) == 1L) continue
            val ip = s.optString("ip3").trim()
            val host = s.optString("host").trim()
            if (ip.isEmpty() || host.isEmpty()) continue
            val dc = num(s.opt("dc_id")).toInt()
            serversByDc.getOrPut(dc) { mutableListOf() }
                .add(WsNode(host, ip, num(s.opt("net_load")).toInt()))
        }

        val out = mutableListOf<WsLocation>()
        val locArr = locRoot.optJSONArray("locations") ?: JSONArray()
        for (i in 0 until locArr.length()) {
            val loc = locArr.optJSONObject(i) ?: continue
            if (!premium && num(loc.opt("premium_only")) != 0L) continue
            val country = loc.optString("country_code").uppercase()
            val region = loc.optString("name")
            val dcs = loc.optJSONArray("datacenters") ?: continue
            for (j in 0 until dcs.length()) {
                val dc = dcs.optJSONObject(j) ?: continue
                if (num(dc.opt("status")) != 1L) continue
                if (!premium && num(dc.opt("premium")) != 0L) continue
                val key = dc.optString("wg_pubkey")
                if (!WsKeys.isKey(key)) continue
                val id = num(dc.opt("id")).toInt()
                val nodes = serversByDc[id].orEmpty()
                if (nodes.isEmpty()) continue
                out += WsLocation(
                    datacenterId = id,
                    country = country,
                    region = region,
                    city = dc.optString("city"),
                    nick = dc.optString("nick"),
                    wgPublicKey = key,
                    nodes = nodes,
                )
            }
        }
        return out.distinctBy { it.datacenterId }
    }

    /**
     * The public mobile inventory. Datacenters describe their WireGuard key and hostname, but the
     * node list is empty — the hostname is both the name the API expects and the endpoint Xray
     * resolves outside the tunnel.
     */
    private fun mobV2(premium: Boolean, hash: String): List<WsLocation> {
        val path = "serverlist/mob-v2/${if (premium) 1 else 0}/${hash.ifBlank { "0" }}"
        val raw = callRaw("GET", Kind.ASSETS, path, null, emptyList(), signed = false)
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        val arr = root.optJSONArray("data") ?: return emptyList()
        val out = mutableListOf<WsLocation>()
        for (i in 0 until arr.length()) {
            val loc = arr.optJSONObject(i) ?: continue
            if (!premium && num(loc.opt("premium_only")) != 0L) continue
            if (loc.has("status") && num(loc.opt("status")) != 1L) continue
            val groups = loc.optJSONArray("groups") ?: continue
            for (j in 0 until groups.length()) {
                val g = groups.optJSONObject(j) ?: continue
                if (!premium && num(g.opt("pro")) != 0L) continue
                val key = g.optString("wg_pubkey")
                if (!WsKeys.isKey(key)) continue
                val host = g.optString("wg_endpoint").trim()
                if (host.isEmpty()) continue
                out += WsLocation(
                    datacenterId = num(g.opt("id")).toInt(),
                    country = loc.optString("country_code").uppercase(),
                    region = loc.optString("name"),
                    city = g.optString("city"),
                    nick = g.optString("nick"),
                    wgPublicKey = key,
                    nodes = listOf(WsNode(host, host, num(g.opt("link_speed")).toInt())),
                )
            }
        }
        return out.distinctBy { it.datacenterId }
    }

    /** WireGuard PSK and address pool for this account's public key. */
    fun wgInit(token: String, publicKey: String, deviceId: String, force: Boolean = false): WsWgInit {
        val params = mutableListOf("wg_pubkey" to publicKey, "device_id" to deviceId)
        if (force) params += "force_init" to "1"
        val data = call("POST", Kind.API, "WgConfigs/init", token, params).getJSONObject("data")
        val c = data.getJSONObject("config")
        val psk = c.optString("PresharedKey")
        if (!WsKeys.isKey(psk)) throw WsApiException(-1, "Windscribe کلید WireGuard برنگرداند")
        return WsWgInit(
            presharedKey = psk,
            allowedIps = c.optString("AllowedIPs").ifBlank { "0.0.0.0/0" },
            cidrs = strings(c.optJSONArray("HashedCIDR")),
        )
    }

    /** Binds the key to a datacenter and returns the tunnel address; empty when the API omits it. */
    fun wgConnect(token: String, publicKey: String, hostname: String, deviceId: String): WsWgAddress {
        val data = call(
            "POST", Kind.API, "WgConfigs/connect", token,
            listOf("wg_pubkey" to publicKey, "hostname" to hostname, "device_id" to deviceId),
        ).getJSONObject("data")
        val c = data.optJSONObject("config") ?: return WsWgAddress("", "")
        return WsWgAddress(c.optString("Address").trim(), c.optString("DNS").trim())
    }

    // ── cached inventory ──────────────────────────────────────────────────────────────────────

    fun encodeLocations(list: List<WsLocation>): String {
        val arr = JSONArray()
        list.forEach { loc ->
            val nodes = JSONArray()
            loc.nodes.forEach { n ->
                nodes.put(JSONObject().put("h", n.hostname).put("i", n.ip).put("l", n.health))
            }
            arr.put(JSONObject()
                .put("dc", loc.datacenterId).put("cc", loc.country).put("r", loc.region)
                .put("c", loc.city).put("n", loc.nick).put("k", loc.wgPublicKey).put("nodes", nodes))
        }
        return arr.toString()
    }

    fun decodeLocations(raw: String): List<WsLocation> = runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val nodesArr = o.optJSONArray("nodes") ?: JSONArray()
            val nodes = (0 until nodesArr.length()).mapNotNull { j ->
                val n = nodesArr.optJSONObject(j) ?: return@mapNotNull null
                WsNode(n.optString("h"), n.optString("i"), n.optInt("l", 100))
            }
            if (nodes.isEmpty()) null else WsLocation(
                o.optInt("dc"), o.optString("cc"), o.optString("r"), o.optString("c"),
                o.optString("n"), o.optString("k"), nodes,
            )
        }
    }.getOrDefault(emptyList())

    // ── WireGuard helpers ─────────────────────────────────────────────────────────────────────

    fun newDeviceId(): String = UUID.randomUUID().toString()

    /** Official client rule: network part of the CIDR plus SHA-256(public key)[0..4] as host bits. */
    fun deriveAddress(publicKey: String, cidr: String): String {
        val parts = cidr.trim().split('/')
        require(parts.size == 2) { "CIDR نامعتبر" }
        val prefix = parts[1].toInt()
        require(prefix in 0..32) { "پیشوند CIDR نامعتبر" }
        val octets = parts[0].split('.').map { it.toInt() }
        require(octets.size == 4 && octets.all { it in 0..255 }) { "آدرس CIDR نامعتبر" }
        val network = (octets[0] shl 24) or (octets[1] shl 16) or (octets[2] shl 8) or octets[3]
        val hostBits = 32 - prefix
        val hostMask = if (hostBits == 32) -1 else (1 shl hostBits) - 1
        val d = MessageDigest.getInstance("SHA-256").digest(WsKeys.decode(publicKey))
        val hash = ((d[0].toInt() and 0xFF) shl 24) or ((d[1].toInt() and 0xFF) shl 16) or
            ((d[2].toInt() and 0xFF) shl 8) or (d[3].toInt() and 0xFF)
        val ip = (network and hostMask.inv()) or (hash and hostMask)
        return "${(ip ushr 24) and 0xFF}.${(ip ushr 16) and 0xFF}.${(ip ushr 8) and 0xFF}.${ip and 0xFF}/32"
    }

    fun tunnelAddress(publicKey: String, init: WsWgInit): String {
        val cidr = init.cidrs.firstOrNull() ?: "100.64.0.0/10"
        return deriveAddress(publicKey, cidr)
    }

    fun dns(): String = DEFAULT_DNS

    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    /**
     * The WireGuard endpoint is dialled from a process outside the tunnel. The account inventory
     * already carries an address (`ip3`); the public list carries a hostname, resolved here so the
     * core never has to ask a filtered resolver once the tunnel is coming up.
     */
    fun resolveEndpoint(host: String): String {
        val h = host.trim()
        if (h.isEmpty() || IPV4.matches(h) || h.contains(':')) return h
        return runCatching {
            java.net.InetAddress.getAllByName(h)
                .firstOrNull { it is java.net.Inet4Address }?.hostAddress ?: h
        }.getOrDefault(h)
    }

    // ── transport ─────────────────────────────────────────────────────────────────────────────

    private enum class Kind { API, ASSETS }

    private fun account(data: JSONObject) = WsAccount(
        username = data.optString("username"),
        session = data.optString("session_auth_hash"),
        premium = num(data.opt("is_premium")) == 1L,
        status = num(data.opt("status")).toInt(),
        used = num(data.opt("traffic_used")),
        max = num(data.opt("traffic_max")),
        locationHash = data.optString("loc_hash"),
        email = data.optString("email").takeIf { it.isNotBlank() && it != "null" },
    )

    private fun call(
        method: String,
        kind: Kind,
        path: String,
        token: String?,
        params: List<Pair<String, String>>,
        signed: Boolean = true,
    ): JSONObject {
        val raw = callRaw(method, kind, path, token, params, signed)
        val o = runCatching { JSONObject(raw) }.getOrElse { throw WsApiException(-1, "پاسخ Windscribe خوانا نبود") }
        val error = runCatching { o.optInt("errorCode", 0) }.getOrDefault(0)
        if (o.has("errorCode") && error != 0) {
            throw WsApiException(error, o.optString("errorMessage").ifBlank { o.optString("errorDescription") })
        }
        if (!o.has("data") || o.isNull("data")) throw WsApiException(-1, "پاسخ Windscribe داده‌ای نداشت")
        return o
    }

    private fun callRaw(
        method: String,
        kind: Kind,
        path: String,
        token: String?,
        params: List<Pair<String, String>>,
        signed: Boolean,
    ): String {
        val time = System.currentTimeMillis() / 1000
        val all = if (signed) params.filter { it.second.isNotEmpty() } + listOf(
            "platform" to PLATFORM,
            "app_version" to APP_VERSION,
            "time" to time.toString(),
            "client_auth_hash" to md5Hex(CLIENT_SECRET + time),
        ) else params

        val encoded = all.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
        val hosts = when (kind) {
            Kind.API -> listOf(API_HOST, API_BACKUP)
            Kind.ASSETS -> listOf(ASSETS_HOST, ASSETS_BACKUP)
        }
        var last: IOException? = null
        for (host in hosts) {
            val hasBody = method == "POST" || method == "PUT"
            val url = "https://$host/${path.trimStart('/')}" + if (!hasBody && encoded.isNotEmpty()) "?$encoded" else ""
            try {
                val c = (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = method
                    connectTimeout = 12_000
                    readTimeout = 18_000
                    instanceFollowRedirects = true
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("User-Agent", USER_AGENT)
                    if (!token.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $token")
                    if (hasBody) {
                        doOutput = true
                        setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                        outputStream.use { it.write(encoded.toByteArray(Charsets.UTF_8)) }
                    }
                }
                val code = c.responseCode
                val body = (if (code in 200..299) c.inputStream else c.errorStream)
                    ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                c.disconnect()
                // 5xx is a broken route, not an API answer: try the next host.
                if (code in 500..599) continue
                if (body.isBlank()) continue
                // A block page or captive portal answers with HTML on 200/403; that is not the
                // API speaking, so the backup domain still deserves a turn.
                val head = body.trimStart()
                if (!head.startsWith("{") && !head.startsWith("[")) continue
                return body
            } catch (e: IOException) {
                last = e
            }
        }
        throw last ?: IOException("هیچ مسیری به Windscribe نرسید")
    }

    // ── small things ──────────────────────────────────────────────────────────────────────────

    private const val SIGNATURE_TOKEN = "if_you_copy_this_you_might_die_a_painful_death"

    fun errorFa(code: Int, message: String): String = when (code) {
        1340 -> "این حساب ورود دومرحله‌ای دارد؛ کد ۶ رقمی را وارد کنید."
        1341 -> "کد دومرحله‌ای درست نیست."
        701 -> "نشست Windscribe منقضی شده؛ دوباره وارد شوید."
        708 -> "پاسخ کپچا درست نبود؛ تصویر تازه را حل کنید."
        707 -> "Windscribe موقتاً درخواست‌ها را محدود کرده؛ کمی بعد دوباره تلاش کنید."
        703 -> "تلاش ناموفق زیاد بود؛ چند دقیقه صبر کنید."
        502 -> "نام کاربری یا رمز عبور معتبر نیست."
        1700 -> "حساب Windscribe مسدود یا منقضی است."
        1310, 1311, 1312, 1313 -> "Windscribe نتوانست کانفیگ WireGuard را بسازد؛ دوباره تلاش کنید."
        else -> when {
            message.contains("credential", true) || message.contains("password", true) ->
                "نام کاربری یا رمز عبور اشتباه است."
            message.isBlank() -> "خطای Windscribe (کد $code)"
            else -> "خطای Windscribe: ${message.take(120)}"
        }
    }

    private fun strings(a: JSONArray?): List<String> =
        if (a == null) emptyList() else (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() }

    private fun num(v: Any?): Long = when (v) {
        null, JSONObject.NULL -> 0L
        is Number -> v.toLong()
        is String -> v.trim().toLongOrNull() ?: v.trim().toDoubleOrNull()?.toLong() ?: 0L
        is Boolean -> if (v) 1L else 0L
        else -> 0L
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun md5Hex(s: String) = hex(MessageDigest.getInstance("MD5").digest(s.toByteArray()))

    private fun sha256Hex(s: String) = hex(MessageDigest.getInstance("SHA-256").digest(s.toByteArray()))

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    /** The API sends the drawing base64-encoded; decode it when that yields readable text. */
    private fun decodeCaptchaArt(raw: String): String {
        val t = raw.trim()
        if (!t.matches(Regex("^[A-Za-z0-9+/\\s]+={0,2}$"))) return raw
        val text = runCatching { String(Base64.decode(t, Base64.DEFAULT), Charsets.UTF_8) }.getOrNull() ?: return raw
        // Windscribe rotates between at least two alphabets: ASCII slant lines (`#+|=-O`) and
        // Unicode blocks (`█`). The old check only allowed printable ASCII, so a block challenge
        // stayed base64 and was shown to the user as an endless code string.
        val art = text.trimEnd('\n', '\r')
        val glyphs = art.filterNot { it.isWhitespace() }
        val readable = glyphs.isNotEmpty() && glyphs.none { Character.isISOControl(it) || it == '\uFFFD' }
        return if (readable && art.contains('\n')) art else raw
    }
}

/**
 * X25519 for the one thing this app needs it for: a WireGuard key pair. The ladder is the RFC 7748
 * one written over BigInteger — slow by cryptographic standards, irrelevant for a key generated
 * once per account.
 */
object WsKeys {
    private val P = BigInteger.ONE.shiftLeft(255).subtract(BigInteger.valueOf(19))
    private val A24 = BigInteger.valueOf(121665)
    private val BASE = ByteArray(32).also { it[0] = 9 }

    fun newPrivateKey(): ByteArray = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }

    fun publicKey(privateKey: ByteArray): ByteArray = x25519(privateKey, BASE)

    fun encode(raw: ByteArray): String = Base64.encodeToString(raw, Base64.NO_WRAP)

    fun decode(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)

    fun isKey(text: String): Boolean = runCatching { decode(text).size == 32 }.getOrDefault(false)

    private fun x25519(scalarIn: ByteArray, point: ByteArray): ByteArray {
        require(scalarIn.size == 32 && point.size == 32)
        val k = scalarIn.copyOf()
        k[0] = (k[0].toInt() and 248).toByte()
        k[31] = ((k[31].toInt() and 127) or 64).toByte()

        val u = point.copyOf().also { it[31] = (it[31].toInt() and 127).toByte() }
        val x1 = leToBig(u).mod(P)

        var x2 = BigInteger.ONE
        var z2 = BigInteger.ZERO
        var x3 = x1
        var z3 = BigInteger.ONE
        var swap = 0

        for (t in 254 downTo 0) {
            val bit = (k[t ushr 3].toInt() ushr (t and 7)) and 1
            swap = swap xor bit
            if (swap == 1) {
                val tx = x2; x2 = x3; x3 = tx
                val tz = z2; z2 = z3; z3 = tz
            }
            swap = bit

            val a = x2.add(z2).mod(P)
            val aa = a.multiply(a).mod(P)
            val b = x2.subtract(z2).mod(P)
            val bb = b.multiply(b).mod(P)
            val e = aa.subtract(bb).mod(P)
            val c = x3.add(z3).mod(P)
            val d = x3.subtract(z3).mod(P)
            val da = d.multiply(a).mod(P)
            val cb = c.multiply(b).mod(P)

            x3 = da.add(cb).mod(P).pow(2).mod(P)
            z3 = da.subtract(cb).mod(P).pow(2).mod(P).multiply(x1).mod(P)
            x2 = aa.multiply(bb).mod(P)
            z2 = e.multiply(aa.add(A24.multiply(e))).mod(P)
        }
        if (swap == 1) {
            val tx = x2; x2 = x3; x3 = tx
            val tz = z2; z2 = z3; z3 = tz
        }
        val out = x2.multiply(z2.modInverse(P)).mod(P)
        return bigToLe(out)
    }

    private fun leToBig(b: ByteArray): BigInteger {
        val be = ByteArray(b.size)
        for (i in b.indices) be[i] = b[b.size - 1 - i]
        return BigInteger(1, be)
    }

    private fun bigToLe(v: BigInteger): ByteArray {
        val be = v.toByteArray().let {
            if (it.size == 33 && it[0] == 0.toByte()) it.copyOfRange(1, 33) else it
        }
        val out = ByteArray(32)
        val offset = 32 - be.size
        for (i in be.indices) out[offset + i] = be[be.size - 1 - i]
        return out
    }
}
