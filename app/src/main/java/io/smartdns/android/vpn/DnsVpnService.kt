package io.smartdns.android.vpn

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.VpnService
import android.os.ParcelFileDescriptor
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.smartdns.android.core.AppState
import io.smartdns.android.core.Notifications
import io.smartdns.android.core.Prefs
import io.smartdns.android.core.RuntimeConfigReader
import io.smartdns.android.ui.MainActivity
import java.net.Inet4Address

/**
 * 只用 VPN 通道接管 DNS，不做全流量代理。
 *
 * 做法（与 DITING 的「简洁模式」、RethinkDNS 的 DNS-only 思路一致）：
 * 1. 建一个只包含虚拟 DNS 地址（以及当前物理网络的 DNS 服务器地址）的 tun；
 * 2. 系统把所有发往这些地址的 53 端口查询丢进 tun；
 * 3. [TunProxy] 解出 DNS 报文，转给本机 smartdns（127.0.0.1:6053），再把答复封装回 tun。
 *
 * 这样：
 * - 其余流量仍走物理网络直连，不经过隧道，不损失速度，也不需要用户态 TCP/IP 栈；
 * - 应用内硬编码的 8.8.8.8 / 114.114.114.114 之类也会被路由进 tun，同样被接管；
 * - 本应用自身（含 smartdns 子进程）通过 addDisallowedApplication 排除在 VPN 之外，
 *   避免上游查询绕回 tun 形成死循环。
 */
class DnsVpnService : VpnService() {

    companion object {
        const val ACTION_START = "io.smartdns.android.vpn.START"
        const val ACTION_STOP = "io.smartdns.android.vpn.STOP"

        private const val NOTIF_ID = 1002
        private const val TUN_V4 = "10.111.222.3"
        private const val DNS_V4 = "10.111.222.2"
        private const val TUN_V6 = "fd00:53:53::3"
        private const val DNS_V6 = "fd00:53:53::2"

        fun start(ctx: Context) {
            val intent = Intent(ctx, DnsVpnService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(ctx, intent)
        }

        fun stop(ctx: Context) {
            val intent = Intent(ctx, DnsVpnService::class.java).setAction(ACTION_STOP)
            runCatching { ctx.startService(intent) }
        }
    }

    private var tun: ParcelFileDescriptor? = null
    private var proxy: TunProxy? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopTunnel()
            else -> startTunnel()
        }
        return START_STICKY
    }

    override fun onRevoke() {
        AppState.log("系统回收了 VPN 权限，DNS 接管已停止")
        stopTunnel()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopTunnelInternal()
        super.onDestroy()
    }

    private fun startTunnel() {
        if (tun != null) return

        try {
            startForeground(NOTIF_ID, notification("正在接管 DNS…"))
        } catch (_: Throwable) {
            // 后台启动 FGS 受限时忽略，VPN 本身仍会通过 onStartCommand 建立
        }

        val prefs = Prefs(this)
        val builder = Builder()
            .setSession("SmartDNS")
            .setMtu(1500)
            // 默认是非阻塞 fd，Java 侧读循环需要阻塞模式，否则会空转
            .setBlocking(true)
            .addAddress(TUN_V4, 24)
            .addDnsServer(DNS_V4)
            .addRoute(DNS_V4, 32)
            .addAddress(TUN_V6, 64)
            .addDnsServer(DNS_V6)
            .addRoute(DNS_V6, 128)

        // 把物理网络正在使用的 DNS 服务器地址也纳入路由，接管硬编码解析。
        // 但内网地址（典型是家里的路由器）必须排除：一旦把路由器地址劫持进隧道，
        // 手机自己访问路由器、NAS、打印机这些内网服务就会断，
        // 路由器把查询转发给手机时，回包也可能被塞进隧道丢掉。
        systemDnsServers().forEach { addr ->
            val host = addr.hostAddress ?: return@forEach
            if (addr.isSiteLocalAddress || addr.isLoopbackAddress ||
                addr.isLinkLocalAddress || addr.isAnyLocalAddress || addr.isMulticastAddress
            ) {
                AppState.log("跳过内网 DNS 地址 $host（不劫持局域网流量）")
                return@forEach
            }
            runCatching {
                if (addr is Inet4Address) builder.addRoute(host, 32) else builder.addRoute(host, 128)
            }
        }

        // 排除自己：否则 smartdns 的上游查询会被自己的 tun 再抓一遍
        runCatching { builder.addDisallowedApplication(packageName) }
        if (prefs.allowBypass) builder.allowBypass()

        val fd = try {
            builder.establish()
        } catch (t: Throwable) {
            AppState.log("建立 VPN 失败：${t.message}")
            null
        }

        if (fd == null) {
            AppState.log("VPN 未建立（可能未授权或被其他 VPN 占用）")
            AppState.vpnRunning.value = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        tun = fd
        // 端口实时取自 conf 里的 bind：用户改端口、重载内核后不用重开接管
        proxy = TunProxy(fd, { currentUpstreamPort() }) { msg -> AppState.log(msg) }.also { it.start() }
        AppState.vpnRunning.value = true
        val cfg = RuntimeConfigReader.read(this)
        AppState.log("DNS 接管已开启：$DNS_V4 → ${cfg.bindDisplay}")
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notification("DNS 接管中"))
        }
    }

    private var cfgPort = 0
    private var cfgPortMtime = -1L

    /** 读 conf 里的 bind 端口，按文件修改时间做缓存，避免每条查询都读盘 */
    private fun currentUpstreamPort(): Int {
        val file = io.smartdns.android.core.RuntimeInstaller.confFile(this)
        val mtime = file.lastModified()
        if (cfgPort == 0 || mtime != cfgPortMtime) {
            cfgPort = RuntimeConfigReader.read(this).bindPort
            cfgPortMtime = mtime
        }
        return cfgPort
    }

    private fun stopTunnel() {
        stopTunnelInternal()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopTunnelInternal() {
        proxy?.interrupt()
        proxy = null
        runCatching { tun?.close() }
        tun = null
        if (AppState.vpnRunning.value) {
            AppState.vpnRunning.value = false
            AppState.log("DNS 接管已关闭")
        }
    }

    private fun systemDnsServers(): List<java.net.InetAddress> {
        return try {
            val cm = getSystemService(ConnectivityManager::class.java) ?: return emptyList()
            val network = cm.activeNetwork ?: return emptyList()
            cm.getLinkProperties(network)?.dnsServers ?: emptyList()
        } catch (_: Throwable) {
            emptyList()
        }
    }

    // 和内核那条通知一样，统一走 Notifications.build()，图标（小图标 + 大图标）由它统一处理，
    // 免得两条通知一个地球一个系统默认图标。
    private fun notification(text: String) = Notifications.build(
        ctx = this,
        channel = Notifications.CHANNEL_VPN,
        title = "SmartDNS · DNS 接管",
        text = text,
        actions = listOf(
            "停止" to PendingIntent.getService(
                this, 2,
                Intent(this, DnsVpnService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
        ),
        contentIntent = PendingIntent.getActivity(
            this, 3,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
    )
}