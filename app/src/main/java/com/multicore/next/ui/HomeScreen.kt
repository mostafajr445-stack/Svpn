package com.multicore.next.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.multicore.next.vpn.VpnBus

private class CoreCard(val id: CoreId?, val title: String, val sub: String, val tone: Tone)

private val ALL_CARDS = listOf(
    // Shipped cores: id set, gated per product flavour by BuildConfig.CORES.
    CoreCard(CoreId.PSIPHON, "Psiphon", "تونل Psiphon + پروکسی‌یاب", Tones.Lime),
    CoreCard(CoreId.AETHER, "Aether", "WARP: MASQUE / WireGuard", Tones.Yellow),
    CoreCard(CoreId.LANTERN, "Lantern", "پروکسی لنترن", Tones.Cyan),
    CoreCard(CoreId.MASTERDNS, "Master DNS", "تونل از راه DNS", Tones.Peach),
    // Roadmap: not built yet (id == null). Always shown, never flavour-gated.
    CoreCard(null, "WireGuard", "به‌زودی", Tones.Lilac),
    CoreCard(null, "V2Ray", "به‌زودی", Tones.Blue),
    CoreCard(null, "OpenVPN", "به‌زودی", Tones.Pink),
    CoreCard(null, "Windscribe", "به‌زودی", Tones.Green),
    CoreCard(null, "Proton", "به‌زودی", Tones.Violet),
)

/** The cores this build carries (BuildConfig.CORES, set per product flavour).
 *  A card with no id is roadmap-only, so it is always shown. */
private val CARDS = ALL_CARDS.filter { c ->
    val id = c.id ?: return@filter true
    com.multicore.next.BuildConfig.CORES.split(',').contains(id.name.lowercase())
}

@Composable
fun HomeScreen(onOpen: (CoreId) -> Unit) {
    val st by VpnBus.state.collectAsState()
    Box(Modifier.fillMaxSize().systemBarsPadding()) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text("MultiCore", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
            Spacer12()
            TonedCard(Tones.Lime, Modifier.fillMaxWidth()) {
                Column {
                    Text("وضعیت اتصال", fontSize = 13.sp, color = Tones.Lime.ink)
                    Spacer12()
                    InkStatus(st.status, st.detail)
                }
            }
            SectionLabel("هسته‌ها")
            CARDS.chunked(2).forEach { pair ->
                Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEach { c -> CoreTile(c, Modifier.weight(1f)) { c.id?.let(onOpen) } }
                    if (pair.size == 1) Box(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun Spacer12() = Box(Modifier.height(12.dp))

@Composable
private fun CoreTile(c: CoreCard, modifier: Modifier, onClick: () -> Unit) {
    TonedCard(c.tone, modifier.height(110.dp), onClick = if (c.id != null) onClick else null) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
            Text(c.title, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = c.tone.ink)
            Text(c.sub, fontSize = 12.sp, color = c.tone.ink.copy(alpha = 0.75f))
        }
    }
}

@Composable
private fun InkStatus(status: com.multicore.next.vpn.Status, detail: String) {
    val label = when (status) {
        com.multicore.next.vpn.Status.IDLE -> "قطع"
        com.multicore.next.vpn.Status.CONNECTING -> "در حال اتصال…"
        com.multicore.next.vpn.Status.CONNECTED -> "وصل"
        com.multicore.next.vpn.Status.ERROR -> "خطا"
    }
    Column {
        Text(label, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Tones.Lime.ink)
        if (detail.isNotBlank()) Text(detail, fontSize = 13.sp, color = Tones.Lime.ink.copy(alpha = 0.8f))
    }
}
