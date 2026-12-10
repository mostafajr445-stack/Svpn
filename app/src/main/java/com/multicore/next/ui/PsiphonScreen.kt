package com.multicore.next.ui

import android.content.Context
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
import com.multicore.next.core.PsiphonConfig
import com.multicore.next.vpn.Status
import com.multicore.next.vpn.VpnBus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PsiphonScreen(onBack: () -> Unit, onConnect: (PsiphonConfig) -> Unit, onDisconnect: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("psiphon", Context.MODE_PRIVATE) }
    val st by VpnBus.state.collectAsState()
    var region by remember { mutableStateOf(prefs.getString("region", "").orEmpty()) }
    val running = st.status == Status.CONNECTING || st.status == Status.CONNECTED

    fun save() {
        prefs.edit().putString("region", region).commit()
    }

    Box(Modifier.fillMaxSize().systemBarsPadding()) {
        GlassBackground()
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            BackBar(onBack)
            Text("Psiphon", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
            Gap()
            CoreHero(
                Tones.Psiphon, st.status, st.detail, running,
                onToggle = { if (running) onDisconnect() else onConnect(PsiphonConfig(region)) },
            )

            SectionLabel("کشور خروجی")
            val shipped = remember { PsiphonConfig.shippedRegions(ctx) }
            if (shipped.servers > 0) {
                Text(
                    "${shipped.servers} سرور در ${shipped.regions.size} کشور — فقط کشورهایی که واقعاً در همین نسخه هستند فهرست شده‌اند.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("${Countries.flag(null)} ${Countries.AUTO}", region.isEmpty()) { region = ""; save() }
                val chips = if (shipped.regions.isNotEmpty()) shipped.regions else PsiphonConfig.REGIONS.map { it to 0 }
                // A region chosen earlier stays visible even if a later entry list dropped it.
                val all = if (region.isNotEmpty() && chips.none { it.first == region }) chips + (region to 0) else chips
                all.forEach { (cc, n) ->
                    Chip(Countries.label(cc) + (if (n > 0) " · $n" else ""), region == cc) { region = cc; save() }
                }
            }
            Text(
                "«خودکار» یعنی خود Psiphon کشوری را می‌گیرد که واقعاً از این خط بیرون می‌زند. اول از راه CDN وصل می‌شود — همان راهی که آدرس‌های Psiphon را فیلتر نمی‌کند — و بعد بقیهٔ راه‌ها.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                "وضعیت «وصل» فقط بعد از آن نوشته می‌شود که واقعاً ترافیک از تونل گذشته باشد؛ تا آن موقع تلفن روی اینترنت عادی خودش می‌ماند.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
            LogPanel(st.log)
        }
    }
}
