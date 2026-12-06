package com.multicore.next.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.multicore.next.vpn.Status

/** A rounded, tinted block: the building piece of every screen. */
@Composable
fun TonedCard(tone: Tone, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val base = modifier.clip(RoundedCornerShape(28.dp)).background(tone.bg)
    Box(if (onClick != null) base.clickable(onClick = onClick) else base) {
        Box(Modifier.padding(18.dp)) { content() }
    }
}

@Composable
fun SectionLabel(text: String) {
    Text(
        text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 6.dp, top = 18.dp, bottom = 8.dp),
    )
}

/** The status dot + words used on the home screen and in the core pages. */
@Composable
fun StatusLine(status: Status, detail: String) {
    val (label, dot) = when (status) {
        Status.IDLE -> "قطع" to MaterialTheme.colorScheme.onSurfaceVariant
        Status.CONNECTING -> "در حال اتصال" to Tones.Yellow.bg
        Status.CONNECTED -> "وصل" to Tones.Lime.bg
        Status.ERROR -> "خطا" to MaterialTheme.colorScheme.error
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.size(8.dp))
            Text(label, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurface)
        }
        if (detail.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(detail, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A small tappable choice, one of a row. */
@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant
    val fg = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
    Box(Modifier.clip(RoundedCornerShape(50)).background(bg).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp)) {
        Text(text, color = fg, fontSize = 13.sp)
    }
}

@Composable
fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

@Composable
fun FullRow(content: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) { content() }
}

/** The state card at the top of a core page: status words, the detail line and the connect button. */
@Composable
fun CoreHero(
    tone: Tone,
    status: Status,
    detail: String,
    running: Boolean,
    onToggle: () -> Unit,
    extra: String = "",
) {
    val t = if (status == Status.ERROR) Tones.Pink else tone
    TonedCard(t, Modifier.fillMaxWidth()) {
        Column {
            Text(
                when (status) {
                    Status.IDLE -> "قطع"
                    Status.CONNECTING -> "در حال اتصال…"
                    Status.CONNECTED -> "وصل"
                    Status.ERROR -> "خطا"
                },
                fontSize = 24.sp, fontWeight = FontWeight.Bold, color = t.ink,
            )
            if (detail.isNotBlank()) Text(detail, fontSize = 13.sp, color = t.ink)
            if (extra.isNotBlank()) Text(extra, fontSize = 13.sp, color = t.ink.copy(alpha = 0.8f))
            Gap()
            androidx.compose.material3.Button(
                onClick = onToggle,
                colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = t.ink, contentColor = t.bg),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (running) "قطع اتصال" else "اتصال") }
        }
    }
}

/** The live log with copy / clear, shared by every core page. */
@Composable
fun LogPanel(lines: List<String>) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    SectionLabel("لاگ زنده")
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surface)
            .heightIn(min = 80.dp, max = 320.dp)
            .androidx_verticalScroll()
            .padding(12.dp),
    ) {
        Text(
            lines.takeLast(120).joinToString("\n").ifEmpty { "—" },
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Row {
        androidx.compose.material3.TextButton(onClick = {
            val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("log", lines.joinToString("\n")))
        }) { Text("کپی لاگ") }
        androidx.compose.material3.TextButton(onClick = { com.multicore.next.vpn.VpnBus.clearLog() }) { Text("پاک کردن") }
    }
}

@Composable
private fun Modifier.androidx_verticalScroll(): Modifier =
    this.then(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState(), reverseScrolling = true))
