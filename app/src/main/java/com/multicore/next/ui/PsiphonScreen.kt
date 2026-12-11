package com.multicore.next.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.multicore.next.core.CleanIps
import com.multicore.next.core.PsiphonConfig
import com.multicore.next.vpn.Status
import com.multicore.next.vpn.VpnBus
import kotlinx.coroutines.delay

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

            SectionLabel("آی‌پی تمیز (اسکن)")
            val clean by CleanIps.state.collectAsState()
            LaunchedEffect(Unit) { CleanIps.load(ctx) }
            val usable = remember(clean.list) { CleanIps.usableCount(clean.list) }
            val pinned = remember(clean.list) { clean.list.count { it.pin } }
            val job = clean.job
            var opts by remember { mutableStateOf(CleanIps.options(ctx)) }
            var ownIps by remember { mutableStateOf("") }
            var ownMsg by remember { mutableStateOf("") }
            fun setOpt(o: CleanIps.ScanOptions) {
                opts = o
                CleanIps.setOptions(ctx, o)
            }
            // One clock for the stage line: it moves once a second, and only while something runs.
            var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
            LaunchedEffect(job.running, job.startedAt) {
                while (job.running) {
                    nowMs = System.currentTimeMillis()
                    delay(1_000)
                }
            }
            Text(
                "این اسکن آدرس‌های لبهٔ CDN را روی خط خودتان پیدا می‌کند و به‌ترتیب می‌آزماید: نخست گواهی TLS (که مال همان CDN باشد)، بعد اینکه واقعاً داده از آن بگذرد، و در پایان «سنجش واقعی» — یک Psiphon موقت که فقط با همان آدرس وصل می‌شود و اتصال واقعی و پینگ را اندازه می‌گیرد. هر آدرسی را بزنید و انتخاب کنید؛ همان‌هایی که انتخاب شده باشند به Psiphon داده می‌شوند.",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp),
            )

            GlassPanel(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text(
                        "تنظیمات اسکن", fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    CleanOptionRow("ارائه‌دهندهٔ CDN") {
                        listOf("akamai" to "Akamai", "fastly" to "Fastly").forEach { (k, n) ->
                            Chip(n, k in opts.providers) {
                                val s = CleanIps.toggleSet(opts.providers, k)
                                if (s.isNotEmpty()) setOpt(opts.copy(providers = s))
                            }
                        }
                    }
                    CleanOptionRow("خانوادهٔ آدرس") {
                        listOf("v6" to "IPv6", "v4" to "IPv4").forEach { (k, n) ->
                            Chip(n, k in opts.families) {
                                val s = CleanIps.toggleSet(opts.families, k)
                                if (s.isNotEmpty()) setOpt(opts.copy(families = s))
                            }
                        }
                    }
                    CleanOptionRow("منبع آدرس‌ها") {
                        listOf(
                            "names" to "نام‌ها", "around" to "همسایه‌ها", "ranges" to "بازه‌ها",
                        ).forEach { (k, n) ->
                            Chip(n, k in opts.sources) {
                                val s = CleanIps.toggleSet(opts.sources, k)
                                if (s.isNotEmpty()) setOpt(opts.copy(sources = s))
                            }
                        }
                    }
                    CleanOptionRow("بیشینهٔ آدرس هر اسکن") {
                        CleanIps.MAX_CHOICES.forEach { n ->
                            Chip("$n", opts.maxIps == n) { setOpt(opts.copy(maxIps = n)) }
                        }
                    }
                    CleanOptionRow("سنجش واقعی خودکار بعد از اسکن") {
                        CleanIps.REAL_CHOICES.forEach { n ->
                            Chip(if (n == 0) "خاموش" else "$n آدرس", opts.realTop == n) {
                                setOpt(opts.copy(realTop = n))
                            }
                        }
                    }
                }
            }

            GlassButton(
                when {
                    job.running -> "در حال اسکن…"
                    usable > 0 -> "اسکن دوباره ($usable آدرس آماده)"
                    else -> "شروع اسکن"
                },
                color = Tones.Psiphon.line,
                height = 48.dp,
                onClick = { if (!job.running) CleanIps.scan(ctx) },
            )
            if (job.running) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        cleanStage(job, nowMs),
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { CleanIps.cancel() }) { Text("توقف") }
                }
            } else if (usable > 0 || clean.list.isNotEmpty()) {
                Text(
                    "$usable آدرس آمادهٔ وصل شدن" +
                        (if (pinned > 0) " · $pinned انتخاب‌شده" else "") +
                        (if (clean.list.isNotEmpty()) " از ${clean.list.size} آدرس آزمایش‌شده." else "."),
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (job.note.isNotBlank()) {
                Text(
                    job.note, fontSize = 12.sp, color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            if (!job.running && clean.list.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(top = 8.dp),
                ) {
                    if (pinned > 0) {
                        Chip("سنجش واقعی انتخاب‌شده‌ها ($pinned)", false) {
                            CleanIps.realTest(ctx, clean.list.filter { it.pin }.map { it.ip })
                        }
                    }
                    val testable = clean.list.count { it.ok }
                    if (testable > 0) {
                        Chip("سنجش واقعی همه ($testable)", false) {
                            CleanIps.realTest(ctx, clean.list.filter { it.ok }.map { it.ip })
                        }
                    }
                    if (pinned > 0) Chip("حذف انتخاب", false) { CleanIps.clearPins(ctx) }
                }
            }

            if (pinned > 0) {
                GlassButton(
                    "اتصال با $pinned آدرس انتخاب‌شده",
                    color = Tones.Psiphon.line,
                    height = 48.dp,
                    onClick = { onConnect(PsiphonConfig(region)) },
                )
            }

            if (!job.running) {
                SectionLabel("آدرس‌های خودتان")
                Text(
                    "هر خط یک آدرس، بدون CIDR. به فهرست اضافه می‌شود و مثل بقیه با «سنجش واقعی» آزمایش می‌شود.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                Field("آدرس‌ها", ownIps, lines = 3) { ownIps = it }
                GlassButton(
                    "افزودن به فهرست", color = Tones.Psiphon.line, height = 42.dp,
                    onClick = {
                        val r = CleanIps.addUser(ctx, ownIps, opts.providers.firstOrNull() ?: "akamai")
                        ownIps = ""
                        ownMsg = when {
                            r.added > 0 && r.bad.isEmpty() -> "${r.added} آدرس افزوده شد؛ برای اطمینان «سنجش واقعی» را بزنید."
                            r.added > 0 -> "${r.added} آدرس افزوده شد · ${r.bad.size} مورد نامعتبر بود."
                            r.bad.isEmpty() -> "آدرسی نوشته نشده."
                            else -> "هیچ آدرس معتبری پیدا نشد."
                        }
                    },
                )
                if (ownMsg.isNotBlank()) {
                    Text(
                        ownMsg, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }

            if (clean.list.isNotEmpty()) {
                SectionLabel("فهرست آدرس‌ها")
                Text(
                    "برای انتخاب یا رها کردن هر آدرس، روی ردیفش بزنید. آدرس انتخاب‌شده با ✓ مشخص می‌شود و همهٔ آدرس‌های انتخاب‌شده به Psiphon داده می‌شوند.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                val shown = clean.list.take(100)
                shown.forEach { e ->
                    CleanIpRow(e) { CleanIps.togglePin(ctx, e.ip) }
                }
                if (clean.list.size > shown.size) {
                    Text(
                        "… و ${clean.list.size - shown.size} آدرس دیگر",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }

            LogPanel(st.log)
        }
    }
}

/** One setting of the scan: a small label over its choices, wrapping under each other. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CleanOptionRow(label: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) { content() }
    }
}

/**
 * The one line that says what the run is doing and how long it has been at it: seconds for the
 * whole run, plus the seconds spent on the address being tested during the real test.
 */
private fun cleanStage(job: CleanIps.Job, nowMs: Long): String {
    val secs = if (job.startedAt in 1..nowMs) (nowMs - job.startedAt) / 1000 else 0
    val head = when (job.stage) {
        "harvest" -> "پیدا کردن نام‌ها و آدرس‌ها"
        "tls" -> "آزمایش TLS: ${job.done} از ${job.total} · ${job.ok} گواهی درست"
        "edge" -> "آزمایش داده: ${job.edgeDone} از ${job.total} · ${job.origin} پاسخ درست"
        "real" -> "سنجش واقعی: ${job.realDone} از ${job.realTotal} · ${job.realOk} وصل شد"
        else -> "در حال اسکن"
    }
    val here = if (job.stage == "real" && job.current.isNotBlank() && job.currentSince in 1..nowMs) {
        " · ${job.current} (${(nowMs - job.currentSince) / 1000} ثانیه)"
    } else ""
    return "$head$here · ${secs} ثانیه"
}

/** One address of the list: tappable to choose it, with what is known about it. */
@Composable
private fun CleanIpRow(e: CleanIps.Entry, onTap: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(if (e.pin) scheme.primary.copy(alpha = 0.14f) else scheme.surface.copy(alpha = 0.40f))
            .clickable(onClick = onTap)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (e.pin) {
                    Text("✓", color = scheme.primary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    e.ip, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    color = scheme.onBackground, fontFamily = FontFamily.Monospace,
                )
            }
            CleanVerdict(e)
        }
        Text(
            cleanDetail(e), fontSize = 11.sp, color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}

/** The badge on a row: the real test outranks the pre-check, which outranks plain TLS. */
@Composable
private fun CleanVerdict(e: CleanIps.Entry) {
    val s = MaterialTheme.colorScheme
    val (text, colour) = when {
        e.real == "ok" -> "وصل · ${e.ping ?: 0} ms" to s.primary
        e.real == "fail" -> "سنجش ناموفق" to s.error
        e.edge == "origin" -> "داده گذشت" to s.primary
        e.edge == "silent" -> "داده نگذشت" to s.error
        e.edge == "other" -> "پاسخ دیگر" to s.tertiary
        e.ok -> "TLS درست" to s.secondary
        else -> "بدون نتیجه" to s.onSurfaceVariant
    }
    Pill(text, colour)
}

/** The line under an address: whose edge it is, which family, how quick, and where it exits. */
private fun cleanDetail(e: CleanIps.Entry): String {
    val bits = ArrayList<String>()
    bits += e.provider.replaceFirstChar { it.uppercase() }
    bits += if (e.v6) "IPv6" else "IPv4"
    e.tlsMs?.let { bits += "TLS $it ms" }
    when (e.edge) {
        "origin" -> bits += "پاسخ درست"
        "silent" -> bits += "بدون پاسخ"
        "other" -> bits += "پاسخ دیگر"
    }
    if (e.real == "ok") {
        e.realMs?.let { bits += "اتصال $it ms" }
        e.egress?.let { bits += "خروج $it" }
    }
    if (e.pin) bits += "انتخاب شده"
    return bits.joinToString(" · ")
}
