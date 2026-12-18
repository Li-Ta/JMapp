package io.manyu.reader

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

internal data class ReaderActions(
    val chapterPicker: () -> Unit,
    val settings: () -> Unit,
    val favorite: () -> Unit,
    val comments: () -> Unit,
    val immersive: () -> Unit,
    val chapter: (Chapter) -> Unit,
    val chapterAt: (Chapter, ReadingPosition) -> Unit,
    val adjacent: suspend (Chapter) -> List<MangaPage>,
)

@Composable
internal fun ReaderMenu(
    destination: Screen.Reader,
    session: ReaderSession,
    options: ReaderOptions,
    onOptions: (ReaderOptions) -> Unit,
    trace: ReaderTrace,
    onRestore: (ReaderPlace) -> Unit,
    mode: ReaderMode,
    autoScrollSpeed: AutoScrollSpeed,
    incognito: Boolean,
    favorite: Boolean,
    actions: ReaderActions,
    immersive: Boolean,
    downloads: DownloadsState?,
    onRetryImages: () -> Unit,
    onDismiss: () -> Unit,
) {
    var tab by remember { mutableIntStateOf(0) }
    val chapters = destination.comic.chapters
    val index = chapters.indexOfFirst { it.id == destination.chapter.id }
    fun readable(chapter: Chapter?): Boolean = chapter != null && (!destination.offlineOnly ||
        downloads?.saved?.any { it.key == OfflineKey(destination.comic.summary.id, chapter.id) } == true)
    fun run(action: () -> Unit) {
        onDismiss()
        action()
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (incognito) "阅读菜单 · 无痕" else "阅读菜单") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("阅读", "进度", "手势", "定时").forEachIndexed { i, name ->
                        FilterChip(tab == i, onClick = { tab = i }, label = { Text(name) })
                    }
                }
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    when (tab) {
                        0 -> {
                            Text(destination.chapter.title, style = MaterialTheme.typography.titleSmall)
                            FlowRow {
                                TextButton(onClick = { run(actions.chapterPicker) }) { Text("章节目录") }
                                TextButton(onClick = { run(actions.settings) }) { Text("阅读设置") }
                                TextButton(onClick = { run(actions.immersive) }) { Text(if (immersive) "退出沉浸" else "沉浸阅读") }
                                TextButton(onClick = { run(actions.favorite) }) { Text(if (favorite) "管理本机收藏" else "本机收藏") }
                                TextButton(onClick = { run(actions.comments) }) { Text("评论") }
                                TextButton(onClick = { run(onRetryImages) }) { Text("补载失败页") }
                                if (mode == ReaderMode.Vertical) {
                                    TextButton(onClick = { run { session.autoScrolling = true } }) { Text("自动滚屏") }
                                }
                            }
                            ToolSwitch("竖向连续阅读", options.continuous) { onOptions(options.copy(continuous = it)) }
                            ToolSwitch("智能裁除白边和黑边", options.crop) { onOptions(options.copy(crop = it)) }
                            ToolSwitch("横屏或平板双页", options.twoPages) { onOptions(options.copy(twoPages = it)) }
                            if (options.twoPages) Help("在横向翻页模式下并排显示两页，日漫模式从右向左排列。")
                            ToolSwitch("显示浮动评论按钮", options.floatingComments) {
                                onOptions(options.copy(floatingComments = it))
                            }
                        }
                        1 -> {
                            if (incognito) {
                                Help("无痕阅读期间不保存进度。")
                            } else {
                                val history = listOf(
                                    "跳转前" to trace.beforeJump, "上次位置" to trace.previous,
                                    "最远位置" to trace.furthest, "当前记录" to trace.current,
                                )
                                if (history.none { it.second != null }) Help("阅读后会在这里保留位置。")
                                history.forEach { (label, place) ->
                                    val chapter = chapters.firstOrNull { it.id == place?.chapterId }
                                    if (chapter != null && place != null) {
                                        Text(label, style = MaterialTheme.typography.labelMedium)
                                        TextButton(onClick = { run { onRestore(place) } }, enabled = readable(chapter)) {
                                            Text("${chapter.title} · 第 ${place.position.pageIndex + 1} 页")
                                        }
                                    }
                                }
                            }
                            val previous = chapters.getOrNull(index - 1)
                            val next = chapters.getOrNull(index + 1)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                TextButton(onClick = { previous?.let { run { actions.chapter(it) } } },
                                    enabled = readable(previous)) { Text("上一章") }
                                TextButton(onClick = { next?.let { run { actions.chapter(it) } } },
                                    enabled = readable(next)) { Text("下一章") }
                            }
                        }
                        2 -> {
                            ToolSwitch("锁定缩放", options.lockZoom) { onOptions(options.copy(lockZoom = it)) }
                            ToolSwitch("锁定翻页方向 · 仅向后读", options.forwardOnly) {
                                onOptions(options.copy(forwardOnly = it))
                            }
                            ToolSwitch("锁定屏幕旋转", options.lockRotation) { onOptions(options.copy(lockRotation = it)) }
                            ToolSwitch("防误触 · 双击翻页", options.doubleTap) { onOptions(options.copy(doubleTap = it)) }
                            Help("上下各占 20%，中间区域按左、中、右划分。可从顶部菜单重新设置。")
                            for (area in TapArea.entries) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text(area.label, Modifier.weight(1f))
                                    Box {
                                        var open by remember { mutableStateOf(false) }
                                        TextButton(onClick = { open = true }) { Text(options.command(area, mode).label) }
                                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                                            TapCommand.entries.forEach { command ->
                                                DropdownMenuItem(
                                                    text = { Text(command.label) },
                                                    onClick = {
                                                        open = false
                                                        onOptions(options.copy(areas = options.areas + (area to command)))
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            TextButton(onClick = { onOptions(options.copy(areas = emptyMap())) }) { Text("还原点击区域") }
                        }
                        3 -> {
                            var speed by remember(options.speed, autoScrollSpeed) {
                                mutableFloatStateOf(if (options.speed == 0) autoScrollSpeed.dpPerSecond else options.speed.toFloat())
                            }
                            Text("自动滚屏 · ${speed.roundToInt()} dp/秒")
                            Slider(value = speed, onValueChange = { speed = it }, valueRange = 10f..320f,
                                onValueChangeFinished = { onOptions(options.copy(speed = speed.roundToInt())) })
                            TextButton(onClick = { onOptions(options.copy(speed = 0)); speed = autoScrollSpeed.dpPerSecond }) {
                                Text("跟随阅读设置 · ${autoScrollSpeed.title}")
                            }
                            ReaderSleepControls(session)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("继续阅读") } },
    )
}

@Composable
private fun ReaderSleepControls(session: ReaderSession) {
    var input by remember { mutableStateOf("") }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val deadline = session.sleepUntil
    LaunchedEffect(deadline) {
        while (deadline > 0 && now < deadline) {
            now = SystemClock.elapsedRealtime()
            delay(1_000)
        }
    }
    val remaining = ((deadline - now).coerceAtLeast(0L) + 59_999L) / 60_000L
    Text(if (deadline > 0) "还剩 $remaining 分钟关闭阅读器" else "定时关闭阅读器",
        style = MaterialTheme.typography.titleSmall)
    FlowRow {
        listOf(15, 30, 60).forEach { duration ->
            TextButton(onClick = { session.setTimer(duration) }) { Text("$duration 分钟") }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = input, onValueChange = { input = it.filter(Char::isDigit).take(3) },
            label = { Text("1–720 分钟") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true, modifier = Modifier.weight(1f),
        )
        val minutes = input.toIntOrNull() ?: 0
        TextButton(onClick = { session.setTimer(minutes) }, enabled = minutes in 1..720) { Text("设置") }
    }
    if (deadline > 0) TextButton(onClick = { session.setTimer(0) }) { Text("取消定时") }
}

@Composable
private fun ToolSwitch(label: String, value: Boolean, update: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value, role = Role.Switch, onValueChange = update),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = value, onCheckedChange = null)
    }
}

@Composable
private fun Help(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
