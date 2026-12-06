package com.quarksave.app.ui

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.quarksave.app.QuarkApi
import com.quarksave.app.GuestDownloader
import com.quarksave.app.DownloadStore
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PREFS = "quark_save"
private const val KEY_COOKIE = "cookie"
private const val KEY_PATH = "savepath"

object Prefs {
    fun cookie(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_COOKIE, "") ?: ""
    fun savepath(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PATH, "") ?: ""
    fun setCookie(c: Context, v: String) =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_COOKIE, v).apply()
    fun setPath(c: Context, v: String) =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PATH, v).apply()
}

private fun fmtBytes(n: Long): String {
    if (n <= 0) return "0 B"
    if (n >= 1073741824L) return String.format(java.util.Locale.US, "%.2f GB", n / 1073741824.0)
    if (n >= 1048576L) return String.format(java.util.Locale.US, "%.1f MB", n / 1048576.0)
    if (n >= 1024L) return String.format(java.util.Locale.US, "%.0f KB", n / 1024.0)
    return "$n B"
}

/** 从一坨文字里提取所有夸克分享链接，兼容用户复制的长文案（含口令/宣传语）。
 * 只收 URL 合法字符（字母数字 ?&=./#%_-），避免贪婪吞掉后面的中文标点/文字。
 * 若同一行里有“提取码：abcd / 密码 abcd”这类文字，自动拼成 链接?pwd=abcd。 */
fun extractQuarkLinks(text: String): List<String> {
    val pat = java.util.regex.Pattern.compile("https?://(?:pan|drive)\\.quark\\.cn/s/[A-Za-z0-9]+[A-Za-z0-9?&=./#%_-]*")
    val hasPwd = java.util.regex.Pattern.compile("[?&#]pwd=")
    // 只有一条链接时，整段文案都可以用来找提取码（码常被单独放在下一行）
    var linkCount = 0
    val counter = pat.matcher(text)
    while (counter.find()) linkCount++
    val m = pat.matcher(text)
    val out = mutableListOf<String>()
    while (m.find()) {
        var u = m.group().trimEnd('.', '，', '。', '！', '；', '、')
        if (u.isEmpty()) continue
        // 链接本身没带提取码时，附近文案里找“提取码：xxxx / 密码 xxxx / 口令 xxxx”
        if (!hasPwd.matcher(u).find()) {
            val scope: String = if (linkCount <= 1) text else {
                val lineStart = text.lastIndexOf('\n', m.start()).let { if (it < 0) 0 else it + 1 }
                var lineEnd = text.indexOf('\n', m.end())
                if (lineEnd < 0) lineEnd = text.length
                // 再多看一行，兼容“链接\n提取码: xxxx”换行写法
                val nextEnd = text.indexOf('\n', lineEnd + 1)
                val scopeEnd = if (nextEnd < 0) text.length else nextEnd
                text.substring(minOf(lineStart, m.start()), maxOf(scopeEnd, m.end()))
            }
            val code = QuarkApi.findPasscode(scope)
            if (code.isNotEmpty()) {
                u = u + (if (u.contains("?")) "&" else "?") + "pwd=" + code
            }
        }
        if (u.isNotEmpty()) out.add(u)
    }
    return out
}

/** 用户补填提取码后，把 pwd=xxxx 写回输入框里同一分享码的那一行，下次不再追问 */
fun attachPasscodeToLine(text: String, pwdId: String, code: String): String {
    if (code.isEmpty()) return text
    val hasPwd = java.util.regex.Pattern.compile("[?&#]pwd=|提取码|提取碼|密码|密碼|口令")
    return text.split("\n").joinToString("\n") { line ->
        val t = line.trim()
        if (t.isEmpty()) return@joinToString line
        val id = try { QuarkApi.extractUrl(t)[0] } catch (_: Exception) { null }
        if (id != null && id == pwdId && !hasPwd.matcher(t).find()) {
            val joined = t + (if (t.contains("?")) "&" else "?") + "pwd=" + code
            line.replace(t, joined)
        } else line
    }
}

/** 一次待填提取码的请求（后台线程阻塞等待 UI 结果） */
class PasscodePrompt(val link: String, val pwdId: String, val message: String) {
    val latch = java.util.concurrent.CountDownLatch(1)
    @Volatile var result: String? = null
    fun finish(code: String?) { result = code; latch.countDown() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuarkSaveApp() {
    val nav = rememberNavController()
    NavHost(
        navController = nav,
        startDestination = "home",
        enterTransition = {
            androidx.compose.animation.slideInHorizontally(
                initialOffsetX = { it },
                animationSpec = androidx.compose.animation.core.tween(300)
            )
        },
        exitTransition = {
            androidx.compose.animation.slideOutHorizontally(
                targetOffsetX = { -it / 3 },
                animationSpec = androidx.compose.animation.core.tween(300)
            )
        },
        popEnterTransition = {
            androidx.compose.animation.slideInHorizontally(
                initialOffsetX = { -it / 3 },
                animationSpec = androidx.compose.animation.core.tween(300)
            )
        },
        popExitTransition = {
            androidx.compose.animation.slideOutHorizontally(
                targetOffsetX = { it },
                animationSpec = androidx.compose.animation.core.tween(300)
            )
        }
    ) {
        composable("home") {
            HomeScreen(onOpenSettings = { nav.navigate("settings") })
        }
        composable("settings") {
            SettingsScreen(onBack = { nav.popBackStack() }, onLogin = {})
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpenSettings: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var links by remember { mutableStateOf(TextFieldValue("")) }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var showProgress by remember { mutableStateOf(false) }
    val logText = remember { StringBuilder() }
    var log by remember { mutableStateOf("") }
    // 提取码弹窗：转存线程阻塞等待用户输入
    var passcodeReq by remember { mutableStateOf<PasscodePrompt?>(null) }
    val mainHandler = remember { android.os.Handler(android.os.Looper.getMainLooper()) }

    // ===== 免登录直接下载状态 =====
    var dlParsing by remember { mutableStateOf(false) }
    var dlRunning by remember { mutableStateOf(false) }
    var dlCancel by remember { mutableStateOf(false) }
    var dlProgress by remember { mutableStateOf(0f) }
    var dlStatus by remember { mutableStateOf("") }
    var dlCandidates by remember { mutableStateOf<List<GuestDownloader.ShareFile>>(emptyList()) }
    var showDlPicker by remember { mutableStateOf(false) }
    var dlSelected by remember { mutableStateOf<Set<Int>>(emptySet()) }
    var dlTargets by remember { mutableStateOf<List<GuestDownloader.ShareFile>>(emptyList()) }
    var dlIndex by remember { mutableStateOf(0) }
    var dlPaused by remember { mutableStateOf(false) }

    // 去重追加工具：按行去重（同样分享码视为重复）；粘贴的长文案会自动提取其中的所有夸克链接
    fun appendDedup(current: String, addition: String): Pair<String, Int> {
        val extracted = extractQuarkLinks(addition).ifEmpty { addition.split("\n").map { it.trim() }.filter { it.isNotEmpty() } }
        val curLines = current.split("\n").map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
        val curSet = curLines.toSet()
        // 用 pwd_id 去重：同一分享不同URL形式视为同一链接
        fun pid(s: String): String? = try { com.quarksave.app.QuarkApi.extractUrl(s)[0] } catch (_: Exception) { null }
        val curPids = curLines.mapNotNull { pid(it) }.toSet()
        val newLines = extracted.map { it.trim() }.filter { it.isNotEmpty() }.filterNot { line ->
            if (curSet.contains(line)) return@filterNot true
            val p = pid(line)
            p != null && curPids.contains(p)
        }.distinct()
        if (newLines.isEmpty()) return Pair(current, 0)
        val merged = (curLines + newLines).joinToString("\n")
        return Pair(merged, newLines.size)
    }

    // ===== 免登录下载：解析链接 → 列文件 → 选择 → 下载 =====
    fun doDownload(files: List<GuestDownloader.ShareFile>, startIndex: Int) {
        if (files.isEmpty() || startIndex >= files.size) return
        dlRunning = true
        dlCancel = false
        dlPaused = false
        dlTargets = files
        dlIndex = startIndex
        Thread {
            var doneCount = startIndex
            val total = files.size
            val gd = GuestDownloader()
            gd.setLog { line -> mainHandler.post { dlStatus = line } }
            var i = startIndex
            while (i < files.size) {
                if (dlCancel || dlPaused) break
                val f = files[i]
                try {
                    mainHandler.post { dlStatus = "【${i + 1}/$total】${f.path} 取直链…" }
                    val du = gd.directUrl(f)
                    if (du == null) {
                        mainHandler.post { dlStatus = "【${i + 1}/$total】${f.path} 直链获取失败，跳过" }
                        i++; mainHandler.post { dlIndex = i }; continue
                    }
                    val temp = DownloadStore.newTempFile(context, f.path)
                    val base = doneCount.toFloat() / total
                    gd.download(du, temp, f.size, 8, object : GuestDownloader.Progress {
                        override fun onProgress(done: Long, totalBytes: Long) {
                            val frac = if (totalBytes > 0) done.toFloat() / totalBytes else 0f
                            mainHandler.post {
                                dlProgress = (base + frac / total).coerceIn(0f, 1f)
                                dlStatus = "【${i + 1}/$total】${f.path}  ${fmtBytes(done)} / ${fmtBytes(totalBytes)}"
                            }
                        }
                        override fun isCancelled(): Boolean = dlCancel
                        override fun isPaused(): Boolean = dlPaused
                    })
                    val path = DownloadStore.publish(context, temp, f.path)
                    temp.delete()
                    doneCount++
                    i++
                    mainHandler.post {
                        dlIndex = i
                        dlProgress = doneCount.toFloat() / total
                        dlStatus = "【$i/$total】已保存：$path"
                    }
                } catch (e: GuestDownloader.PausedException) {
                    mainHandler.post { dlIndex = i; dlStatus = "已暂停（${i + 1}/$total）${f.path}" }
                    break
                } catch (e: Exception) {
                    mainHandler.post { dlStatus = "【${i + 1}/$total】${f.path} 失败：${e.message}" }
                    i++; mainHandler.post { dlIndex = i }
                }
            }
            mainHandler.post {
                dlRunning = false
                if (dlCancel) {
                    dlStatus = "已取消"
                    try {
                        if (dlIndex < files.size) {
                            val tf = DownloadStore.newTempFile(context, files[dlIndex].path)
                            tf.delete()
                            java.io.File(tf.path + ".state").delete()
                        }
                    } catch (_: Exception) { }
                } else if (dlPaused) {
                    // 保持暂停状态，保留 .part + .state 供继续
                } else {
                    dlProgress = 1f
                    dlStatus = "下载完成：$doneCount/$total"
                }
                android.widget.Toast.makeText(context, dlStatus, android.widget.Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    fun startDlFlow() {
        val text = links.text.trim()
        if (text.isEmpty()) {
            android.widget.Toast.makeText(context, "请粘贴分享链接", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        // 提取夸克 + UC 分享链接（兼容长文案）
        val urls = mutableListOf<String>()
        val pat = java.util.regex.Pattern.compile("https?://(?:pan\\.quark\\.cn|drive\\.uc\\.cn|fast\\.uc\\.cn)/s/[0-9A-Za-z]+(?:[?#][0-9A-Za-z_=&%.+\\-]*)?")
        val mm = pat.matcher(text)
        while (mm.find()) urls.add(mm.group())
        val finalUrls = if (urls.isNotEmpty()) urls else text.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
        dlParsing = true
        dlStatus = "解析中…"
        Thread {
            val all = mutableListOf<GuestDownloader.ShareFile>()
            var lastErr = ""
            for (u in finalUrls) {
                try {
                    val gd = GuestDownloader()
                    all.addAll(gd.listFiles(u, GuestDownloader.passcodeOf(u)))
                } catch (e: Exception) {
                    lastErr = e.message ?: ""
                }
            }
            mainHandler.post {
                dlParsing = false
                if (all.isEmpty()) {
                    dlStatus = if (lastErr.isNotEmpty()) "解析失败：$lastErr" else "没有解析到文件"
                    android.widget.Toast.makeText(context, dlStatus, android.widget.Toast.LENGTH_LONG).show()
                } else if (all.size == 1) {
                    doDownload(all, 0)
                } else {
                    dlCandidates = all
                    dlSelected = all.indices.toSet()
                    showDlPicker = true
                }
            }
        }.start()
    }

    // 消费来自 Deep Link / 扫码的待填充链接（监听状态变化，回到前台也生效）
    val incomingLinkState = LinkState.incoming
    LaunchedEffect(incomingLinkState.value) {
        val incoming = LinkState.consume()
        if (incoming != null && incoming.isNotBlank()) {
            val (merged, added) = appendDedup(links.text, incoming)
            if (added == 0) {
                android.widget.Toast.makeText(context, "链接已在列表中，已去重", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                links = TextFieldValue(merged)
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("夸克自动转存", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { /* 扫码入口放在输入区 */ onOpenSettings() }) {
                        Icon(Icons.Filled.Settings, contentDescription = "设置")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.Top
        ) {
            Spacer(Modifier.height(8.dp))
            Text("粘贴分享链接", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(
                "每行一个，转存到你的夸克网盘",
                fontSize = 12.sp,
                color = Color(0xFF8A93A0),
                modifier = Modifier.padding(top = 3.dp)
            )

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(Modifier.padding(14.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("分享链接", fontSize = 11.sp, color = Color(0xFF8A93A0), modifier = Modifier.weight(1f))
                        // 从剪贴板粘贴（带去重）
                        TextButton(onClick = {
                            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            val clip = cm.primaryClip
                            if (clip != null && clip.itemCount > 0) {
                                val pasted = clip.getItemAt(0).coerceToText(context).toString().trim()
                                if (pasted.isNotEmpty()) {
                                    val (merged, added) = appendDedup(links.text, pasted)
                                    if (added == 0) {
                                        android.widget.Toast.makeText(context, "链接已在列表中，已去重", android.widget.Toast.LENGTH_SHORT).show()
                                    } else {
                                        links = TextFieldValue(merged)
                                        android.widget.Toast.makeText(context, "已填入 $added 个新链接", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                } else {
                                    android.widget.Toast.makeText(context, "剪贴板为空", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            } else {
                                android.widget.Toast.makeText(context, "剪贴板为空", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }) {
                            Text("粘贴", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        }
                        // 扫码按钮
                        TextButton(onClick = {
                            context.startActivity(android.content.Intent(context, com.quarksave.app.ScanActivity::class.java))
                        }) {
                            Text("扫码", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    OutlinedTextField(
                        value = links,
                        onValueChange = { links = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp),
                        placeholder = { Text("粘贴夸克网盘分享链接，每行一个", fontSize = 13.sp) },
                        minLines = 3, maxLines = 7,
                        shape = RoundedCornerShape(13.dp)
                    )
                    Text(
                        "在微信/浏览器长按复制分享链接，或扫二维码，点「粘贴」/「扫码」填入",
                        fontSize = 10.sp, color = Color(0xFF8A93A0), modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }

            // 转存进度（默认隐藏，有任务才显示）
            if (showProgress) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("转存进度", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        LinearProgressIndicator(
                            progress = progress,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .height(6.dp)
                        )
                        Text(log, fontSize = 11.sp, color = Color(0xFF8A93A0),
                            modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }

            Button(
                onClick = {
                    val cookie = Prefs.cookie(context)
                    if (cookie.isEmpty()) { android.widget.Toast.makeText(context, "请先在设置里登录夸克账号", android.widget.Toast.LENGTH_SHORT).show(); return@Button }
                    val savepath = Prefs.savepath(context)
                    val text = links.text.trim()
                    if (text.isEmpty()) { android.widget.Toast.makeText(context, "请粘贴分享链接", android.widget.Toast.LENGTH_SHORT).show(); return@Button }
                    startTransfer(context, text, savepath, running, { running = it }, { progress = it }, { showProgress = it }, logText, { log = logText.toString() },
                        onNeedPasscode = { link, pwdId, msg ->
                            val req = PasscodePrompt(link, pwdId, msg)
                            mainHandler.post { passcodeReq = req }
                            // 后台线程阻塞等待弹窗结果（最长 10 分钟，避免卡死）
                            try { req.latch.await(10, java.util.concurrent.TimeUnit.MINUTES) } catch (_: InterruptedException) { }
                            val code = req.result?.trim().orEmpty()
                            if (code.isEmpty()) null else code
                        }
                    ) { done, total ->
                        log = logText.toString()
                        // 不清空输入框：避免误删用户粘贴的长文案中的原文案；去重已在粘贴/提交时处理
                        if (done > 0) {
                            android.widget.Toast.makeText(context, "已转存 $done 个", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                enabled = !running,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
                    .height(48.dp)
            ) {
                Text(if (running) "转存中…" else "开始转存", fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }

            // ===== 免登录直接下载（夸克 / UC，不登录、不转存） =====
            OutlinedButton(
                onClick = { startDlFlow() },
                enabled = !running && !dlRunning && !dlParsing,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .height(46.dp)
            ) {
                Text(
                    when {
                        dlParsing -> "解析中…"
                        dlRunning -> "下载中…"
                        else -> "下载到本地（免登录）"
                    },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            if (dlRunning || dlPaused || dlStatus.isNotEmpty()) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 12.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("下载进度", fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            if (dlRunning && !dlPaused) {
                                TextButton(onClick = { dlPaused = true }) { Text("暂停", fontSize = 12.sp) }
                            }
                            if (dlPaused && !dlRunning) {
                                TextButton(onClick = { dlPaused = false; doDownload(dlTargets, dlIndex) }) {
                                    Text("继续", fontSize = 12.sp)
                                }
                            }
                            if (dlRunning || dlPaused) {
                                TextButton(onClick = {
                                    dlCancel = true
                                    dlPaused = false
                                    if (!dlRunning) {
                                        try {
                                            if (dlIndex < dlTargets.size) {
                                                val tf = DownloadStore.newTempFile(context, dlTargets[dlIndex].path)
                                                tf.delete()
                                                java.io.File(tf.path + ".state").delete()
                                            }
                                        } catch (_: Exception) { }
                                        dlStatus = "已取消"
                                    }
                                }) { Text("取消", fontSize = 12.sp) }
                            }
                        }
                        LinearProgressIndicator(
                            progress = dlProgress,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                                .height(6.dp)
                        )
                        Text(dlStatus, fontSize = 11.sp, color = Color(0xFF8A93A0),
                            modifier = Modifier.padding(top = 8.dp))
                    }
                }
            }
        }
    }

    // ===== 多文件选择弹窗（多个文件时让用户确认全部/指定） =====
    if (showDlPicker) {
        AlertDialog(
            onDismissRequest = { showDlPicker = false },
            title = { Text("选择要下载的文件", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        "共 ${dlCandidates.size} 个文件，勾选后下载到 Download/${DownloadStore.SUBDIR}/：",
                        fontSize = 12.sp, color = Color(0xFF5A6472)
                    )
                    LazyColumn(Modifier.heightIn(max = 360.dp).padding(top = 8.dp)) {
                        itemsIndexed(dlCandidates) { idx, f ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        dlSelected = if (idx in dlSelected) dlSelected - idx else dlSelected + idx
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = idx in dlSelected,
                                    onCheckedChange = { checked ->
                                        dlSelected = if (checked) dlSelected + idx else dlSelected - idx
                                    }
                                )
                                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                                    val dir = f.path.substringBeforeLast('/', "")
                                    if (dir.isNotEmpty()) {
                                        Text("📁 $dir", fontSize = 10.sp, color = Color(0xFF8A93A0), maxLines = 1)
                                    }
                                    Text(f.name, fontSize = 13.sp, maxLines = 1)
                                    Text(
                                        "${fmtBytes(f.size)} · ${if (f.video) "视频" else "文件"} · ${if (f.platform == "uc") "UC" else "夸克"}",
                                        fontSize = 10.sp, color = Color(0xFF8A93A0)
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Row {
                    TextButton(onClick = {
                        val allSelected = dlCandidates.isNotEmpty() && dlSelected.size == dlCandidates.size
                        dlSelected = if (allSelected) emptySet() else dlCandidates.indices.toSet()
                    }) {
                        Text(
                            if (dlCandidates.isNotEmpty() && dlSelected.size == dlCandidates.size) "取消全选" else "全选",
                            fontSize = 13.sp
                        )
                    }
                    TextButton(onClick = {
                        val picked = dlSelected.sorted().map { dlCandidates[it] }
                        showDlPicker = false
                        doDownload(picked, 0)
                    }) {
                        Text("下载选中 (${dlSelected.size})", fontSize = 13.sp)
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showDlPicker = false }) {
                    Text("取消", fontSize = 13.sp)
                }
            }
        )
    }

    // ===== 需要提取码时弹窗（链接没写码 / 码写错了） =====
    passcodeReq?.let { req ->
        var input by remember(req) { mutableStateOf("") }
        val focus = remember(req) { androidx.compose.ui.focus.FocusRequester() }
        LaunchedEffect(req) { focus.requestFocus() }
        AlertDialog(
            onDismissRequest = { req.finish(null); passcodeReq = null },
            title = { Text("该分享需要提取码", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        if (req.message.isBlank() || req.message == "未知错误")
                            "这个分享链接需要提取码才能打开，请输入："
                        else "服务端提示：${req.message}\n请输入提取码：",
                        fontSize = 13.sp, color = Color(0xFF5A6472)
                    )
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .focusRequester(focus),
                        placeholder = { Text("提取码，如 a1b2", fontSize = 13.sp) },
                        shape = RoundedCornerShape(13.dp)
                    )
                    Text(
                        "填对后会自动写回上面的链接，下次不用再输",
                        fontSize = 10.sp, color = Color(0xFF8A93A0), modifier = Modifier.padding(top = 6.dp)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val code = input.trim()
                    if (code.isEmpty()) {
                        android.widget.Toast.makeText(context, "请输入提取码", android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        // 写回输入框对应那一行，避免重复询问
                        links = TextFieldValue(attachPasscodeToLine(links.text, req.pwdId, code))
                        req.finish(code)
                        passcodeReq = null
                    }
                }) { Text("确定", fontSize = 14.sp) }
            },
            dismissButton = {
                TextButton(onClick = { req.finish(null); passcodeReq = null }) {
                    Text("跳过此链接", fontSize = 14.sp)
                }
            }
        )
    }
}

fun startTransfer(
    context: Context,
    links: String,
    savepath: String,
    running: Boolean,
    setRunning: (Boolean) -> Unit,
    setProgress: (Float) -> Unit,
    setShowProgress: (Boolean) -> Unit,
    logText: StringBuilder,
    commitLog: () -> Unit,
    onNeedPasscode: ((link: String, pwdId: String, message: String) -> String?)? = null,
    onComplete: (done: Int, total: Int) -> Unit = { _, _ -> }
) {
    setRunning(true); setShowProgress(true); setProgress(0f)
    logText.setLength(0)
    val cookie = Prefs.cookie(context)
    val api = QuarkApi(cookie)
    api.setLogListener { line ->
        logText.append(line); commitLog()
    }
    // 只提链接：从长文案中提取所有夸克链接，无链接时 fallback 原行
    val extractedForTransfer = extractQuarkLinks(links)
    val raw = if (extractedForTransfer.isNotEmpty()) extractedForTransfer else links.split("\n").map { it.trim() }.filter { it.isNotEmpty() }
    if (extractedForTransfer.isNotEmpty() && extractedForTransfer.size != links.split("\n").map { it.trim() }.filter { it.isNotEmpty() }.size) {
        logText.append("已从长文案提取 ${extractedForTransfer.size} 个链接\n"); commitLog()
    }
    val seenPid = mutableSetOf<String>()
    val seenUrl = mutableSetOf<String>()
    val lines = mutableListOf<String>()
    var dupInInput = 0
    for (s in raw) {
        val pidRaw: String? = try { QuarkApi.extractUrl(s)[0] } catch (_: Exception) { null }
        val pid = pidRaw ?: s
        if (seenUrl.contains(s) || seenPid.contains(pid)) { dupInInput++; continue }
        seenUrl.add(s); seenPid.add(pid)
        lines.add(s)
    }
    if (dupInInput > 0) { logText.append("输入去重：跳过 $dupInInput 个重复链接\n"); commitLog() }
    val total = lines.size
    logText.append("开始转存，共 $total 个链接（${if (savepath.isEmpty()) "根目录" else savepath}）\n"); commitLog()
    // 在后台线程跑，UI 回调切回主线程
    val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
    val t = Thread {
        var done = 0
        var processed = 0
        for ((i, link) in lines.withIndex()) {
            mainHandler.post { logText.append("\n【${i + 1}/$total】$link\n"); commitLog() }
            val ok = try {
                if (onNeedPasscode != null) {
                    api.saveTask(link, savepath) { l, id, msg -> onNeedPasscode.invoke(l, id, msg) }
                } else {
                    api.saveTask(link, savepath)
                }
            } catch (e: Exception) { false }
            if (ok) done++
            processed++
            val p = processed.toFloat() / total
            mainHandler.post { setProgress(p) }
        }
        mainHandler.post { logText.append("\n全部完成：成功 $done / $total\n"); commitLog() }
        mainHandler.post {
            setRunning(false)
            onComplete(done, total)
        }
    }
    t.start()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onBack: () -> Unit, onLogin: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var cookie by remember { mutableStateOf(Prefs.cookie(context)) }
    var path by remember { mutableStateOf(Prefs.savepath(context)) }
    var status by remember { mutableStateOf(if (Prefs.cookie(context).isEmpty()) "未登录" else "已登录") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.Top
        ) {
            // 夸克账号卡片
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("夸克账号", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF8A93A0))
                    Text(status, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                    Text(
                        "Cookie（登录 pan.quark.cn 后 F12 复制）",
                        fontSize = 11.sp, color = Color(0xFF8A93A0), modifier = Modifier.padding(top = 12.dp)
                    )
                    OutlinedTextField(
                        value = cookie,
                        onValueChange = { cookie = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        placeholder = { Text("粘贴 Cookie 覆盖当前账号…", fontSize = 12.sp) },
                        minLines = 2, maxLines = 4,
                        shape = RoundedCornerShape(13.dp)
                    )
                    Button(
                        onClick = {
                            Prefs.setCookie(context, cookie)
                            status = "验证中…"
                            val ck = cookie
                            Thread {
                                try {
                                    val api = QuarkApi(ck)
                                    val nick = api.accountNickname
                                    if (nick != null) {
                                        Prefs.setCookie(context, ck)
                                        status = "已登录：$nick"
                                    } else {
                                        status = "未登录"
                                    }
                                } catch (e: Exception) {
                                    status = "未登录"
                                }
                            }.start()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp)
                            .height(44.dp)
                    ) {
                        Text("登录 / 切换账号", fontSize = 14.sp)
                    }
                }
            }

            // 转存目标卡片
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
            ) {
                Column(Modifier.padding(16.dp)) {
                    Text("转存目标", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color(0xFF8A93A0))
                    Text("目标文件夹", fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                    OutlinedTextField(
                        value = path,
                        onValueChange = { path = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 6.dp),
                        placeholder = { Text("/自动转存（留空=根目录）", fontSize = 14.sp) },
                        singleLine = true,
                        shape = RoundedCornerShape(13.dp)
                    )
                    Text(
                        "留空 = 存到网盘根目录；不存在的文件夹会自动创建",
                        fontSize = 11.sp, color = Color(0xFF8A93A0), modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }

            // 保存设置
            Button(
                onClick = { Prefs.setPath(context, path); android.widget.Toast.makeText(context, "设置已保存", android.widget.Toast.LENGTH_SHORT).show(); onBack() },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp)
                    .height(48.dp)
            ) {
                Text("保存设置", fontSize = 15.sp)
            }
        }
    }
}