package io.manyu.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.first

internal data class CatalogShelf(
    val saved: Set<String> = emptySet(),
    val downloads: Set<String> = emptySet(),
    val updates: Set<String> = emptySet(),
    val history: Map<String, ReadingProgress> = emptyMap(),
    val hidden: Set<String> = emptySet(),
    val ignored: Set<String> = emptySet(),
    val blockedAuthors: Set<String> = emptySet(),
    val blockedWords: Set<String> = emptySet(),
    val blockedTags: Set<String> = emptySet(),
    val local: List<ComicSummary> = emptyList(),
    val open: (ComicSummary) -> Unit = {},
) {
    fun accepts(comic: ComicSummary) = comic.id !in hidden && comic.id !in ignored &&
        blockedWords.none { comic.title.contains(it, true) } &&
        blockedAuthors.none { a -> comic.author.split('·').any { it.trim().equals(a, true) } } &&
        comic.tags.none { canonicalTagKey(it) in blockedTags }
    fun actions(comic: ComicSummary) = FavoriteCardActions(null, null, { open(comic) }, null,
        longClickLabel = "快捷收藏与管理")
}
internal val LocalCatalog = compositionLocalOf { CatalogShelf() }

@Composable
internal fun rememberShelf(
    model: ReaderViewModel, local: LocalFavoritesState, recent: List<ReadingProgress>, cloud: List<ComicSummary>,
    onOpen: (ComicSummary) -> Unit,
): CatalogShelf {
    val saved = model.downloads.collectAsStateWithLifecycle().value.saved
    val followed by model.followedComics.collectAsStateWithLifecycle(emptyList())
    val blocked by model.blockedTags.collectAsStateWithLifecycle()
    val options = LocalOptions.current
    val open by rememberUpdatedState(onOpen)
    return remember(local, saved, followed, blocked, recent, options, cloud) {
        CatalogShelf(
            local.ids + cloud.map { it.id }, saved.map { it.key.comicId }.toSet(),
            followed.filter { it.updates.isNotEmpty() }.map { it.id }.toSet(),
            recent.associateBy { it.comic.id }, local.privateIds,
            options.tokens("discover.ignored"), options.tokens("discover.authors"), options.tokens("discover.words"),
            blocked.map(::canonicalTagKey).toSet(), local.comics,
        ) { open(it) }
    }
}

internal fun DownloadsState.publicOnly(local: LocalFavoritesState): DownloadsState {
    if (!local.loading && local.error == null && local.privateIds.isEmpty()) return this
    fun shown(id: String) = !local.loading && local.error == null && id !in local.privateIds
    return copy(saved = saved.filter { shown(it.key.comicId) }, copies = copies.filter { shown(it.key.comicId) },
        tasks = tasks.filter { shown(it.key.comicId) }, active = active?.takeIf { shown(it.comicId) },
        inspecting = inspecting?.takeIf { shown(it.comicId) },
        message = null)
}

@Composable
internal fun CoverBadges(comic: ComicSummary, modifier: Modifier = Modifier) {
    val options = LocalOptions.current
    val shelf = LocalCatalog.current
    val id = comic.id
    val mark = shelf.history[id]
    val labels = buildList {
        if (id in shelf.updates && options.flag("ui.badge.update", true)) add("更新")
        if (id in shelf.saved && options.flag("ui.badge.saved", true)) add("已藏")
        if (id in shelf.downloads && options.flag("ui.badge.offline", true)) add("已下载")
        if (mark != null && options.flag("ui.badge.reading", true)) add(if (mark.finished) "已读" else "第 ${mark.position.pageIndex + 1} 页")
        if (id in options.tokens("discover.fresh") && options.flag("ui.badge.new", true)) add("新作")
    }
    if (labels.isEmpty()) return
    FlowRow(modifier.padding(3.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        labels.forEach { label ->
            Surface(color = Color.Black.copy(alpha = 0.72f), contentColor = Color.White, shape = RoundedCornerShape(4.dp)) {
                Text(label, Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                    style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun QuickComicDialog(
    comic: ComicSummary, localModel: LocalFavoritesViewModel, local: LocalFavoritesState, model: ReaderViewModel,
    onPermission: () -> Unit, close: () -> Unit,
) {
    val followed = model.followedComics.collectAsStateWithLifecycle(emptyList()).value.any { it.id == comic.id }
    val saved = comic.id in local.ids
    val hidden = comic.id in local.privateIds
    val prefs = LocalContext.current.extras
    val opts = LocalOptions.current
    AlertDialog(onDismissRequest = close, title = { Text(comic.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column {
                if (hidden) Note("请在对应的加锁收藏夹中管理这部作品。")
                else {
                    TextButton({ close(); localModel.setSaved(comic, !saved) }, enabled = local.canEdit) {
                        Text(if (saved) "从本机收藏移除" else "加入本机收藏")
                    }
                    TextButton({
                        close()
                        model.setFollowedComics(listOf(comic), !followed)
                        if (!followed) onPermission()
                    }) { Text(if (followed) "停止追更" else "追更提醒") }
                    TextButton({
                        prefs.edit { putString("discover.ignored", (opts.tokens("discover.ignored") + comic.id).joinToString("\n")) }
                        close()
                    }) { Text("不感兴趣") }
                    comic.author.split('·').map(String::trim).filter(String::isNotBlank).take(3).forEach { author ->
                        TextButton({
                            prefs.edit { putString("discover.authors", (opts.tokens("discover.authors") + author).joinToString("\n")) }
                            close()
                        }) { Text("屏蔽作者 · $author", maxLines = 1) }
                    }
                }
            }
        }, confirmButton = { TextButton(close) { Text("关闭") } })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderCommentPanel(
    id: String, accountModel: AccountViewModel, login: Boolean, onLogin: (Boolean) -> Unit,
    onClose: () -> Unit, onAlbum: (String) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = { if (login) onLogin(false); onClose() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.88f).imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (login) "登录" else "漫画评论", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(onClose) { Text(if (login) "返回评论" else "继续阅读") }
            }
            CommentsScreen(id, accountModel, login, onLogin, Modifier.weight(1f), onAlbum)
        }
    }
}

@Composable
internal fun SaveGridPosition(key: String, state: LazyGridState, ready: Boolean) {
    val app = LocalContext.current
    val prefs = app.getSharedPreferences("list-positions", 0)
    val options = LocalOptions.current
    if (!ready || !options.flag("ui.restore", true) || options.paused || options.flag("privacy.search")) return
    val stored = remember(key) { prefs.getString(key, null)?.split(',') }
    LaunchedEffect(key, state) {
        if (state.firstVisibleItemIndex == 0 && state.firstVisibleItemScrollOffset == 0 && stored != null) {
            val index = stored.firstOrNull()?.toIntOrNull() ?: return@LaunchedEffect
            val offset = stored.getOrNull(1)?.toIntOrNull() ?: 0
            val size = snapshotFlow { state.layoutInfo.totalItemsCount }.first { it > 0 }
            if (index in 0 until size) state.scrollToItem(index, offset)
        }
    }
    fun save() {
        if (state.layoutInfo.totalItemsCount > 0) prefs.edit {
            putString(key, "${state.firstVisibleItemIndex},${state.firstVisibleItemScrollOffset}")
        }
    }
    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_STOP) { save() }
    DisposableEffect(key, state) { onDispose { save() } }
}
