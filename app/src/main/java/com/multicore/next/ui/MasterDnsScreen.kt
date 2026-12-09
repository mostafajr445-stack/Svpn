package com.multicore.next.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.multicore.next.core.MdnsConfig
import com.multicore.next.vpn.Status
import com.multicore.next.vpn.VpnBus

private val METHODS = listOf("0 · None", "1 · XOR", "2 · ChaCha20", "3 · AES-128", "4 · AES-192", "5 · AES-256")

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun MasterDnsScreen(onBack: () -> Unit, onConnect: (MdnsConfig) -> Unit, onDisconnect: () -> Unit) {
    val ctx = LocalContext.current
    val st by VpnBus.state.collectAsState()
    var cfg by remember { mutableStateOf(MdnsConfig.load(ctx)) }
    var advanced by remember { mutableStateOf(false) }
    fun edit(c: MdnsConfig) { cfg = c; c.save(ctx) }
    val running = st.status == Status.CONNECTING || st.status == Status.CONNECTED

    Box(Modifier.fillMaxSize().systemBarsPadding()) {
        GlassBackground()
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                BackBar(onBack)
            }
            Text("Master DNS", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
            Gap()

            TonedCard(if (st.status == Status.ERROR) Tones.Error else Tones.MasterDns, Modifier.fillMaxWidth()) {
                Column {
                    Text(
                        when (st.status) {
                            Status.IDLE -> "قطع"; Status.CONNECTING -> "در حال اتصال…"
                            Status.CONNECTED -> "وصل"; Status.ERROR -> "خطا"
                        },
                        fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Tones.MasterDns.ink,
                    )
                    if (st.detail.isNotBlank()) Text(st.detail, fontSize = 13.sp, color = Tones.MasterDns.ink)
                    if (running || st.upResolvers + st.downResolvers > 0) {
                        Text(
                            "resolver سالم: ${st.upResolvers} · ناسالم: ${st.downResolvers}",
                            fontSize = 13.sp, color = Tones.MasterDns.ink.copy(alpha = 0.8f),
                        )
                    }
                    Gap()
                    Button(
                        onClick = {
                            if (running) onDisconnect() else {
                                val p = cfg.problem()
                                if (p != null) VpnBus.local(Status.ERROR, p) else onConnect(cfg)
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Tones.MasterDns.ink, contentColor = Tones.MasterDns.bg),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (running) "قطع اتصال" else "اتصال") }
                }
            }

            SectionLabel("سرور")
            Field("دامنه (چند دامنه با ویرگول)", cfg.domains) { edit(cfg.copy(domains = it)) }
            Gap(8)
            Field("کلید رمزنگاری", cfg.key) { edit(cfg.copy(key = it)) }
            Gap(8)
            Text("روش رمزنگاری", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Gap(6)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                METHODS.forEachIndexed { i, m -> Chip(m, cfg.method == i) { edit(cfg.copy(method = i)) } }
            }

            SectionLabel("Resolverها (هر خط یک آی‌پی)")
            OutlinedTextField(
                value = cfg.resolvers, onValueChange = { edit(cfg.copy(resolvers = it)) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp),
                textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp),
                placeholder = { Text("23.216.53.1\n23.59.248.1") },
            )
            Text(
                "${cfg.resolverList().size} resolver معتبر",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp),
            )

            SectionLabel("پیشرفته")
            TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "بستن" else "نمایش تنظیمات پیشرفته") }
            if (advanced) {
                Field("پورت پروکسی محلی", cfg.socksPort.toString(), number = true) {
                    it.toIntOrNull()?.let { n -> edit(cfg.copy(socksPort = n.coerceIn(1024, 65000))) }
                }
                Gap(8)
                Field("حداکثر resolver فعال", cfg.maxActive.toString(), number = true) {
                    it.toIntOrNull()?.let { n -> edit(cfg.copy(maxActive = n.coerceIn(1, 500))) }
                }
                MdnsConfig.OPTIONS.forEach { o ->
                    Gap(8)
                    Field(o.key, cfg.extras[o.key] ?: o.def) { v -> edit(cfg.copy(extras = cfg.extras + (o.key to v))) }
                }
                TextButton(onClick = { edit(cfg.copy(extras = emptyMap())) }) { Text("بازنشانی مقادیر پیشرفته") }
            }

            SectionLabel("لاگ زنده")
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surface)
                    .heightIn(min = 80.dp, max = 320.dp).verticalScroll(rememberScrollState(), reverseScrolling = true).padding(12.dp),
            ) {
                Text(
                    st.log.takeLast(120).joinToString("\n").ifEmpty { "—" },
                    fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row {
                TextButton(onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("log", st.log.joinToString("\n")))
                }) { Text("کپی لاگ") }
                TextButton(onClick = { VpnBus.clearLog() }) { Text("پاک کردن") }
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, number: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = if (number) KeyboardOptions(keyboardType = KeyboardType.Number) else KeyboardOptions.Default,
    )
}
