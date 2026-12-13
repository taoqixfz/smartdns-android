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
 * 内核服务与 DNS 接管服务共用同一个通知 ID、同一条通道，任何一方状态变化都只刷新这一条，
 * 通知栏里永远不会出现第二条，也就没有可折叠的对象。
 *
 * 正文用系统标准样式（见 [Notifications.build]），不再自绘：vivo OriginOS 收起态不渲染
 * 第三方自定义布局，会把整条通知折成「1个通知」的占位卡。
 */
object NotifHub {

    const val ID = 1001

    fun statusText(): String =
        if (AppState.vpnRunning.value) "DNS 接管中" else "未接管 DNS"

    fun titleText(): String =
        if (AppState.engineRunning.value) {
            "运行中 · ${AppState.runtimeVersion.value.ifBlank { "内核就绪" }}"
        } else {
            "内核未运行"
        }

    fun build(ctx: Context, override: String? = null, body: String? = null): Notification {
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
            // 标题放状态，正文放接管情况：vivo 收起态只会显示系统原生这行标题+正文
            title = override ?: titleText(),
            text = body ?: statusText(),
            actions = listOf("停止" to stop),
            contentIntent = open
        )
    }

    /** 状态变化后刷新；两个服务都停了就把通知撤掉 */
    fun refresh(ctx: Context, override: String? = null, body: String? = null) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        runCatching {
            if (override == null && body == null && !AppState.engineRunning.value && !AppState.vpnRunning.value) {
                nm.cancel(ID)
            } else {
                nm.notify(ID, build(ctx, override, body))
            }
        }
        // 桌面小组件跟通知一起刷，两边永远显示同一份状态
        io.smartdns.android.system.SmartDnsWidgetProvider.refresh(ctx)
    }

    fun cancel(ctx: Context) {
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(ID) }
    }
}