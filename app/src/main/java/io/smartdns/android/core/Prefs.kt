package io.smartdns.android.core

import android.content.Context
import io.smartdns.android.BuildConfig

class Prefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("smartdns_prefs", Context.MODE_PRIVATE)

    /** 开机自启：默认关闭，只有用户主动打开才在开机时拉起内核 */
    var autoStart: Boolean
        get() = sp.getBoolean("auto_start", false)
        set(value) = sp.edit().putBoolean("auto_start", value).apply()

    /**
     * 用户希望内核处于什么状态。
     * 手动启动置 true、点「停止」置 false，进程被系统杀掉后重建时按这个状态决定要不要接着跑。
     */
    var engineWanted: Boolean
        get() = sp.getBoolean("engine_wanted", false)
        set(value) = sp.edit().putBoolean("engine_wanted", value).apply()

    /** 允许其他应用绕过 VPN（关闭时 DNS 接管更彻底） */
    var allowBypass: Boolean
        get() = sp.getBoolean("allow_bypass", false)
        set(value) = sp.edit().putBoolean("allow_bypass", value).apply()

    /** 内核更新源（manifest.json），留空表示不检查更新 */
    var manifestUrl: String
        get() = sp.getString("manifest_url", BuildConfig.DEFAULT_MANIFEST_URL) ?: ""
        set(value) = sp.edit().putString("manifest_url", value.trim()).apply()

    /** 广告过滤订阅链接，一行一个 */
    var adUrls: String
        get() = sp.getString("ad_urls", AdListUpdater.DEFAULT_URL) ?: AdListUpdater.DEFAULT_URL
        set(value) = sp.edit().putString("ad_urls", value).apply()

    /** 上次成功拉取订阅的时间戳（0 表示从未更新） */
    var adLastUpdate: Long
        get() = sp.getLong("ad_last_update", 0L)
        set(value) = sp.edit().putLong("ad_last_update", value).apply()

    /** 上次更新的结果，给界面回显用 */
    var adLastResult: String
        get() = sp.getString("ad_last_result", "") ?: ""
        set(value) = sp.edit().putString("ad_last_result", value).apply()

    /**
     * 补充拦截规则（上游订阅没收的 5 个常见广告/追踪域），默认开启。
     * 单独存一份，关闭时只是把 conf/rules.extra.conf 清空，订阅规则一条都不动。
     */
    var extraBlock: Boolean
        get() = sp.getBoolean("extra_block", true)
        set(value) = sp.edit().putBoolean("extra_block", value).apply()
}