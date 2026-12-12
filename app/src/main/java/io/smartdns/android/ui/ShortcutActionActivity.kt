package io.smartdns.android.ui

import android.app.Activity
import android.os.Bundle
import io.smartdns.android.core.SmartDnsService

/**
 * 桌面长按图标 →「停止 SmartDNS」的落点。
 *
 * 快捷方式的 intent 只能启动 Activity，所以用这个透明页中转一下：执行完立刻 finish，
 * 不显示界面、不进最近任务。
 */
class ShortcutActionActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        when (intent?.action) {
            SmartDnsService.ACTION_STOP_ALL -> SmartDnsService.stopAllNow(this)
            SmartDnsService.ACTION_START -> SmartDnsService.start(this)
        }
        finish()
    }
}