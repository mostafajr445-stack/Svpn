package com.multicore.next.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.sin

/** Liquid-glass design tokens: the deep page colour and the aurora blobs floating on it. */
object Glass {
    val DeepDark = Color(0xFF05070D)
    val DeepLight = Color(0xFFEDF1F8)

    /** One blob per hue; positions drift on a closed path so the loop never jumps. */
    val DarkBlobs = listOf(Color(0xFF2E6BFF), Color(0xFF7C4DFF), Color(0xFF00C2A8))
    val LightBlobs = listOf(Color(0xFF9EC1FF), Color(0xFFC4B5FF), Color(0xFF8FE7D8))
}

/** Blends a colour toward white — the lighter stop of a glass gradient. */
fun Color.lift(f: Float = 0.28f): Color =
    Color(red + (1f - red) * f, green + (1f - green) * f, blue + (1f - blue) * f, alpha)

/** The page behind every screen: a deep ground with slowly drifting aurora blobs.
 *  Static when the system animator scale is 0 (reduced motion). */
@Composable
fun GlassBackground() {
    val ctx = LocalContext.current
    val reduced = remember(ctx) {
        runCatching {
            android.provider.Settings.Global.getFloat(
                ctx.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            ) == 0f
        }.getOrDefault(false)
    }
    val dark = isSystemInDarkTheme()
    val base = if (dark) Glass.DeepDark else Glass.DeepLight
    val blobs = if (dark) Glass.DarkBlobs else Glass.LightBlobs
    val transition = rememberInfiniteTransition(label = "aurora")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(26_000, easing = LinearEasing), RepeatMode.Restart),
        label = "aurora-phase",
    )
    val phase = if (reduced) 0.15f else progress

    Canvas(Modifier.fillMaxSize().background(base)) {
        val radius = size.minDimension * 0.66f
        blobs.forEachIndexed { i, colour ->
            val a = phase * (2f * Math.PI.toFloat()) + i * 2.0944f // 120° apart
            val centre = Offset(
                size.width * (0.5f + 0.34f * sin(a)),
                size.height * (0.42f + 0.24f * sin(a * 2f + 1f) + 0.12f * i),
            )
            drawCircle(
                brush = Brush.radialGradient(
                    listOf(colour.copy(alpha = if (dark) 0.40f else 0.55f), colour.copy(alpha = 0f)),
                    centre,
                    radius,
                ),
                radius = radius,
                center = centre,
            )
        }
    }
}

/** A rounded glass slab: translucent gradient fill, the lit top edge that reads as glass, soft shadow.
 *  Callers pad the content themselves. */
@Composable
fun GlassPanel(
    modifier: Modifier = Modifier,
    shape: RoundedCornerShape = RoundedCornerShape(24.dp),
    fill: Brush? = null,
    borderAlpha: Float = 0.22f,
    elevation: Dp = 18.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val dark = isSystemInDarkTheme()
    val brush = fill ?: Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = if (dark) 0.13f else 0.74f),
            Color.White.copy(alpha = if (dark) 0.05f else 0.46f),
        ),
    )
    var base = modifier
        .shadow(elevation, shape, ambientColor = Color.Black.copy(alpha = 0.45f), spotColor = Color.Black.copy(alpha = 0.45f))
        .clip(shape)
        .background(brush)
    if (onClick != null) base = base.clickable(onClick = onClick)
    Box(base) {
        // The specular line along the top edge — what makes a flat fill read as glass.
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().height(1.dp).background(
                Brush.horizontalGradient(
                    listOf(
                        Color.Transparent,
                        Color.White.copy(alpha = if (dark) 0.50f else 0.95f),
                        Color.Transparent,
                    ),
                ),
            ),
        )
        content()
    }
}

/** The primary action: a filled gradient pill with a matching glow. */
@Composable
fun GlassButton(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color(0xFF3B82F6),
    height: Dp = 54.dp,
    glow: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .shadow(if (glow) 26.dp else 14.dp, shape, ambientColor = color.copy(alpha = 0.55f), spotColor = color.copy(alpha = 0.75f))
            .clip(shape)
            .background(Brush.horizontalGradient(listOf(color, color.lift(0.30f))))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** A status dot with a halo in its own colour. */
@Composable
fun GlowDot(colour: Color, size: Dp = 10.dp, glow: Dp = 8.dp) {
    Box(
        Modifier.size(size)
            .then(if (glow > 0.dp) Modifier.shadow(glow, CircleShape, ambientColor = colour, spotColor = colour) else Modifier)
            .clip(CircleShape)
            .background(colour),
    )
}

/** A small tinted capsule: badges, «به‌زودی», the header status word. */
@Composable
fun Pill(text: String, colour: Color, modifier: Modifier = Modifier, fontSize: Int = 11) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier
            .clip(shape)
            .background(colour.copy(alpha = 0.16f))
            .border(1.dp, colour.copy(alpha = 0.45f), shape)
            .padding(horizontal = 11.dp, vertical = 5.dp),
    ) {
        Text(text, color = colour, fontSize = fontSize.sp, fontWeight = FontWeight.Medium)
    }
}

/** Tone ink that stays readable on glass: the light palette keeps the tone's own ink,
 *  the dark palette needs the lifted one. */
@Composable
fun inkFor(t: Tone): Color = if (isSystemInDarkTheme()) Color(0xFFF3F6FB) else t.ink
