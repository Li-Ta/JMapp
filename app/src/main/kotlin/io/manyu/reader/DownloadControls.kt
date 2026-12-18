package io.manyu.reader

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.edit
import kotlin.math.roundToInt

@Composable
internal fun DownloadQualityOptions(quality: DownloadQuality, onSelect: (DownloadQuality) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DownloadQuality.entries.forEach { option ->
            FilterChip(selected = quality == option, onClick = { onSelect(option) }, label = { Text(option.title) })
        }
    }
    Note("均衡和省空间在手机端压缩图片，下载流量与原画质相同。")
}

@Composable
internal fun DownloadQualityDialog(chapterCount: Int, onClose: () -> Unit, onDownload: (DownloadQuality) -> Unit) {
    var quality by rememberSaveable { mutableStateOf(DownloadQuality.Original) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("选择下载画质") },
        text = { Column { DownloadQualityOptions(quality) { quality = it } } },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
        confirmButton = { TextButton(onClick = { onDownload(quality) }) { Text("下载 $chapterCount 章") } },
    )
}

@Composable
internal fun SearchDownloadDialog(
    model: ReaderViewModel,
    items: List<ComicSummary>,
    onDismiss: () -> Unit,
    onDownload: (List<ChapterDownloadRequest>) -> Unit,
) {
    var quality by rememberSaveable { mutableStateOf(DownloadQuality.Original) }
    var checked by remember(items) { mutableIntStateOf(0) }
    var skipped by remember(items) { mutableIntStateOf(0) }
    var pending by remember(items) { mutableStateOf<List<ChapterDownloadRequest>?>(null) }
    LaunchedEffect(items) {
        val available = model.prepareBatch(items) { checked = it }
        skipped = items.size - available.size
        val downloads = model.downloads.value
        val occupied = downloads.saved.mapTo(mutableSetOf(), OfflineChapter::key)
        downloads.tasks.mapTo(occupied, DownloadTask::key)
        pending = available.pendingChapters(occupied)
    }
    val requests = pending.orEmpty()
    val chapters = requests.sumOf { it.chapterIds.size }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (pending == null) "正在核对章节" else "批量下载 · 已选 ${items.size} 部") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    pending == null -> Text("已核对 $checked / ${items.size} 部，取消后会保留勾选。")
                    chapters > 0 -> {
                        Text("将下载 ${requests.size} 部作品的全部可读章节，共新增 $chapters 章。已下载或已排队的章节会跳过。")
                        DownloadQualityOptions(quality) { quality = it }
                    }
                    skipped < items.size -> Text("可下载的章节均已下载或已在队列中。")
                }
                if (skipped > 0) Note("有 $skipped 部作品暂无可读章节或资料加载失败，已跳过。")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(if (pending != null && chapters == 0) "返回" else "取消") } },
        confirmButton = {
            if (chapters > 0) {
                TextButton(onClick = { onDownload(requests.map { it.copy(quality = quality) }) }) {
                    Text("下载 $chapters 章")
                }
            }
        },
    )
}

@Composable
internal fun DownloadPreferences() {
    val options = LocalOptions.current
    val parallel = options.number("download.concurrency", 2).coerceIn(1, 4)
    val retries = options.number("download.retries", 2).coerceIn(0, 5)
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) {
        Text(if (expanded) "收起下载设置" else "下载设置 · $parallel 张并发 · 自动重试 $retries 次")
    }
    if (expanded) {
        DownloadSlider("download.concurrency", "同时下载图片数", parallel, 1..4)
        DownloadSlider("download.retries", "单次请求网络失败后重试", retries, 0..5)
        Note("并发数从下一章生效。0 次表示关闭下载队列的自动重试。")
        ToggleSetting("download.notify", "下载结果通知", true)
    }
}

@Composable
private fun DownloadSlider(key: String, label: String, value: Int, range: IntRange) {
    val prefs = LocalContext.current.extras
    var draft by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Text("$label · ${draft.roundToInt()}", style = MaterialTheme.typography.bodyMedium)
    Slider(draft, { draft = it }, steps = range.last - range.first - 1,
        valueRange = range.first.toFloat()..range.last.toFloat(),
        onValueChangeFinished = { prefs.edit { putInt(key, draft.roundToInt()) } })
}

@Composable
internal fun DownloadOrderDialog(tasks: List<DownloadTask>, onClose: () -> Unit, onSave: (List<OfflineKey>) -> Unit) {
    var ordered by remember { mutableStateOf(tasks) }
    fun move(from: Int, to: Int) {
        if (from !in ordered.indices || from == to) return
        ordered = ordered.toMutableList().apply { add(to.coerceIn(0, lastIndex), removeAt(from)) }
    }
    AlertDialog(
        onDismissRequest = onClose, title = { Text("下载顺序") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Note("拖动左侧手柄调整章节。暂停、等待网络和失败的章节会先跳过。")
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 380.dp)) {
                    itemsIndexed(ordered, key = { _, task -> "${task.key.comicId}:${task.key.chapterId}" }) { index, task ->
                        var offset by remember { mutableFloatStateOf(0f) }
                        Row(Modifier.fillMaxWidth().height(66.dp).zIndex(if (offset != 0f) 1f else 0f)
                            .graphicsLayer { translationY = offset }, verticalAlignment = Alignment.CenterVertically) {
                            Text("☰", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.pointerInput(index) {
                                    detectDragGestures(
                                        onDragCancel = { offset = 0f },
                                        onDragEnd = {
                                            move(index, index + (offset / 66.dp.toPx()).roundToInt())
                                            offset = 0f
                                        },
                                    ) { change, amount ->
                                        change.consume()
                                        offset += amount.y
                                    }
                                }.padding(vertical = 12.dp, horizontal = 8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(task.comic.summary.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelMedium)
                                Text(task.chapter.title, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { move(index, index - 1) }, enabled = index > 0) { Text("上移") }
                            TextButton(onClick = { move(index, index + 1) }, enabled = index < ordered.lastIndex) { Text("下移") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(ordered.map(DownloadTask::key)) }) { Text("应用顺序") } },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
    )
}
