package com.multicore.next.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** A card colour with the ink that reads on it. */
class Tone(val bg: Color, val ink: Color)

object Tones {
    val Lime = Tone(Color(0xFFD4F56A), Color(0xFF26330A))
    val Pink = Tone(Color(0xFFFBD0E6), Color(0xFF4A0F33))
    val Peach = Tone(Color(0xFFFFD5C2), Color(0xFF52210F))
    val Cyan = Tone(Color(0xFFBDEFF5), Color(0xFF08363D))
    val Lilac = Tone(Color(0xFFDCD0FB), Color(0xFF2A1A5C))
    val Blue = Tone(Color(0xFFC7DBFB), Color(0xFF0E2A5A))
    val Yellow = Tone(Color(0xFFFBEFA6), Color(0xFF4A3F08))
    val Green = Tone(Color(0xFFC6F0CF), Color(0xFF0D3A1B))
    val Violet = Tone(Color(0xFFE3C9F7), Color(0xFF3C0F5C))
}

@Composable
fun NextTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) {
        darkColorScheme(
            primary = Tones.Lime.bg, onPrimary = Tones.Lime.ink,
            background = Color(0xFF0E0F12), onBackground = Color(0xFFEDEEF0),
            surface = Color(0xFF17181C), onSurface = Color(0xFFEDEEF0),
            surfaceVariant = Color(0xFF22242A), onSurfaceVariant = Color(0xFFB4B7BE),
            error = Color(0xFFFF8A8A),
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF2F3D0B), onPrimary = Color.White,
            background = Color(0xFFF6F6F2), onBackground = Color(0xFF15161A),
            surface = Color.White, onSurface = Color(0xFF15161A),
            surfaceVariant = Color(0xFFEAEAE4), onSurfaceVariant = Color(0xFF55585F),
            error = Color(0xFFB3261E),
        )
    }
    MaterialTheme(colorScheme = scheme, content = content)
}
