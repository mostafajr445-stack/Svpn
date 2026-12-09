package com.multicore.next.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.multicore.next.core.ProxyFinder
import com.multicore.next.vpn.Status
import com.multicore.next.vpn.VpnBus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PsiphonScreen(onBack: () -> Unit, onConnect: (PsiphonConfig) -> Unit, onDisconnect: () -> Unit) {
    val ctx = LocalContext.current
    val prefs = remember { ctx.getSharedPreferences("psiphon", Context.MODE_PRIVATE) }
    val st by VpnBus.state.collectAsState()
    val fs by ProxyFinder.state.collectAsState()
    var region by remember { mutableStateOf(prefs.getString("region", "").orEmpty()) }
    var viaProxy by remember { mutableStateOf(prefs.getBoolean("viaProxy", false)) }
    var proxyCc by remember { mutableStateOf(prefs.getString("proxyCc", "").orEmpty()) }
    var note by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { ProxyFinder.load(ctx) }
    val running = st.status == Status.CONNECTING || st.status == Status.CONNECTED
    val countries = ProxyFinder.byCountry(fs.found)

    fun save() {
        prefs.edit().putString("region", region).putBoolean("viaProxy", viaProxy).putString("proxyCc", proxyCc).commit()
    }

    Box(Modifier.fillMaxSize().systemBarsPadding()) {
        GlassBackground()
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            BackBar(onBack)
            Text("Psiphon", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
            Gap()
            CoreHero(
                Tones.Psiphon, st.status, note.ifBlank { st.detail }, running,
                onToggle = {
                    note = ""
                    if (running) onDisconnect() else {
                        val urls = if (viaProxy) ProxyFinder.urls(proxyCc.ifBlank { null }) else emptyList()
                        if (viaProxy && urls.isEmpty()) note = "پروکسی‌ای پیدا نشده؛ اول «جست‌وجوی پروکسی» را بزنید."
                        else onConnect(PsiphonConfig(region, urls))
                    }
                },
            )

            SectionLabel("مسیر اتصال")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("مستقیم", !viaProxy) { viaProxy = false; save() }
                Chip("از راه پروکسی", viaProxy) { viaProxy = true; save() }
            }
            Text(
                "«از راه پروکسی» برای وقتی است که راه‌های خود Psiphon روی خط شما بسته است: اول به پروکسی، بعد به Psiphon.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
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
                Chip("بهترین", region.isEmpty()) { region = ""; save() }
                val chips = if (shipped.regions.isNotEmpty()) shipped.regions else PsiphonConfig.REGIONS.map { it to 0 }
                // A region chosen earlier stays visible even if a later entry list dropped it.
                val all = if (region.isNotEmpty() && chips.none { it.first == region }) chips + (region to 0) else chips
                all.forEach { (cc, n) ->
                    Chip(if (n > 0) "$cc · $n" else cc, region == cc) { region = cc; save() }
                }
            }

            SectionLabel("پروکسی‌یاب")
            GlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), elevation = 10.dp) {
                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                    Text(
                        if (fs.running) fs.phase else if (fs.found.isEmpty()) "هنوز پروکسی‌ای پیدا نشده" else "${fs.found.size} پروکسی سالم در ${countries.size} کشور",
                        fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (fs.running && fs.total > 0) {
                        Text(
                            "${fs.tested} از ${fs.total} آزمایش شد · ${fs.ok} سالم",
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (fs.updatedAt > 0) {
                        Text(
                            "آخرین جست‌وجو: " + java.text.SimpleDateFormat("MM/dd HH:mm", java.util.Locale.US).format(java.util.Date(fs.updatedAt)),
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Gap()
                    GlassButton(
                        if (fs.running) "توقف" else "جست‌وجوی پروکسی (روی خط شما)",
                        color = Tones.Psiphon.line, height = 46.dp,
                        onClick = { if (fs.running) ProxyFinder.cancel() else ProxyFinder.start(ctx) },
                    )
                }
            }
            if (countries.isNotEmpty()) {
                SectionLabel("پروکسی از کدام کشور؟")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("همه", proxyCc.isEmpty()) { proxyCc = ""; save() }
                    countries.entries.sortedByDescending { it.value.size }.forEach { (cc, list) ->
                        Chip("$cc · ${list.size}", proxyCc == cc) { proxyCc = cc; save() }
                    }
                }
            }
            LogPanel(st.log)
        }
    }
}
