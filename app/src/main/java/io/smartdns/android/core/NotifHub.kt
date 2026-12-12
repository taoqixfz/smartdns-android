package io.smartdns.android.core

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import io.smartdns.android.ui.MainActivity

/**
 * 全 App 只维护**一条**常驻通知。
 *
 * 起因：内核服务和 DNS 接管服务各自 startForeground 发一条通知，两条通知在 vivo /
 * OriginOS 上会被系统折叠成「1个通知」的堆叠卡片，收起状态既看不到状态文字，
 * 也看不到自绘的「停止」按钮——自绘布局根本没机会显示。
 * 现在两个前台服务共用同一个通知 ID 和同一条通道，系统没有可折叠的对象，
 * 收起状态就是我们的自绘布局。
 *
 * 正文统一由 [statusText] 拼：内核状态 + 是否在接管 DNS。
 */
object NotifHub {

    const val ID = 1001

    fun statusText(): String {
        val parts = mutableListOf<String>()
        parts += if (AppState.engineRunning.value) {
            "运行中 · ${AppState.runtimeVersion.value.ifBlank { "内核就绪" }}"
        } else {
            "未运行"
        }
        if (AppState.vpnRunning.value) parts += "DNS 接管中"
        return parts.joinToString(" · ")
    }

    fun build(ctx: Context, override: String? = null): Notification {
        val open = PendingIntent.getActivity(
            ctx, 0,
            Intent(ctx, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            ctx, 1,
            Intent(ctx, SmartDnsService::class.java).setAction(SmartDnsService.ACTION_STOP_ALL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notifications.build(
            ctx = ctx,
            channel = Notifications.CHANNEL_ENGINE,
            title = "SmartDNS",
            text = override ?: statusText(),
            actions = listOf("停止" to stop),
            contentIntent = open
        )
    }

    /** 状态变化后刷新；两个服务都停了就把通知撤掉 */
    fun refresh(ctx: Context, override: String? = null) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            if (override == null && !AppState.engineRunning.value && !AppState.vpnRunning.value) {
                nm.cancel(ID)
            } else {
                nm.notify(ID, build(ctx, override))
            }
        }
    }

    fun cancel(ctx: Context) {
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(ID) }
    }
}