package io.smartdns.android.system

import android.os.Handler
import android.os.Looper
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import io.smartdns.android.core.AppState
import io.smartdns.android.core.RuntimeInstaller
import io.smartdns.android.core.SmartDnsService

/**
 * 下拉快捷面板里的开关：一格就能看状态、一键启停（内核 + DNS 接管一起）。
 *
 * 通知栏收起态在 vivo 上不给第三方画按钮，这里就是「不展开也能停」的正式入口。
 */
class SmartDnsTileService : TileService() {

    private val main = Handler(Looper.getMainLooper())

    override fun onStartListening() {
        refresh()
    }

    override fun onClick() {
        val running = AppState.engineRunning.value || AppState.vpnRunning.value
        if (running) {
            SmartDnsService.stopAllNow(this)
        } else {
            RuntimeInstaller.ensureDirs(this)
            if (RuntimeInstaller.isInstalled(this)) SmartDnsService.start(this)
        }
        main.postDelayed({ refresh() }, 900)
    }

    private fun refresh() {
        val tile = qsTile ?: return
        val running = AppState.engineRunning.value || AppState.vpnRunning.value
        tile.state = if (running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "SmartDNS"
        tile.updateTile()
    }
}