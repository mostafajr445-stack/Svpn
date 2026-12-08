package com.multicore.next

import android.Manifest
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.core.content.ContextCompat
import com.multicore.next.core.CoreKind
import com.multicore.next.ui.App
import com.multicore.next.ui.NextTheme
import com.multicore.next.vpn.NextVpnService
import com.multicore.next.vpn.VpnBus

class MainActivity : ComponentActivity() {

    private var pendingCfg: Bundle? = null
    private var pendingKind: String = CoreKind.MASTERDNS

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val cfg = pendingCfg ?: return@registerForActivityResult
        pendingCfg = null
        if (it.resultCode == RESULT_OK) launch(pendingKind, cfg) else VpnBus.local(com.multicore.next.vpn.Status.ERROR, "مجوز VPN داده نشد.")
    }
    private val notifPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        VpnBus.register(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        setContent {
            NextTheme {
                // The page colour follows the theme (light or dark), never a fixed black window.
                androidx.compose.material3.Surface(
                    modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                    color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                ) {
                    // Every string in this app is Persian, so the layout is RTL whatever the device locale says.
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.ui.platform.LocalLayoutDirection provides androidx.compose.ui.unit.LayoutDirection.Rtl,
                    ) {
                        App(onConnect = { kind, cfg -> connect(kind, cfg) }, onDisconnect = { NextVpnService.stop(this) })
                    }
                }
            }
        }
    }

    /** Asks for the VPN permission when needed, then starts the service. */
    private fun connect(kind: String, cfg: Bundle) {
        val ask = VpnService.prepare(this)
        if (ask == null) launch(kind, cfg) else { pendingKind = kind; pendingCfg = cfg; vpnPermission.launch(ask) }
    }

    private fun launch(kind: String, cfg: Bundle) {
        VpnBus.begin(kind)
        NextVpnService.start(this, kind, cfg)
    }
}
