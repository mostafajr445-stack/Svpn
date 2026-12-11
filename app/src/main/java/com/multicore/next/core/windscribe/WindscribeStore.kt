package com.multicore.next.core.windscribe

import android.content.Context

/**
 * The small amount of state a Windscribe login leaves behind.
 *
 * The session hash and the WireGuard private key are credentials: this file keeps them in the app's
 * private preferences (the same place every other core keeps its settings) and never in the log,
 * the bus or a bundle that leaves the process.
 */
object WindscribeStore {
    private const val FILE = "windscribe"

    private fun p(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun account(ctx: Context): WsAccount? {
        val s = p(ctx)
        val session = s.getString("session", "").orEmpty()
        val user = s.getString("username", "").orEmpty()
        if (session.isBlank() || user.isBlank()) return null
        return WsAccount(
            username = user,
            session = session,
            premium = s.getBoolean("premium", false),
            status = s.getInt("status", 1),
            used = s.getLong("used", 0),
            max = s.getLong("max", 0),
            locationHash = s.getString("loc_hash", "").orEmpty(),
            email = s.getString("email", null),
        )
    }

    fun saveAccount(ctx: Context, a: WsAccount) {
        p(ctx).edit()
            .putString("username", a.username)
            .putString("session", a.session)
            .putBoolean("premium", a.premium)
            .putInt("status", a.status)
            .putLong("used", a.used)
            .putLong("max", a.max)
            .putString("loc_hash", a.locationHash)
            .putString("email", a.email)
            .commit()
    }

    fun clearAccount(ctx: Context) {
        val s = p(ctx)
        val user = s.getString("username", "").orEmpty().trim().lowercase()
        val edit = s.edit()
            .remove("username").remove("session").remove("premium").remove("status")
            .remove("used").remove("max").remove("loc_hash").remove("email")
        if (user.isNotBlank()) {
            edit.remove("key_$user")
            edit.remove("wg_${user}_psk").remove("wg_${user}_allowed").remove("wg_${user}_cidrs")
        }
        edit.commit()
    }

    fun deviceId(ctx: Context): String {
        val s = p(ctx)
        val have = s.getString("device", "").orEmpty()
        if (have.isNotBlank()) return have
        val fresh = WindscribeApi.newDeviceId()
        s.edit().putString("device", fresh).commit()
        return fresh
    }

    /** One private key per account: Windscribe keeps one session per public key. */
    fun privateKey(ctx: Context, username: String): String {
        val s = p(ctx)
        val name = "key_${username.trim().lowercase()}"
        s.getString(name, null)?.takeIf { WsKeys.isKey(it) }?.let { return it }
        val fresh = WsKeys.encode(WsKeys.newPrivateKey())
        s.edit().putString(name, fresh).commit()
        return fresh
    }

    /** The registered WireGuard parameters, reused when `WgConfigs/init` is unavailable. */
    fun wgInit(ctx: Context, username: String): WsWgInit? {
        val s = p(ctx)
        val pre = "wg_${username.trim().lowercase()}_"
        val psk = s.getString(pre + "psk", null) ?: return null
        if (!WsKeys.isKey(psk)) return null
        val cidrs = s.getString(pre + "cidrs", "").orEmpty()
            .split(',').map { it.trim() }.filter { it.isNotEmpty() }
        val allowed = s.getString(pre + "allowed", "0.0.0.0/0").orEmpty()
        return WsWgInit(psk, allowed.ifBlank { "0.0.0.0/0" }, cidrs)
    }

    fun saveWgInit(ctx: Context, username: String, init: WsWgInit) {
        val pre = "wg_${username.trim().lowercase()}_"
        p(ctx).edit()
            .putString(pre + "psk", init.presharedKey)
            .putString(pre + "allowed", init.allowedIps)
            .putString(pre + "cidrs", init.cidrs.joinToString(","))
            .commit()
    }

    fun serversJson(ctx: Context): String = p(ctx).getString("servers", "").orEmpty()

    fun saveServers(ctx: Context, json: String) =
        p(ctx).edit().putString("servers", json).putLong("servers_at", System.currentTimeMillis()).commit()

    fun selectedDatacenter(ctx: Context): Int = p(ctx).getInt("dc", 0)

    fun saveSelectedDatacenter(ctx: Context, id: Int) = p(ctx).edit().putInt("dc", id).commit()

    /** Through Cloudflare WARP by default: on a filtered line Windscribe's own addresses are blackholed. */
    fun viaCloudflare(ctx: Context): Boolean = p(ctx).getBoolean("cf", true)

    fun saveViaCloudflare(ctx: Context, value: Boolean) = p(ctx).edit().putBoolean("cf", value).commit()
}
