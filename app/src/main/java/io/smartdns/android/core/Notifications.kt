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
     * 通知内容我们自己画（RemoteViews），不走系统的标准排版。
     *
     * 原因：通知卡片左侧那一格图标，在 MIUI/HyperOS 上是 ROM 拿「应用图标」自己渲染的，
     * setSmallIcon / setLargeIcon 都改不动它（我们手机上那格一直是个黑底罗盘——
     * 既不在 APK 资源里，也不听我们的 setLargeIcon）。自绘之后这一格是我们自己的图，
     * 系统没有插手空间，顺带也不会再多出一个「右侧大图标」。
     */
    fun build(
        ctx: Context,
        channel: String,
        title: String,
        text: String,
        actions: List<Pair<String, PendingIntent>> = emptyList(),
        contentIntent: PendingIntent? = null
    ): Notification {
        val rv = RemoteViews(ctx.packageName, R.layout.notification_smartdns)
        rv.setImageViewResource(R.id.notif_icon, R.drawable.ic_brand)
        rv.setTextViewText(R.id.notif_title, title)
        rv.setTextViewText(R.id.notif_text, text)

        contentIntent?.let {
            rv.setOnClickPendingIntent(R.id.notif_root, it)
            rv.setOnClickPendingIntent(R.id.notif_title, it)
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
            // 状态栏小图标必须是白色剪影；这里用位图而不是矢量图：
            // MIUI/HyperOS 渲染矢量小图标会失败并退回自己的「通用图标」（黑底罗盘就是这样来的），
            // 位图则一定能画出来。
            .setSmallIcon(R.drawable.ic_stat_white)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCustomContentView(rv)
            .setCustomBigContentView(rv)
        // 注意：不要用 DecoratedCustomViewStyle——它会把系统那套「应用图标」头部又套回来
        contentIntent?.let { builder.setContentIntent(it) }
        return builder.build()
    }
}