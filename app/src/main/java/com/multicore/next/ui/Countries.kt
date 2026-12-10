package com.multicore.next.ui

import java.util.Locale

/**
 * Country labels for the exit picker: the flag comes from the ISO code itself, and the name from
 * the phone's own Persian locale — no table here to fall out of date, and no name we would have
 * to translate by hand.
 */
object Countries {

    /** The regional-indicator pair for [code], or 🌐 when it is not a country. */
    fun flag(code: String?): String {
        val c = code?.trim()?.uppercase(Locale.ROOT) ?: return GLOBE
        if (c.length != 2 || c.any { it !in 'A'..'Z' }) return GLOBE
        // Cloudflare's Tor pseudo-codes are not countries.
        if (c == "T1" || c == "XX") return GLOBE
        val base = 0x1F1E6
        return String(Character.toChars(base + (c[0] - 'A'))) +
            String(Character.toChars(base + (c[1] - 'A')))
    }

    /** The country's name in Persian, as the phone itself writes it; the English one as a fallback. */
    fun name(code: String): String {
        val c = code.trim().uppercase(Locale.ROOT)
        if (c.length != 2 || c.any { it !in 'A'..'Z' }) return c
        val fa = Locale("", c).getDisplayCountry(Locale("fa"))
        if (fa.isNotEmpty() && fa != c) return fa
        return Locale("", c).getDisplayCountry(Locale.ENGLISH).ifEmpty { c }
    }

    /** "پرچم نام" — one chip label. */
    fun label(code: String) = "${flag(code)} ${name(code)}"

    /** Let Psiphon pick the exit it can actually reach: the default, and the honest one. */
    const val AUTO = "خودکار"

    private const val GLOBE = "🌐"
}
