package com.multicore.next.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.multicore.next.core.Fronting
import com.multicore.next.core.PsiphonConfig
import com.multicore.next.core.ProxyUrl
import com.multicore.next.vpn.Status
import com.multicore.next.vpn.VpnBus
import org.json.JSONObject

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PsiphonScreen(onBack: () -> Unit, onConnect: (PsiphonConfig) -> Unit, onDisconnect: () -> Unit) {
    val ctx = LocalContext.current
    val st by VpnBus.state.collectAsState()
    var cfg by remember { mutableStateOf(PsiphonConfig.load(ctx)) }
    val running = st.status == Status.CONNECTING || st.status == Status.CONNECTED
    val colours = MaterialTheme.colorScheme

    fun edit(c: PsiphonConfig) {
        cfg = c
        c.save(ctx)
    }

    Box(Modifier.fillMaxSize().systemBarsPadding()) {
        GlassBackground()
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            BackBar(onBack)
            Text("Psiphon", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = colours.onBackground)
            Gap()
            CoreHero(
                Tones.Psiphon, st.status, st.detail, running,
                onToggle = { if (running) onDisconnect() else onConnect(cfg) },
            )

            SectionLabel("کشور خروجی")
            val shipped = remember { PsiphonConfig.shippedRegions(ctx) }
            if (shipped.servers > 0) {
                Text(
                    "${shipped.servers} سرور در ${shipped.regions.size} کشور — فقط کشورهایی که واقعاً در همین نسخه هستند فهرست شده‌اند.",
                    fontSize = 12.sp, color = colours.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("${Countries.flag(null)} ${Countries.AUTO}", cfg.region.isEmpty()) { edit(cfg.copy(region = "")) }
                val chips = if (shipped.regions.isNotEmpty()) shipped.regions else PsiphonConfig.REGIONS.map { it to 0 }
                // A region chosen earlier stays visible even if a later entry list dropped it.
                val all = if (cfg.region.isNotEmpty() && chips.none { it.first == cfg.region }) chips + (cfg.region to 0) else chips
                all.forEach { (cc, n) ->
                    Chip(Countries.label(cc) + (if (n > 0) " · $n" else ""), cfg.region == cc) { edit(cfg.copy(region = cc)) }
                }
            }
            Text(
                "«خودکار» یعنی خودِ Psiphon کشوری را می‌گیرد که واقعاً از این خط بیرون می‌زند.",
                fontSize = 12.sp, color = colours.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
            )
            Text(
                "وضعیت «وصل» فقط بعد از آن نوشته می‌شود که واقعاً ترافیک از تونل گذشته باشد؛ تا آن موقع تلفن روی اینترنت عادی خودش می‌ماند.",
                fontSize = 12.sp, color = colours.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
            )

            SectionLabel("پروتکل اتصال")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PsiphonConfig.MODES.forEach { (id, label) ->
                    Chip(label, cfg.mode == id) { edit(cfg.copy(mode = id)) }
                }
            }
            Text(
                when (cfg.mode) {
                    PsiphonConfig.MODE_CDN ->
                        "فقط راه‌هایی که روی لبهٔ CDN تمام می‌شوند. آدرس خودِ Psiphon هرگز روی خط نمی‌آید، پس فیلترینگِ مسدودسازیِ مستقیم چیزی برای مسدود کردن نمی‌بیند — به‌این‌قیمت که اگر CDN بسته شود، راه دیگری نماند."
                    PsiphonConfig.MODE_DIRECT ->
                        "بدون CDN: سرور خودِ Psiphon مستقیم شماره‌گیری می‌شود. ساده‌تر است، اما آدرس‌های خودِ Psiphon روی بعضی خط‌ها بی‌جواب‌اند و فیلترینگ آن‌ها را می‌بندد."
                    else ->
                        "خودِ Psiphon راه‌ها را می‌سنجد: نخست از راه CDN — همان راهی که آدرس‌های Psiphon را فیلتر نمی‌کند — بعد بقیهٔ راه‌ها، و در پایان با تاکتیک‌های ایران. هر راهی را که واقعاً ترافیک حمل کند می‌پذیرد."
                },
                fontSize = 12.sp, color = colours.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp),
            )
            if (cfg.mode == PsiphonConfig.MODE_CDN && shipped.fronting > 0) {
                Text(
                    "در همین نسخه ${shipped.fronting} سرور از ${shipped.servers} از راه CDN می‌آیند؛ اگر هیچ‌کدام جواب نداد، حالت «خودکار» بقیهٔ راه‌ها را هم می‌سنجد.",
                    fontSize = 12.sp, color = colours.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
                )
            }

            SectionLabel("پراکسی")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PsiphonConfig.PROXIES.forEach { (id, label) ->
                    Chip(label, cfg.proxy == id) { edit(cfg.copy(proxy = id)) }
                }
            }
            if (cfg.proxy == PsiphonConfig.PROXY_MANUAL) {
                Gap(8)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Box(Modifier.weight(1f)) { Field("میزبان", cfg.proxyHost) { edit(cfg.copy(proxyHost = it)) } }
                    Box(Modifier.weight(0.45f)) {
                        Field("پورت", cfg.proxyPort, number = true) { edit(cfg.copy(proxyPort = it)) }
                    }
                }
                Gap(8)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("نیاز به نام کاربری و رمز", cfg.proxyAuth) { edit(cfg.copy(proxyAuth = !cfg.proxyAuth)) }
                }
                if (cfg.proxyAuth) {
                    Gap(8)
                    Field("نام کاربری", cfg.proxyUser) { edit(cfg.copy(proxyUser = it)) }
                    Gap(8)
                    Field("رمز", cfg.proxyPass) { edit(cfg.copy(proxyPass = it)) }
                    Gap(8)
                    Field("دامنه (اختیاری)", cfg.proxyDomain) { edit(cfg.copy(proxyDomain = it)) }
                }
            }
            if (cfg.proxy != PsiphonConfig.PROXY_OFF) {
                val refused = ProxyUrl.refuse(cfg.proxy, cfg.proxyHost, cfg.proxyPort, cfg.proxyAuth, cfg.proxyUser)
                if (refused != null) {
                    Text(
                        "پراکسی نادیده گرفته می‌شود: $refused",
                        fontSize = 12.sp, color = colours.error, modifier = Modifier.padding(top = 6.dp),
                    )
                } else {
                    Text(
                        "همهٔ اتصال‌های تونل از این پراکسی می‌گذرد؛ یعنی اگر پراکسی خودش به اینترنت نرسد، Psiphon هم وصل نمی‌شود.",
                        fontSize = 12.sp, color = colours.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }

            if (cfg.mode != PsiphonConfig.MODE_DIRECT) {
                SectionLabel("پیشرفته — لبهٔ CDN")
                Text(
                    "این دو جعبه و نام‌ها فقط روی راه‌های CDN اثر دارند؛ در حالت «اتصال مستقیم» بی‌کارند. خالی گذاشتن یعنی خودِ هسته از پیش‌فرض‌هایش استفاده می‌کند.",
                    fontSize = 12.sp, color = colours.onSurfaceVariant, modifier = Modifier.padding(bottom = 8.dp),
                )
                Fronting.CDNS.forEach { cdn ->
                    val box = remember(cfg.edges) { edgeOf(cfg.edges, cdn.id) }
                    val parsed = remember(box) { Fronting.parse(box) }
                    Field("آدرس‌های لبهٔ ${cdn.label}", box, lines = 3) { edit(cfg.copy(edges = withEdge(cfg.edges, cdn.id, it))) }
                    Text(
                        buildString {
                            append("${parsed.cidrs.size} آدرس معتبر")
                            if (parsed.bad.isNotEmpty()) append(" · ${parsed.bad.size} مورد نادرست")
                        },
                        fontSize = 11.sp,
                        color = if (parsed.bad.isEmpty()) colours.onSurfaceVariant else colours.error,
                        modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
                    )
                    if (parsed.bad.isNotEmpty()) {
                        Text(
                            "کنار گذاشته شد: ${parsed.bad.take(6).joinToString("، ")}",
                            fontSize = 11.sp, color = colours.error, modifier = Modifier.padding(bottom = 8.dp),
                        )
                    }
                }
                Text(
                    "هر خط یک آدرس یا یک بازهٔ کوچک است — حداکثر /24 برای IPv4 و /120 برای IPv6. این آدرس‌ها به‌جای پاسخِ DNSِ خودِتان به نام‌های fronting داده می‌شوند و فقط هنگام شماره‌گیری از راه CDN به‌کار می‌روند.",
                    fontSize = 12.sp, color = colours.onSurfaceVariant, modifier = Modifier.padding(bottom = 10.dp),
                )

                val names = remember(cfg.frontNames) { Fronting.names(cfg.frontNames) }
                Field("نام‌های جایگزین fronting", cfg.frontNames, lines = 3) { edit(cfg.copy(frontNames = it)) }
                Text(
                    if (names.isEmpty()) "خالی یعنی نام‌های خودِ فهرستِ Psiphon."
                    else "${names.size} نام نوشته شده: ${names.take(4).joinToString("، ")}${if (names.size > 4) "، …" else ""}",
                    fontSize = 11.sp, color = colours.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
                )
                Text(
                    "تجربی: این نام‌ها جای الگوی نامِ هر ورودیِ fronting را می‌گیرند و به‌عنوان نشانیِ شماره‌گیری و همچنین SNI به‌کار می‌روند. امضای همان ورودی‌ها هم حذف می‌شود، چون امضا همهٔ فیلدها را پوشش می‌دهد و بدون حذف، هسته ورودیِ دست‌کاری‌شده را دور می‌ریزد — و چون ورودی‌ها از داخل خودِ همین برنامه خوانده می‌شوند، چیزی از دست نمی‌رود. نام باید واقعاً پشت لبهٔ CDN باشد؛ نامِ نادرست یعنی وصل نشدن.",
                    fontSize = 11.sp, color = colours.error, modifier = Modifier.padding(top = 6.dp),
                )
            }

            LogPanel(st.log)
        }
    }
}

/** One CDN's box as the page holds it: the raw text the user typed, or "" when it has none. */
private fun edgeOf(json: String, id: String): String =
    runCatching { JSONObject(json).optString(id) }.getOrDefault("")

/** The same JSON with one CDN's box replaced; a blank box is dropped rather than kept empty. */
private fun withEdge(json: String, id: String, text: String): String {
    val obj = runCatching { JSONObject(json) }.getOrNull() ?: JSONObject()
    if (text.isBlank()) obj.remove(id) else obj.put(id, text)
    return obj.toString()
}
