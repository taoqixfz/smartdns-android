package io.smartdns.android.core

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.smartdns.android.R
import io.smartdns.android.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/**
 * 常驻前台服务：拉起并守护 smartdns 子进程。
 *
 * 关键点：
 * - 子进程与 App 同 uid，直接跑在应用私有目录，不需要 root；
 * - LD_LIBRARY_PATH 指向 runtime/lib，插件 smartdns_ui.so 由内核 dlopen；
 * - 内核异常退出时按 2s 间隔自动重启，连续失败 5 次后放弃并停止，避免死循环。
 */
class SmartDnsService : Service() {

    companion object {
        const val ACTION_START = "io.smartdns.android.action.START"
        const val ACTION_STOP = "io.smartdns.android.action.STOP"
        const val ACTION_RESTART = "io.smartdns.android.action.RESTART"
        /** 通知里的「停止」：内核和 DNS 接管一起停 */
        const val ACTION_STOP_ALL = "io.smartdns.android.action.STOP_ALL"

        fun start(ctx: Context) {
            Prefs(ctx).engineWanted = true
            val intent = Intent(ctx, SmartDnsService::class.java).setAction(ACTION_START)
            ContextCompat.startForegroundService(ctx, intent)
        }

        fun stop(ctx: Context) {
            Prefs(ctx).engineWanted = false
            val intent = Intent(ctx, SmartDnsService::class.java).setAction(ACTION_STOP)
            runCatching { ctx.startService(intent) }
        }

        /** 通知按钮 / 快捷磁贴的「全部停止」：DNS 接管和内核一起停 */
        fun stopAllNow(ctx: Context) {
            Prefs(ctx).engineWanted = false
            val intent = Intent(ctx, SmartDnsService::class.java).setAction(ACTION_STOP_ALL)
            runCatching { ContextCompat.startForegroundService(ctx, intent) }
        }

        /** 改完配置后热重启内核进程，服务本身不退出。 */
        fun restart(ctx: Context) {
            val intent = Intent(ctx, SmartDnsService::class.java).setAction(ACTION_RESTART)
            runCatching { ctx.startService(intent) }
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    private var process: Process? = null

    @Volatile
    private var wantRunning = false

    private lateinit var prefs: Prefs

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        startForeground(NotifHub.ID, NotifHub.build(this, "正在启动内核…", "正在加载配置与规则"))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> stopEngine()
            ACTION_STOP_ALL -> stopAll()
            ACTION_RESTART -> {
                updateNotification("正在重启…", "内核正在重载配置")
                process?.destroy()
                if (!wantRunning) startEngine()
            }
            ACTION_START -> startEngine()
            // intent 为空 = 系统把服务重新拉起来（START_STICKY）。
            // 只有用户上次是要它跑着的，才接着跑；用户点过「停止」就不再自己起来。
            else -> if (!wantRunning) {
                if (prefs.engineWanted) {
                    startEngine()
                } else {
                    stopForeground(STOP_FOREGROUND_DETACH)
                    NotifHub.refresh(this)
                    stopSelf()
                }
            }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        wantRunning = false
        runCatching { process?.destroy() }
        process = null
        scope.cancel()
        AppState.engineRunning.value = false
        super.onDestroy()
    }

    private fun startEngine() {
        if (job?.isActive == true) return
        wantRunning = true
        prefs.engineWanted = true
        RuntimeInstaller.migrateLegacyPort(this)
        RuntimeInstaller.ensureLogFile(this)
        RuntimeInstaller.ensureCaFile(this)
        RuntimeInstaller.ensureCacheFile(this)
        RuntimeInstaller.ensureTlsCertConfig(this)
        RuntimeInstaller.ensureDefaultConfig(this)
        RuntimeInstaller.ensureRuleInclude(this)

        AppState.runtimeVersion.value = RuntimeInstaller.version(this)
        job = scope.launch {
            // 启动前先验一遍内核文件（是否 ELF、架构是否对、lib 是否齐）。
            // 老版本残留的 shell 启动脚本会让 exec 报 "syntax error: unexpected '('"，
            // 这里直接判定为损坏并用内置包重装（conf/data 保留）。
            RuntimeInstaller.repairIfNeeded(this@SmartDnsService)
            if (!RuntimeInstaller.isInstalled(this@SmartDnsService)) {
                AppState.log("内核未安装：请到「设置」里下载内核包，或使用带内置内核的版本")
                AppState.engineRunning.value = false
                updateNotification("内核未安装", "点首页「启动」重新安装内核")
                runCatching { stopSelf() }
                return@launch
            }
            AppState.runtimeVersion.value = RuntimeInstaller.version(this@SmartDnsService)
            supervise()
        }
    }

    private suspend fun supervise() {
        var failures = 0
        while (wantRunning) {
            // 每次（重）拉起前都过一遍：用户可能刚改过配置
            runCatching {
                RuntimeInstaller.migrateLegacyPort(this)
                RuntimeInstaller.ensureLogFile(this)
                RuntimeInstaller.ensureCaFile(this)
                RuntimeInstaller.ensureCacheFile(this)
                RuntimeInstaller.ensureTlsCertConfig(this)
                // 每次重启都过一遍默认值迁移：用户点「重载配置」时也能拿到新版默认行为
                RuntimeInstaller.ensureDefaultConfig(this)
                RuntimeInstaller.ensureRuleInclude(this)
            }
            val p = launchProcess()
            if (p == null) {
                failures++
                if (failures >= 3) {
                    AppState.engineRunning.value = false
                    updateNotification("启动失败，请查看日志", "DNS 未接管")
                    wantRunning = false
                    prefs.engineWanted = false
                    break
                }
                delay(1500)
                continue
            }

            AppState.engineRunning.value = true
            NotifHub.refresh(this)

            val code = try {
                p.waitFor()
            } catch (_: InterruptedException) {
                -1
            }

            process = null
            AppState.engineRunning.value = false
            if (!wantRunning) break

            failures++
            if (failures > 5) {
                AppState.log("内核反复退出（code=$code），已停止自动重启")
                updateNotification("已停止（内核异常）", "DNS 未接管")
                wantRunning = false
                prefs.engineWanted = false
                break
            }
            AppState.log("内核退出（code=$code），2 秒后重启")
            delay(2000)
        }

        if (!wantRunning) {
            stopForeground(STOP_FOREGROUND_DETACH)
            NotifHub.refresh(this)
            stopSelf()
        }
    }

    private fun launchProcess(): Process? {
        return try {
            val root = RuntimeInstaller.root(this)
            val pb = ProcessBuilder(
                RuntimeInstaller.bin(this).absolutePath,
                "-f",
                "-c", RuntimeInstaller.confFile(this).absolutePath,
                "-p", RuntimeInstaller.pidFile(this).absolutePath
            )
            pb.directory(root)
            pb.redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = RuntimeInstaller.libDir(this).absolutePath
            pb.environment()["HOME"] = root.absolutePath
            pb.environment()["TMPDIR"] = cacheDir.absolutePath

            val p = pb.start()
            process = p
            AppState.log("启动内核：${RuntimeInstaller.bin(this).absolutePath}")

            Thread({
                runCatching {
                    p.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line -> if (line.isNotBlank()) AppState.log(line) }
                    }
                }
            }, "smartdns-stdout").start()

            p
        } catch (t: Throwable) {
            AppState.log("启动失败：${t.message}")
            null
        }
    }

    private fun stopEngine() {
        wantRunning = false
        prefs.engineWanted = false
        runCatching { process?.destroy() }
        process = null
        job?.cancel()
        job = null
        AppState.engineRunning.value = false
        stopForeground(STOP_FOREGROUND_DETACH)
        NotifHub.refresh(this)
        stopSelf()
    }

    /** 「停止」按钮：DNS 接管和内核一起停 */
    private fun stopAll() {
        runCatching { io.smartdns.android.vpn.DnsVpnService.stop(this) }
        stopEngine()
    }

    private fun updateNotification(text: String, body: String? = null) = NotifHub.refresh(this, text, body)
}