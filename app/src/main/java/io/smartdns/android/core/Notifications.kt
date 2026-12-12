package io.smartdns.android.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import io.smartdns.android.R

object Notifications {

    /**
     * 1.4.0：通道换新 ID。
     *
     * 通道的重要性、折叠行为一旦创建就被系统记住（用户在系统设置里改过的更不会变），
     * 旧通道 `smartdns-engine` 在 1.3.5–1.3.9 期间一直是「自定义布局」的通知，
     * 在 vivo 上被记成了折叠卡片。留着它只会让新逻辑继续踩旧的系统记录，所以换一条干净通道。
     */
    const val CHANNEL_ENGINE = "smartdns-service-v2"

    /** 1.3.x 的旧通道，建新通道时顺手删掉，免得系统设置里留一堆重名项 */
    private const val CHANNEL_ENGINE_OLD = "smartdns-engine"
    private const val CHANNEL_VPN_OLD = "smartdns-vpn"

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ENGINE, "SmartDNS 运行状态", NotificationManager.IMPORTANCE_LOW).apply {
                description = "本地 DNS 解析器与 DNS 接管的常驻状态"
                setShowBadge(false)
                enableLights(false)
                enableVibration(false)
                setSound(null, null)
            }
        )
        runCatching {
            nm.deleteNotificationChannel(CHANNEL_ENGINE_OLD)
            nm.deleteNotificationChannel(CHANNEL_VPN_OLD)
        }
    }

    /**
     * 系统标准通知，不再自绘正文。
     *
     * 1.3.5 起为了在「收起状态」露出停止按钮，正文改成了自定义 RemoteViews。
     * 模拟器（原生 Android）确实能用，但 vivo OriginOS 收起态**不渲染第三方自定义布局**，
     * 直接把整条通知折成一张「1个通知」的占位卡——图标 + 应用名 + 「1个通知」，正文全丢。
     * 也就是说不论两条还是一天，只要用 setCustomContentView，收起态在 vivo 上就是这个样子。
     *
     * 所以正文交回系统：收起态至少能读到状态文字（1.3.4 及以前就是这样，vivo 显示正常），
     * 「停止」放在展开后的大图 action 里，另外下拉快捷面板的 SmartDNS 磁贴可以一格停掉。
     */
    fun build(
        ctx: Context,
        channel: String,
        title: String,
        text: String,
        actions: List<Pair<String, PendingIntent>> = emptyList(),
        contentIntent: PendingIntent? = null
    ): Notification {
        val builder = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat_white)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        contentIntent?.let { builder.setContentIntent(it) }
        actions.forEach { (label, pi) ->
            builder.addAction(R.drawable.ic_stat_white, label, pi)
        }
        return builder.build()
    }
}