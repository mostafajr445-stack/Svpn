package com.multicore.next.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.multicore.next.core.AetherConfig
import com.multicore.next.core.ProxyFinder
import com.multicore.next.vpn.Status
import com.multicore.next.vpn.VpnBus

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AetherScreen(onBack: () -> Unit, onConnect: (AetherConfig) -> Unit, onDisconnect: () -> Unit) {
    val ctx = LocalContext.current
    val st by VpnBus.state.collectAsState()
    val fs by ProxyFinder.state.collectAsState()
    var cfg by remember { mutableStateOf(AetherConfig.load(ctx)) }
    var note by remember { mutableStateOf("") }
    fun edit(c: AetherConfig) { cfg = c; c.save(ctx) }
    val running = st.status == Status.CONNECTING || st.status == Status.CONNECTED
    androidx.compose.runtime.LaunchedEffect(Unit) { ProxyFinder.load(ctx) }

    /** The config that actually starts: a proxy path is resolved here, at the moment of connecting. */
    fun effective(): AetherConfig? {
        if (!cfg.viaProxy) return cfg.copy(upstream = "")
        val url = ProxyFinder.urls(null).firstOrNull()
        if (url == null) {
            note = "پروکسی‌ای پیدا نشده؛ اول «جست‌وجوی پروکسی» را بزنید."
            return null
        }
        return cfg.copy(upstream = url)
    }

    Box(Modifier.fillMaxSize().systemBarsPadding()) {
        GlassBackground()
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            BackBar(onBack)
            Text("Aether", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
            Gap()
            CoreHero(
                Tones.Aether, st.status, note.ifBlank { st.detail }, running,
                extra = if (cfg.viaProxy && cfg.upstream.isBlank()) "مسیر: از راه پروکسی" else "",
                onToggle = {
                    note = ""
                    if (running) onDisconnect()
                    else effective()?.let(onConnect)
                },
            )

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

                SectionLabel("نام سرور MASQUE (SNI)")
                Field("اختیاری — مثلاً chatgpt.com", cfg.masqueSni) { edit(cfg.copy(masqueSni = it)) }
                Text(
                    "خالی یعنی خودِ موتور نام را انتخاب می‌کند؛ گذاشتن دامنهٔ پرترافیک مثل chatgpt.com دست‌کاریِ تشخیصِ سرشبکه را سخت‌تر می‌کند.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
                )
            }

            SectionLabel("ECH — نهفتن نام سرور")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AetherConfig.ECHS.forEach { (id, label) -> Chip(label, cfg.ech == id) { edit(cfg.copy(ech = id)) } }
            }
            if (cfg.ech.isNotBlank()) {
                if (cfg.protocol != "wg" && cfg.h2) {
                    Text(
                        "ECH روی HTTP/2 حمل نمی‌شود؛ یا HTTP/3 را انتخاب کنید یا ECH را خاموش بگذارید.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp),
                    )
                }
                Gap(8)
                Field("راه‌گشای ECH (اختیاری)", cfg.echDns) { edit(cfg.copy(echDns = it)) }
                Gap(8)
                Field("دامنهٔ کلید ECH (اختیاری)", cfg.echDomain) { edit(cfg.copy(echDomain = it)) }
                Text(
                    "خالی یعنی پیش‌فرض: راه‌گشا https://1.1.1.1/dns-query و دامنه cloudflare-ech.com. حالت «سخت‌گیرانه» یعنی اگر کلید ECH گیر نیامد، اصلاً وصل نشود.",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
                )
            }

            SectionLabel("خانوادهٔ IP")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AetherConfig.IPS.forEach { (id, label) -> Chip(label, cfg.ip == id) { edit(cfg.copy(ip = id)) } }
            }
            Text(
                "«دوگانه» سرورهای IPv4 و IPv6 را هر دو می‌آزماید؛ روی خطی که IPv6 ندارد کندتر است.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
            )

            SectionLabel("استتار (Noize)")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AetherConfig.NOIZES.forEach { (id, label) -> Chip(label, cfg.noize == id) { edit(cfg.copy(noize = id)) } }
            }
            Text(
                "«خودکار» یعنی فایروال روی MASQUE و متعادل روی بقیه؛ تهاجمی پنهان‌کاری بیشتر و سبک‌تری دارد.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
            )

            SectionLabel("مسیر اتصال")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("مستقیم", !cfg.viaProxy) { edit(cfg.copy(viaProxy = false)) }
                Chip("از راه پروکسی", cfg.viaProxy) { edit(cfg.copy(viaProxy = true)) }
            }
            Text(
                "اگر راه‌های خود WARP روی خط شما بسته است، اول به پروکسی، بعد به سرور Aether.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
            )
            if (cfg.viaProxy) {
                Spacer(Modifier.height(10.dp))
                GlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), elevation = 10.dp) {
                    Column(Modifier.fillMaxWidth().padding(14.dp)) {
                        Text(
                            when {
                                fs.running -> fs.phase
                                fs.found.isEmpty() -> "هنوز پروکسی‌ای پیدا نشده"
                                else -> "${fs.found.size} پروکسی سالم روی همین خط"
                            },
                            fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        if (fs.running && fs.total > 0) {
                            Text(
                                "${fs.tested} از ${fs.total} آزمایش شد · ${fs.ok} سالم",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        GlassButton(
                            if (fs.running) "توقف جست‌وجو" else "جست‌وجوی پروکسی",
                            color = Tones.Aether.line, height = 44.dp,
                            onClick = { if (fs.running) ProxyFinder.cancel() else ProxyFinder.start(ctx) },
                        )
                    }
                }
            }

            SectionLabel("سطح گزارش")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AetherConfig.LOGS.forEach { (id, label) -> Chip(label, cfg.logLevel == id) { edit(cfg.copy(logLevel = id)) } }
            }
            Text(
                "«اشکال‌زدایی» و «ردیابی» برای وقتی است که وصل نمی‌شود و می‌خواهید دلیلش را در لاگ ببینید.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
            )

            LogPanel(st.log)
        }
    }
}
