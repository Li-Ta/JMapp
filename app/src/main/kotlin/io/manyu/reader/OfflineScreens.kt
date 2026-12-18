package io.manyu.reader

import android.net.Uri
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun DownloadChapterDialog(
    comic: ComicDetail,
    reading: ComicReading,
    state: DownloadsState,
    onDismiss: () -> Unit,
    onDownload: (List<Chapter>, DownloadQuality) -> Unit,
) {
    var selected by remember(comic.summary.id) { mutableStateOf(emptySet<String>()) }
    var quality by rememberSaveable(comic.summary.id) { mutableStateOf(DownloadQuality.Original) }
    val current = comic.chapters.indexOfFirst { it.id == reading.lastChapterId }
    val groups = remember(comic.chapters) { comic.chapters.chunked(CHAPTERS_PER_GROUP) }
    var expanded by remember(comic.summary.id) { mutableIntStateOf(current.coerceAtLeast(0) / CHAPTERS_PER_GROUP) }
    val saved = remember(state.saved, comic.summary.id) {
        state.saved.filter { it.key.comicId == comic.summary.id }.map { it.key.chapterId }.toSet()
    }
    val queued = remember(state.tasks, comic.summary.id) {
        state.tasks.filter { it.key.comicId == comic.summary.id }.associateBy { it.key.chapterId }
    }
    val selectableIds = remember(comic.chapters, saved, queued.keys) {
        comic.chapters.mapTo(mutableSetOf(), Chapter::id) - saved - queued.keys
    }
    val available = selected.intersect(selectableIds)
    val unread = selectableIds.filterTo(mutableSetOf()) { reading.chapters[it]?.finished != true }
    val remaining = if (current >= 0) {
        comic.chapters.drop(current).mapTo(mutableSetOf(), Chapter::id).intersect(selectableIds)
    } else emptySet()
    val canSelect = !state.loading && !state.cancelling && !state.changingLocation && state.location.available
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择下载章节") },
        text = {
            if (state.loading) {
                LoadingPanel("正在读取已下载章节")
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    val location = state.location
                    val context = LocalContext.current
                    val free = state.remainingBytes?.let { Formatter.formatFileSize(context, it) }
                    Text(
                        if (location.available) "保存到 ${location.shortPath()}"
                        else "存放位置无法访问，请在离线下载中重新选择",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (location.available) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                    )
                    if (free != null) {
                        val pages = comic.pageCount?.takeIf {
                            quality == DownloadQuality.Original && available.size == comic.chapters.size
                        }
                        val forecast = pages?.let { Formatter.formatFileSize(context, estimateDownloadBytes(it, 0, 0)) }
                        val spaceCheck = if (quality == DownloadQuality.Original) "下载前逐章检查空间" else "保存时逐页检查空间"
                        Text("剩余空间 $free" + (forecast?.let { " · 预计需 $it" } ?: " · $spaceCheck"),
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Text("下载画质", style = MaterialTheme.typography.labelLarge)
                    DownloadQualityOptions(quality) { quality = it }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = unread.isNotEmpty() && available == unread,
                            onClick = { selected = if (available == unread) emptySet() else unread },
                            enabled = canSelect && unread.isNotEmpty(),
                            label = { Text("仅下载未读 · ${unread.size}") },
                        )
                        if (current >= 0) {
                            FilterChip(
                                selected = remaining.isNotEmpty() && available == remaining,
                                onClick = { selected = if (available == remaining) emptySet() else remaining },
                                enabled = canSelect && remaining.isNotEmpty(),
                                label = { Text("从当前章到最新章") },
                            )
                        }
                    }
                    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 300.dp)) {
                        groups.forEachIndexed { index, chapters ->
                            val start = index * CHAPTERS_PER_GROUP + 1
                            val end = start + chapters.lastIndex
                            val range = if (start == end) "第 $start 章" else "第 $start–$end 章"
                            val groupIds = chapters.mapTo(mutableSetOf(), Chapter::id).intersect(selectableIds)
                            val allSelected = groupIds.isNotEmpty() && available.containsAll(groupIds)
                            item(key = "download-group-$index") {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    TextButton(
                                        onClick = { expanded = if (expanded == index) -1 else index },
                                        modifier = Modifier.weight(1f),
                                    ) { Text(range) }
                                    TextButton(
                                        onClick = { selected = if (allSelected) selected - groupIds else selected + groupIds },
                                        enabled = canSelect && groupIds.isNotEmpty(),
                                    ) { Text(if (allSelected) "取消本节" else "全选本节") }
                                }
                            }
                            if (expanded == index) {
                                items(chapters, key = Chapter::id) { chapter ->
                                    val downloaded = chapter.id in saved
                                    val task = queued[chapter.id]
                                    val checked = chapter.id in available
                                    val selectable = canSelect && chapter.id in selectableIds
                                    Row(
                                        Modifier.fillMaxWidth().toggleable(
                                            value = checked || downloaded,
                                            enabled = selectable,
                                            role = Role.Checkbox,
                                            onValueChange = { added ->
                                                selected = if (added) selected + chapter.id else selected - chapter.id
                                            },
                                        ).padding(vertical = 12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked || downloaded, onCheckedChange = null, enabled = selectable)
                                        Column {
                                            Text(chapter.title, style = MaterialTheme.typography.bodyLarge)
                                            val status = when {
                                                downloaded -> "已下载"
                                                task?.error != null -> "可在离线下载中重试"
                                                task?.paused == true -> "可在离线下载中继续"
                                                task?.waitingForSpace == true -> "等待可用空间"
                                                task != null -> "下载队列中"
                                                else -> null
                                            }
                                            status?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
        confirmButton = {
            TextButton(
                onClick = { onDownload(comic.chapters.filter { it.id in available }, quality) },
                enabled = canSelect && available.isNotEmpty(),
            ) { Text(if (available.isEmpty()) "下载" else "下载 ${available.size} 章") }
        },
    )
}

@Composable
internal fun DownloadsScreen(
    state: DownloadsState,
    reading: Map<String, ComicReading>,
    recent: List<ReadingProgress>,
    order: OfflineLibraryOrder,
    onOrder: (OfflineLibraryOrder) -> Unit,
    filter: OfflineLibraryFilter,
    onFilter: (OfflineLibraryFilter) -> Unit,
    onFolder: (ComicSummary) -> Unit,
    onResume: (ComicSummary) -> Unit,
    onContinueDownload: (DownloadTask) -> Unit,
    onContinueAll: () -> Unit,
    onPause: (DownloadTask) -> Unit,
    onPauseAll: () -> Unit,
    onPrioritize: (DownloadTask) -> Unit,
    onPauseComic: (String) -> Unit,
    onContinueComic: (String) -> Unit,
    onPrioritizeComic: (String) -> Unit,
    onRetryNetwork: () -> Unit,
    onReauthorize: (Uri) -> Unit,
    onRecheckSpace: (DownloadLocation) -> Unit,
    onClearReaderCache: () -> Unit,
    onRescan: () -> Unit,
    onWifiOnly: (Boolean) -> Unit,
    onAllowMobile: (Set<OfflineKey>) -> Unit,
    onDiscard: (DownloadTask) -> Unit,
    onCancel: () -> Unit,
    onChooseLocation: () -> Unit,
    onUsePrivateLocation: () -> Unit,
    onTransferDownloads: (DownloadTransfer) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showLocation by rememberSaveable { mutableStateOf(false) }
    var confirmTransfer by rememberSaveable { mutableStateOf<DownloadTransfer?>(null) }
    var confirmCancel by rememberSaveable { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf<DownloadTask?>(null) }
    var expandedComic by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedComicGroup by rememberSaveable { mutableStateOf(false) }
    var arranging by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val books = remember(state.saved) { state.saved.groupByComic() }
    val folders = remember(books, recent, reading, order) {
        when (order) {
            OfflineLibraryOrder.Title -> books
            OfflineLibraryOrder.Downloaded -> books.sortedByDescending { book -> book.chapters.maxOf { it.savedAt } }
            OfflineLibraryOrder.Read -> {
                val ranks = recent.mapIndexed { index, item -> item.comic.id to index }.toMap()
                books.sortedWith(compareBy<OfflineComic> { ranks[it.comic.summary.id] ?: Int.MAX_VALUE }
                    .thenByDescending { reading[it.comic.summary.id]?.lastReadAt ?: 0L })
            }
        }
    }
    val visibleFolders = remember(folders, reading, filter) { filter.apply(folders, reading) }
    val copiesByComic = remember(state.copies) { state.copies.groupBy { it.key.comicId } }
    val size = remember(state.copies, context) { Formatter.formatFileSize(context, state.copies.sumOf { it.storageBytes }) }
    val grouped = remember(state.tasks) { state.tasks.groupBy { it.key.comicId } }
    val failures = remember(state.tasks) {
        state.tasks.filter { it.error != null }.groupBy { it.failureType ?: DownloadFailureType.Other }
    }
    val spaceHolds = remember(state.tasks) { state.tasks.filter(DownloadTask::waitingForSpace).groupBy { it.location.tree } }
    val visibleGroup = if (selectedComicGroup) expandedComic else state.active?.comicId ?: grouped.keys.firstOrNull()
    val retryTask: (DownloadTask) -> Unit = { task ->
        val tree = task.location.tree
        if (task.failureType == DownloadFailureType.Location && tree != null) onReauthorize(tree)
        else onContinueDownload(task)
    }
    DownloadList(modifier) {
        if (state.loading) {
            item { LoadingPanel("正在读取离线下载") }
        } else {
            item {
                DownloadHeader("已下载 ${folders.size} 部 · ${state.saved.size} 章", size) { showLocation = true }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        "新下载保存到 ${state.location.shortPath()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        val remaining = state.remainingBytes?.let { Formatter.formatFileSize(context, it) }
                        Text(
                            remaining?.let { "剩余空间 $it" } ?: "暂时无法读取剩余空间",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = onClearReaderCache) { Text("清理阅读缓存") }
                    }
                    if (state.scanning) {
                        Text("正在核对下载目录", style = MaterialTheme.typography.bodySmall)
                    } else {
                        TextButton(
                            onClick = onRescan,
                            enabled = !state.cleaning && !state.changingLocation && state.transfer == null,
                        ) { Text("重新扫描") }
                    }
                    Row(
                        Modifier.fillMaxWidth().toggleable(
                            value = state.wifiOnly, enabled = !state.cancelling, role = Role.Switch, onValueChange = onWifiOnly,
                        ).padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("仅 Wi-Fi 下载", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = state.wifiOnly, onCheckedChange = null, enabled = !state.cancelling)
                    }
                    val waitingForWifi = state.tasks.filter { it.runnable && state.waitReason(it) == DownloadWait.Wifi }
                    DownloadPreferences()
                    if (waitingForWifi.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${waitingForWifi.size} 章等待 Wi-Fi",
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            TextButton(
                                onClick = { onAllowMobile(waitingForWifi.mapTo(mutableSetOf(), DownloadTask::key)) },
                                enabled = !state.cancelling,
                            ) { Text("本次允许流量") }
                        }
                    }
                    if (!state.location.available) {
                        Text("当前存放位置无法访问，请重新选择", color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall)
                    } else if (state.missingLocations > 0) {
                        Text("有 ${state.missingLocations} 个以前使用的位置无法访问，可重新授权",
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                    if (state.changingLocation) Text("正在更新存放位置", style = MaterialTheme.typography.bodySmall)
                    if (state.cleaning) Text("正在清理所选下载", style = MaterialTheme.typography.bodySmall)
                    state.transfer?.let { transfer ->
                        val action = if (transfer.type == DownloadTransfer.Move) "正在搬移和验证" else "正在复制"
                        Text("$action ${transfer.processed} / ${transfer.total} 章", style = MaterialTheme.typography.bodySmall)
                        LinearProgressIndicator(
                            progress = { transfer.processed.toFloat() / transfer.total.coerceAtLeast(1) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    state.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
            }
            items(spaceHolds.values.toList(), key = { "space-${it.first().location.tree}" }) { tasks ->
                val location = tasks.first().location
                GlassSurface(cornerRadius = 18.dp, classicColor = MaterialTheme.colorScheme.surface) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Text("${location.shortPath()}空间不足 · ${tasks.size} 章等待", style = MaterialTheme.typography.titleSmall)
                        TextButton(onClick = { onRecheckSpace(location) }, enabled = !state.cancelling) {
                            Text("检查空间并继续")
                        }
                    }
                }
            }
            if (failures.isNotEmpty()) {
                item { Text("失败章节 · ${failures.values.sumOf(List<DownloadTask>::size)} 章", style = MaterialTheme.typography.titleMedium) }
                DownloadFailureType.entries.forEach { type ->
                    val failed = failures[type] ?: return@forEach
                    item(key = "failed-header-${type.name}") {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("${type.title} · ${failed.size} 章", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            if (type == DownloadFailureType.Network) {
                                TextButton(onClick = onRetryNetwork, enabled = !state.cancelling) { Text("重试网络失败") }
                            }
                        }
                    }
                    items(failed, key = { "failed-${it.key.comicId}-${it.key.chapterId}" }, contentType = { "download-task" }) { task ->
                        DownloadTaskCard(
                            task = task, active = false, waiting = null, showComic = true,
                            canAct = !state.cancelling && (type != DownloadFailureType.Location || !state.editingFiles),
                            canPrioritize = false, onContinue = retryTask, onPause = onPause, onPrioritize = onPrioritize,
                            onDismiss = { confirmDiscard = it },
                        )
                    }
                }
            }
            if (state.tasks.isNotEmpty() || state.cancelling) {
                item {
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text("下载队列", Modifier.align(Alignment.CenterVertically).padding(end = 8.dp),
                            style = MaterialTheme.typography.titleMedium)
                        if (state.tasks.size > 1) {
                            TextButton(onClick = { arranging = true }, enabled = !state.cancelling) { Text("拖动排序") }
                        }
                        if (state.tasks.any(DownloadTask::runnable)) {
                            TextButton(onClick = onPauseAll, enabled = !state.cancelling) { Text("暂停全部") }
                        }
                        if (state.tasks.any { it.paused && it.error == null }) {
                            TextButton(onClick = onContinueAll, enabled = !state.cancelling) { Text("继续全部") }
                        }
                        if (state.tasks.any { it.error == null } || state.cancelling) {
                            TextButton(onClick = { confirmCancel = true }, enabled = !state.cancelling) {
                                Text(if (state.cancelling) "正在取消" else "取消队列")
                            }
                        }
                    }
                }
                val first = state.tasks.firstOrNull(DownloadTask::runnable)?.key
                grouped.forEach { (comicId, tasks) ->
                    val expanded = comicId == visibleGroup
                    val pending = tasks.filter { it.error == null }
                    item(key = "queue-comic-$comicId") {
                        DownloadQueueComic(
                            tasks = tasks, active = state.active, expanded = expanded, enabled = !state.cancelling,
                            canPrioritize = grouped.size > 1,
                            onToggle = {
                                selectedComicGroup = true
                                expandedComic = if (expanded) null else comicId
                            },
                            onPause = { onPauseComic(comicId) },
                            onContinue = { onContinueComic(comicId) },
                            onPrioritize = { onPrioritizeComic(comicId) },
                        )
                    }
                    if (expanded) items(pending, key = { "task-${it.key.comicId}-${it.key.chapterId}" },
                        contentType = { "download-task" }) { task ->
                        val active = task.key == state.active
                        DownloadTaskCard(
                            task = task, active = active, waiting = state.waitReason(task),
                            canAct = !state.cancelling, canPrioritize = !active && task.key != first,
                            onContinue = onContinueDownload, onPause = onPause, onPrioritize = onPrioritize,
                            onDismiss = { confirmDiscard = it },
                            speed = state.speed.takeIf { active },
                        )
                    }
                }
            }
            if (folders.isEmpty() && state.tasks.isEmpty()) {
                item { StatusPanel("可以在漫画详情里选择要下载的章节") }
            }
            if (folders.isNotEmpty()) {
                item(key = "offline-library-search") {
                    OutlinedTextField(
                        value = filter.query,
                        onValueChange = { onFilter(filter.copy(query = it)) },
                        label = { Text("搜索离线漫画") },
                        placeholder = { Text("书名、作者或 JM 编号") },
                        trailingIcon = if (filter.query.isNotEmpty()) {
                            { TextButton(onClick = { onFilter(filter.copy(query = "")) }) { Text("清除") } }
                        } else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item(key = "offline-library-order", contentType = "library-order") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = filter.unreadOnly,
                            onClick = { onFilter(filter.copy(unreadOnly = !filter.unreadOnly)) },
                            label = { Text("只看未读") },
                        )
                        for (choice in OfflineLibraryOrder.entries) {
                            FilterChip(selected = choice == order, onClick = { onOrder(choice) }, label = { Text(choice.title) })
                        }
                    }
                }
                if (visibleFolders.isEmpty()) item { StatusPanel("没有符合条件的离线漫画") }
            }
            items(visibleFolders, key = { "folder-${it.comic.summary.id}" }, contentType = { "offline-comic" }) { folder ->
                val comic = folder.comic.summary
                val book = reading[comic.id] ?: ComicReading(comic.id)
                val copies = copiesByComic[comic.id].orEmpty()
                DownloadFolderCard(folder, book, copies, { onFolder(comic) }, { onResume(comic) })
            }
        }
    }
    if (arranging) {
        DownloadOrderDialog(state.tasks, onClose = { arranging = false }) { keys ->
            (context.applicationContext as ManyuApplication).offline.reorder(keys)
            arranging = false
        }
    }
    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            title = { Text("取消下载队列？") },
            text = { Text("队列中下载到一半的图片会被清除。") },
            dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text("返回") } },
            confirmButton = {
                TextButton(onClick = {
                    confirmCancel = false
                    onCancel()
                }) { Text("取消下载") }
            },
        )
    }
    confirmDiscard?.let { task ->
        AlertDialog(
            onDismissRequest = { confirmDiscard = null },
            title = { Text("移除下载任务？") },
            text = { Text("「${task.chapter.title}」已下载的部分会被清除。") },
            dismissButton = { TextButton(onClick = { confirmDiscard = null }) { Text("返回") } },
            confirmButton = {
                TextButton(onClick = {
                    confirmDiscard = null
                    onDiscard(task)
                }) { Text("移除") }
            },
        )
    }
    if (showLocation) {
        DownloadSettingsDialog(
            state = state,
            onChoose = {
                showLocation = false
                onChooseLocation()
            },
            onUsePrivate = {
                showLocation = false
                onUsePrivateLocation()
            },
            onTransfer = { type ->
                showLocation = false
                confirmTransfer = type
            },
            onClose = { showLocation = false },
        )
    }
    confirmTransfer?.let { type ->
        val moving = type == DownloadTransfer.Move
        val count = if (moving) state.movable else state.copyable
        val target = state.location.shortPath()
        val details = if (moving) {
            "将 $count 章搬到 $target。应用会在目标位置逐页试读并核对内容，验证通过后才会删除这一章的原文件。"
        } else "将 $count 章复制到 $target，原来的文件也会保留。"
        AlertDialog(
            onDismissRequest = { confirmTransfer = null },
            title = { Text(if (moving) "搬移已有下载？" else "复制已有下载？") },
            text = { Text(details) },
            dismissButton = { TextButton(onClick = { confirmTransfer = null }) { Text("取消") } },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmTransfer = null
                        onTransferDownloads(type)
                    },
                    enabled = count > 0 && !state.editingFiles &&
                        state.location.available && (!moving || state.location.canVerifyOffline),
                ) { Text(if (moving) "确认搬移" else "确认复制") }
            },
        )
    }
}

@Composable
internal fun DownloadFolderScreen(
    folder: OfflineComic?,
    state: DownloadsState,
    reading: ComicReading,
    onOpen: (OfflineChapter) -> Unit,
    onResume: (ComicSummary) -> Unit,
    onRemove: (OfflineChapter) -> Unit,
    onClean: (DownloadCleanup) -> Unit,
    onInspect: () -> Unit,
    onRepair: (List<OfflineRepairIssue>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showLocation by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<OfflineChapter?>(null) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    var onlyRead by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var cleanup by remember { mutableStateOf<DownloadCleanup?>(null) }
    var showInspection by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val copies = remember(state.copies, folder?.comic?.summary?.id) {
        state.copies.filter { it.key.comicId == folder?.comic?.summary?.id }
    }
    val locations = remember(copies) { copies.groupingBy { it.folder.bookPath }.fold(0L) { total, copy -> total + copy.storageBytes } }
    val markedCopies = copies.filter { it.key.chapterId in selected }
    var pendingExport by rememberSaveable { mutableStateOf<String?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.comicbook+zip")) { uri ->
        val requested = pendingExport
        pendingExport = null
        if (uri != null && requested != null) {
            (context.applicationContext as ManyuApplication).offline.exportCbz(requested, uri)
        }
    }
    DownloadList(modifier) {
        if (folder == null) {
            item { StatusPanel("这个文件夹还没有下载章节") }
        } else {
            item {
                val size = Formatter.formatFileSize(context, copies.sumOf { it.storageBytes })
                DownloadHeader("已下载 ${folder.chapters.size} 章", size) { showLocation = true }
            }
            state.message?.let { item { Text(it, style = MaterialTheme.typography.bodySmall) } }
            state.exporting?.takeIf { it.comicId == folder.comic.summary.id }?.let { progress ->
                item {
                    val checking = progress.done < progress.total
                    val stage = if (checking) "校验图片" else "写入 CBZ"
                    val done = if (checking) progress.done else progress.done - progress.total
                    Text("$stage · $done / ${progress.total} 页", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator({ progress.done.toFloat() / progress.total.coerceAtLeast(1) / 2 }, Modifier.fillMaxWidth())
                }
            }
            if (state.cleaning) item { Text("正在清理所选下载", style = MaterialTheme.typography.bodySmall) }
            if (!selecting) item {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (folder.resumeChapter(reading) != null) {
                        FilledTonalButton(onClick = { onResume(folder.comic.summary) }) { Text(resumeLabel(reading)) }
                    }
                    TextButton(enabled = !state.editingFiles, onClick = { selecting = true }) { Text("批量清理") }
                    TextButton(onClick = {
                        onInspect()
                        showInspection = true
                    }, enabled = !state.editingFiles && state.inspecting?.checking != true) { Text("检查完整性") }
                    TextButton(enabled = pendingExport == null && !state.editingFiles && state.inspecting?.checking != true, onClick = {
                        val summary = folder.comic.summary
                        pendingExport = summary.id
                        try {
                            export.launch(cbzName(summary.title, summary.id))
                        } catch (_: android.content.ActivityNotFoundException) {
                            pendingExport = null
                            (context.applicationContext as ManyuApplication).offline.reportWorkerIssue("找不到可保存文件的系统应用")
                        } catch (_: SecurityException) {
                            pendingExport = null
                            (context.applicationContext as ManyuApplication).offline.reportWorkerIssue("无法打开保存窗口，请检查文件权限")
                        }
                    }) { Text("导出 CBZ") }
                }
                readingLabel(reading)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
            val shown = if (selecting && onlyRead) folder.chapters.filter { reading.chapters[it.key.chapterId]?.finished == true }
                else folder.chapters
            if (selecting) item {
                DownloadSelectionBar(
                    onlyRead = onlyRead,
                    onReadFilter = { onlyRead = it },
                    canSelect = shown.isNotEmpty(),
                    onSelectAll = { selected = selected + shown.map { it.key.chapterId } },
                    onClearSelection = { selected = emptySet() },
                    onFinish = { selected = emptySet(); onlyRead = false; selecting = false },
                    plan = DownloadCleanup(markedCopies),
                    enabled = !state.editingFiles,
                    onPreview = { cleanup = it },
                )
            }
            if (shown.isEmpty()) item { Text("还没有已读的下载章节", style = MaterialTheme.typography.bodySmall) }
            items(shown, key = { it.key.chapterId }) { chapter ->
                val id = chapter.key.chapterId
                DownloadChapterCard(
                    chapter, folder.chapterNumber(chapter), reading.chapters[id],
                    selected = if (selecting) id in selected else null,
                    onClick = {
                        if (selecting) selected = if (id in selected) selected - id else selected + id
                        else onOpen(chapter)
                    },
                    onRemove = if (selecting) null else { { removing = chapter } },
                    canRemove = !state.editingFiles,
                )
            }
        }
    }
    if (showLocation && locations.isNotEmpty()) {
        DownloadLocationDialog(locations) { showLocation = false }
    }
    if (showInspection && folder != null) {
        DownloadInspectionDialog(
            result = state.inspecting?.takeIf { it.comicId == folder.comic.summary.id },
            onClose = { showInspection = false },
            onRepair = { issues ->
                showInspection = false
                onRepair(issues)
            },
        )
    }
    cleanup?.let { plan ->
        AlertDialog(
            onDismissRequest = { cleanup = null },
            title = { Text("清理所选下载？") },
            text = {
                Column(
                    Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("${plan.chapters} 章 · ${plan.copies.size} 份下载")
                    Text("预计释放 ${Formatter.formatFileSize(context, plan.bytes)}",
                        style = MaterialTheme.typography.titleSmall)
                    plan.copies.groupingBy { it.folder.bookPath }.fold(0L) { total, copy -> total + copy.storageBytes }
                        .forEach { (path, size) ->
                            Text("${Formatter.formatFileSize(context, size)} · $path",
                                style = MaterialTheme.typography.bodySmall)
                        }
                }
            },
            dismissButton = { TextButton(onClick = { cleanup = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = !state.editingFiles, onClick = {
                    onClean(plan)
                    cleanup = null
                    selected = emptySet()
                    onlyRead = false
                    selecting = false
                }) { Text("确认批量清理", color = MaterialTheme.colorScheme.error) }
            },
        )
    }
    removing?.let { chapter ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text("清理已下载的章节？") },
            text = { Text("「${chapter.chapter.title}」在 ${chapter.folder.bookPath} 的这一份离线图片将被删除。") },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } },
            confirmButton = {
                TextButton(enabled = !state.editingFiles, onClick = {
                    onRemove(chapter)
                    removing = null
                }) { Text("确认清理", color = MaterialTheme.colorScheme.error) }
            },
        )
    }
}

@Composable
private fun DownloadInspectionDialog(
    result: OfflineInspection?,
    onClose: () -> Unit,
    onRepair: (List<OfflineRepairIssue>) -> Unit,
) {
    val checking = result?.checking != false
    val issues = result?.issues.orEmpty()
    val pages = issues.sumOf { it.damaged.size }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("检查下载") },
        text = {
            if (checking) {
                LoadingPanel(if (result == null) "正在读取章节" else "正在检查 ${result.scanned} / ${result.total} 章")
            } else {
                Column(Modifier.heightIn(max = 310.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    val unavailable = result.inaccessible
                    Text(if (pages == 0 && unavailable.isEmpty()) "已检查 ${result.scanned} 章，图片可正常打开"
                        else "已检查 ${result.scanned} 章，发现 $pages 页需要补下载")
                    for (issue in issues) {
                        Text("${issue.chapter.chapter.title} · 第 ${issue.damaged.joinToString("、") { (it + 1).toString() }} 页",
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (unavailable.isNotEmpty()) {
                        Text("以下章节无法访问，请检查授权或重新扫描", style = MaterialTheme.typography.bodySmall)
                        unavailable.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("关闭") } },
        confirmButton = {
            if (!checking && pages > 0) TextButton(onClick = { onRepair(issues) }) { Text("补下载 $pages 页") }
        },
    )
}

@Composable
private fun DownloadSelectionBar(
    onlyRead: Boolean,
    onReadFilter: (Boolean) -> Unit,
    canSelect: Boolean,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onFinish: () -> Unit,
    plan: DownloadCleanup,
    enabled: Boolean,
    onPreview: (DownloadCleanup) -> Unit,
) {
    Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !onlyRead, onClick = { onReadFilter(false) }, label = { Text("全部章节") })
            FilterChip(selected = onlyRead, onClick = { onReadFilter(true) }, label = { Text("已读章节") })
            TextButton(enabled = canSelect, onClick = onSelectAll) { Text("全选本列表") }
            TextButton(enabled = plan.copies.isNotEmpty(), onClick = onClearSelection) { Text("取消选中") }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val size = Formatter.formatFileSize(LocalContext.current, plan.bytes)
            FilledTonalButton(enabled = enabled && plan.copies.isNotEmpty(), onClick = { onPreview(plan) }) {
                Text("清理已选 ${plan.chapters} 章 · $size")
            }
            TextButton(onClick = onFinish) { Text("退出多选") }
        }
    }
}

@Composable
private fun DownloadChapterCard(
    chapter: OfflineChapter,
    number: Int,
    reading: ChapterReading?,
    selected: Boolean?,
    onClick: () -> Unit,
    onRemove: (() -> Unit)?,
    canRemove: Boolean,
) {
    GlassSurface(onClick = onClick, cornerRadius = 18.dp, classicColor = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (selected != null) Checkbox(checked = selected, onCheckedChange = null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(chapter.chapter.title, style = MaterialTheme.typography.titleSmall)
                val size = Formatter.formatFileSize(LocalContext.current, chapter.storageBytes)
                val quality = if (chapter.quality == DownloadQuality.Original) "" else " · ${chapter.quality.title}"
                Text("目录第 $number 章 · ${chapter.pageCount} 页 · $size$quality", style = MaterialTheme.typography.labelMedium)
                reading?.let {
                    Text(it.position.readingLabel(it.atEnd), color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium)
                }
            }
            onRemove?.let { TextButton(onClick = it, enabled = canRemove) { Text("清理") } }
        }
    }
}

@Composable
private fun DownloadList(modifier: Modifier, content: LazyListScope.() -> Unit) {
    CenteredContent(modifier) {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(18.dp, 18.dp, 18.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}

@Composable
private fun DownloadHeader(title: String, size: String, onLocation: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(size, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onLocation) { Text("存放位置") }
    }
}

@Composable
private fun DownloadFolderCard(
    folder: OfflineComic,
    reading: ComicReading,
    copies: List<OfflineChapter>,
    onOpen: () -> Unit,
    onResume: () -> Unit,
) {
    GlassSurface(onClick = onOpen, cornerRadius = 18.dp, classicColor = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = MaterialTheme.shapes.small,
            ) {
                Glyph(Symbol.Folder, Modifier.padding(7.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(folder.comic.summary.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium)
                val size = Formatter.formatFileSize(LocalContext.current, copies.sumOf { it.storageBytes })
                Text("JM${folder.comic.summary.id} · ${folder.chapters.size} 章 · $size",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                val unread = folder.unreadCount(reading)
                Text(if (unread > 0) "还有 $unread 章离线未读" else "下载的章节已读完",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                readingLabel(reading)?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2) }
            }
            if (folder.resumeChapter(reading) != null) TextButton(onClick = onResume) { Text(resumeLabel(reading)) }
            else Glyph(Symbol.Forward)
        }
    }
}

private fun resumeLabel(reading: ComicReading) = if (reading.lastChapterId != null) "续读" else "开始阅读"

private fun readingLabel(reading: ComicReading): String? = reading.bookmark()?.let { bookmark ->
    val chapter = bookmark.chapterTitle.ifBlank { "上次阅读" }
    bookmark.mark?.let { "$chapter · ${it.position.readingLabel(it.atEnd)}" } ?: chapter
}

@Composable
private fun DownloadLocationDialog(paths: Map<String, Long>, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("存放位置") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SelectionContainer {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        paths.forEach { (path, bytes) ->
                            Text(path, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                            Text(Formatter.formatFileSize(LocalContext.current, bytes), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}

@Composable
private fun DownloadSettingsDialog(
    state: DownloadsState,
    onChoose: () -> Unit,
    onUsePrivate: () -> Unit,
    onTransfer: (DownloadTransfer) -> Unit,
    onClose: () -> Unit,
) {
    val canChange = !state.loading && !state.editingFiles
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("存放位置") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text("新下载保存到", style = MaterialTheme.typography.labelLarge)
                SelectionContainer {
                    Text(state.location.path, style = MaterialTheme.typography.bodyMedium)
                }
                Text("要存到 Download，可先在里面新建「${stringResource(R.string.app_name)}」子文件夹，再选择「使用此文件夹」。",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onChoose, enabled = canChange) { Text("更改存放位置") }
                if (state.location.tree != null) {
                    TextButton(onClick = onUsePrivate, enabled = canChange) { Text("使用应用专属目录") }
                }
                if (state.movable > 0 && state.location.canVerifyOffline) {
                    FilledTonalButton(
                        onClick = { onTransfer(DownloadTransfer.Move) },
                        enabled = canChange && state.location.available,
                    ) {
                        Text("搬移已有下载（${state.movable} 章）")
                    }
                }
                if (state.copyable > 0) {
                    TextButton(onClick = { onTransfer(DownloadTransfer.Copy) }, enabled = canChange && state.location.available) {
                        Text("复制已有下载（${state.copyable} 章）")
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}

private fun DownloadLocation.shortPath(): String = if (tree == null) "应用专属目录" else path

@Composable
private fun DownloadQueueComic(
    tasks: List<DownloadTask>,
    active: OfflineKey?,
    expanded: Boolean,
    enabled: Boolean,
    canPrioritize: Boolean,
    onToggle: () -> Unit,
    onPause: () -> Unit,
    onContinue: () -> Unit,
    onPrioritize: () -> Unit,
) {
    val pending = tasks.count { it.runnable && it.key != active }
    val paused = tasks.count { it.paused && it.error == null }
    val waitingForSpace = tasks.count { it.waitingForSpace && !it.paused && it.error == null }
    val failed = tasks.count { it.error != null }
    val current = tasks.firstOrNull { it.key == active }
    val summary = listOfNotNull(
        current?.let { "正在下 ${it.chapter.title}" },
        "$pending 章排队".takeIf { pending > 0 },
        "$paused 章暂停".takeIf { paused > 0 },
        "$waitingForSpace 章等待空间".takeIf { waitingForSpace > 0 },
        "$failed 章失败".takeIf { failed > 0 },
    ).joinToString(" · ")
    Column {
        GlassSurface(onClick = onToggle, cornerRadius = 18.dp, classicColor = MaterialTheme.colorScheme.surface) {
            Row(
                Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(tasks.first().comic.summary.title, style = MaterialTheme.typography.titleSmall)
                    if (summary.isNotBlank()) Text(summary, style = MaterialTheme.typography.bodySmall)
                }
                Glyph(Symbol.Forward, Modifier.rotate(if (expanded) 90f else 0f))
            }
        }
        if (expanded) {
            FlowRow(Modifier.fillMaxWidth()) {
                if (tasks.any(DownloadTask::runnable) && canPrioritize) {
                    TextButton(onClick = onPrioritize, enabled = enabled) { Text("整部置顶") }
                }
                if (tasks.any { it.error == null && !it.paused }) {
                    TextButton(onClick = onPause, enabled = enabled) { Text("暂停整部") }
                }
                if (paused > 0) TextButton(onClick = onContinue, enabled = enabled) { Text("继续整部") }
            }
        }
    }
}

@Composable
private fun DownloadTaskCard(
    task: DownloadTask,
    active: Boolean,
    waiting: DownloadWait?,
    canAct: Boolean,
    canPrioritize: Boolean,
    showComic: Boolean = false,
    onContinue: (DownloadTask) -> Unit,
    onPause: (DownloadTask) -> Unit,
    onPrioritize: (DownloadTask) -> Unit,
    onDismiss: (DownloadTask) -> Unit,
    speed: DownloadSpeed? = null,
) {
    val context = LocalContext.current
    GlassSurface(cornerRadius = 18.dp, classicColor = MaterialTheme.colorScheme.surface) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (showComic) DownloadTitles(task.comic, task.chapter)
            else Text(task.chapter.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            if (task.repair != null) Text("补页", style = MaterialTheme.typography.labelMedium)
            val status = when {
                task.error != null -> task.error
                task.paused -> "已暂停"
                task.waitingForSpace -> "空间不足，已暂停"
                waiting != null -> waiting.label
                !active -> "等待下载"
                task.pageCount == 0 -> "正在读取图片列表"
                else -> "正在下载"
            }
            val detail = if (task.pageCount == 0) status else "$status · ${task.pagesDone} / ${task.pageCount} 页"
            val quality = if (task.quality == DownloadQuality.Original) "" else " · ${task.quality.title}"
            Text(detail + quality, style = MaterialTheme.typography.bodySmall,
                color = if (task.error == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error)
            val running = speed.takeIf { active && waiting == null && task.runnable }
            val traffic = listOfNotNull(
                task.bytesDone.takeIf { it > 0L }?.let { "已保存 ${Formatter.formatFileSize(context, it)}" },
                task.estimatedRemainingBytes?.let { "剩余约 ${Formatter.formatShortFileSize(context, it)}" },
                running?.let { "${Formatter.formatShortFileSize(context, it.bytesPerSecond)}/s" },
                running?.remainingSeconds?.let { "预计剩余 ${DateUtils.formatElapsedTime(it)}" },
                task.retries.takeIf { it > 0 }?.let { "累计重试 $it 次" },
            ).joinToString(" · ")
            if (traffic.isNotEmpty()) {
                Text(traffic, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (task.failureType == DownloadFailureType.Location) {
                Text(task.location.shortPath(), style = MaterialTheme.typography.bodySmall)
            }
            when {
                task.pageCount > 0 -> LinearProgressIndicator(
                    progress = { task.pagesDone.toFloat() / task.pageCount }, modifier = Modifier.fillMaxWidth(),
                )
                active && waiting == null -> LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (task.runnable) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { onPause(task) }, enabled = canAct) { Text("暂停") }
                    if (canPrioritize) TextButton(onClick = { onPrioritize(task) }, enabled = canAct) { Text("置顶") }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!task.waitingForSpace || task.paused || task.error != null) {
                        FilledTonalButton(onClick = { onContinue(task) }, enabled = canAct) {
                            Text(when {
                                task.failureType == DownloadFailureType.Location -> "重新授权"
                                task.error != null -> "重试"
                                else -> "继续"
                            })
                        }
                    }
                    TextButton(onClick = { onDismiss(task) }, enabled = canAct) { Text("移除") }
                }
            }
        }
    }
}

@Composable
private fun DownloadTitles(comic: ComicDetail, chapter: Chapter) {
    Text(comic.summary.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
    if (chapter.title != comic.summary.title) {
        Text(chapter.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
    }
}
