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
     * 广告过滤总开关，**默认关闭**。
     *
     * 关闭时不引用任何订阅规则，内核一条域名都不拦；订阅链接和已下载的清单都留着，
     * 打开开关后（再点一次更新或直接重载）立即恢复。改成默认关是因为
     * 「该拦的漏、不该拦的偶尔误伤」会直接影响正常上网，让用户自己决定要不要开。
     */
    var adBlock: Boolean
        get() = sp.getBoolean("ad_block", false)
        set(value) = sp.edit().putBoolean("ad_block", value).apply()
}