package com.multicore.next.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.multicore.next.vpn.Status

/** An enamel plate in one line's hue: tinted ground, its route colour as a full border. */
@Composable
fun TonedCard(tone: Tone, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    var base = modifier.clip(shape).background(tone.bg)
    if (onClick != null) base = base.clickable(onClick = onClick)
    Box(base.border(1.5.dp, tone.line, shape)) {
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

/** One labelled text input, shared by every settings screen; [lines] > 1 opens it for pasting a list. */
@Composable
fun Field(label: String, value: String, number: Boolean = false, lines: Int = 1, onChange: (String) -> Unit) {
    androidx.compose.material3.OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = lines <= 1,
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = if (number) {
            androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number)
        } else {
            androidx.compose.foundation.text.KeyboardOptions.Default
        },
    )
}

/** The visible twin of the system Back gesture; mirrored because every string here is Persian. */
@Composable
fun BackBar(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(
            Icons.Filled.ArrowBack,
            contentDescription = "بازگشت",
            modifier = Modifier.graphicsLayer(scaleX = -1f),
        )
    }
}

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
    val colours = MaterialTheme.colorScheme
    val failed = status == Status.ERROR
    val accent = if (failed) colours.error else tone.line
    GlassPanel(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        elevation = 20.dp,
        borderAlpha = if (failed) 0.40f else 0.22f,
    ) {
        Column(Modifier.fillMaxWidth().padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                GlowDot(accent, size = 12.dp, glow = 12.dp)
                Spacer(Modifier.size(10.dp))
                Text(
                    when (status) {
                        Status.IDLE -> "قطع"
                        Status.CONNECTING -> "در حال اتصال…"
                        Status.CONNECTED -> "وصل"
                        Status.ERROR -> "خطا"
                    },
                    style = MaterialTheme.typography.titleLarge,
                    color = if (failed) colours.error else colours.onBackground,
                )
            }
            if (detail.isNotBlank()) {
                Text(
                    detail, fontSize = 13.sp, color = colours.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (extra.isNotBlank()) {
                Text(extra, fontSize = 13.sp, color = colours.onSurfaceVariant.copy(alpha = 0.85f))
            }
            Spacer(Modifier.height(16.dp))
            GlassButton(
                if (running) "قطع اتصال" else "اتصال",
                color = if (running && !failed) Color(0xFFE5484D) else accent,
                glow = status == Status.CONNECTED,
                onClick = onToggle,
            )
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
