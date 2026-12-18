package io.manyu.reader

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import coil3.SingletonImageLoader
import java.io.IOException
import java.time.LocalDateTime
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val screenNames = mapOf(
    "Main" to "主页", "Tools" to "工具", "Search" to "搜索", "History" to "历史",
    "Favorites" to "收藏", "FollowUpdates" to "追更", "Downloads" to "下载",
    "DownloadFolder" to "下载目录", "About" to "关于", "Detail" to "详情",
    "Comments" to "评论", "Reader" to "阅读器",
)
private val errorTypes = setOf(
    "SourceException", "IOException", "SocketTimeoutException", "UnknownHostException", "SSLException",
    "TimeoutException", "IllegalArgumentException", "IllegalStateException", "ImageHttpError",
    "ResponseException", "ResourceNotFoundException", "ParseResponseException", "SessionExpired",
    "JmComicException", "JSONException", "NetworkException", "SocketException", "ConnectException",
)

// Export only known event codes. Never include a free-form exception message, intent or identifier.
internal fun diagnosticEvent(line: String): String? {
    val time = runCatching { LocalDateTime.parse(line.substringBefore(' ')).withNano(0) }.getOrNull() ?: return null
    val event = line.substringAfter(' ', "")
    val value = event.substringAfter(' ', "")
    val detail = when {
        event == "统计写入失败" -> event
        event.startsWith("界面 ") -> "界面 " + (screenNames[value] ?: return null)
        event.startsWith("模式 ") -> "模式 " + (ReaderMode.entries.find { it.name == value }?.title ?: return null)
        event.startsWith("加载失败 ") -> "加载失败 " + (value.takeIf { it in errorTypes } ?: "其他错误")
        else -> return null
    }
    return "$time  $detail"
}

private enum class CacheKind(val title: String) {
    Covers("封面"), Images("阅读图片"), Details("漫画详情"), Searches("搜索结果与标签"),
}

private fun cacheSize(bytes: Long): String = when {
    bytes == 0L -> "0 B"
    bytes < 1024 * 1024 -> String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0)
    else -> String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)
}

private fun ManyuApplication.cacheSummary(): Map<CacheKind, String> {
    val covers = SingletonImageLoader.get(this)
    return mapOf(
        CacheKind.Covers to cacheSize((covers.diskCache?.size ?: 0L) + (covers.memoryCache?.size ?: 0L)),
        CacheKind.Images to cacheSize(diskCache.bytesUsed() + source.imageBytes()),
        CacheKind.Details to "${source.detailCount()} 条",
        CacheKind.Searches to "${source.searchCount()} 条",
    )
}

private fun ManyuApplication.clearCategory(kind: CacheKind) {
    when (kind) {
        CacheKind.Covers -> {
            val covers = SingletonImageLoader.get(this)
            covers.memoryCache?.clear()
            covers.diskCache?.clear()
        }
        CacheKind.Images -> {
            val success = diskCache.clear()
            source.clearImageMemory()
            if (!success) throw IOException("Incomplete image cache cleanup")
        }
        CacheKind.Details -> source.clearDetails()
        CacheKind.Searches -> source.clearSearches()
    }
}

@Composable
internal fun DiagnosticsScreen(model: ReaderViewModel, modifier: Modifier) {
    val context = LocalContext.current
    val app = context.applicationContext as ManyuApplication
    val appName = stringResource(R.string.app_name)
    val scope = rememberCoroutineScope()
    val options = LocalOptions.current
    val journal = model.journal
    var events by remember { mutableStateOf(journal.traceLines().mapNotNull(::diagnosticEvent)) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var caches by remember { mutableStateOf(emptyMap<CacheKind, String>()) }
    var allEvents by remember { mutableStateOf(false) }
    val info = listOf(
        "$appName ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        "Android API ${Build.VERSION.SDK_INT}",
        "最近阅读模式 · " + (events.lastOrNull { "  模式 " in it }?.substringAfter("  模式 ") ?: "暂无记录"),
        "低性能模式 · " + if (options.flag("ui.lite")) "已开启" else "已关闭",
    )
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val data = (info + "" + events).joinToString("\n")
        scope.launch {
            busy = true
            message = try {
                withContext(Dispatchers.IO) {
                    val output = context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                    output.bufferedWriter(Charsets.UTF_8).use { it.write(data) }
                }
                "诊断报告已保存"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "保存失败，请重新选择存放位置"
            } finally {
                busy = false
            }
        }
    }
    suspend fun update(kind: CacheKind?) {
        busy = true
        try {
            caches = withContext(Dispatchers.IO) {
                if (kind != null) app.clearCategory(kind)
                app.cacheSummary()
            }
            if (kind == CacheKind.Images) {
                model.refreshReaderCache()
                app.offline.recheckSpace()
            }
            if (kind != null) message = "${kind.title}缓存已清理"
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            message = "缓存暂时无法完整读取或清理，请稍后重试"
        } finally {
            busy = false
        }
    }
    LaunchedEffect(app) { update(null) }
    ToolsColumn(modifier) {
        ToolsGroup("分类缓存") {
            Note("包含内存和磁盘占用。清理缓存会保留离线下载、阅读记录、收藏和搜索历史。")
            CacheKind.entries.forEach { kind ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(kind.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Note(caches[kind] ?: "…")
                    TextButton(enabled = !busy, onClick = { scope.launch { update(kind) } }) { Text("清理") }
                }
            }
            message?.let { Note(it) }
        }
        ToolsGroup("本机诊断") {
            info.forEach { Note(it) }
            ToggleSetting("privacy.diagnostics", "在本机记录诊断信息")
            Note("开启后只保留最近 60 条界面、阅读模式与错误类型记录，无痕时暂停。导出内容可在下方查看，不包含账号、作品信息、搜索词或评论。")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                FilledTonalButton(
                    onClick = { exporter.launch("$appName-诊断报告.txt") }, enabled = !busy,
                ) { Text("导出报告") }
                TextButton(onClick = { journal.clearTrace(); events = emptyList() }, enabled = !busy && events.isNotEmpty()) {
                    Text("清空记录")
                }
            }
            if (events.isEmpty()) Note("暂无记录")
            val shown = if (allEvents) events else events.takeLast(8)
            shown.asReversed().forEach { Note(it.replaceFirst('T', ' ')) }
            if (events.size > 8) TextButton(onClick = { allEvents = !allEvents }) {
                Text(if (allEvents) "收起" else "查看全部 ${events.size} 条")
            }
        }
    }
}
