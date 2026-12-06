package com.multicore.next.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.multicore.next.vpn.Status
import com.multicore.next.vpn.VpnBus

@Composable
fun LanternScreen(onBack: () -> Unit, onConnect: () -> Unit, onDisconnect: () -> Unit) {
    val ctx = LocalContext.current
    val st by VpnBus.state.collectAsState()
    val running = st.status == Status.CONNECTING || st.status == Status.CONNECTED
    val tone = if (st.status == Status.ERROR) Tones.Pink else Tones.Cyan

    Box(Modifier.fillMaxSize().systemBarsPadding()) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            TextButton(onClick = onBack) { Text("‹ بازگشت") }
            Text("Lantern", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
            Gap()
            TonedCard(tone, Modifier.fillMaxWidth()) {
                Column {
                    Text(
                        when (st.status) {
                            Status.IDLE -> "قطع"; Status.CONNECTING -> "در حال اتصال…"
                            Status.CONNECTED -> "وصل"; Status.ERROR -> "خطا"
                        },
                        fontSize = 24.sp, fontWeight = FontWeight.Bold, color = tone.ink,
                    )
                    if (st.detail.isNotBlank()) Text(st.detail, fontSize = 13.sp, color = tone.ink)
                    Gap()
                    Button(
                        onClick = { if (running) onDisconnect() else onConnect() },
                        colors = ButtonDefaults.buttonColors(containerColor = tone.ink, contentColor = tone.bg),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(if (running) "قطع اتصال" else "اتصال") }
                }
            }
            Gap()
            Text(
                "Lantern خودش فهرست سرورها را می‌گیرد؛ تنظیمی لازم نیست. اولین اتصال ممکن است تا یک دقیقه طول بکشد.",
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SectionLabel("لاگ زنده")
            Box(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surface)
                    .heightIn(min = 80.dp, max = 360.dp).verticalScroll(rememberScrollState(), reverseScrolling = true).padding(12.dp),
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
