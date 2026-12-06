package com.multicore.next.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.multicore.next.core.AetherConfig
import com.multicore.next.vpn.Status
import com.multicore.next.vpn.VpnBus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AetherScreen(onBack: () -> Unit, onConnect: (AetherConfig) -> Unit, onDisconnect: () -> Unit) {
    val ctx = LocalContext.current
    val st by VpnBus.state.collectAsState()
    var cfg by remember { mutableStateOf(AetherConfig.load(ctx)) }
    fun edit(c: AetherConfig) { cfg = c; c.save(ctx) }
    val running = st.status == Status.CONNECTING || st.status == Status.CONNECTED

    Box(Modifier.fillMaxSize().systemBarsPadding()) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            TextButton(onClick = onBack) { Text("‹ بازگشت") }
            Text("Aether", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
            Gap()
            CoreHero(Tones.Yellow, st.status, st.detail, running, onToggle = { if (running) onDisconnect() else onConnect(cfg) })

            SectionLabel("پروتکل")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AetherConfig.PROTOCOLS.forEach { (id, label) -> Chip(label, cfg.protocol == id) { edit(cfg.copy(protocol = id)) } }
            }
            SectionLabel("روش جست‌وجوی سرور")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AetherConfig.SCANS.forEach { (id, label) -> Chip(label, cfg.scan == id) { edit(cfg.copy(scan = id)) } }
            }
            if (cfg.protocol != "wg") {
                SectionLabel("حمل MASQUE")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("HTTP/3 (QUIC)", !cfg.h2) { edit(cfg.copy(h2 = false)) }
                    Chip("HTTP/2 (TCP)", cfg.h2) { edit(cfg.copy(h2 = true)) }
                    if (cfg.h2) Chip("Fragment", cfg.fragment) { edit(cfg.copy(fragment = !cfg.fragment)) }
                }
            }
            LogPanel(st.log)
        }
    }
}
