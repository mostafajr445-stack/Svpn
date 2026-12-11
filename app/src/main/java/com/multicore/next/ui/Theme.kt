package com.multicore.next.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** One metro line as a plate: [bg] the enamel tint, [ink] what reads on it, [line] the route colour. */
class Tone(val bg: Color, val ink: Color, val line: Color)

/** Tehran Metro line colours, one per shipped core; roadmap lines stay uncoloured. */
object Tones {
    val Psiphon = Tone(Color(0xFFFCE0E3), Color(0xFF7A0A14), Color(0xFFE4002B))
    val Aether = Tone(Color(0xFFDFE7F7), Color(0xFF0A2A66), Color(0xFF0B3D91))
    val Lantern = Tone(Color(0xFFD8F0E1), Color(0xFF0A5228), Color(0xFF009639))
    val MasterDns = Tone(Color(0xFFFDE8D4), Color(0xFF7A3A05), Color(0xFFF58220))
    val Windscribe = Tone(Color(0xFFDCEFFA), Color(0xFF063A57), Color(0xFF00A3E0))
    val Roadmap = Tone(Color(0xFFEDEEF0), Color(0xFF3A4048), Color(0xFF8A9099))
    val Error = Tone(Color(0xFFFBE0DE), Color(0xFF7E1611), Color(0xFFC62828))

    /** Reserved for a line that is moving rather than carrying: the connecting state. */
    val Moving = Color(0xFFC9A227)
    val Enamel = Color(0xFFF5F5F2)
    val Ink = Color(0xFF111827)
}

private val SvpnTypography = Typography(
    headlineMedium = TextStyle(fontWeight = FontWeight.Bold, fontSize = 30.sp, lineHeight = 38.sp),
    titleLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 20.sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 22.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp),
)

@Composable
fun NextTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = if (dark) {
        darkColorScheme(
            primary = Color(0xFF8FB4FF), onPrimary = Color(0xFF00204F),
            background = Glass.DeepDark, onBackground = Color(0xFFE9EDF5),
            // Translucent surfaces so the aurora reads through every field and card.
            surface = Color.White.copy(alpha = 0.10f), onSurface = Color(0xFFE9EDF5),
            surfaceVariant = Color.White.copy(alpha = 0.16f), onSurfaceVariant = Color(0xFFAEB8C6),
            outline = Color.White.copy(alpha = 0.30f),
            error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF0B3D91), onPrimary = Color.White,
            background = Glass.DeepLight, onBackground = Tones.Ink,
            surface = Color.White.copy(alpha = 0.66f), onSurface = Tones.Ink,
            surfaceVariant = Color.White.copy(alpha = 0.80f), onSurfaceVariant = Color(0xFF454B54),
            outline = Color(0xFFC7CBD1),
            error = Color(0xFFC62828), onError = Color.White,
        )
    }
    MaterialTheme(colorScheme = scheme, typography = SvpnTypography, content = content)
}
