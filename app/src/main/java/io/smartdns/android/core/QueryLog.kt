package io.smartdns.android.core

import android.content.Context
import java.io.File

/**
 * 内核查询日志（smartdns 的 audit 输出）读取与解析。
 *
 * 内核写出来的每一行长这样：
 * ```
 * [2026-12-13 07:12:33,412] 192.168.1.2 query game.qq.com, type 1, time 13ms, speed: 0.0ms, group default, result 1.2.3.4
 * ```
 * 打开 `audit-SOA yes` 之后，被 address 规则拦掉（返回 SOA/NXDOMAIN）的查询也会有一行，
 * result 显示 `soa`，正好用来核对拦截是否真的命中。
 *
 * 日志按 audit-size 滚动，最多 audit-num 个文件，这里把它们全读出来再取最近 N 条。
 */
object QueryLog {

    data class Entry(
        val time: String,
        val client: String,
        val domain: String,
        val qtype: String,
        val cost: String,
        val speed: String,
        val group: String,
        val result: String
    ) {
        /**
         * 内核返回了合成的空应答（SOA）。
         *
         * 注意别一律当成「被拦截」：广告规则命中和「该域名本来就没有这种记录」
         * （最常见的 AAAA）在内核日志里都是 `soa` 这一种写法，审计日志不分。
         */
        val soa: Boolean get() = result == "soa" || result.startsWith("dualstack soa")
    }

    private val LINE_RE = Regex(
        "^\\[([^\\]]+)]\\s+(\\S+)\\s+query\\s+(.+?),\\s*type\\s*(\\d+),\\s*time\\s*(\\d+)ms," +
            "\\s*speed:\\s*(-?[\\d.]+)ms,\\s*group\\s*([^,]*),\\s*result\\s*(.*)$"
    )

    private val TYPE_NAMES = mapOf(
        1 to "A", 2 to "NS", 5 to "CNAME", 6 to "SOA", 12 to "PTR", 15 to "MX", 16 to "TXT",
        28 to "AAAA", 33 to "SRV", 35 to "NAPTR", 43 to "DS", 46 to "RRSIG", 48 to "DNSKEY",
        52 to "TLSA", 64 to "SVCB", 65 to "HTTPS", 255 to "ANY", 257 to "CAA"
    )

    /** 审计日志文件，按修改时间从旧到新（滚动后的旧文件先读） */
    private fun files(ctx: Context): List<File> =
        (RuntimeInstaller.logDir(ctx).listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.startsWith("smartdns-audit") }
            .sortedBy { it.lastModified() }

    fun available(ctx: Context): Boolean = files(ctx).any { it.length() > 0 }

    /**
     * 读最近 [limit] 条查询，返回**新的在前**。
     * 全程同步 IO，调用方放到 Dispatchers.IO。
     */
    fun read(ctx: Context, limit: Int = 400): List<Entry> {
        val out = ArrayDeque<Entry>(limit)
        files(ctx).forEach { f ->
            runCatching {
                f.bufferedReader().useLines { lines ->
                    lines.forEach { raw ->
                        val e = parse(raw) ?: return@forEach
                        if (out.size >= limit) out.removeFirst()
                        out.addLast(e)
                    }
                }
            }
        }
        return out.toList().asReversed()
    }

    fun parse(raw: String): Entry? {
        val m = LINE_RE.find(raw) ?: return null
        val g = m.groupValues
        val code = g[4].toIntOrNull() ?: 0
        return Entry(
            time = g[1],
            client = g[2],
            domain = g[3],
            qtype = TYPE_NAMES[code] ?: "T$code",
            cost = g[5],
            speed = g[6],
            group = g[7].trim().ifBlank { "default" },
            result = g[8].trim()
        )
    }
}