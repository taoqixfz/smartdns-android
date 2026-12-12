package io.smartdns.android.system

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import io.smartdns.android.R
import io.smartdns.android.core.AppState
import io.smartdns.android.core.SmartDnsService
import io.smartdns.android.ui.MainActivity

/**
 * 桌面小组件：卡片上直接写状态 + 右侧一个「停止/启动」。
 *
 * 存在的理由：vivo 通知栏收起态不渲染第三方自绘布局，通知里画不出按钮；
 * 桌面这一格的 RemoteViews 由桌面（标准 AppWidgetHost）渲染，不受通知栏那套限制，
 * 所以「不展开、不添磁贴、不点进 App 就能停」只剩这一条路。
 */
class SmartDnsWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val views = buildViews(context)
        appWidgetIds.forEach { appWidgetManager.updateAppWidget(it, views) }
    }

    companion object {

        fun buildViews(ctx: Context): RemoteViews {
            val rv = RemoteViews(ctx.packageName, R.layout.widget_smartdns)

            val engine = AppState.engineRunning.value
            val vpn = AppState.vpnRunning.value
            val running = engine || vpn

            val title = when {
                engine -> "运行中 · ${AppState.runtimeVersion.value.ifBlank { "内核" }}"
                vpn -> "DNS 接管中"
                else -> "已停止"
            }
            val sub = when {
                vpn -> "DNS 接管中"
                engine -> "未接管 DNS"
                else -> "点这里启动"
            }

            rv.setTextViewText(R.id.widget_title, title)
            rv.setTextViewText(R.id.widget_sub, sub)
            rv.setTextViewText(R.id.widget_action, if (running) "停止" else "启动")

            val open = PendingIntent.getActivity(
                ctx, 0,
                Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            rv.setOnClickPendingIntent(R.id.widget_root, open)
            rv.setOnClickPendingIntent(R.id.widget_title, open)
            rv.setOnClickPendingIntent(R.id.widget_sub, open)

            val action = if (running) SmartDnsService.ACTION_STOP_ALL else SmartDnsService.ACTION_START
            rv.setOnClickPendingIntent(
                R.id.widget_action,
                PendingIntent.getService(
                    ctx, 1,
                    Intent(ctx, SmartDnsService::class.java).setAction(action),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            return rv
        }

        /** 状态变化后重画所有已放置的小组件 */
        fun refresh(ctx: Context) {
            runCatching {
                val mgr = AppWidgetManager.getInstance(ctx) ?: return
                val ids = mgr.getAppWidgetIds(ComponentName(ctx, SmartDnsWidgetProvider::class.java))
                if (ids == null || ids.isEmpty()) return
                val views = buildViews(ctx)
                ids.forEach { mgr.updateAppWidget(it, views) }
            }
        }

        /** 连同 DNS 接管一起停：小组件点「停止」走这条 */
        fun stopAll(ctx: Context) {
            SmartDnsService.stopAllNow(ctx)
        }
    }
}