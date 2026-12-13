package io.smartdns.android.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.smartdns.android.core.AdListUpdater
import io.smartdns.android.core.AppState
import io.smartdns.android.core.Prefs
import io.smartdns.android.core.QueryLog
import io.smartdns.android.core.RuntimeConfig
import io.smartdns.android.core.RuntimeConfigReader
import io.smartdns.android.core.RuntimeInstaller
import io.smartdns.android.core.SmartDnsService
import io.smartdns.android.update.KernelInstaller
import io.smartdns.android.vpn.DnsVpnService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    onRequestVpn: () -> Unit,
    onOpenWebUi: () -> Unit
) {
    val context = LocalContext.current
    val engineRunning by AppState.engineRunning.collectAsState()
    val vpnRunning by AppState.vpnRunning.collectAsState()
    val version by AppState.runtimeVersion.collectAsState()
    val logs by AppState.logs.collectAsState()

    // 首页展示的地址/端口全部来自 conf/smartdns.conf，内核重启或版本变化时重新读一次
    val cfg = remember(engineRunning, version) { RuntimeConfigReader.read(context) }

    var tab by remember { mutableIntStateOf(0) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("SmartDNS") },
                actions = {
                    TextButton(onClick = onOpenWebUi) { Text("控制台") }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
        ) {
            StatusHeader(engineRunning, vpnRunning, version)

            TabRow(selectedTabIndex = tab) {
                val titles = listOf("首页", "配置", "查询", "日志", "设置")
                titles.forEachIndexed { index, title ->
                    Tab(
                        selected = tab == index,
                        onClick = { tab = index },
                        text = { Text(title) }
                    )
                }
            }

            when (tab) {
                0 -> HomeTab(
                    engineRunning = engineRunning,
                    vpnRunning = vpnRunning,
                    version = version,
                    cfg = cfg,
                    installed = RuntimeInstaller.isInstalled(context),
                    onStart = { SmartDnsService.start(context) },
                    onStop = { SmartDnsService.stop(context) },
                    onRestart = { SmartDnsService.restart(context) },
                    onToggleVpn = {
                        if (vpnRunning) {
                            DnsVpnService.stop(context)
                        } else {
                            if (!engineRunning) SmartDnsService.start(context)
                            onRequestVpn()
                        }
                    },
                    onOpenWebUi = onOpenWebUi,
                    onGoSettings = { tab = 4 }
                )

                1 -> ConfigTab()
                2 -> QueryLogTab()
                3 -> LogTab(logs)
                else -> SettingsTab(onOpenWebUi = onOpenWebUi)
            }
        }
    }
}

@Composable
private fun StatusHeader(engine: Boolean, vpn: Boolean, version: String) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StatusDot(engine)
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (engine) "内核运行中" else "内核已停止",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Spacer(Modifier.width(12.dp))
            StatusDot(vpn)
            Spacer(Modifier.width(8.dp))
            Text(
                text = if (vpn) "DNS 已接管" else "未接管",
                style = MaterialTheme.typography.bodyMedium
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = version.ifBlank { "无内核" },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun StatusDot(active: Boolean) {
    Surface(
        modifier = Modifier.size(9.dp),
        shape = MaterialTheme.shapes.small,
        color = if (active) Color(0xFF2E9E4F) else MaterialTheme.colorScheme.outline
    ) {}
}

@Composable
private fun HomeTab(
    engineRunning: Boolean,
    vpnRunning: Boolean,
    version: String,
    cfg: RuntimeConfig,
    installed: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onToggleVpn: () -> Unit,
    onOpenWebUi: () -> Unit,
    onGoSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("运行状态", style = MaterialTheme.typography.titleMedium)
                InfoRow("内核版本", version.ifBlank { "未安装" })
                InfoRow("内核进程", if (engineRunning) "运行中" else "已停止")
                InfoRow("DNS 接管", if (vpnRunning) "已接管（仅 DNS）" else "未接管")
                InfoRow("监听地址", cfg.bindDisplay)
                InfoRow("控制台", cfg.uiDisplay)
            }
        }

        if (!installed) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("还没有安装内核", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "内核由 CI 从上游 pymumu/smartdns 编译，可在「设置」里填入更新源后一键下载。",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = onGoSettings) { Text("去设置") }
                }
            }
        }

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("内核", style = MaterialTheme.typography.titleMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onStart, enabled = !engineRunning && installed) { Text("启动") }
                    OutlinedButton(onClick = onStop, enabled = engineRunning) { Text("停止") }
                    OutlinedButton(onClick = onRestart, enabled = engineRunning) { Text("重载配置") }
                }
                HorizontalDivider()
                Text("DNS 接管", style = MaterialTheme.typography.titleMedium)
                Text(
                    "用系统 VPN 通道把设备上所有 53 端口查询导入本机 smartdns，其余流量直连，不改变访问速度。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onToggleVpn,
                        colors = if (vpnRunning) {
                            ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        } else {
                            ButtonDefaults.buttonColors()
                        }
                    ) { Text(if (vpnRunning) "关闭 DNS 接管" else "开启 DNS 接管") }
                }
                HorizontalDivider()
                OutlinedButton(onClick = onOpenWebUi, modifier = Modifier.fillMaxWidth()) {
                    Text("打开 WebUI 控制台（与 OpenWrt 一致）")
                }
            }
        }

        Text(
            "小提示：系统「私人 DNS」若设为「指定主机名」会绕过本接管，请改为「自动」或「关闭」。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ConfigTab() {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var loaded by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        text = runCatching { RuntimeInstaller.confFile(context).readText() }.getOrDefault("")
        loaded = true
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            // 键盘弹出时把内容顶上去，别让「保存并重载」按钮被输入法挡住
            .imePadding()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            "conf/smartdns.conf · 语法与 OpenWrt 相同",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = text,
            onValueChange = {
                text = it
                message = ""
            },
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
            enabled = loaded
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val ok = runCatching {
                        RuntimeInstaller.confFile(context).writeText(text)
                        true
                    }.getOrDefault(false)
                    if (ok) {
                        SmartDnsService.restart(context)
                        message = "已保存，内核正在重载"
                        AppState.log("用户保存了配置，触发重载")
                    } else {
                        message = "保存失败"
                    }
                },
                enabled = loaded
            ) { Text("保存并重载") }

            OutlinedButton(
                onClick = {
                    val tpl = runCatching {
                        context.assets.open("smartdns.conf").bufferedReader().use { it.readText() }
                            .replace("@RUNTIME@", RuntimeInstaller.root(context).absolutePath)
                    }.getOrDefault("")
                    text = tpl
                    message = "已载入默认配置（尚未保存）"
                }
            ) { Text("恢复默认") }
        }
        if (message.isNotBlank()) {
            Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun QueryLogTab() {
    val context = LocalContext.current
    var entries by remember { mutableStateOf<List<QueryLog.Entry>>(emptyList()) }
    var filter by remember { mutableStateOf("") }
    var hasLog by remember { mutableStateOf(false) }
    var tick by remember { mutableIntStateOf(0) }
    var auto by remember { mutableStateOf(true) }

    LaunchedEffect(tick) {
        val r = withContext(Dispatchers.IO) { QueryLog.read(context, 400) }
        val any = withContext(Dispatchers.IO) { QueryLog.available(context) }
        entries = r
        hasLog = any
    }

    LaunchedEffect(auto) {
        if (!auto) return@LaunchedEffect
        while (true) {
            delay(3000)
            tick++
        }
    }

    val shown = remember(entries, filter) {
        val q = filter.trim().lowercase()
        if (q.isEmpty()) entries
        else entries.filter {
            it.domain.lowercase().contains(q) || it.client.contains(q) || it.result.lowercase().contains(q)
        }
    }

    val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
    fun copy(text: String, tip: String) {
        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("smartdns-query", text))
        android.widget.Toast.makeText(context, tip, android.widget.Toast.LENGTH_SHORT).show()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("DNS 查询记录", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { auto = !auto }) { Text(if (auto) "自动刷新" else "已暂停") }
            TextButton(onClick = { tick++ }) { Text("刷新") }
            TextButton(
                onClick = {
                    if (shown.isEmpty()) {
                        android.widget.Toast.makeText(context, "没有可复制的记录", android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        copy(shown.joinToString("\n") { queryLine(it) }, "已复制 ${shown.size} 条（点单条可只复制那条）")
                    }
                }
            ) { Text("复制") }
        }

        OutlinedTextField(
            value = filter,
            onValueChange = { filter = it },
            label = { Text("过滤：域名 / 客户端 IP / 结果") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp)
        )

        if (!hasLog) {
            Text(
                "还没有查询记录。先确认内核在运行，然后用一下网络（刷个网页、进一局游戏），几秒内就会出现。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }

        LazyColumn(modifier = Modifier.weight(1f)) {
            items(shown) { e ->
                Text(
                    text = queryLine(e),
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                    color = if (e.soa) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { copy(queryLine(e), "已复制这一条") }
                        .padding(vertical = 1.dp)
                )
            }
        }

        Text(
            "共 ${shown.size} 条，新的在最上面。点「复制」复制当前列表，点单条只复制那一条。" +
                "SOA = 内核直接合成空应答：可能命中了拦截规则，也可能该域名本来就没有这种记录（AAAA 最常见）。",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/** 查询页一行文本，界面显示和复制到剪贴板用同一份格式。 */
private fun queryLine(e: QueryLog.Entry): String =
    "${e.time}  ${e.client}  ${e.domain}  ${e.qtype}  ${e.cost}ms  " + if (e.soa) "SOA" else e.result

@Composable
private fun LogTab(logs: List<String>) {
    val listState = rememberLazyListState()

    LaunchedEffect(logs.size) {
        if (logs.isNotEmpty()) listState.animateScrollToItem(logs.lastIndex)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("内核日志", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { AppState.clearLogs() }) { Text("清空") }
        }
        LazyColumn(state = listState, modifier = Modifier.weight(1f)) {
            items(logs) { line ->
                Text(
                    text = line,
                    style = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 11.sp),
                    modifier = Modifier.padding(vertical = 1.dp)
                )
            }
        }
        Text(
            "完整日志：files/runtime/log/smartdns.log",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun SettingsTab(onOpenWebUi: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()

    var autoStart by remember { mutableStateOf(prefs.autoStart) }
    var allowBypass by remember { mutableStateOf(prefs.allowBypass) }
    var manifestUrl by remember { mutableStateOf(prefs.manifestUrl) }
    var updateState by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var version by remember { mutableStateOf(RuntimeInstaller.version(context)) }

    var adUrls by remember { mutableStateOf(prefs.adUrls) }
    var adState by remember { mutableStateOf("") }
    var adBusy by remember { mutableStateOf(false) }
    var adBlock by remember { mutableStateOf(prefs.adBlock) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("内核与更新", style = MaterialTheme.typography.titleMedium)
        InfoRow("当前内核", version.ifBlank { "未安装" })
        InfoRow("设备 ABI", io.smartdns.android.update.Updater.currentAbi())

        OutlinedTextField(
            value = manifestUrl,
            onValueChange = {
                manifestUrl = it
                prefs.manifestUrl = it
            },
            label = { Text("内核更新源 manifest.json") },
            modifier = Modifier.fillMaxWidth(),
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
            singleLine = false,
            maxLines = 3
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = {
                    if (busy) return@Button
                    busy = true
                    scope.launch {
                        updateState = "准备中…"
                        val result = KernelInstaller.update(context, manifestUrl) { p -> updateState = p }
                        updateState = result
                        version = RuntimeInstaller.version(context)
                        busy = false
                    }
                },
                enabled = !busy
            ) { Text(if (busy) "处理中…" else "检查并更新内核") }

            if (busy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        }
        if (updateState.isNotBlank()) {
            Text(updateState, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }

        HorizontalDivider()

        Text("广告过滤（订阅）", style = MaterialTheme.typography.titleMedium)

        SwitchRow(
            title = if (adBlock) "广告过滤：已开启" else "广告过滤：已关闭",
            hint = "默认关闭。关着的时候内核一条广告域名都不拦，订阅清单留在手机上但不生效；" +
                "打开后重新载入内核即可开始拦截。拦截可能误伤正常网页，自己决定要不要开。",
            checked = adBlock
        ) { on ->
            adBlock = on
            prefs.adBlock = on
            scope.launch {
                withContext(Dispatchers.IO) { RuntimeInstaller.ensureRuleInclude(context) }
                if (AppState.engineRunning.value) {
                    SmartDnsService.restart(context)
                    adState = if (on) "广告过滤已开启，内核正在重载" else "广告过滤已关闭，内核正在重载"
                } else {
                    adState = if (on) "广告过滤已开启（内核未运行，下次启动生效）" else "广告过滤已关闭"
                }
            }
        }

        Text(
            "一行一个订阅链接，和 AdGuard 一样直接贴规则地址即可。" +
                "支持 smartdns 的 address /域名/#、hosts、AdGuard 语法和纯域名清单；" +
                "更新后自动重载内核。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        OutlinedTextField(
            value = adUrls,
            onValueChange = {
                adUrls = it
                prefs.adUrls = it
            },
            label = { Text("订阅链接") },
            modifier = Modifier.fillMaxWidth(),
            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
            minLines = 3,
            maxLines = 6
        )

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(
                onClick = {
                    if (adBusy) return@Button
                    adBusy = true
                    scope.launch {
                        adState = "准备中…"
                        val r = withContext(Dispatchers.IO) {
                            AdListUpdater.update(context) { p -> adState = p }
                        }
                        adState = r.message
                        if (r.ok && AppState.engineRunning.value) {
                            SmartDnsService.restart(context)
                            adState = r.message + "，内核已重载"
                        }
                        adBusy = false
                    }
                },
                enabled = !adBusy
            ) { Text(if (adBusy) "更新中…" else "立即更新规则") }

            OutlinedButton(
                onClick = {
                    adUrls = AdListUpdater.DEFAULT_URL
                    prefs.adUrls = adUrls
                    adState = "已恢复默认订阅（点「立即更新规则」生效）"
                }
            ) { Text("恢复默认") }

            if (adBusy) CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        }

        val last = prefs.adLastUpdate
        var ruleCount by remember { mutableIntStateOf(-1) }
        LaunchedEffect(adState, last) {
            ruleCount = withContext(Dispatchers.IO) { AdListUpdater.domainCount(context) }
        }
        if (ruleCount >= 0) {
            Text(
                when {
                    !adBlock -> "当前未拦截广告（开关关着，规则文件留着，打开即生效）"
                    ruleCount > 0 -> "当前生效规则：$ruleCount 条域名"
                    else -> "当前生效规则：0 条（规则未加载，点「立即更新规则」重下）"
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (adBlock && ruleCount == 0) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (last > 0) {
            val stamp = remember(last) {
                java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA).format(java.util.Date(last))
            }
            Text(
                "上次更新：$stamp",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        val shown = adState.ifBlank { prefs.adLastResult }
        if (shown.isNotBlank()) {
            Text(shown, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        }

        HorizontalDivider()

        Text("启动与接管", style = MaterialTheme.typography.titleMedium)
        SwitchRow(
            title = "开机自动启动内核",
            hint = "默认关闭。打开后只影响手机重启；App 被打开时不会自己启动内核，点过「停止」也不会自己恢复。",
            checked = autoStart
        ) {
            autoStart = it
            prefs.autoStart = it
        }
        SwitchRow(
            title = "允许应用绕过 VPN",
            hint = "默认关闭。打开后系统允许其他应用不经过本 VPN，用于和别的 VPN、企业内网共存；一般场景保持关闭，DNS 接管更彻底。",
            checked = allowBypass
        ) {
            allowBypass = it
            prefs.allowBypass = it
        }

        HorizontalDivider()
        OutlinedButton(onClick = onOpenWebUi, modifier = Modifier.fillMaxWidth()) {
            Text("打开 WebUI 控制台")
        }

        Text(
            "更新原理：本机不编译 smartdns。CI 每天检查上游 pymumu/smartdns 的新 tag，" +
                "用 NDK 交叉编译出 bin + lib + www 打包成 runtime.zip，App 只负责下载、校验、替换。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        HorizontalDivider()
        Text("关于", style = MaterialTheme.typography.titleMedium)
        InfoRow("App 版本", remember { appVersion(context) })
        Text(
            "本应用是 smartdns 的 Android 外壳：内核、Dashboard 前端均来自上游，遵循 GPLv3。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun appVersion(ctx: android.content.Context): String =
    runCatching {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        "${pi.versionName} (${pi.longVersionCode})"
    }.getOrDefault("未知")

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(
                hint,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}