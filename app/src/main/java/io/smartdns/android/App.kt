package io.smartdns.android

import android.app.Application
import io.smartdns.android.core.AdListUpdater
import io.smartdns.android.core.AppState
import io.smartdns.android.core.Notifications
import io.smartdns.android.core.RuntimeInstaller

class App : Application() {

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannels(this)
        RuntimeInstaller.ensureDirs(this)
        RuntimeInstaller.ensureDefaultConfig(this)
        RuntimeInstaller.ensureRuleInclude(this)
        AdListUpdater.migrateDefaultUrl(this)
        AppState.runtimeVersion.value = RuntimeInstaller.version(this)

        // 内置内核（可选）：CI 打包时会把 runtime.zip 放进 assets，
        // 首次启动在后台解包，避免阻塞冷启动。
        // 顺带做一次完整性校验：目录结构变了、或者 bin/smartdns 被老版本残留的
        // 启动脚本覆盖了，就在这里自动重装（conf/data 保留）。
        Thread({
            runCatching { RuntimeInstaller.repairIfNeeded(this) }
            if (!RuntimeInstaller.isInstalled(this)) {
                RuntimeInstaller.installBundledAsset(this)
            }
            // 广告订阅：超过 24 小时没更新就顺手拉一次（失败了不影响启动）
            runCatching { AdListUpdater.updateIfStale(this) }
        }, "runtime-bootstrap").start()
    }
}