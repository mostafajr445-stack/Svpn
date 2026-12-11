package com.multicore.next.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.multicore.next.BuildConfig
import com.multicore.next.vpn.Status
import com.multicore.next.vpn.VpnBus

private class Station(val id: CoreId?, val title: String, val sub: String, val tone: Tone)

private val ALL_STATIONS = listOf(
    // Shipped lines: id set, gated per product flavour by BuildConfig.CORES.
    Station(CoreId.PSIPHON, "Psiphon", "تونل Psiphon، کشور خروجی و آی‌پی تمیز", Tones.Psiphon),
    Station(CoreId.AETHER, "Aether", "WARP: MASQUE / WireGuard", Tones.Aether),
    Station(CoreId.LANTERN, "Lantern", "پروکسی لنترن", Tones.Lantern),
    Station(CoreId.MASTERDNS, "Master DNS", "تونل از راه DNS", Tones.MasterDns),
    Station(CoreId.WINDSCRIBE, "Windscribe", "WireGuard با حساب خودتان، از راه کلادفلر", Tones.Windscribe),
    // Roadmap: not built yet (id == null). Always shown, never flavour-gated.
    Station(null, "WireGuard", "به‌زودی", Tones.Roadmap),
    Station(null, "V2Ray", "به‌زودی", Tones.Roadmap),
    Station(null, "OpenVPN", "به‌زودی", Tones.Roadmap),
    Station(null, "Proton", "به‌زودی", Tones.Roadmap),
)

/** The lines this build carries (BuildConfig.CORES, set per product flavour).
 *  A station with no id is roadmap-only, so it is always shown. */
private val STATIONS = ALL_STATIONS.filter { s ->
    val id = s.id ?: return@filter true
    BuildConfig.CORES.split(',').contains(id.name.lowercase())
}

/** The route band draws the shipped lines plus a terminus; roadmap stations are not on the map. */
private val LINES = STATIONS.filter { it.id != null }

private const val ACTION_BLUE = 0xFF3B82F6
private const val ACTION_RED = 0xFFE5484D

@Composable
fun HomeScreen(onOpen: (CoreId) -> Unit, onDisconnect: () -> Unit) {
    val st by VpnBus.state.collectAsState()
    val colors = MaterialTheme.colorScheme
    val running = st.status == Status.CONNECTING || st.status == Status.CONNECTED
    val active = LINES.indexOfFirst { it.id?.name?.lowercase() == st.core }
    val error = st.status == Status.ERROR

    // Reduced motion (animator scale 0) draws the stroke instantly instead of animating it.
    val ctx = LocalContext.current
    val reducedMotion = remember(ctx) {
        runCatching {
            android.provider.Settings.Global.getFloat(
                ctx.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            ) == 0f
        }.getOrDefault(false)
    }
    val lit by animateFloatAsState(
        targetValue = if (st.status == Status.CONNECTED) 1f else 0f,
        animationSpec = if (reducedMotion) tween(0) else tween(220, easing = FastOutSlowInEasing),
        label = "route-lit",
    )
    val boarding = LINES.getOrNull(active) ?: LINES.firstOrNull()
    val target = boarding?.id
    val plate = when {
        running -> "قطع اتصال"
        boarding != null -> "سوار شدن بر خط ${boarding.title}"
        else -> "انتخاب خط"
    }
    val onPlate: () -> Unit = when {
        running -> onDisconnect
        target != null -> { { onOpen(target) } }
        else -> { {} }
    }

    val statusWord = when (st.status) {
        Status.IDLE -> "قطع"
        Status.CONNECTING -> "در حال اتصال"
        Status.CONNECTED -> "وصل"
        Status.ERROR -> "خطا"
    }
    val dotColour = when {
        error -> colors.error
        st.status == Status.CONNECTING -> Tones.Moving
        active >= 0 -> LINES[active].tone.line
        else -> colors.outline
    }
    val accent = when {
        running && !error -> androidx.compose.ui.graphics.Color(ACTION_RED)
        active >= 0 -> LINES[active].tone.line
        else -> androidx.compose.ui.graphics.Color(ACTION_BLUE)
    }

    Box(Modifier.fillMaxSize()) {
        GlassBackground()
        Column(
            Modifier.fillMaxSize()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            // ── Header ──────────────────────────────────────────────
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Svpn",
                        style = MaterialTheme.typography.headlineMedium,
                        color = colors.onBackground,
                    )
                    Text(
                        "چهار هسته، یک خروجی",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                Pill(statusWord, dotColour)
            }

            // ── Hero: state + the one action ────────────────────────
            GlassPanel(
                Modifier.fillMaxWidth(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
                elevation = 24.dp,
            ) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        GlowDot(dotColour, size = 12.dp, glow = 12.dp)
                        Spacer(Modifier.size(10.dp))
                        Text(
                            statusWord,
                            style = MaterialTheme.typography.titleLarge,
                            color = if (error) colors.error else colors.onBackground,
                        )
                        Spacer(Modifier.weight(1f))
                        val coreLabel = when {
                            active >= 0 -> LINES[active].title
                            else -> "آماده"
                        }
                        Pill(coreLabel, if (active >= 0) LINES[active].tone.line else colors.outline)
                    }
                    if (st.detail.isNotBlank()) {
                        Text(
                            st.detail,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                    Spacer(Modifier.height(18.dp))
                    GlassButton(plate, color = accent, glow = st.status == Status.CONNECTED, onClick = onPlate)
                    Spacer(Modifier.height(14.dp))
                    val exitWord = when (st.status) {
                        Status.CONNECTED -> "فعال"
                        Status.CONNECTING -> "در راه"
                        else -> "غیرفعال"
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "خروجی",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant,
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            exitWord,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (st.status == Status.CONNECTED) accent else colors.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(Modifier.height(14.dp))

            // ── The map ─────────────────────────────────────────────
            GlassPanel(
                Modifier.fillMaxWidth(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                elevation = 12.dp,
            ) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
                    RouteBand(st = st, active = active, lit = lit, dotColour = dotColour, statusWord = statusWord)
                }
            }

            Spacer(Modifier.height(20.dp))
            SectionLabel("هسته‌ها")
            STATIONS.filter { it.id != null }.forEach { s ->
                CoreCard(s) { s.id?.let(onOpen) }
            }

            Spacer(Modifier.height(10.dp))
            SectionLabel("نقشهٔ راه")
            STATIONS.filter { it.id == null }.forEach { s -> CoreCard(s, null) }

            Spacer(Modifier.height(28.dp))
        }
    }
}

/** One core as a glass slab: tone glow, name, sub, and either a chevron or a «به‌زودی» badge. */
@Composable
private fun CoreCard(s: Station, onClick: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    GlassPanel(
        Modifier.fillMaxWidth().padding(bottom = 10.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
        borderAlpha = if (onClick != null) 0.22f else 0.10f,
        elevation = if (onClick != null) 12.dp else 6.dp,
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlowDot(s.tone.line, size = 12.dp, glow = if (onClick != null) 10.dp else 0.dp)
            Spacer(Modifier.size(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    s.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (onClick != null) colors.onBackground else colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    s.sub,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onClick == null) {
                Pill("به‌زودی", Tones.Roadmap.line)
            } else {
                Text(
                    "‹",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Light,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun RouteBand(
    st: com.multicore.next.vpn.UiState,
    active: Int,
    lit: Float,
    dotColour: androidx.compose.ui.graphics.Color,
    statusWord: String,
) {
    val colors = MaterialTheme.colorScheme
    val error = st.status == Status.ERROR

    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            GlowDot(dotColour, size = 10.dp, glow = 8.dp)
            Spacer(Modifier.size(8.dp))
            Text(
                statusWord,
                style = MaterialTheme.typography.titleMedium,
                color = if (error) colors.error else colors.onBackground,
            )
            Spacer(Modifier.weight(1f))
            Text(
                if (error) st.detail else "",
                style = MaterialTheme.typography.bodySmall,
                color = colors.error,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                modifier = Modifier.weight(1.4f, fill = false),
            )
        }

        val cells = LINES.size + 1
        Canvas(Modifier.fillMaxWidth().height(44.dp).padding(top = 12.dp)) {
            val cell = size.width / cells
            fun cx(i: Int) = size.width - cell * (i + 0.5f)
            val y = size.height / 2f
            val hair = 2.dp.toPx()
            val thick = 6.dp.toPx()
            val r = 7.dp.toPx()

            drawLine(
                colors.onBackground.copy(alpha = 0.18f),
                Offset(cx(0), y), Offset(cx(cells - 1), y),
                strokeWidth = hair, cap = StrokeCap.Round,
            )
            if (active in LINES.indices && lit > 0f) {
                val from = cx(active)
                val to = cx(cells - 1)
                drawLine(
                    LINES[active].tone.line,
                    Offset(from, y), Offset(from + (to - from) * lit, y),
                    strokeWidth = thick, cap = StrokeCap.Round,
                )
            }
            LINES.forEachIndexed { i, s ->
                val colour = if (i == active) s.tone.line else colors.onBackground.copy(alpha = 0.35f)
                drawCircle(colour, r, Offset(cx(i), y), style = androidx.compose.ui.graphics.drawscope.Stroke(hair))
                if (i == active) drawCircle(colour, r * 0.45f, Offset(cx(i), y))
            }
            val terminus = colors.onBackground.copy(alpha = if (active >= 0) 1f else 0.35f)
            drawCircle(terminus, r * 0.5f, Offset(cx(cells - 1), y))
        }

        Row(Modifier.fillMaxWidth()) {
            LINES.forEach { s ->
                Column(
                    Modifier.weight(1f).padding(top = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        s.title, style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            Column(
                Modifier.weight(1f).padding(top = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("خروجی", style = MaterialTheme.typography.labelMedium, color = colors.onSurface, textAlign = TextAlign.Center)
                Text(
                    when (st.status) {
                        Status.CONNECTED -> "فعال"
                        Status.CONNECTING -> "در راه"
                        else -> "غیرفعال"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
