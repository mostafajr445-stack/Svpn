package com.multicore.next.ui

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.multicore.next.core.CoreKind
import com.multicore.next.core.MdnsConfig
import com.multicore.next.vpn.VpnBus
import kotlinx.coroutines.delay

enum class CoreId { MASTERDNS, LANTERN }

@Composable
fun App(onConnect: (String, MdnsConfig) -> Unit, onDisconnect: () -> Unit) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { while (true) { delay(2_000); VpnBus.checkAlive() } }
    BackHandler(enabled = open != null) { open = null }
    when (open) {
        CoreId.MASTERDNS.name -> MasterDnsScreen(onBack = { open = null }, onConnect = { onConnect(CoreKind.MASTERDNS, it) }, onDisconnect = onDisconnect)
        CoreId.LANTERN.name -> LanternScreen(onBack = { open = null }, onConnect = { onConnect(CoreKind.LANTERN, MdnsConfig()) }, onDisconnect = onDisconnect)
        else -> HomeScreen(onOpen = { open = it.name })
    }
}
