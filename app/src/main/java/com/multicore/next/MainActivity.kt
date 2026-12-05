package com.multicore.next

import android.Manifest
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.multicore.next.core.MdnsConfig
import com.multicore.next.ui.App
import com.multicore.next.ui.NextTheme
import com.multicore.next.vpn.NextVpnService
import com.multicore.next.vpn.VpnBus

class MainActivity : ComponentActivity() {

    private var pendingCfg: MdnsConfig? = null

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val cfg = pendingCfg ?: return@registerForActivityResult
        pendingCfg = null
        if (it.resultCode == RESULT_OK) launch(cfg) else VpnBus.local(com.multicore.next.vpn.Status.ERROR, "مجوز VPN داده نشد.")
    }
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        VpnBus.register(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            NextTheme { App(onConnect = ::connect, onDisconnect = { NextVpnService.stop(this) }) }
        }
    }

    /** Asks for the VPN permission when needed, then starts the service. */
    private fun connect(cfg: MdnsConfig) {
        val ask = VpnService.prepare(this)
        if (ask == null) launch(cfg) else { pendingCfg = cfg; vpnPermission.launch(ask) }
    }

    private fun launch(cfg: MdnsConfig) {
        VpnBus.begin()
        NextVpnService.start(this, cfg)
    }
}
