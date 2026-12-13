package io.smartdns.android.core

import android.content.Context
import android.system.Os
import java.io.File
import java.io.FileNotFoundException
import java.util.zip.ZipFile

/**
 * 内核运行目录管理。
 *
 * 目录结构（都在应用私有空间，不需要 root、不需要存储权限）：
 *
 * ```
 * files/runtime/
 * ├── bin/smartdns          内核可执行文件（CI 交叉编译产物）
 * ├── lib/                  依赖与插件：libssl.so、libcrypto.so、smartdns_ui.so
 * ├── www/                  Dashboard 前端静态文件
 * ├── conf/smartdns.conf    用户配置（升级不覆盖）
 * ├── data/                 cache、dashboard 数据
 * ├── log/                  内核日志
 * └── VERSION               当前内核版本（上游 tag）
 * ```
 *
 * 升级内核 = 替换 bin/lib/www/VERSION，conf 与 data 原样保留。
 */
object RuntimeInstaller {

    private const val ASSET_BUNDLE = "runtime.zip"

    fun root(ctx: Context): File = File(ctx.filesDir, "runtime")
    fun bin(ctx: Context): File = File(root(ctx), "bin/smartdns")
    fun libDir(ctx: Context): File = File(root(ctx), "lib")
    fun wwwDir(ctx: Context): File = File(root(ctx), "www")
    fun dataDir(ctx: Context): File = File(root(ctx), "data")
    fun logDir(ctx: Context): File = File(root(ctx), "log")
    fun confDir(ctx: Context): File = File(root(ctx), "conf")
    fun confFile(ctx: Context): File = File(confDir(ctx), "smartdns.conf")
    fun pidFile(ctx: Context): File = File(root(ctx), "smartdns.pid")

    fun isInstalled(ctx: Context): Boolean = bin(ctx).isFile

    /**
     * 运行目录的「结构版本」。换了内核的安装方式 / 目录布局就 +1，
     * 老用户升级 App 后会被判定为需要重装内置内核，避免残留旧文件。
     */
    private const val RUNTIME_SCHEMA = 2
    private const val SCHEMA_KEY = "runtime_schema"

    /** 期望的 ELF e_machine（AArch64=0xB7，x86_64=0x3E，ARM=0x28，x86=0x03） */
    private fun expectedMachine(): Int {
        val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull().orEmpty()
        return when {
            abi.startsWith("arm64") -> 0xB7
            abi.startsWith("x86_64") -> 0x3E
            abi.startsWith("armeabi") -> 0x28
            abi.startsWith("x86") -> 0x03
            else -> 0
        }
    }

    /**
     * 校验运行目录能不能真的跑起来，返回 null 表示正常，否则返回人话原因。
     *
     * 背景：老版本（或早期测试包）留下的 `bin/smartdns` 可能是个 shell 启动脚本，
     * 甚至是被写坏的文本文件；直接 exec 它，报的是一句莫名其妙的
     * `smartdns[3]: syntax error: unexpected '('`，用户完全看不出是内核文件坏了。
     * 这里在启动前把这类文件认出来。
     */
    fun verify(ctx: Context): String? {
        val b = bin(ctx)
        if (!b.isFile) return "缺少 bin/smartdns"
        if (b.length() < 100_000L) return "bin/smartdns 大小异常（${b.length()} 字节）"
        if (!b.canExecute()) return "bin/smartdns 没有执行权限"
        val head = ByteArray(20)
        val n = runCatching { b.inputStream().use { it.read(head) } }.getOrDefault(0)
        if (n < 20) return "bin/smartdns 读取失败"
        val isElf = head[0] == 0x7F.toByte() && head[1] == 'E'.code.toByte() &&
            head[2] == 'L'.code.toByte() && head[3] == 'F'.code.toByte()
        if (!isElf) return "bin/smartdns 不是 ELF 可执行文件（是旧版本残留的启动脚本或被写坏了）"
        val machine = (head[18].toInt() and 0xFF) or ((head[19].toInt() and 0xFF) shl 8)
        val want = expectedMachine()
        if (want != 0 && machine != want) {
            return "bin/smartdns 架构不匹配（文件 0x%02x，设备 0x%02x）".format(machine, want)
        }
        if (!File(libDir(ctx), "libssl.so").isFile) return "缺少 lib/libssl.so"
        if (!File(libDir(ctx), "libcrypto.so").isFile) return "缺少 lib/libcrypto.so"
        return null
    }

    /**
     * 内核文件坏了就用内置包重装（conf 与 data 原样保留）。
     * 返回 true 表示这次做过修复。
     */
    fun repairIfNeeded(ctx: Context): Boolean {
        val sp = ctx.getSharedPreferences("smartdns_prefs", Context.MODE_PRIVATE)
        val schema = sp.getInt(SCHEMA_KEY, 0)
        // 全新安装（目录都没有、也从未记录过结构版本）走正常安装流程，不算异常
        if (!isInstalled(ctx) && schema == 0) return false
        val problem = verify(ctx)
        if (problem == null && schema >= RUNTIME_SCHEMA) return false

        if (problem != null) {
            AppState.log("内核文件异常：$problem → 用内置内核包重装（配置保留）")
        } else {
            AppState.log("内核目录结构需要升级 → 用内置内核包重装（配置保留）")
        }

        // 不预先删旧目录：installZip 解到 staging、校验通过后才替换，
        // 包不对（比如 ABI 不匹配）时旧内核原样保留，不会越修越坏。
        val ok = installBundledAsset(ctx, force = true)
        if (!ok) {
            AppState.log("内置内核包安装失败，请到「设置」里检查内核更新源")
            return true
        }
        sp.edit().putInt(SCHEMA_KEY, RUNTIME_SCHEMA).apply()
        val still = verify(ctx)
        if (still != null) {
            AppState.log("重装后仍然异常：$still")
        } else {
            AppState.log("内核已重装：${version(ctx).ifBlank { "未知版本" }}")
        }
        return true
    }

    fun version(ctx: Context): String {
        val f = File(root(ctx), "VERSION")
        return if (f.isFile) f.readText().trim() else ""
    }

    fun ensureDirs(ctx: Context) {
        listOf(root(ctx), libDir(ctx), wwwDir(ctx), dataDir(ctx), logDir(ctx), confDir(ctx))
            .forEach { it.mkdirs() }
    }

    /**
     * 内核启动前把日志文件「变成一个普通文件」。
     *
     * 原因：smartdns 内部会对自己配置的 log-file 路径做一次“建目录”动作
     * （src/smartdns.c 的 create_dir_with_perm(_smartdns_log_path())）。
     * 在 Android 上，当 log-file 的父目录已存在、而日志文件本身还不存在时，
     * 这一步会把日志路径建成一个同名**目录**，随后 tlog 打开它报
     * “open log file ... failed, Is a directory”，内核启动即失败（exit 255）。
     * 预先建好空文件就能绕开这条路径。
     */
    fun ensureLogFile(ctx: Context) {
        ensureDirs(ctx)
        runCatching {
            touchAsFile(File(logDir(ctx), "smartdns.log"))
            touchAsFile(File(logDir(ctx), "smartdns-audit.log"))
            val conf = confFile(ctx)
            if (conf.isFile) {
                conf.readLines().forEach { raw ->
                    val line = raw.substringBefore('#').trim()
                    if (line.startsWith("log-file ") || line.startsWith("audit-file ")) {
                        val p = line.substringAfter(' ').trim()
                        if (p.isNotEmpty()) touchAsFile(File(p))
                    }
                }
            }
        }
    }

    /**
     * Android 上 5353 被系统 mDNS（mdnsd）占着，内核绑不上。
     * 老配置里的 5353 自动迁移到 6053（与 DnsVpnService 的 UPSTREAM_PORT 保持一致）。
     */
    fun migrateLegacyPort(ctx: Context) {
        val f = confFile(ctx)
        if (!f.isFile) return
        val text = f.readText()
        if (!text.contains("127.0.0.1:5353")) return
        f.writeText(text.replace("127.0.0.1:5353", "127.0.0.1:6053"))
        AppState.log("配置迁移：监听端口 5353 → 6053（5353 被系统 mDNS 占用）")
    }

    private fun touchAsFile(f: File) {
        if (f.isDirectory) f.deleteRecursively()
        if (!f.exists()) {
            f.parentFile?.mkdirs()
            runCatching { f.createNewFile() }
        }
    }

    /**
     * Android 没有 /etc/ssl/certs，smartdns 启动时会报
     * “load system CA certificate failed, disable upstream certificate verification”，
     * 也就是 DoH/DoT 的证书校验被关掉（能被中间人伪造）。
     *
     * 这里把 APK 里的 cacert.pem 放到 runtime/conf/ 并在配置里补一行 ca-file。
     */
    fun ensureCaFile(ctx: Context) {
        runCatching {
            ensureDirs(ctx)
            val pem = File(confDir(ctx), "cacert.pem")
            if (!pem.isFile || pem.length() < 1024) {
                ctx.assets.open("cacert.pem").use { input ->
                    pem.outputStream().use { output -> input.copyTo(output) }
                }
            }
            val conf = confFile(ctx)
            if (!conf.isFile) return
            val text = conf.readText()
            if (text.lineSequence().any { it.substringBefore('#').trim().startsWith("ca-file") }) return
            conf.appendText("\n# 由 App 自动补充：DoH/DoT 上游证书校验用的 CA 包\nca-file ${pem.absolutePath}\n")
            AppState.log("配置补全：ca-file → ${pem.absolutePath}")
        }
    }

    /**
     * TLS 相关入口（`smartdns-ui.ip https://...`、`bind-tls`、`bind-https`）需要证书。
     *
     * 上游默认的证书文件名是**相对路径**（smartdns-cert.pem 之类），由 conf 目录拼出来；
     * 在 Android 上这条相对路径拼出来会写失败（日志 `create key/cert file failed. Not a directory`
     * → `http server error: get cert error` → 内核直接退出），
     * 表现就是「配置里写 https 打不开，只能 http」。
     *
     * 这里只做一件事：用户没指定证书路径时，把三条路径补成 runtime/conf 下的绝对路径，
     * 并打开 bind-cert-generate，让内核自己签发一张 CN=SmartDNS Root 的证书链。
     * 用户自己写了 bind-cert-* 就完全不动。
     */
    fun ensureTlsCertConfig(ctx: Context) {
        runCatching {
            val conf = confFile(ctx)
            if (!conf.isFile) return
            val text = conf.readText()
            val lines = text.lineSequence().map { it.substringBefore('#').trim() }.toList()
            val needsCert = lines.any {
                it.startsWith("smartdns-ui.ip https://") ||
                    it == "bind-tls" || it.startsWith("bind-tls ") ||
                    it == "bind-https" || it.startsWith("bind-https ")
            }
            if (!needsCert) return
            if (lines.any { it.startsWith("bind-cert-file") }) return

            val dir = confDir(ctx)
            val sb = StringBuilder()
            sb.append("\n# 由 App 自动补充：Android 上证书相对路径写不进去，改成绝对路径并让内核自签\n")
            if (lines.none { it.startsWith("bind-cert-file ") }) {
                sb.append("bind-cert-file ${File(dir, "smartdns-cert.pem").absolutePath}\n")
            }
            if (lines.none { it.startsWith("bind-cert-key-file ") }) {
                sb.append("bind-cert-key-file ${File(dir, "smartdns-key.pem").absolutePath}\n")
            }
            if (lines.none { it.startsWith("bind-cert-root-key-file ") }) {
                sb.append("bind-cert-root-key-file ${File(dir, "smartdns-root-key.pem").absolutePath}\n")
            }
            if (lines.none { it.startsWith("bind-cert-generate") }) {
                sb.append("bind-cert-generate yes\n")
            }
            conf.appendText(sb.toString())
            AppState.log("配置补全：TLS 证书路径 → ${File(dir, "smartdns-cert.pem").absolutePath}")
        }
    }

    /**
     * 缓存文件同样被 `create_dir_with_perm(dns_conf_get_cache_dir())` 影响：
     * cache-file 还不存在时会被建成同名目录，之后写缓存报 `Is a directory`，
     * 持久化缓存因此失效。预先建好空文件即可。
     */
    fun ensureCacheFile(ctx: Context) {
        runCatching {
            ensureDirs(ctx)
            touchAsFile(File(dataDir(ctx), "smartdns.cache"))
            val conf = confFile(ctx)
            if (conf.isFile) {
                conf.readLines().forEach { raw ->
                    val line = raw.substringBefore('#').trim()
                    if (line.startsWith("cache-file ")) {
                        val p = line.removePrefix("cache-file ").trim()
                        if (p.isNotEmpty()) touchAsFile(File(p))
                    }
                }
            }
        }
    }

    /**
     * 广告过滤的挂载点。
     *
     * 规则本体由 [AdListUpdater] 按订阅生成到 conf/rules.generated.conf，
     * 这里只负责两件事：
     *  1. 保证 rules.generated.conf 存在（空文件内核也能读）；
     *  2. 主配置里挂一行 `conf-file <绝对路径>`，并在升级时把老版本自动塞进去的
     *     `domain-set -name adlist` 两行注释掉，避免新旧规则同时生效。
     */
    fun ensureRuleInclude(ctx: Context) {
        runCatching {
            ensureDirs(ctx)
            val gen = AdListUpdater.generatedConf(ctx)
            if (!gen.isFile) {
                gen.writeText("# 由 App 自动生成：广告过滤订阅规则（设置 → 广告过滤 里更新）\n")
            }

            val conf = confFile(ctx)
            if (!conf.isFile) return

            // 1) 迁移老版本的内置清单：注释掉，不再生效
            val old = conf.readText()
            if (old.contains("domain-set -name adlist") || old.contains("address /domain-set:adlist/")) {
                val migrated = old.lines().joinToString("\n") { line ->
                    val t = line.trim()
                    if ((t.startsWith("domain-set -name adlist") || t.startsWith("address /domain-set:adlist/"))
                        && !t.startsWith("#")
                    ) {
                        "#[已由订阅规则取代] $line"
                    } else {
                        line
                    }
                }
                conf.writeText(migrated)
                AppState.log("配置迁移：内置 adlist 规则已停用，改用订阅规则")
            }

            // 2) 挂上 conf-file：订阅规则一个文件、补充拦截规则一个文件
            //    补充规则的开关只改文件内容，不改这两行 include，避免反复改用户配置
            ExtraRules.render(ctx)

            val text = conf.readText()
            val wired = text.lines().any { line ->
                val t = line.trim()
                !t.startsWith("#") && t.startsWith("conf-file") && t.contains("rules.generated.conf")
            }
            if (!wired) {
                conf.appendText(
                    "\n# 由 App 自动补充：广告过滤订阅规则（在「设置 → 广告过滤」里维护订阅链接）\n" +
                        "conf-file ${gen.absolutePath}\n"
                )
                AppState.log("配置补全：conf-file → ${gen.absolutePath}")
            }

            val extra = ExtraRules.file(ctx)
            val extraWired = conf.readText().lines().any { line ->
                val t = line.trim()
                !t.startsWith("#") && t.startsWith("conf-file") && t.contains("rules.extra.conf")
            }
            if (!extraWired) {
                conf.appendText(
                    "\n# 由 App 自动补充：订阅里没有的补充拦截规则（设置 → 补充拦截规则 可关）\n" +
                        "conf-file ${extra.absolutePath}\n"
                )
                AppState.log("配置补全：conf-file → ${extra.absolutePath}")
            }
        }
    }

    /** 首次启动写入默认配置；已存在则不动（升级不覆盖用户配置），但会迁移老版本默认值。 */
    fun ensureDefaultConfig(ctx: Context) {
        val target = confFile(ctx)
        if (!(target.isFile && target.length() > 0)) {
            ensureDirs(ctx)
            val template = File(confDir(ctx), "smartdns.conf.default")
            val text = when {
                template.isFile -> template.readText()
                else -> ctx.assets.open("smartdns.conf").bufferedReader().use { it.readText() }
            }
            target.writeText(text.replace("@RUNTIME@", root(ctx).absolutePath))
        }
        migrateKnownDefaults(ctx)
        migrateLatencyAndAudit(ctx)
        migrateGameRule(ctx)
    }

    /**
     * 老版本默认值 → 新默认值的迁移。
     *
     * 升级不覆盖用户配置，所以默认值变了（比如 1.3.6 关掉 dualstack-ip-selection，
     * 不再把 AAAA 抹成 SOA）之后，老用户手上的 conf 还是旧值，必须显式改一行。
     * 只动「和上一版默认值一字不差」的那一行，用户自己改过的配置完全不碰。
     */
    private fun migrateKnownDefaults(ctx: Context) {
        runCatching {
            val f = confFile(ctx)
            if (!f.isFile) return
            val text = f.readText()
            if (!text.contains("dualstack-ip-selection yes")) return
            val patched = text.lines().joinToString("\n") { line ->
                if (line.trim() == "dualstack-ip-selection yes") {
                    "dualstack-ip-selection no   # 1.3.6 起默认关闭：开着会把 v6 较慢的域名 AAAA 抹成 SOA"
                } else {
                    line
                }
            }
            if (patched != text) {
                f.writeText(patched)
                AppState.log("配置迁移：关闭 dualstack-ip-selection（不再抑制 AAAA），需要重载内核生效")
            }
        }
    }

    /**
     * 1.4.2 的默认值迁移：测速只留 tcp:443、响应模式改 first-ping、打开查询审计、
     * 给腾讯系（qq.com）加「不测速 + 不用过期缓存」。
     *
     * 只认「和 1.4.1 默认值一字不差」的行；用户自己写过的配置不动。
     * 这样老用户升级后不用手动改配置，也能拿到新的延迟表现。
     */
    private fun migrateLatencyAndAudit(ctx: Context) {
        val f = confFile(ctx)
        if (!f.isFile) return
        val old = f.readText()
        var changed = false

        val lines = old.lines().map { line ->
            when (line.trim()) {
                "# speed-check-mode ping,tcp:80,tcp:443" -> {
                    changed = true
                    "speed-check-mode tcp:443   # 1.4.2：只测 443，不再白等 ping / tcp:80 两档"
                }

                "response-mode fastest-ip" -> {
                    changed = true
                    "response-mode first-ping   # 1.4.2：第一个测通的 IP 就返回，不等全部候选"
                }

                "# audit-enable yes" -> {
                    changed = true
                    "audit-enable yes"
                }

                "# audit-size 128k" -> {
                    changed = true
                    "audit-size 512k"
                }

                "# audit-num 2" -> {
                    changed = true
                    "audit-num 2"
                }

                "# audit-SOA no" -> {
                    changed = true
                    "audit-SOA yes"
                }

                else -> {
                    if (line.trim().startsWith("# audit-file ")) {
                        changed = true
                        line.trim().removePrefix("# ")
                    } else {
                        line
                    }
                }
            }
        }.toMutableList()

        val hasGameRule = lines.any {
            val t = it.substringBefore('#').trim()
            t.startsWith("domain-rules /qq.com/") ||
                t.startsWith("domain-rules /df.qq.com/") ||
                t.startsWith("domain-rules /tplay.qq.com/")
        }
        if (!hasGameRule) {
            lines += ""
            lines += "# 由 App 补充（1.4.2）：腾讯系（微信/QQ/三角洲行动等手游）跳过测速、不用过期缓存"
            lines += "# 游戏接入服务器用 443 测不准，测偏了会被送到远节点；过期缓存会让客户端卡在「正在连接」"
            lines += "domain-rules /qq.com/ -speed-check-mode none -no-serve-expired"
            changed = true
        }

        if (changed) {
            f.writeText(lines.joinToString("\n"))
            AppState.log(
                "配置迁移：测速 tcp:443、响应 first-ping、开启查询日志、qq.com 跳过测速（需要重载内核生效）"
            )
        }
    }

    /**
     * 1.4.2 用的是宽松的 `/qq.com/`，会连微信、QQ 主域一起跳过测速。
     *
     * 1.4.3 依据真机查询日志收窄到两处：
     *  - `df.qq.com`：三角洲的服务器发现 / 大厅 / 资源 CDN（dscs-prod-*、lobby-prod-b、cdn.df 等）
     *  - `tplay.qq.com`：对局接入（dfm-ws.broker.tplay.qq.com）
     * 只替换「和 1.4.2 一字不差」的那一行，用户自己写过的不碰。
     */
    private fun migrateGameRule(ctx: Context) {
        val f = confFile(ctx)
        if (!f.isFile) return
        val old = f.readText()
        val hadWide = old.contains("domain-rules /qq.com/ -speed-check-mode none -no-serve-expired")

        val keep = mutableListOf<String>()
        var replaced = false
        old.lines().forEach { line ->
            when {
                line.trim() == "domain-rules /qq.com/ -speed-check-mode none -no-serve-expired" -> {
                    if (!replaced) {
                        keep += "domain-rules /df.qq.com/ -speed-check-mode none -no-serve-expired"
                        keep += "domain-rules /tplay.qq.com/ -speed-check-mode none -no-serve-expired"
                        replaced = true
                    }
                }

                // 1.4.2 配套的两行注释一起换掉，别留下「qq.com 全域」的错误说明
                hadWide && line.trim().startsWith("# 由 App 补充（1.4.2）") -> Unit
                hadWide && line.trim().startsWith("# 游戏接入服务器用 443 测不准") -> Unit

                else -> keep += line
            }
        }

        // 去重：1.4.2 迁移 + 1.4.3 迁移连续跑过时，这两行可能被写了两遍
        val seen = HashSet<String>()
        val deduped = keep.filter { line ->
            val t = line.trim()
            if (t.startsWith("domain-rules /df.qq.com/") || t.startsWith("domain-rules /tplay.qq.com/")) {
                seen.add(t)
            } else {
                true
            }
        }

        val next = deduped.joinToString("\n")
        if (next != old) {
            f.writeText(next)
            AppState.log("配置迁移：游戏规则从 /qq.com/ 收窄到 /df.qq.com/ + /tplay.qq.com/（需要重载内核生效）")
        }
    }

    /**
     * 把打包进 APK assets 的 runtime.zip 安装到私有目录。
     * 只在「尚未安装内核」时执行，避免覆盖用户已经更新过的版本。
     */
    fun installBundledAsset(ctx: Context, force: Boolean = false): Boolean {
        if (!force && isInstalled(ctx)) return false
        val tmp = File(ctx.cacheDir, "bundled-runtime.zip")
        return try {
            ctx.assets.open(ASSET_BUNDLE).use { input ->
                tmp.outputStream().use { output -> input.copyTo(output) }
            }
            installZip(ctx, tmp)
        } catch (_: FileNotFoundException) {
            false
        } catch (t: Throwable) {
            AppState.log("内置内核解包失败：${t.message}")
            false
        } finally {
            tmp.delete()
        }
    }

    /**
     * 原子安装一个 runtime 包：
     * 解压到 staging → 备份旧目录 → 换入 → 还原用户配置 → 清理。
     */
    fun installZip(ctx: Context, zip: File): Boolean {
        val root = root(ctx)
        val staging = File(ctx.filesDir, "runtime.staging")
        val backup = File(ctx.filesDir, "runtime.old")

        staging.deleteRecursively()
        backup.deleteRecursively()
        if (!staging.mkdirs()) return false

        try {
            ZipFile(zip).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    val target = File(staging, entry.name)
                    // 防 zip slip
                    if (!target.canonicalPath.startsWith(staging.canonicalPath + File.separator)) continue
                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        zf.getInputStream(entry).use { input ->
                            target.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                }
            }
        } catch (t: Throwable) {
            AppState.log("解包失败：${t.message}")
            staging.deleteRecursively()
            return false
        }

        // 兼容两种打包方式：带 runtime/ 前缀，或不带前缀
        val base = File(staging, "runtime").takeIf { it.isDirectory } ?: staging
        if (!File(base, "bin/smartdns").isFile) {
            AppState.log("内核包结构不正确：缺少 bin/smartdns")
            staging.deleteRecursively()
            return false
        }

        // 换内核包之前先看架构：包里是 x86_64、手机是 arm64 的话，
        // 装上去只会得到一个「执行不了的内核」，宁可保持现状。
        val machine = elfMachine(File(base, "bin/smartdns"))
        val want = expectedMachine()
        if (machine == 0) {
            AppState.log("内核包里的 bin/smartdns 不是有效的 ELF 文件，已取消安装")
            staging.deleteRecursively()
            return false
        }
        if (want != 0 && machine != want) {
            AppState.log(
                "内核包架构不匹配（包内 0x%02x，设备 0x%02x），已取消安装；请用对应 ABI 的内核包"
                    .format(machine, want)
            )
            staging.deleteRecursively()
            return false
        }

        val userConf = confFile(ctx).takeIf { it.isFile }?.readText()

        var movedOld = false
        if (root.exists()) {
            movedOld = root.renameTo(backup)
            if (!movedOld) {
                // 极少数情况下 rename 失败（目录被占用），退化为逐项覆盖
                AppState.log("旧内核目录无法改名，改为覆盖安装")
            }
        }

        val installed = if (movedOld || !root.exists()) {
            base.renameTo(root) || copyRecursively(base, root)
        } else {
            copyRecursively(base, root)
        }

        if (!installed) {
            if (movedOld) backup.renameTo(root)
            staging.deleteRecursively()
            return false
        }

        ensureDirs(ctx)
        makeExecutable(bin(ctx))

        if (userConf != null) {
            confFile(ctx).writeText(userConf)
        } else {
            ensureDefaultConfig(ctx)
        }

        backup.deleteRecursively()
        staging.deleteRecursively()
        AppState.runtimeVersion.value = version(ctx)
        AppState.log("内核安装完成：${version(ctx).ifBlank { "未知版本" }}")
        return true
    }

    private fun copyRecursively(from: File, to: File): Boolean {
        to.mkdirs()
        val children = from.listFiles() ?: return false
        for (child in children) {
            val dest = File(to, child.name)
            val ok = if (child.isDirectory) copyRecursively(child, dest) else {
                runCatching { child.inputStream().use { i -> dest.outputStream().use { o -> i.copyTo(o) } } }.isSuccess
            }
            if (!ok) return false
        }
        return true
    }

    /** 读 ELF 头里的 e_machine；不是 ELF 返回 0 */
    private fun elfMachine(file: File): Int {
        val head = ByteArray(20)
        val n = runCatching { file.inputStream().use { it.read(head) } }.getOrDefault(0)
        if (n < 20) return 0
        val isElf = head[0] == 0x7F.toByte() && head[1] == 'E'.code.toByte() &&
            head[2] == 'L'.code.toByte() && head[3] == 'F'.code.toByte()
        if (!isElf) return 0
        return (head[18].toInt() and 0xFF) or ((head[19].toInt() and 0xFF) shl 8)
    }

    private fun makeExecutable(file: File) {
        if (!file.isFile) return
        file.setExecutable(true, false)
        runCatching { Os.chmod(file.absolutePath, 493) } // 0755
    }
}