package com.multicore.next.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.multicore.next.BuildConfig
import com.multicore.next.vpn.Status
import com.multicore.next.vpn.VpnBus

private class Station(val id: CoreId?, val title: String, val sub: String, val tone: Tone)

private val ALL_STATIONS = listOf(
    // Shipped lines: id set, gated per product flavour by BuildConfig.CORES.
    Station(CoreId.PSIPHON, "Psiphon", "تونل Psiphon + پروکسی‌یاب", Tones.Psiphon),
    Station(CoreId.AETHER, "Aether", "WARP: MASQUE / WireGuard", Tones.Aether),
    Station(CoreId.LANTERN, "Lantern", "پروکسی لنترن", Tones.Lantern),
    Station(CoreId.MASTERDNS, "Master DNS", "تونل از راه DNS", Tones.MasterDns),
    // Roadmap: not built yet (id == null). Always shown, never flavour-gated.
    Station(null, "WireGuard", "به‌زودی", Tones.Roadmap),
    Station(null, "V2Ray", "به‌زودی", Tones.Roadmap),
    Station(null, "OpenVPN", "به‌زودی", Tones.Roadmap),
    Station(null, "Windscribe", "به‌زودی", Tones.Roadmap),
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

@Composable
fun HomeScreen(onOpen: (CoreId) -> Unit, onDisconnect: () -> Unit) {
    val st by VpnBus.state.collectAsState()
    val running = st.status == Status.CONNECTING || st.status == Status.CONNECTED
    val active = LINES.indexOfFirst { it.id?.name?.lowercase() == st.core }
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

    Box(Modifier.fillMaxSize().systemBarsPadding()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Text(
                "Svpn",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
            )
            RouteBand(st = st, active = active, lit = lit)

            Spacer(Modifier.height(16.dp))
            val colors = MaterialTheme.colorScheme
            Box(
                Modifier.fillMaxWidth()
                    .height(56.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(colors.onBackground)
                    .clickable(onClick = onPlate),
            ) {
                Text(
                    plate,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.background,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            SectionLabel("هسته‌ها")
            STATIONS.forEach { s -> StationRow(s) { s.id?.let(onOpen) } }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun RouteBand(st: com.multicore.next.vpn.UiState, active: Int, lit: Float) {
    val colors = MaterialTheme.colorScheme
    val error = st.status == Status.ERROR
    val statusWord = when (st.status) {
        Status.IDLE -> "قطع"
        Status.CONNECTING -> "در حال اتصال"
        Status.CONNECTED -> "وصل"
        Status.ERROR -> "خطا"
    }
    val exitWord = when (st.status) {
        Status.CONNECTED -> "فعال"
        Status.CONNECTING -> "در راه"
        else -> "غیرفعال"
    }

    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val dotColour = when {
                error -> colors.error
                st.status == Status.CONNECTING -> Tones.Moving
                active >= 0 -> LINES[active].tone.line
                else -> colors.outline
            }
            Box(Modifier.size(10.dp).clip(CircleShape).background(dotColour))
            Spacer(Modifier.size(8.dp))
            Text(
                statusWord,
                style = MaterialTheme.typography.titleLarge,
                color = if (error) colors.error else colors.onBackground,
            )
        }
        if (st.detail.isNotBlank()) {
            Text(
                st.detail,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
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
                    exitWord, style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant, textAlign = TextAlign.Center,
                )
            }
        }
    }
}

@Composable
private fun StationRow(s: Station, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tappable = s.id != null
    Row(
        Modifier.fillMaxWidth().height(68.dp)
            .then(if (tappable) Modifier.clickable(onClick = onClick) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(32.dp).fillMaxHeight()) {
            Canvas(Modifier.fillMaxSize()) {
                val x = size.width / 2f
                drawLine(
                    s.tone.line, Offset(x, 0f), Offset(x, size.height),
                    strokeWidth = 3.dp.toPx(),
                )
                drawCircle(s.tone.line, 6.dp.toPx(), Offset(x, size.height / 2f))
                if (tappable) drawCircle(colors.background, 3.dp.toPx(), Offset(x, size.height / 2f))
            }
        }
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(
                s.title, style = MaterialTheme.typography.titleMedium,
                color = if (tappable) colors.onSurface else colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                s.sub, style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
