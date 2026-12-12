package io.smartdns.android.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import io.smartdns.android.R

object Notifications {

    const val CHANNEL_ENGINE = "smartdns-engine"
    const val CHANNEL_VPN = "smartdns-vpn"

    /** 桌面图标缓存：通知的大图标直接用它，保证「通知栏图标 = 桌面图标」 */
    private var appIcon: Bitmap? = null

    private fun appIcon(ctx: Context): Bitmap? {
        appIcon?.let { return it }
        // 不再去解 @mipmap/ic_launcher：
        //   1) 它在 API 26+ 是 adaptive-icon 的 XML，BitmapFactory 直接返回 null；
        //   2) 个别 ROM（HyperOS/MIUI）会把首次安装时的应用图标缓存下来，
        //      桌面图标新的、通知栏还是旧的那个。
        // 所以这里用一张自带的彩色矢量图（绿底白线地球）现画成位图，
        // 得到什么就是什么，不受包图标缓存影响。
        val bmp = runCatching {
            ContextCompat.getDrawable(ctx, R.drawable.ic_brand)?.toBitmap(192, 192)
        }.getOrNull()
        appIcon = bmp
        AppState.log("通知大图标：${bmp?.let { "${it.width}x${it.height}" } ?: "生成失败，退回系统默认"}")
        return bmp
    }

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

    fun build(
        ctx: Context,
        channel: String,
        title: String,
        text: String,
        actions: List<Pair<String, android.app.PendingIntent>> = emptyList(),
        contentIntent: android.app.PendingIntent? = null
    ): Notification {
        val builder = NotificationCompat.Builder(ctx, channel)
            // 状态栏光靠一条 24dp 的剪影，形状信息几乎丢光，所以：
            // 小图标用与桌面同构的地球剪影，大图标明确塞入品牌位图。
            // 部分 ROM（HyperOS/MIUI）会缓存首次安装时的应用图标，
            // 只靠 setSmallIcon 会出现「通知栏一个图标、桌面另一个图标」，加大图标可绕过缓存。
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        contentIntent?.let { builder.setContentIntent(it) }
        appIcon(ctx)?.let { builder.setLargeIcon(it) }
        actions.forEach { (label, pi) -> builder.addAction(0, label, pi) }
        return builder.build()
    }
}