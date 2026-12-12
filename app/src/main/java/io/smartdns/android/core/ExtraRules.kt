package io.smartdns.android.core

import android.content.Context
import java.io.File

/**
 * 补充拦截规则：默认订阅（217heidai/adblockfilters）里**没有**收的几个国内广告/追踪域。
 *
 * 2026-12-13 的外部复测（45 个域名有拦截证据、0 误杀）里明确漏拦的就是这几个：
 * tanx.com / alimama.com / click.taobao.com / connect.facebook.net / tongji.baidu.com。
 * 上游规则源偏保守（怕误伤阿里系），所以放在这里单独维护，不依赖订阅源。
 *
 * 实现方式和订阅规则一样：写一个独立的 conf 文件，由主配置 `conf-file` 挂进去。
 * 关掉开关只是把这个文件写成空注释，订阅规则一个字都不动。
 */
object ExtraRules {

    data class Rule(val domain: String, val note: String)

    val RULES = listOf(
        Rule("tanx.com", "阿里妈妈广告交易平台（TAE）"),
        Rule("alimama.com", "阿里妈妈广告投放与统计"),
        Rule("click.taobao.com", "淘宝站外点击跳转/统计"),
        Rule("connect.facebook.net", "Facebook 社交插件与像素统计"),
        Rule("tongji.baidu.com", "百度统计（hm.baidu.com 已在订阅规则里）")
    )

    fun file(ctx: Context): File = File(RuntimeInstaller.confDir(ctx), "rules.extra.conf")

    /** 按当前开关重写规则文件。关闭时保留文件但只有注释，内核照样能读。 */
    fun render(ctx: Context) {
        val on = Prefs(ctx).extraBlock
        val sb = StringBuilder()
        sb.append("# 由 App 自动生成，请勿手改（设置 → 补充拦截规则）\n")
        if (on) {
            sb.append("# 上游订阅未收录、由 App 补充拦截的域名，共 ").append(RULES.size).append(" 条\n")
            RULES.forEach { rule ->
                // 注意：`address /域名/#` 结尾的 # 是 NXDOMAIN 标记，这一行后面不能再跟注释
                sb.append("# ").append(rule.note).append('\n')
                sb.append("address /").append(rule.domain).append("/#\n")
            }
        } else {
            sb.append("# 已在设置里关闭补充拦截规则\n")
        }
        runCatching {
            RuntimeInstaller.ensureDirs(ctx)
            file(ctx).writeText(sb.toString())
        }
    }

    /** 给设置页回显用 */
    fun count(): Int = RULES.size
}