package io.smartdns.android.core

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 广告/追踪过滤的「订阅」实现。
 *
 * 上游 smartdns 本身不带订阅功能，只能读本地域名清单
 * （`domain-set -name xxx -type list -file /path`）。所以这里做和 AdGuard 一样的活：
 *
 *   订阅 URL → 下载 → 解析成域名 → 每个订阅写一个清单文件 → 生成 rules.generated.conf
 *
 * 生成的规则文件长这样（每行一个 `address /domain/#` 就是 NXDOMAIN）：
 *
 * ```
 * domain-set -name ads_1 -type list -file <runtime>/conf/rules/ads-1.conf
 * address /domain-set:ads_1/#
 * ```
 *
 * 然后再由 [RuntimeInstaller.ensureRuleInclude] 在主配置里挂一行 `conf-file`。
 * 好处是：用户自己的 smartdns.conf 一个字都不用动，规则也不会被升级覆盖。
 */
object AdListUpdater {

    /** 默认订阅：217heidai/adblockfilters 的 smartdns 版（AdGuard/EasyList 等合并，8 小时一更）
     *
     * 默认入口仍是原来那条 GitHub 加速链（1.3.7 一度改成 jsDelivr 直连，部分网络下
     * cdn.jsdelivr.net 完全连不上，已改回）。真正保证「下得下来」的是 [download]：
     * 把同一条 GitHub raw 地址展开成 jsDelivr / gh-proxy 等多个源**并行竞速**，
     * 谁先下完用谁，不再赌单一入口。 */
    const val DEFAULT_URL =
        "https://v6.gh-proxy.org/https://raw.githubusercontent.com/217heidai/adblockfilters/dist/adblocksmartdns.conf"

    private val DOMAIN_RE = Regex("^[a-z0-9*_.-]+$")
    private val WS_RE = Regex("\\s+")
    private val FILE_RE = Regex("-file\\s+(\\S+)")
    private val RAW_RE = Regex("^https?://raw\\.githubusercontent\\.com/([^/]+)/([^/]+)/([^/]+)/(.+)$")
    private val JS_RE = Regex("^https?://(?:cdn|gcore|fastly|testingcf)\\.jsdelivr\\.net/gh/([^/]+)/([^@/]+)@([^/]+)/(.+)$")

    data class Result(val ok: Boolean, val message: String)

    fun urls(ctx: Context): List<String> =
        Prefs(ctx).adUrls.split('\n').map { it.trim() }.filter { it.isNotEmpty() }

    /** 1.3.7 用过的默认订阅地址（jsDelivr 直连，部分网络连不上），升级时改回原默认值 */
    private const val DEFAULT_URL_V2 =
        "https://cdn.jsdelivr.net/gh/217heidai/adblockfilters@dist/adblocksmartdns.conf"

    /** 用户没改过订阅（还是某个旧默认值）时，升级成当前默认入口 */
    fun migrateDefaultUrl(ctx: Context) {
        val prefs = Prefs(ctx)
        val cur = prefs.adUrls.trim()
        if (cur == DEFAULT_URL_V2) {
            prefs.adUrls = DEFAULT_URL
            AppState.log("订阅地址迁移：jsDelivr 直连改回 GitHub 加速链（多源并行竞速兜底）")
        }
    }

    fun rulesDir(ctx: Context): File = File(RuntimeInstaller.confDir(ctx), "rules")

    fun generatedConf(ctx: Context): File = File(RuntimeInstaller.confDir(ctx), "rules.generated.conf")

    /**
     * 拉取所有订阅并重建规则文件。返回一句话结果，调用方拿去显示即可。
     * 全程在调用线程执行（请放到 IO 协程里）。
     *
     * 关键点：**先写到 rules.staging，成功了才整体换掉**。
     * 以前的写法是先把 rules 目录删掉再下载，一旦网络失败（GitHub 走代理经常这样），
     * 结果就是「规则全没了 + 时间戳照样记成刚刚更新」，广告过滤静默失效 24 小时。
     * 现在单个订阅失败会沿用上一次的清单，全部失败则一行规则都不动。
     */
    fun update(ctx: Context, onProgress: (String) -> Unit = {}): Result {
        if (!Prefs(ctx).adBlock) {
            // 开关关着就什么都不写：已下载的清单留在磁盘上，打开开关立刻能用，不用重下
            return Result(false, "广告过滤是关闭状态，先把设置里的开关打开再更新")
        }
        val list = urls(ctx)
        if (list.isEmpty()) {
            return Result(false, "没有订阅链接，先填一个再更新")
        }

        val oldDir = rulesDir(ctx)
        val stageDir = File(RuntimeInstaller.confDir(ctx), "rules.staging")
        stageDir.deleteRecursively()
        stageDir.mkdirs()

        val sb = StringBuilder()
        sb.append("# 由 App 自动生成，请勿手改\n")
        sb.append("# 生成时间：").append(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())).append('\n')

        var total = 0
        var succeeded = 0
        val failures = mutableListOf<String>()

        list.forEachIndexed { index, url ->
            val n = index + 1
            onProgress("下载订阅 $n/${list.size} …")

            val reason: String? = try {
                val text = download(ctx, url, onProgress)
                onProgress("解析订阅 $n/${list.size} …")
                val domains = LinkedHashSet<String>(4096)
                text.lineSequence().forEach { line ->
                    extractDomain(line)?.let { domains.add(it) }
                }
                when {
                    domains.isEmpty() -> "解析到 0 条域名（可能链接返回的是网页而不是规则）"
                    else -> {
                        val file = File(stageDir, "ads-$n.conf")
                        file.bufferedWriter().use { w ->
                            domains.forEach { d ->
                                w.write(d)
                                w.write("\n")
                            }
                        }
                        total += domains.size
                        succeeded++
                        // 注意：写进配置的必须是**换入之后**的最终路径，不能是 staging 路径
                        sb.append("domain-set -name ads_").append(n)
                            .append(" -type list -file ").append(finalPath(oldDir, n)).append('\n')
                        sb.append("address /domain-set:ads_").append(n).append("/#\n")
                        null
                    }
                }
            } catch (t: Throwable) {
                t.message ?: "下载失败"
            }

            if (reason != null) {
                // 失败的这个订阅：有旧清单就沿用，别因为一次网络抖动把整份规则清空
                val old = File(oldDir, "ads-$n.conf")
                if (old.isFile && old.length() > 0) {
                    val kept = File(stageDir, "ads-$n.conf")
                    runCatching { old.copyTo(kept, overwrite = true) }
                    if (kept.isFile) {
                        total += countLines(kept)
                        sb.append("domain-set -name ads_").append(n)
                            .append(" -type list -file ").append(finalPath(oldDir, n)).append('\n')
                        sb.append("address /domain-set:ads_").append(n).append("/#\n")
                        failures += "#$n $reason（沿用上次的清单）"
                        return@forEachIndexed
                    }
                }
                failures += "#$n $reason"
            }
        }

        val prefs = Prefs(ctx)
        val stamp = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date())

        if (succeeded == 0) {
            // 一条都没拿到、也没有可沿用的旧清单：现有规则保持原样，时间戳不更新，
            // 下次打开 App 还会再试（不会干等 24 小时）
            stageDir.deleteRecursively()
            val message = "更新失败：${failures.joinToString("；")}；现有规则保持不变"
            prefs.adLastResult = message
            AppState.log("广告规则：$message")
            return Result(false, message)
        }

        // 成功了至少一个订阅：整体替换
        oldDir.deleteRecursively()
        if (!stageDir.renameTo(oldDir)) {
            stageDir.copyRecursively(oldDir, overwrite = true)
            stageDir.deleteRecursively()
        }
        generatedConf(ctx).writeText(sb.toString())
        RuntimeInstaller.ensureRuleInclude(ctx)

        if (failures.isEmpty()) {
            prefs.adLastUpdate = System.currentTimeMillis()
        }
        val message = when {
            failures.isEmpty() -> "已更新 ${list.size} 个订阅，共 $total 条域名（$stamp）"
            else -> "更新了 $succeeded/${list.size} 个订阅，共 $total 条域名；异常：${failures.joinToString("；")}"
        }
        prefs.adLastResult = message
        AppState.log("广告规则：$message")
        return Result(true, message)
    }

    /**
     * 启动时调用：超过 24 小时没更新就顺手更新一次。
     * 另外，规则文件缺失或为空（比如上次下载失败被清空了、或者刚重装完）也强制拉一次，
     * 否则「广告过滤开着但一条规则都没加载」这种状态会一直没人发现。
     */
    fun updateIfStale(ctx: Context, maxAgeHours: Long = 24) {
        if (!Prefs(ctx).adBlock) return
        val prefs = Prefs(ctx)
        val healthy = rulesHealthy(ctx)
        if (healthy) {
            val age = System.currentTimeMillis() - prefs.adLastUpdate
            if (age < maxAgeHours * 3600_000L) return
        } else {
            AppState.log("广告规则为空或缺失 → 强制重新拉取订阅")
        }
        runCatching { update(ctx) }
    }

    /** 规则是否真的可用：有生成的 include、清单文件存在且非空 */
    fun rulesHealthy(ctx: Context): Boolean {
        val gen = generatedConf(ctx)
        if (!gen.isFile || gen.length() < 20) return false
        val body = runCatching { gen.readText() }.getOrDefault("")
        val files = FILE_RE.findAll(body).map { it.groupValues[1] }.toList()
        if (files.isEmpty()) return false
        return files.all { path ->
            val f = File(path)
            f.isFile && f.length() > 100
        }
    }

    private fun finalPath(dir: File, n: Int): String = File(dir, "ads-$n.conf").absolutePath

    /** 当前生效的规则条数（域名行数合计），用于设置页回显 */
    fun domainCount(ctx: Context): Int {
        val files = rulesDir(ctx).listFiles() ?: return 0
        var n = 0
        files.forEach { f -> if (f.isFile) n += countLines(f) }
        return n
    }

    private fun countLines(f: File): Int =
        runCatching { f.bufferedReader().use { r -> var c = 0; while (r.readLine() != null) c++; c } }.getOrDefault(0)

    /**
     * 下载一条订阅：把同一个文件展开成多个镜像源，**并行竞速**，谁先下完用谁。
     *
     * 之前是逐个换源重试，问题是前面几个源各自卡满超时（8.8MB 的清单在限速的
     * 加速链上经常 60 秒都下不完），用户看到的就是「一直转圈、最后失败」。
     * 现在所有源同时开始，最快成功的那个直接返回，整体耗时约等于最快的那个源。
     */
    private fun download(ctx: Context?, url: String, onProgress: (String) -> Unit): String {
        val cands = mirrors(url)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(
            cands.size.coerceIn(1, 5)
        ) { r -> Thread(r, "adlist-download").apply { isDaemon = true } }
        val done = java.util.concurrent.LinkedBlockingQueue<Any>()
        val errs = java.util.concurrent.ConcurrentHashMap<String, String>()
        try {
            onProgress("并行下载中（${cands.size} 个源）…")
            cands.forEach { cand ->
                pool.execute {
                    try {
                        done.offer(downloadOne(ctx, cand))
                    } catch (t: Throwable) {
                        errs[hostOf(cand)] = t.message ?: t.javaClass.simpleName
                        done.offer(t)
                    }
                }
            }
            var finished = 0
            while (finished < cands.size) {
                val r = done.take()
                if (r is String) return r
                finished++
                if (finished < cands.size) onProgress("有源失败，等其余源（$finished/${cands.size}）…")
            }
        } finally {
            pool.shutdownNow()
        }
        throw RuntimeException(
            errs.entries.joinToString("；") { "${it.key}: ${it.value}" }.ifBlank { "下载失败" }
        )
    }

    private fun hostOf(u: String): String = runCatching { URL(u).host }.getOrDefault(u)

    /**
     * 把一条 GitHub raw 地址展开成多个下载源（[download] 里并行竞速）。
     *
     * 用户填的地址永远排在最前面，剩下的都是同一份文件的其他入口：
     * jsDelivr 系列、gh-proxy 系列、GitHub raw 原文。
     */
    private fun mirrors(url: String): List<String> {
        val out = LinkedHashSet<String>()
        out += url.trim()
        var raw = url.trim()
        listOf(
            "https://v6.gh-proxy.org/", "https://gh-proxy.com/",
            "https://ghfast.top/", "https://ghproxy.net/"
        ).forEach { p -> if (raw.startsWith(p, true)) raw = raw.substring(p.length) }

        // jsDelivr 形式 → 还原成 GitHub raw，方便再派生别的镜像
        JS_RE.find(raw)?.let { m ->
            raw = "https://raw.githubusercontent.com/${m.groupValues[1]}/${m.groupValues[2]}/${m.groupValues[3]}/${m.groupValues[4]}"
        }

        val m = RAW_RE.find(raw)
        if (m != null) {
            val owner = m.groupValues[1]
            val repo = m.groupValues[2]
            val branch = m.groupValues[3]
            val path = m.groupValues[4]
            val rawUrl = "https://raw.githubusercontent.com/$owner/$repo/$branch/$path"
            out += "https://gh-proxy.com/$rawUrl"
            out += "https://cdn.jsdelivr.net/gh/$owner/$repo@$branch/$path"
            out += "https://gcore.jsdelivr.net/gh/$owner/$repo@$branch/$path"
            out += "https://fastly.jsdelivr.net/gh/$owner/$repo@$branch/$path"
            out += rawUrl
        }
        return out.toList()
    }

    /**
     * 拿一个「不是 VPN」的物理网络（Wi-Fi / 移动数据），把下载连接绑上去。
     *
     * 为什么必须这么干：本 App 的 VPN 接管了全系统 DNS，内核重启、隧道重建、
     * 上游抖动的那几秒里系统解析会整体失败，报错就是
     * `Unable to resolve host "cdn.jsdelivr.net"`。订阅下载如果走系统解析，
     * 就等于「用自己要装的规则所在的那套 DNS 去下载规则」，一旦内核状态不好就永远下不来。
     * 绑到物理网络后走运营商/路由器的 DNS，和本机内核彻底解耦。
     */
    private fun physicalNetwork(ctx: Context?): android.net.Network? {
        val cm = ctx?.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? android.net.ConnectivityManager ?: return null
        val nets = runCatching { cm.allNetworks.toList() }.getOrDefault(emptyList())
        return nets.firstOrNull { n ->
            val caps = runCatching { cm.getNetworkCapabilities(n) }.getOrNull() ?: return@firstOrNull false
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                (caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) ||
                    caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET))
        }
    }

    /**
     * 下载单个地址。
     *
     * 8.8MB 在手机网络上经常「下到一半断流」，所以这里做了两件事：
     *  - 第一次请求带 gzip（体积只有 1.9MB）
     *  - 万一中断，改用明文 + Range 断点续传接着下（最多 3 轮），不从头再来
     */
    private fun downloadOne(ctx: Context?, url: String): String {
        var buf = java.io.ByteArrayOutputStream(9 shl 20)
        var useGzip = true
        val net = physicalNetwork(ctx)

        repeat(3) { round ->
            var current = url
            var redirects = 0
            while (redirects < 5) {
                val raw = if (net != null) net.openConnection(URL(current)) else URL(current).openConnection()
                val conn = (raw as HttpURLConnection).apply {
                    connectTimeout = 12_000
                    readTimeout = 60_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "SmartDNS-Android/${android.os.Build.VERSION.SDK_INT}")
                    setRequestProperty("Accept", "*/*")
                    if (useGzip) {
                        setRequestProperty("Accept-Encoding", "gzip")
                    } else {
                        setRequestProperty("Accept-Encoding", "identity")
                        if (buf.size() > 0) setRequestProperty("Range", "bytes=${buf.size()}-")
                    }
                }
                try {
                    val code = conn.responseCode
                    if (code in 300..399) {
                        val loc = conn.getHeaderField("Location")
                        if (!loc.isNullOrBlank()) {
                            current = if (loc.startsWith("http")) loc else URL(URL(current), loc).toString()
                            redirects++
                            continue
                        }
                    }
                    if (code == 200 && buf.size() > 0) {
                        // 服务器不认 Range，只能重下
                        buf = java.io.ByteArrayOutputStream(9 shl 20)
                    }
                    if (code != 200 && code != 206) throw RuntimeException("HTTP $code")

                    val gzipped = useGzip && conn.contentEncoding?.contains("gzip", true) == true
                    val input = conn.inputStream
                    val stream = if (gzipped) java.util.zip.GZIPInputStream(input) else input
                    stream.use { ins ->
                        val chunk = ByteArray(64 * 1024)
                        while (true) {
                            val n = ins.read(chunk)
                            if (n <= 0) break
                            buf.write(chunk, 0, n)
                        }
                    }
                    val text = String(buf.toByteArray(), Charsets.UTF_8)
                    if (text.trimStart().startsWith("<")) {
                        throw RuntimeException("返回的是 HTML 页面，不是规则文件")
                    }
                    return text
                } catch (t: Throwable) {
                    if (round >= 2) throw t
                    // 断流：丢掉 gzip，下一轮用明文 + Range 续传
                    if (useGzip) {
                        useGzip = false
                        buf = java.io.ByteArrayOutputStream(9 shl 20)
                    }
                    break
                } finally {
                    conn.disconnect()
                }
            }
        }
        throw RuntimeException("下载中断")
    }

    /**
     * 一行文本 → 域名。兼容这几种写法：
     *  - smartdns:    address /ads.example.com/#
     *  - hosts:       0.0.0.0 ads.example.com / 127.0.0.1 ads.example.com
     *  - AdGuard:     ||ads.example.com^
     *  - 纯域名:      ads.example.com
     */
    private fun extractDomain(lineIn: String): String? {
        var s = lineIn.trim()
        if (s.isEmpty()) return null
        if (s.startsWith("#") || s.startsWith("!") || s.startsWith("[")) return null

        s = when {
            s.startsWith("address") -> {
                val a = s.indexOf('/')
                if (a < 0) return null
                val b = s.indexOf('/', a + 1)
                if (b < 0) return null
                s.substring(a + 1, b)
            }
            s.startsWith("||") -> s.removePrefix("||").substringBefore('^')
            s.startsWith("0.0.0.0") || s.startsWith("127.0.0.1") ->
                s.split(WS_RE).getOrNull(1) ?: return null
            else -> s.split(WS_RE).first()
        }

        s = s.trim().trimEnd('.').lowercase()
        if (s.length < 3 || s.length > 253) return null
        if (!s.contains('.')) return null
        if (!DOMAIN_RE.matches(s)) return null
        return s
    }
}