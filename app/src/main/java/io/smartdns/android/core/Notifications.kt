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
     * 正文自绘，但**不画图标**。
     *
     * 两个约束同时成立：
     * 1. vivo 官方《自定义通知适配规范》：通知卡片左侧那一格「应用图标」是系统必选元素，
     *    由系统自己画，应用画不掉；应用在自定义布局里再画一遍 App 图标属于「图标重复」。
     * 2. 系统标准排版只在**展开后**才显示 action 按钮，收起状态下看不到「停止」。
     *
     * 所以：那一格图标交回系统，正文（状态文字 + 停止按钮）自己画，收起时按钮就常驻可见。
     */
    fun build(
        ctx: Context,
        channel: String,
        title: String,
        text: String,
        actions: List<Pair<String, PendingIntent>> = emptyList(),
        contentIntent: PendingIntent? = null
    ): Notification {
        val rv = RemoteViews(ctx.packageName, R.layout.notification_compact)
        // 系统会自己显示应用名，这里只放状态文字，避免和应用名重复
        rv.setTextViewText(R.id.notif_text, text.ifBlank { title })

        contentIntent?.let {
            rv.setOnClickPendingIntent(R.id.notif_root, it)
            rv.setOnClickPendingIntent(R.id.notif_text, it)
        }

        val action = actions.firstOrNull()
        if (action != null) {
            rv.setViewVisibility(R.id.notif_action, View.VISIBLE)
            rv.setTextViewText(R.id.notif_action, action.first)
            rv.setOnClickPendingIntent(R.id.notif_action, action.second)
        } else {
            rv.setViewVisibility(R.id.notif_action, View.GONE)
        }

        val builder = NotificationCompat.Builder(ctx, channel)
            .setSmallIcon(R.drawable.ic_stat_white)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCustomContentView(rv)

        contentIntent?.let { builder.setContentIntent(it) }
        // 不再 addAction：自绘正文里已经有按钮，再加系统按钮会出现两个「停止」
        return builder.build()
    }
}