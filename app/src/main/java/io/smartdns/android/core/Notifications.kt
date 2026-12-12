package io.smartdns.android.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import io.smartdns.android.R

object Notifications {

    const val CHANNEL_ENGINE = "smartdns-engine"
    const val CHANNEL_VPN = "smartdns-vpn"

    fun ensureChannels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ENGINE, "SmartDNS 内核", NotificationManager.IMPORTANCE_LOW).apply {
                description = "本地 DNS 解析器运行状态"
                setShowBadge(false)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_VPN, "DNS 接管", NotificationManager.IMPORTANCE_LOW).apply {
                description = "VpnService 接管系统 DNS"
                setShowBadge(false)
            }
        )
    }

    /**
     * 用系统标准排版，不再自绘通知内容。
     *
     * vivo 官方《自定义通知适配规范》写得很明确：通知卡片左侧那一格「应用图标」是系统
     * 自己画的（必选元素），应用画不掉、也改不动；应用在自定义布局里再画一遍 App 图标
     * 属于「图标重复」，会被判为不合规。所以我们只提供标题、正文和「停止」按钮，
     * 那一格交给系统去画应用图标。
     *
     * 状态栏小图标用白色位图（矢量小图标在部分 ROM 上会被替换成系统占位图）。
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
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        contentIntent?.let { builder.setContentIntent(it) }
        actions.firstOrNull()?.let { (label, pi) -> builder.addAction(0, label, pi) }
        return builder.build()
    }
}