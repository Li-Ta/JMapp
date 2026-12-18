package io.manyu.reader

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.random.Random

private enum class ShelfDialog {
    Tools, Create, Rename, Delete, Seal, Unseal, Unlock, Move, PermitMove, Actions, Filters, Remove, Download, Read, Copy,
}

@Composable
internal fun LocalFavoritesScreen(
    state: LocalFavoritesState,
    layout: CatalogLayout,
    reading: Map<String, ComicReading>,
    onOpen: (String) -> Unit,
    onResume: (String) -> Unit,
    onRemove: (ComicSummary) -> Unit,
    onRetry: () -> Unit,
    model: LocalFavoritesViewModel,
    accountModel: AccountViewModel,
    followed: List<FollowedComic>,
    downloads: DownloadsState,
    onFollow: (List<ComicSummary>, Boolean) -> Unit,
    onDownload: (List<ChapterDownloadRequest>) -> Unit,
    modifier: Modifier = Modifier,
) {
    var access by remember { mutableStateOf<FolderAccess?>(null) }
    var folderId by rememberSaveable { mutableStateOf("") }
    var dialog by remember { mutableStateOf<ShelfDialog?>(null) }
    var target by remember { mutableStateOf<LocalFolder?>(null) }
    val public = state.shelf
    val active = access
    val unlocked = if (active == null) public else key(active, public) {
        var result by remember { mutableStateOf<LocalShelf?>(null) }
        LaunchedEffect(active, public) {
            try {
                result = withContext(Dispatchers.Default) { public.open(active) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                access = null
            }
        }
        result
    }
    val folder = unlocked?.folders?.find { it.id == folderId && it.vault == null }
    val selectedFolder = folder?.id.orEmpty()
    val shelf = unlocked ?: public
    val context = LocalContext.current
    val appName = stringResource(R.string.app_name)
    val settings = remember(context) { context.extras }
    var filter by remember(selectedFolder, active) {
        val order = settings.getString("fav.order", null)
        mutableStateOf(LocalBookFilter(order = LocalBookOrder.entries.find { it.name == order }
            ?: LocalBookOrder.Added, randomSeed = Random.nextInt()))
    }
    var searching by remember(selectedFolder, active) { mutableStateOf(false) }
    var selecting by remember(selectedFolder, active) { mutableStateOf(false) }
    var selected by remember(selectedFolder, active) { mutableStateOf(emptySet<String>()) }
    val account by accountModel.state.collectAsStateWithLifecycle()
    val progress by model.progress.collectAsStateWithLifecycle()
    val watched = remember(followed) { followed.associateBy { it.id } }
    val saved = remember(downloads.saved) { downloads.saved.mapTo(mutableSetOf()) { it.key.comicId } }
    val books = remember(shelf, selectedFolder) { shelf.inFolder(selectedFolder) }
    val visible = remember(books, filter, watched, reading, saved) { filter.apply(books, reading, watched, saved) }
    val selectedBooks = visible.filter { it.id in selected }
    val ids = selectedBooks.mapTo(mutableSetOf(), LocalBook::id)
    val allFollowed = selectedBooks.all { it.id in watched }
    val allPinned = selectedBooks.all { it.pinned }
    val canEdit = state.canEdit && progress == null
    val permits = listOfNotNull(active)
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(model::exportFile)
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::importFile)
    }
    fun finishSelection() {
        selected = emptySet()
        selecting = false
        dialog = null
    }
    fun toggle(id: String) {
        selecting = true
        selected = if (id in selected) selected - id else selected + id
    }
    fun closePrivate() {
        if (active != null) folderId = ""
        access = null
        target = null
        finishSelection()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { closePrivate() }
    BackHandler(selecting || active != null) {
        if (selecting) finishSelection() else closePrivate()
    }
    LaunchedEffect(filter.order, selectedFolder, active, state.loading) {
        if (active == null && filter.order == LocalBookOrder.Updated && !state.loading) {
            model.check(books, loadTime = true, force = false)
        }
    }
    CenteredContent(modifier) {
        when {
            state.loading || unlocked == null -> LoadingPanel("正在读取本机收藏")
            state.error != null -> StatusPanel(state.error, "重试", onRetry)
            else -> Column(Modifier.fillMaxSize()) {
                val covers = remember(shelf) {
                    shelf.books.groupBy { it.folderId }.mapValues { (id, titles) ->
                        val coverId = shelf.folder(id).coverId
                        (titles.find { it.id == coverId } ?: titles.first()).comic.cover
                    }
                }
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(
                            selected = selectedFolder.isEmpty(), enabled = !selecting,
                            onClick = { closePrivate(); folderId = "" },
                            label = { Text("全部 ${public.books.size}") },
                        )
                    }
                    items(shelf.sortedFolders, key = LocalFolder::id) { entry ->
                        val locked = entry.vault != null
                        FilterChip(
                            selected = entry.id == selectedFolder, enabled = !selecting,
                            onClick = {
                                if (locked) {
                                    target = entry
                                    dialog = ShelfDialog.Unlock
                                } else if (entry.id != selectedFolder) {
                                    closePrivate()
                                    folderId = entry.id
                                }
                            },
                            leadingIcon = if (locked) null else {
                                { Cover(covers[entry.id], Modifier.size(24.dp)) }
                            },
                            label = { Text(listOfNotNull("置顶".takeIf { entry.pinned },
                                "已锁".takeIf { locked }, entry.name).joinToString(" · "), maxLines = 1) },
                        )
                    }
                    item {
                        TextButton(onClick = { dialog = ShelfDialog.Create }, enabled = !selecting && canEdit) {
                            Text("＋新建")
                        }
                    }
                }
                if (searching) {
                    OutlinedTextField(
                        value = filter.query,
                        onValueChange = { filter = filter.copy(query = it) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        singleLine = true,
                        placeholder = { Text("名称、作者、JM 编号或标签") },
                        trailingIcon = {
                            TextButton(onClick = { searching = false; filter = filter.copy(query = ""); finishSelection() }) {
                                Text("收起")
                            }
                        },
                        enabled = !selecting,
                    )
                }
                LazyRow(contentPadding = PaddingValues(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (selecting) {
                        item { Text("已选 ${ids.size}", Modifier.padding(horizontal = 8.dp)) }
                        item {
                            TextButton(onClick = { selected = visible.mapTo(mutableSetOf(), LocalBook::id) }) { Text("全选") }
                        }
                        item {
                            TextButton(onClick = { selected = visible.mapTo(mutableSetOf(), LocalBook::id) - selected }) {
                                Text("反选")
                            }
                        }
                        item {
                            TextButton(onClick = { dialog = ShelfDialog.Actions }, enabled = ids.isNotEmpty() && canEdit) {
                                Text("批量操作")
                            }
                        }
                        item { TextButton(onClick = ::finishSelection) { Text("完成") } }
                    } else {
                        if (active != null) item { TextButton(onClick = ::closePrivate) { Text("立即锁定") } }
                        item { TextButton(onClick = { searching = !searching; filter = filter.copy(query = "") }) { Text("搜索") } }
                        item { TextButton(onClick = { dialog = ShelfDialog.Filters }) { Text("筛选 · ${filter.order.label}") } }
                        item { TextButton(onClick = { selecting = true }, enabled = visible.isNotEmpty() && canEdit) { Text("多选") } }
                        item {
                            TextButton(onClick = { visible.randomOrNull()?.let { onResume(it.id) } }, enabled = visible.isNotEmpty()) {
                                Text("随机读")
                            }
                        }
                        item { TextButton(onClick = { dialog = ShelfDialog.Tools }) { Text("更多") } }
                    }
                }
                progress?.let { current ->
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${current.label} · ${current.completed} / ${current.size}", Modifier.weight(1f))
                        TextButton(onClick = model::cancelBatch) { Text("取消") }
                    }
                }
                key(selectedFolder, layout, filter) {
                    val grid = rememberLazyGridState()
                    val byId = remember(visible) { visible.associateBy { it.id } }
                    if (active == null && filter.query.isEmpty() && filter.order != LocalBookOrder.Randomized) {
                        SaveGridPosition("local-$selectedFolder-$layout-${filter.order}-${filter.read}", grid, visible.isNotEmpty())
                    }
                    ComicGrid(layout, Modifier.weight(1f), grid) {
                        item(key = "shelf-header", span = { GridItemSpan(maxLineSpan) }) {
                            when {
                                books.isEmpty() -> StatusPanel(if (selectedFolder.isEmpty()) "在漫画详情点「本机收藏」即可添加，无需登录。"
                                    else "这个收藏夹还是空的。长按其他收藏夹里的作品，可批量移入这里。")
                                visible.isEmpty() -> StatusPanel("没有符合条件的收藏", "重置筛选", {
                                    filter = LocalBookFilter(order = filter.order)
                                })
                                else -> Text(
                                    "${visible.size} 部 · " + if (active == null) "仅保存在本机，长按可多选" else "已解锁，离开页面自动锁定",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        comicEntries(
                            comics = visible.map(LocalBook::comic),
                            layout = layout,
                            onOpen = onOpen,
                            onManage = if (selecting) null else {
                                { comic -> selected = setOf(comic.id); dialog = ShelfDialog.Actions }
                            },
                            manageEnabled = canEdit,
                            favoriteActions = { comic ->
                                val bookmark = reading[comic.id]?.bookmark()
                                val book = byId.getValue(comic.id)
                                FavoriteCardActions(
                                    bookmark = bookmark,
                                    selected = (comic.id in selected).takeIf { selecting },
                                    onSelect = { toggle(comic.id) },
                                    onResume = if (bookmark == null || selecting) null else { { onResume(comic.id) } },
                                    followed = comic.id in watched,
                                    pinned = book.pinned,
                                    hasNew = book.unreadUpdates(reading[comic.id], watched[comic.id]).isNotEmpty(),
                                )
                            },
                        )
                    }
                }
            }
        }
    }
    val dismiss = { dialog = null }
    val currentDialog = dialog ?: return
    when (currentDialog) {
        ShelfDialog.Filters -> ShelfFilterDialog(filter, dismiss) {
            filter = it
            settings.edit { putString("fav.order", it.order.name) }
            dismiss()
        }
        ShelfDialog.Tools -> ShelfMenu("本机收藏", dismiss) {
            if (active == null) {
                ShelfOption("检查当前收藏夹更新", canEdit && books.isNotEmpty()) {
                    model.check(books, filter.order == LocalBookOrder.Updated)
                    dismiss()
                }
                ShelfOption("新建收藏夹", canEdit) { dialog = ShelfDialog.Create }
            }
            if (folder != null) {
                ShelfOption(if (folder.pinned) "取消收藏夹置顶" else "置顶收藏夹", canEdit) {
                    model.change("已更新收藏夹", permits) { it.changeFolder(it.folder(folder.id).copy(pinned = !folder.pinned)) }
                    dismiss()
                }
                if (folder.coverId != null) ShelfOption("恢复自动封面", canEdit) {
                    model.change("已恢复自动封面", permits) { it.changeFolder(it.folder(folder.id).copy(coverId = null)) }
                    dismiss()
                }
                if (folder.id != DEFAULT_LOCAL_FOLDER) {
                    ShelfOption("重命名收藏夹", canEdit) { dialog = ShelfDialog.Rename }
                    if (active == null) {
                        ShelfOption("设置独立密码", canEdit) { target = folder; dialog = ShelfDialog.Seal }
                        ShelfOption("删除收藏夹", canEdit) { dialog = ShelfDialog.Delete }
                    } else {
                        ShelfOption("取消密码保护", canEdit) { dialog = ShelfDialog.Unseal }
                    }
                }
            }
            if (active == null) {
                ShelfOption("导出本机收藏", canEdit) { dismiss(); export.launch("$appName-收藏.json") }
                ShelfOption("导入并合并收藏", canEdit) { dismiss(); restore.launch(arrayOf("application/json", "text/plain")) }
                Text("普通收藏按编号合并。加锁目录仍需原密码，备份含目录名称及编号索引，请妥善保管。",
                    style = MaterialTheme.typography.bodySmall)
                FollowDownloadOptions()
            }
        }
        ShelfDialog.Create, ShelfDialog.Rename -> {
            val existing = if (currentDialog == ShelfDialog.Rename) folder else null
            LocalFolderNameDialog(existing, shelf.folders, dismiss) { name ->
                model.change("已保存收藏夹", if (existing == null) emptyList() else permits) {
                    if (existing == null) it.addFolder(name) else it.changeFolder(it.folder(existing.id).copy(name = name))
                }
                dismiss()
            }
        }
        ShelfDialog.Delete -> if (folder != null) {
            ShelfConfirm("删除「${folder.name}」？", "其中的作品将移回默认收藏，阅读进度与下载保留。", dismiss) {
                model.change("已删除收藏夹") { it.deleteFolder(folder.id) }
                folderId = ""
                dismiss()
            }
        }
        ShelfDialog.Unseal -> if (active != null) {
            ShelfConfirm("取消密码保护？", "该收藏夹将恢复为普通收藏，作品会重新出现在全部收藏与相关记录中。", dismiss) {
                model.change("已取消密码保护") { it.open(active) }
                closePrivate()
            }
        }
        ShelfDialog.Unlock, ShelfDialog.Seal, ShelfDialog.PermitMove -> target?.let { destination ->
            FolderPasswordDialog(destination, currentDialog == ShelfDialog.Seal, public, dismiss) { key ->
                when (currentDialog) {
                    ShelfDialog.Seal -> {
                        model.change("已为此收藏夹加锁") { it.seal(key) }
                        folderId = ""
                    }
                    ShelfDialog.PermitMove -> {
                        model.change("已移动 ${ids.size} 部", permits + key) { it.move(ids, key.id) }
                        finishSelection()
                    }
                    else -> {
                        access = key
                        folderId = key.id
                    }
                }
                dismiss()
            }
        }
        ShelfDialog.Actions -> ShelfMenu("管理 ${ids.size} 部收藏", dismiss) {
            val selectedOne = selectedBooks.singleOrNull()
            if (selectedOne != null) {
                ShelfOption("设为「${shelf.folder(selectedOne.folderId).name}」封面", canEdit) {
                    model.change("已更新收藏夹封面", permits) {
                        it.changeFolder(it.folder(selectedOne.folderId).copy(coverId = selectedOne.id))
                    }
                    finishSelection()
                }
            }
            ShelfOption(if (allPinned) "取消置顶" else "置顶作品", canEdit) {
                model.change("已更新置顶", permits) {
                    it.copy(books = it.books.map { book -> if (book.id in ids) book.copy(pinned = !allPinned) else book })
                }
                finishSelection()
            }
            ShelfOption("移动到收藏夹", canEdit) { dialog = ShelfDialog.Move }
            if (active == null) {
                ShelfOption(if (allFollowed) "取消追更" else "开启追更提醒", canEdit) {
                    onFollow(selectedBooks.map { it.comic }, !allFollowed)
                    finishSelection()
                }
                ShelfOption("下载全部章节", canEdit) { dialog = ShelfDialog.Download }
                ShelfOption("标为已读", canEdit) { dialog = ShelfDialog.Read }
                ShelfOption(if (account.account == null) "复制到云端（请先登录）" else "复制到云端",
                    account.account != null && !account.busy && canEdit) { dialog = ShelfDialog.Copy }
            } else {
                Text("移回普通收藏后可追更、下载、批量标为已读或复制到云端。", style = MaterialTheme.typography.bodySmall)
            }
            ShelfOption("移除收藏", canEdit) { dialog = ShelfDialog.Remove }
        }
        ShelfDialog.Move -> ShelfMenu("移动到收藏夹", dismiss) {
            if (active != null) Text("移至普通收藏夹后，作品会出现在全部收藏与相关记录中。")
            val targets = shelf.folders.filter { destination -> selectedBooks.any { it.folderId != destination.id } }
            if (targets.isEmpty()) Text("请先在「更多」中新建收藏夹。")
            targets.forEach { destination ->
                ShelfOption(destination.name + if (destination.vault != null) " · 已锁" else "", canEdit) {
                    if (destination.vault != null) {
                        target = destination
                        dialog = ShelfDialog.PermitMove
                    } else {
                        model.change("已移动 ${ids.size} 部", permits) { it.move(ids, destination.id) }
                        finishSelection()
                    }
                }
            }
        }
        ShelfDialog.Remove -> ShelfConfirm("移除 ${ids.size} 部本机收藏？",
            if (active == null) "阅读进度、已下载章节与云端收藏都会保留。"
            else "移除后这些作品将失去密码保护，已有阅读记录、下载和追更将重新显示，之后备份也会包含相关记录。", dismiss) {
            if (selectedBooks.size == 1 && active == null) onRemove(selectedBooks.single().comic)
            else model.change("已移除 ${ids.size} 部", permits) { it.move(ids, null) }
            finishSelection()
        }
        ShelfDialog.Download -> ShelfConfirm("下载 ${ids.size} 部作品？", "加入全部可下载章节，跳过已下载和排队中的章节。", dismiss) {
            model.download(selectedBooks, onDownload)
            finishSelection()
        }
        ShelfDialog.Read -> ShelfConfirm("将 ${ids.size} 部作品标为已读？", "标记现有章节并保留页码。", dismiss) {
            model.markRead(selectedBooks)
            finishSelection()
        }
        ShelfDialog.Copy -> {
            val owner = account.account ?: return
            ShelfConfirm("复制到 ${owner.displayName} 的云端收藏？",
                "复制 ${ids.size} 部到云端默认收藏，保留本机收藏和已有云端目录。", dismiss) {
                accountModel.copyLocalFavorites(selectedBooks.map { it.comic }, owner.id)
                finishSelection()
            }
        }
    }
}
