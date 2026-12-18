
package io.manyu.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Checkbox
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal data class FavoriteUpdateResults(
    val updates: Map<String, FavoriteUpdate>,
    val downloadable: Map<String, FavoriteUpdate>,
    val onlyUpdates: Boolean,
    val checking: Boolean,
    val checked: Int,
    val failures: Int,
)

@Composable
internal fun FavoritesScreen(
    state: FavoritesState,
    account: AccountState,
    layout: CatalogLayout,
    onLogin: () -> Unit,
    onRefresh: () -> Unit,
    onRetryUpdates: () -> Unit,
    onFolder: (Int) -> Unit,
    onOrder: (FavoriteOrder) -> Unit,
    onCreate: (String) -> Unit,
    onRename: (Int, String) -> Unit,
    onDelete: (Int) -> Unit,
    bookmarks: Map<String, ReadingBookmark>,
    tracking: FavoriteUpdateResults,
    onToggleUpdates: () -> Unit,
    onOpenUpdate: (String, String) -> Unit,
    onDownloadUpdates: (List<FavoriteUpdate>) -> Unit,
    followed: List<FollowedComic>,
    followNotificationsEnabled: Boolean,
    onFollow: (List<ComicSummary>, Boolean) -> Unit,
    onFollowNotificationSettings: () -> Unit,
    onNext: () -> Unit,
    onOpen: (String) -> Unit,
    onResume: (String) -> Unit,
    onManage: (ComicSummary) -> Unit,
    onMultiselect: () -> Unit,
    onSelect: (String) -> Unit,
    onClearSelection: () -> Unit,
    onBatch: (FavoriteFolder?) -> Unit,
    onCopyToLocal: (List<ComicSummary>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accountId = account.account?.id
    CenteredContent(modifier) {
        if (accountId == null) {
            if (account.busy) LoadingPanel("正在读取账号")
            else StatusPanel(account.message ?: "登录 JM 账号后可查看云端收藏", "去登录", onLogin)
        } else {
            var newFolder by remember { mutableStateOf(false) }
            var renaming by rememberSaveable(accountId) { mutableStateOf<Int?>(null) }
            var pendingDelete by rememberSaveable(accountId) { mutableStateOf<Int?>(null) }
            var batchMove by remember { mutableStateOf(false) }
            var batchRemove by remember { mutableStateOf(false) }
            var copyLocal by remember { mutableStateOf(false) }
            var managingFollows by rememberSaveable { mutableStateOf(false) }
            val selectedFolder = state.folders.firstOrNull { it.id == state.folderId && it.id > 0 }
            val targetFolders = state.folders.filter { it.id > 0 && it.id != state.folderId }
            val canBatch = !account.busy && state.selectedIds.isNotEmpty()
            val followedIds = remember(followed) { followed.mapTo(mutableSetOf(), FollowedComic::id) }
            val hidden = LocalCatalog.current.hidden
            val publicComics = state.comics.filterNot { it.id in hidden }
            val selectedComics = publicComics.filter { it.id in state.selectedIds }
            val allFollowed = selectedComics.isNotEmpty() && selectedComics.all { it.id in followedIds }
            val selectedUpdates = state.comics.mapNotNull { comic ->
                tracking.downloadable[comic.id]?.takeIf { comic.id in state.selectedIds }
            }
            Column(Modifier.fillMaxSize()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(state.folders, key = FavoriteFolder::id) { folder ->
                        FilterChip(
                            selected = folder.id == state.folderId,
                            onClick = { onFolder(folder.id) },
                            enabled = !account.busy && !state.selecting,
                            label = { Text(folder.title, maxLines = 1) },
                        )
                    }
                }
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FavoriteOrder.entries.forEach { order ->
                        FilterChip(
                            selected = order == state.order,
                            onClick = { onOrder(order) },
                            enabled = !account.busy && !state.selecting,
                            label = { Text(order.title, maxLines = 1) },
                        )
                    }
                    FilterChip(
                        selected = tracking.onlyUpdates,
                        onClick = onToggleUpdates,
                        enabled = !state.selecting && (tracking.onlyUpdates || !account.busy && !state.loading),
                        label = { Text("只看有更新") },
                    )
                }
                if (state.selecting) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                    ) {
                        Text("已选 ${state.selectedIds.size} 部", Modifier.align(Alignment.CenterVertically).padding(horizontal = 6.dp),
                            style = MaterialTheme.typography.labelLarge)
                        TextButton(onClick = { batchMove = true }, enabled = canBatch && targetFolders.isNotEmpty()) {
                            Text("换目录")
                        }
                        TextButton(onClick = { copyLocal = true }, enabled = canBatch) { Text("复制到本机") }
                        TextButton(onClick = { batchRemove = true }, enabled = canBatch) { Text("取消收藏") }
                        if (selectedUpdates.isNotEmpty()) {
                            TextButton(onClick = { onDownloadUpdates(selectedUpdates) }, enabled = canBatch) {
                                Text("下载新章")
                            }
                        }
                        TextButton(onClick = { onFollow(selectedComics, !allFollowed) }, enabled = canBatch) {
                            Text(if (allFollowed) "取消追更" else "追更提醒")
                        }
                        TextButton(onClick = onClearSelection, enabled = !account.busy) { Text("完成") }
                    }
                    if (account.busy && !state.loading) LoadingPanel("正在处理收藏")
                    state.batchMessage?.let {
                        Text(it, Modifier.padding(horizontal = 18.dp, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                } else {
                    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        TextButton(onClick = { newFolder = true }, enabled = !account.busy) { Text("新建目录") }
                        if (selectedFolder != null) {
                            TextButton(onClick = { renaming = selectedFolder.id }, enabled = !account.busy) { Text("重命名") }
                            TextButton(onClick = { pendingDelete = selectedFolder.id }, enabled = !account.busy) { Text("删除目录") }
                        }
                        TextButton(onClick = onRefresh, enabled = !account.busy) { Text("刷新") }
                        TextButton(onClick = onMultiselect, enabled = !account.busy && state.comics.isNotEmpty()) {
                            Text("多选")
                        }
                        TextButton(onClick = { managingFollows = true }) {
                            Text(if (followed.isEmpty()) "追更管理" else "追更管理（${followed.size}）")
                        }
                    }
                }
                val visibleComics = if (tracking.onlyUpdates) publicComics.filter { it.id in tracking.updates } else publicComics
                key(state.folderId, state.order, layout, tracking.onlyUpdates) {
                    val grid = rememberLazyGridState()
                    SaveGridPosition("cloud-${accountId.hashCode()}-${state.folderId}-$layout-${state.order}-${tracking.onlyUpdates}",
                        grid, visibleComics.isNotEmpty())
                    ComicGrid(layout, Modifier.weight(1f), grid) {
                        comicEntries(
                            comics = visibleComics,
                            layout = layout,
                            onOpen = { id ->
                                val update = tracking.updates[id]?.takeIf { tracking.onlyUpdates }
                                if (update == null) onOpen(id) else onOpenUpdate(id, update.first.id)
                            },
                            onManage = onManage.takeUnless { state.selecting },
                            manageEnabled = !account.busy,
                            favoriteActions = { comic ->
                                val bookmark = bookmarks[comic.id]
                                val update = tracking.updates[comic.id]
                                val jumpTo = update?.takeIf { tracking.onlyUpdates }?.first
                                FavoriteCardActions(
                                    bookmark = bookmark,
                                    selected = (comic.id in state.selectedIds).takeIf { state.selecting },
                                    onSelect = { onSelect(comic.id) },
                                    onResume = when {
                                        state.selecting -> null
                                        jumpTo != null -> { { onOpenUpdate(comic.id, jumpTo.id) } }
                                        bookmark != null -> { { onResume(comic.id) } }
                                        else -> null
                                    },
                                    update = update,
                                    followed = comic.id in followedIds,
                                    resumeLabel = if (jumpTo != null) "看更新" else "续读",
                                    onDownloadUpdate = tracking.downloadable[comic.id]
                                        ?.takeUnless { state.selecting || account.busy }
                                        ?.let { pending -> { onDownloadUpdates(listOf(pending)) } },
                                )
                            },
                        )
                        item(key = "favorite-status", contentType = "status", span = { GridItemSpan(maxLineSpan) }) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                when {
                                    state.loading || !state.attempted -> LoadingPanel("正在读取收藏")
                                    state.error != null -> StatusPanel(state.error, "重试", if (state.selecting) onNext else onRefresh)
                                    publicComics.isEmpty() && state.nextPage == null -> StatusPanel("这个目录还没有可显示的收藏")
                                    tracking.onlyUpdates && tracking.checking -> LoadingPanel(
                                        if (selectedFolder == null) "正在检查全部收藏，已查看 ${tracking.checked} 部"
                                        else "正在检查「${selectedFolder.title}」里的收藏，已查看 ${tracking.checked} 部",
                                    )
                                    tracking.onlyUpdates && visibleComics.isEmpty() && tracking.failures == 0 ->
                                        StatusPanel("这个目录暂无新章")
                                    !tracking.onlyUpdates && state.nextPage != null -> FilledTonalButton(
                                        onClick = onNext, enabled = !account.busy, modifier = Modifier.fillMaxWidth(),
                                    ) { Text("加载更多") }
                                }
                                if (tracking.onlyUpdates && tracking.failures > 0) {
                                    StatusPanel(
                                        "${tracking.failures} 部漫画未能检查更新",
                                        "重试失败项".takeUnless { tracking.checking || account.busy },
                                        onRetryUpdates,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            if (newFolder) {
                FolderNameDialog(
                    onDismiss = { newFolder = false },
                    onSave = { name ->
                        newFolder = false
                        onCreate(name)
                    },
                )
            }
            state.folders.firstOrNull { it.id == renaming }?.let { folder ->
                FolderNameDialog(
                    folder = folder,
                    onDismiss = { renaming = null },
                    onSave = { name ->
                        renaming = null
                        onRename(folder.id, name)
                    },
                )
            }
            if (batchMove) {
                BatchMoveDialog(targetFolders, state.selectedIds.size, onDismiss = { batchMove = false }) { folder ->
                    batchMove = false
                    onBatch(folder)
                }
            }
            if (managingFollows) {
                FollowedComicsDialog(
                    followed, followNotificationsEnabled, onFollowNotificationSettings,
                    onRemove = { onFollow(listOf(ComicSummary(it.id, it.title, "", null)), false) },
                    onClose = { managingFollows = false },
                )
            }
            if (copyLocal) {
                AlertDialog(
                    onDismissRequest = { copyLocal = false },
                    title = { Text("复制到本机收藏？") },
                    text = { Text("将所选 ${selectedComics.size} 部作品加入本机默认收藏，已有收藏会跳过。云端原目录保持不变。") },
                    confirmButton = {
                        TextButton(onClick = {
                            copyLocal = false
                            onCopyToLocal(selectedComics)
                            onClearSelection()
                        }, enabled = canBatch) { Text("复制") }
                    },
                    dismissButton = { TextButton(onClick = { copyLocal = false }) { Text("取消") } },
                )
            }
            if (batchRemove) {
                AlertDialog(
                    onDismissRequest = { batchRemove = false },
                    title = { Text("取消 ${state.selectedIds.size} 部收藏？") },
                    text = { Text("这些漫画将从 JM 账号的收藏中移除。") },
                    confirmButton = {
                        TextButton(onClick = {
                            batchRemove = false
                            onBatch(null)
                        }, enabled = canBatch) { Text("确认取消收藏", color = MaterialTheme.colorScheme.error) }
                    },
                    dismissButton = { TextButton(onClick = { batchRemove = false }) { Text("返回") } },
                )
            }
            val folderToDelete = state.folders.firstOrNull { it.id == pendingDelete && it.id > 0 }
            if (folderToDelete != null) {
                DeleteFolderDialog(
                    folder = folderToDelete,
                    busy = account.busy,
                    onDismiss = { pendingDelete = null },
                    onConfirm = {
                        pendingDelete = null
                        onDelete(folderToDelete.id)
                    },
                )
            }
        }
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun FavoriteSourceTabs(local: Boolean, enabled: Boolean, onSelect: (Boolean) -> Unit) {
    PrimaryTabRow(selectedTabIndex = if (local) 0 else 1, containerColor = androidx.compose.ui.graphics.Color.Transparent) {
        for (isLocal in listOf(true, false)) {
            Tab(
                selected = isLocal == local,
                onClick = { onSelect(isLocal) },
                enabled = enabled,
                selectedContentColor = MaterialTheme.colorScheme.primary,
                unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                text = { Text(if (isLocal) "本机收藏" else "云端收藏") },
            )
        }
    }
}

@Composable
internal fun LocalFavoriteButton(
    comic: ComicSummary,
    state: LocalFavoritesState,
    onChange: (ComicSummary, Boolean) -> Unit,
    onRetry: () -> Unit,
) {
    val saved = comic.id in state.ids
    var removing by rememberSaveable(comic.id) { mutableStateOf(false) }
    FilledTonalButton(
        enabled = state.canEdit || state.error != null,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        onClick = {
            when {
                state.error != null -> onRetry()
                saved -> removing = true
                else -> onChange(comic, true)
            }
        },
    ) {
        Text(when {
            state.error != null -> "重试本机收藏"
            saved -> "已收藏到本机"
            else -> "本机收藏"
        })
    }
    if (saved && removing) {
        RemoveLocalFavoriteDialog(comic, state.canEdit, onDismiss = { removing = false }) { onChange(comic, false) }
    }
}

@Composable
private fun RemoveLocalFavoriteDialog(comic: ComicSummary, enabled: Boolean, onDismiss: () -> Unit, onRemove: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("移除本机收藏？") },
        text = { Text("将从本机收藏中移除《${comic.title}》，保留阅读进度和已下载的章节。") },
        confirmButton = {
            TextButton(onClick = { onDismiss(); onRemove() }, enabled = enabled) {
                Text("移除", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

internal data class FavoriteCardActions(
    val bookmark: ReadingBookmark?,
    val selected: Boolean?,
    val onSelect: () -> Unit,
    val onResume: (() -> Unit)?,
    val update: FavoriteUpdate? = null,
    val resumeLabel: String = "续读",
    val onDownloadUpdate: (() -> Unit)? = null,
    val followed: Boolean = false,
    val longClickLabel: String = "选择收藏",
    val pinned: Boolean = false,
    val hasNew: Boolean = false,
)

@Composable
internal fun FavoriteQuickActions(actions: FavoriteCardActions?, modifier: Modifier = Modifier) {
    if (actions == null) return
    FlowRow(modifier, verticalArrangement = Arrangement.Center) {
        if (actions.pinned) Text("置顶", Modifier.align(Alignment.CenterVertically).padding(horizontal = 6.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        if (actions.hasNew) Text("有更新", Modifier.align(Alignment.CenterVertically).padding(horizontal = 6.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
        if (actions.followed) Text("追更中", Modifier.align(Alignment.CenterVertically).padding(horizontal = 6.dp),
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        actions.onResume?.let { TextButton(onClick = it) { Text(actions.resumeLabel) } }
        actions.onDownloadUpdate?.let { TextButton(onClick = it) { Text("下载新章") } }
    }
}

@Composable
private fun FollowedComicsDialog(
    followed: List<FollowedComic>,
    notificationsEnabled: Boolean,
    onNotificationSettings: () -> Unit,
    onRemove: (FollowedComic) -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("追更提醒") },
        text = {
            Column {
                if (!notificationsEnabled) {
                    Text("允许通知后可收到新章提醒", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onNotificationSettings) { Text("通知设置") }
                }
                if (followed.isEmpty()) Text("在收藏中多选漫画，再点「追更提醒」。")
                else LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(followed, key = FollowedComic::id) { comic ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(comic.title, Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            TextButton(onClick = { onRemove(comic) }) { Text("取消追更") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}

@Composable
internal fun FavoriteUpdateLabel(update: FavoriteUpdate) {
    Text(
        if (update.cached) "上次检查 · 新增 ${update.count} 章"
        else "新增 ${update.count} 章 · 从 ${update.first.title} 开始",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

internal fun Modifier.comicCardAction(favorite: FavoriteCardActions?, onOpen: () -> Unit): Modifier {
    val selected = favorite?.selected
    val selectionState = if (selected == null) this else semantics {
        stateDescription = if (selected) "已选中" else "未选中"
    }
    return selectionState.combinedClickable(
        role = Role.Button,
        onLongClickLabel = favorite?.longClickLabel,
        onLongClick = favorite?.onSelect,
        onClick = if (selected != null) favorite.onSelect else onOpen,
    )
}

@Composable
internal fun FavoriteReadingLabel(bookmark: ReadingBookmark) {
    val chapter = bookmark.chapterTitle.ifBlank { "上次阅读" }
    val position = bookmark.mark?.let { it.position.readingLabel(it.atEnd) } ?: "未读"
    Text(
        "$chapter · $position",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelSmall,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun FavoriteSelectionBox(selected: Boolean, modifier: Modifier = Modifier) {
    Checkbox(checked = selected, onCheckedChange = null, modifier = modifier)
}

@Composable
private fun DeleteFolderDialog(
    folder: FavoriteFolder,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除「${folder.title}」？") },
        text = { Text("目录将从 JM 账号中删除。想保留里面的收藏，可以先把漫画移到其他目录。") },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = !busy) {
                Text("确认删除", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun FavoriteManageButton(onClick: () -> Unit, enabled: Boolean, modifier: Modifier = Modifier) {
    FilledTonalIconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.semantics { contentDescription = "管理收藏" },
    ) { Glyph(Symbol.More) }
}

@Composable
internal fun FavoriteFolderDialog(
    editor: FavoriteEditor,
    busy: Boolean,
    onSelect: (FavoriteFolder?) -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
) {
    val options = editor.options
    val folders = options?.let {
        if (it.saved) it.folders else listOf(FavoriteFolder(0, "默认收藏")) + it.folders
    }.orEmpty()
    var selection by rememberSaveable(editor.comic.id) { mutableIntStateOf(-1) }
    val selected = folders.firstOrNull { it.id == selection } ?: folders.firstOrNull { it.id == 0 }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(if (options?.saved == true) "管理收藏" else "收藏到目录") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(editor.comic.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (editor.error != null) {
                    Text(editor.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                when {
                    editor.saving -> LoadingPanel("正在保存收藏")
                    options == null && editor.error == null -> LoadingPanel("正在读取收藏目录")
                    folders.isNotEmpty() -> {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp).selectableGroup()) {
                            items(folders, key = FavoriteFolder::id) { folder ->
                                val chosen = selected == folder
                                Row(
                                    Modifier.fillMaxWidth().selectable(
                                        selected = chosen,
                                        enabled = !busy,
                                        role = Role.RadioButton,
                                        onClick = { selection = folder.id },
                                    ).padding(vertical = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    RadioButton(selected = chosen, onClick = null, enabled = !busy)
                                    Text(folder.title, style = MaterialTheme.typography.bodyLarge)
                                }
                            }
                        }
                    }
                    options?.saved == true -> Text("可在个人中心的收藏里新建目录")
                }
                if (options?.saved == true && !editor.saving) {
                    TextButton(onClick = { onSelect(null) }, enabled = !busy) { Text("取消收藏") }
                }
            }
        },
        confirmButton = {
            if (options == null && editor.error != null) {
                TextButton(onClick = onRetry, enabled = !busy) { Text("重试") }
            } else if (options != null && folders.isNotEmpty()) {
                TextButton(onClick = { selected?.let(onSelect) }, enabled = selected != null && !busy) {
                    Text(if (options.saved) "移动到此目录" else "收藏到此目录")
                }
            }
        },
        dismissButton = { TextButton(onClick = onClose, enabled = !editor.saving) { Text("关闭") } },
    )
}

@Composable
private fun FolderNameDialog(folder: FavoriteFolder? = null, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var title by rememberSaveable(folder?.id) { mutableStateOf(folder?.title.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (folder == null) "新建收藏目录" else "重命名目录") },
        text = {
            OutlinedTextField(
                value = title,
                onValueChange = { title = it },
                label = { Text("目录名称") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(onClick = { onSave(title) }, enabled = title.isNotBlank() && title.trim() != folder?.title) {
                Text(if (folder == null) "创建" else "保存")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun BatchMoveDialog(
    folders: List<FavoriteFolder>,
    count: Int,
    onDismiss: () -> Unit,
    onMove: (FavoriteFolder) -> Unit,
) {
    var id by rememberSaveable { mutableStateOf<Int?>(null) }
    val selected = folders.firstOrNull { it.id == id }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("移动 $count 部收藏") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 260.dp).selectableGroup()) {
                items(folders, key = FavoriteFolder::id) { folder ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected == folder, role = Role.RadioButton) {
                            id = folder.id
                        }.padding(vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = selected == folder, onClick = null)
                        Text(folder.title)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { selected?.let(onMove) }, enabled = selected != null) { Text("移到此目录") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
