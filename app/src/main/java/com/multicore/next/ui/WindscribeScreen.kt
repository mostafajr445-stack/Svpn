package com.multicore.next.ui

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.multicore.next.core.windscribe.WindscribeApi
import com.multicore.next.core.windscribe.WindscribeConfig
import com.multicore.next.core.windscribe.WindscribeStore
import com.multicore.next.core.windscribe.WsAccount
import com.multicore.next.core.windscribe.WsApiException
import com.multicore.next.core.windscribe.WsKeys
import com.multicore.next.core.windscribe.WsLocation
import com.multicore.next.vpn.Status
import com.multicore.next.vpn.VpnBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Windscribe: account, inventory and one WireGuard session, optionally carried by Cloudflare.
 *
 * The page is written like the other cores' pages — same glass, same one action — because the
 * provider should not change how the app feels. What is new here is the order of truth: nothing is
 * called "connected" until the engine has carried a real request through the node.
 */
@Composable
fun WindscribeScreen(onBack: () -> Unit, onConnect: (Bundle) -> Unit, onDisconnect: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by VpnBus.state.collectAsState()

    var account by remember { mutableStateOf(WindscribeStore.account(ctx)) }
    var locations by remember { mutableStateOf(WindscribeApi.decodeLocations(WindscribeStore.serversJson(ctx))) }
    var selectedDc by remember { mutableStateOf(WindscribeStore.selectedDatacenter(ctx)) }
    var viaCf by remember { mutableStateOf(WindscribeStore.viaCloudflare(ctx)) }

    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var twoFa by remember { mutableStateOf("") }
    var need2fa by remember { mutableStateOf(false) }
    var captchaArt by remember { mutableStateOf<String?>(null) }
    var captchaAnswer by remember { mutableStateOf("") }
    var pendingToken by remember { mutableStateOf("") }

    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }

    val running = st.status == Status.CONNECTING || st.status == Status.CONNECTED
    val selected = locations.firstOrNull { it.datacenterId == selectedDc } ?: locations.minByOrNull { it.best?.health ?: 100 }

    fun mergeAccount(a: WsAccount) {
        WindscribeStore.saveAccount(ctx, a)
        account = a
    }

    fun loadInventory(a: WsAccount) {
        scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) {
                WindscribeApi.locations(a.session, a.premium, a.locationHash)
            } }
            result.onSuccess { list ->
                locations = list
                WindscribeStore.saveServers(ctx, WindscribeApi.encodeLocations(list))
                if (list.none { it.datacenterId == selectedDc }) {
                    val first = list.minByOrNull { it.best?.health ?: 100 }
                    if (first != null) { selectedDc = first.datacenterId; WindscribeStore.saveSelectedDatacenter(ctx, first.datacenterId) }
                }
            }.onFailure {
                failure = if (locations.isEmpty()) friendly(it) else "فهرست تازه نیامد؛ فهرست ذخیره‌شده نمایش داده می‌شود."
            }
        }
    }

    // Opening the page with a live session refreshes the account and the inventory once.
    LaunchedEffect(Unit) {
        val a = account ?: return@LaunchedEffect
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { WindscribeApi.session(a.session) } }
                .onSuccess { fresh ->
                    mergeAccount(fresh)
                    loadInventory(fresh)
                }
                .onFailure { e ->
                    if (e is WsApiException && e.code == 701) {
                        WindscribeStore.clearAccount(ctx); account = null
                        failure = "نشست منقضی شده؛ دوباره وارد شوید."
                    }
                }
        }
    }

    fun finishLogin(secureToken: String, answer: String) {
        scope.launch {
            busy = true; failure = ""; note = "ورود به Windscribe…"
            val result = runCatching { withContext(Dispatchers.IO) {
                val a = WindscribeApi.login(username, password, twoFa, secureToken, answer)
                WindscribeStore.saveAccount(ctx, a)
                val list = runCatching { WindscribeApi.locations(a.session, a.premium, a.locationHash) }.getOrDefault(emptyList())
                a to list
            } }
            busy = false; note = ""
            result.onSuccess { (a, list) ->
                account = a
                password = ""
                captchaArt = null; captchaAnswer = ""; need2fa = false; pendingToken = ""
                if (list.isNotEmpty()) {
                    locations = list
                    WindscribeStore.saveServers(ctx, WindscribeApi.encodeLocations(list))
                    val first = list.minByOrNull { it.best?.health ?: 100 }
                    if (first != null) { selectedDc = first.datacenterId; WindscribeStore.saveSelectedDatacenter(ctx, first.datacenterId) }
                } else {
                    loadInventory(a)
                }
                if (a.status != 1) failure = "این حساب فعال نیست (وضعیت ${a.status})."
            }.onFailure { e ->
                if (e is WsApiException && e.code == 1340) {
                    need2fa = true
                    failure = WindscribeApi.errorFa(e.code, e.serverMessage)
                } else if (e is WsApiException && e.code == 708) {
                    captchaArt = null
                    failure = WindscribeApi.errorFa(e.code, e.serverMessage)
                } else {
                    failure = friendly(e)
                }
            }
        }
    }

    fun startLogin() {
        if (username.isBlank() || password.isEmpty()) { failure = "نام کاربری و رمز عبور را پر کنید."; return }
        scope.launch {
            busy = true; failure = ""; note = "گرفتن اجازهٔ ورود…"
            val token = runCatching { withContext(Dispatchers.IO) { WindscribeApi.authToken(username) } }
            busy = false; note = ""
            token.onSuccess { at ->
                pendingToken = at.token
                if (at.captcha != null) {
                    captchaArt = at.captcha
                    need2fa = false
                    failure = ""
                } else {
                    captchaArt = null
                    finishLogin(at.token, "")
                }
            }.onFailure { failure = friendly(it) }
        }
    }

    fun refreshAccount() {
        val a = account ?: return
        scope.launch {
            busy = true; failure = ""; note = "تازه‌سازی حساب…"
            runCatching { withContext(Dispatchers.IO) { WindscribeApi.session(a.session) } }
                .onSuccess { fresh -> mergeAccount(fresh); loadInventory(fresh) }
                .onFailure { e ->
                    failure = friendly(e)
                    if (e is WsApiException && e.code == 701) { WindscribeStore.clearAccount(ctx); account = null }
                }
            busy = false; note = ""
        }
    }

    fun connect() {
        if (busy) return
        val a = account ?: return
        val loc = selected ?: run { failure = "سروری برای اتصال نیست؛ فهرست را تازه کنید."; return }
        val node = loc.best ?: run { failure = "این سرور گرهٔ سالمی ندارد."; return }
        scope.launch {
            busy = true; failure = ""; note = "ساختن کانفیگ WireGuard…"
            val result = runCatching { withContext(Dispatchers.IO) {
                val key = WindscribeStore.privateKey(ctx, a.username)
                val pub = WsKeys.encode(WsKeys.publicKey(WsKeys.decode(key)))
                val device = WindscribeStore.deviceId(ctx)
                val cached = WindscribeStore.wgInit(ctx, a.username)
                // Registration is idempotent while the key stays the same; retry PSK generation
                // once (1310) and, when the account is out of key slots (1313), ask the API to
                // drop the oldest key. If the call still fails, a previously registered PSK can
                // still open the tunnel.
                val fresh = runCatching {
                    try {
                        WindscribeApi.wgInit(a.session, pub, device)
                    } catch (e: WsApiException) {
                        when (e.code) {
                            1310 -> WindscribeApi.wgInit(a.session, pub, device)
                            1313 -> WindscribeApi.wgInit(a.session, pub, device, force = true)
                            else -> throw e
                        }
                    }
                }.getOrNull()
                val init = fresh ?: cached
                    ?: throw WsApiException(-1, "Windscribe کانفیگ WireGuard را برنگرداند")
                if (fresh != null) WindscribeStore.saveWgInit(ctx, a.username, fresh)
                // The official client derives the tunnel address from the key and the CIDR pool;
                // `WgConfigs/connect` is legacy and not needed (nor guaranteed) on current accounts.
                val address = WindscribeApi.tunnelAddress(pub, init)
                WindscribeConfig(
                    endpoint = WindscribeApi.resolveEndpoint(node.ip),
                    port = WindscribeApi.WG_PORT,
                    publicKey = loc.wgPublicKey,
                    presharedKey = init.presharedKey,
                    privateKey = key,
                    address = address,
                    dns = WindscribeApi.dns(),
                    viaCloudflare = viaCf,
                    label = "${Countries.name(loc.country)} · ${loc.label}",
                )
            } }
            busy = false; note = ""
            result.onSuccess { onConnect(it.toBundle()) }
                .onFailure { e ->
                    failure = friendly(e)
                    if (e is WsApiException && e.code == 701) { WindscribeStore.clearAccount(ctx); account = null }
                }
        }
    }

    Box(Modifier.fillMaxSize().systemBarsPadding()) {
        GlassBackground()
        Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
            BackBar(onBack)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Windscribe", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onBackground)
                Spacer(Modifier.weight(1f))
                account?.let { Pill(if (it.premium) "پریمیوم" else "رایگان", Tones.Windscribe.line) }
            }
            Text(
                "WireGuard از حساب خودتان؛ در خط فیلترشده، از راه کلادفلر",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Gap()

            CoreHero(
                Tones.Windscribe,
                st.status,
                st.detail.ifBlank { note },
                running,
                onToggle = {
                    if (running) onDisconnect()
                    else if (account == null) failure = "اول وارد حساب Windscribe شوید."
                    else connect()
                },
                extra = selected?.let {
                    "${Countries.flag(it.country)} ${Countries.name(it.country)} · ${it.label}" +
                        (if (viaCf) " · از راه کلادفلر" else " · مستقیم")
                }.orEmpty(),
            )

            if (failure.isNotBlank()) {
                Text(
                    failure, color = MaterialTheme.colorScheme.error, fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            if (busy) Text(note.ifBlank { "کمی صبر کنید…" }, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

            if (account == null) {
                SectionLabel("ورود به حساب")
                GlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), elevation = 10.dp) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Field("نام کاربری یا ایمیل", username) { username = it }
                        Gap(8)
                        OutlinedTextField(
                            value = password, onValueChange = { password = it },
                            label = { Text("رمز عبور") }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (need2fa) {
                            Gap(8)
                            Field("کد دومرحله‌ای", twoFa) { twoFa = it.filter(Char::isDigit).take(6) }
                        }
                        captchaArt?.let { art ->
                            Gap(10)
                            Text("کپچای زیر را بنویسید", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            CaptchaArt(art)
                            Gap(8)
                            OutlinedTextField(
                                value = captchaAnswer,
                                onValueChange = { captchaAnswer = it.trim() },
                                label = { Text("پاسخ کپچا") },
                                singleLine = true,
                                textStyle = LocalTextStyle.current.copy(
                                    fontFamily = FontFamily.Monospace,
                                    textDirection = TextDirection.Ltr,
                                ),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Gap(8)
                            GlassButton("تأیید کپچا", height = 46.dp) {
                                finishLogin(pendingToken, captchaAnswer)
                            }
                            TextButton(onClick = {
                                scope.launch {
                                    val again = runCatching { withContext(Dispatchers.IO) { WindscribeApi.authToken(username) } }
                                    again.onSuccess { at -> pendingToken = at.token; captchaArt = at.captcha; captchaAnswer = "" }
                                        .onFailure { failure = friendly(it) }
                                }
                            }) { Text("کپچای تازه") }
                        }
                        if (captchaArt == null) {
                            Gap(10)
                            GlassButton(if (busy) "کمی صبر کنید…" else "ورود", color = Tones.Windscribe.line) {
                                if (!busy) startLogin()
                            }
                        }
                        TextButton(onClick = {
                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://windscribe.com/signup"))) }
                        }) { Text("حساب ندارید؟ ساخت حساب در Windscribe") }
                        Text(
                            "رمز عبور ذخیره نمی‌شود؛ فقط نشست و کلید WireGuard در حافظهٔ خصوصی برنامه می‌مانند.",
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                val a = account!!
                SectionLabel("حساب")
                GlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), elevation = 10.dp) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            GlowDot(Tones.Windscribe.line, size = 10.dp, glow = 8.dp)
                            Spacer(Modifier.size(8.dp))
                            Text(a.username, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onBackground)
                            Spacer(Modifier.weight(1f))
                            Text(
                                if (a.max > 0) "${gb(a.remaining)} مانده" else "حجم نامحدود",
                                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (a.max > 0) {
                            Gap(6)
                            Text(
                                "${gb(a.used)} از ${gb(a.max)} مصرف شده",
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Gap(6)
                        Row {
                            TextButton(onClick = { if (!busy) refreshAccount() }) { Text("تازه‌سازی") }
                            TextButton(onClick = {
                                runCatching {
                                    val token = a.session
                                    scope.launch { withContext(Dispatchers.IO) { WindscribeApi.logout(token) } }
                                }
                                WindscribeStore.clearAccount(ctx)
                                account = null; locations = emptyList(); failure = ""
                            }) { Text("خروج") }
                        }
                    }
                }

                SectionLabel("سرور")
                Field("جست‌وجوی کشور یا شهر", query) { query = it }
                Gap(8)
                if (locations.isEmpty()) {
                    Text(
                        "فهرست سرورها نیامد؛ «تازه‌سازی» را بزنید.",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val filtered = remember(locations, query) {
                        val q = query.trim()
                        val list = if (q.isEmpty()) locations else locations.filter {
                            it.country.contains(q, true) || Countries.name(it.country).contains(q) ||
                                it.label.contains(q, true) || it.region.contains(q, true)
                        }
                        list.sortedWith(compareBy({ it.country }, { it.city }))
                    }
                    filtered.take(60).forEach { loc ->
                        LocationRow(
                            loc = loc,
                            selected = loc.datacenterId == selected?.datacenterId,
                            onClick = {
                                if (!running) {
                                    selectedDc = loc.datacenterId
                                    WindscribeStore.saveSelectedDatacenter(ctx, loc.datacenterId)
                                }
                            },
                        )
                    }
                    if (filtered.isEmpty()) Text("سروری با این نام پیدا نشد.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                SectionLabel("مسیر عبور")
                GlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), elevation = 8.dp) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("از راه کلادفلر (WARP)", fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onBackground)
                            Text(
                                "بسته‌های WireGuard داخل تونل WARP می‌روند؛ برای خطی که آدرس‌های Windscribe را می‌بندد.",
                                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = viaCf,
                            enabled = !running,
                            onCheckedChange = { viaCf = it; WindscribeStore.saveViaCloudflare(ctx, it) },
                        )
                    }
                }
                Text(
                    "مستقیم فقط وقتی برگزینید که آدرس‌های Windscribe از این خط باز باشند؛ در غیر این صورت کلادفلر مسیر مطمئن‌تری است.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }

            LogPanel(st.log)
            Spacer(Modifier.size(16.dp))
        }
    }
}

@Composable
private fun CaptchaArt(art: String) {
    val ink = MaterialTheme.colorScheme.onSurface.toArgb()
    val bitmap = remember(art, ink) { renderCaptcha(art, ink) }
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "کپچا",
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxWidth().aspectRatio(bitmap.width.toFloat() / bitmap.height),
        )
    }
}

/**
 * Windscribe sends the challenge as a character grid — ASCII slant art (`#+|=-O`) or Unicode
 * blocks (`█`) — and the official client paints it. Drawing it into a bitmap does the same here:
 * the RTL paragraph can no longer reorder the rows, and block art stays crisp instead of turning
 * into a long base64 string.
 */
private fun renderCaptcha(art: String, ink: Int): Bitmap {
    val lines = art.replace("\r\n", "\n").replace('\r', '\n').trimEnd('\n').split('\n')
    val cols = (lines.maxOfOrNull { it.length } ?: 1).coerceAtLeast(1)
    val rows = lines.size.coerceAtLeast(1)
    val cell = 64f
    val pad = 12f
    val bitmap = Bitmap.createBitmap(
        (cols * cell + pad * 2f).toInt(),
        (rows * cell + pad * 2f).toInt(),
        Bitmap.Config.ARGB_8888,
    )
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink
        typeface = Typeface.MONOSPACE
        textSize = cell
        textAlign = Paint.Align.CENTER
    }
    val metrics = paint.fontMetrics
    val baseline = cell / 2f - (metrics.ascent + metrics.descent) / 2f
    lines.forEachIndexed { row, line ->
        val top = pad + row * cell
        val bottom = top + cell
        line.forEachIndexed { col, ch ->
            if (ch != ' ') {
                val left = pad + col * cell
                val right = left + cell
                when (ch) {
                    '\u2588' -> canvas.drawRect(left, top, right, bottom, paint)
                    '\u2580' -> canvas.drawRect(left, top, right, top + cell / 2f, paint)
                    '\u2584' -> canvas.drawRect(left, top + cell / 2f, right, bottom, paint)
                    '\u258C' -> canvas.drawRect(left, top, left + cell / 2f, bottom, paint)
                    '\u2590' -> canvas.drawRect(left + cell / 2f, top, right, bottom, paint)
                    '\u2591', '\u2592', '\u2593' -> {
                        paint.alpha = when (ch) {
                            '\u2591' -> 0x55
                            '\u2592' -> 0x99
                            else -> 0xCC
                        }
                        canvas.drawRect(left, top, right, bottom, paint)
                        paint.alpha = 0xFF
                    }
                    else -> canvas.drawText(ch.toString(), left + cell / 2f, top + baseline, paint)
                }
            }
        }
    }
    return bitmap
}

@Composable
private fun LocationRow(loc: WsLocation, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tone = if (selected) Tones.Windscribe.line else colors.outline
    GlassPanel(
        Modifier.fillMaxWidth().padding(bottom = 6.dp),
        shape = RoundedCornerShape(14.dp),
        borderAlpha = if (selected) 0.55f else 0.14f,
        elevation = if (selected) 10.dp else 3.dp,
        onClick = onClick,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(10.dp).clip(CircleShape)
                    .background(if (selected) tone else colors.outline),
            )
            Spacer(Modifier.size(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "${Countries.flag(loc.country)} ${loc.label.ifBlank { loc.region }}",
                    fontSize = 14.sp, color = colors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    Countries.name(loc.country) + (loc.nodes.minOfOrNull { it.health }?.let { " · بار $it" } ?: ""),
                    fontSize = 11.sp, color = colors.onSurfaceVariant, maxLines = 1,
                )
            }
        }
    }
}

private fun friendly(e: Throwable): String = when (e) {
    is WsApiException -> WindscribeApi.errorFa(e.code, e.serverMessage)
    is java.net.UnknownHostException -> "به Windscribe نرسیدیم؛ اینترنت را بررسی کنید."
    is java.net.SocketTimeoutException -> "Windscribe پاسخ نداد؛ دوباره تلاش کنید."
    else -> e.message?.take(140) ?: "خطای نامشخص"
}

private fun gb(bytes: Long): String {
    val g = bytes / 1_073_741_824.0
    return if (g >= 10 || g == Math.floor(g)) "%.0f GB".format(Locale.US, g)
    else "%.1f GB".format(Locale.US, g)
}
