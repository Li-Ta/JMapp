
package io.jmapp.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch

@Composable
internal fun SearchScreen(
    state: SearchState,
    recent: ReadingProgress?,
    searches: List<SearchTerm>,
    scroll: LazyListState,
    onChange: (String) -> Unit,
    onSearch: () -> Unit,
    onRecentSearch: (SearchTerm) -> Unit,
    onClearSearches: () -> Unit,
    onComic: (String) -> Unit,
    onContinue: (ReadingProgress) -> Unit,
    onRetry: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(state.submitted == null, scroll) {
        if (state.submitted == null) scroll.scrollToItem(0)
    }
    val submit = {
        if (state.draft.isNotBlank()) {
            keyboard?.hide()
            focus.clearFocus()
            onSearch()
            scope.launch { scroll.scrollToItem(0) }
        }
    }

    CenteredContent(modifier) {
        LazyColumn(
            state = scroll,
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 26.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item {
                Text("搜索漫画", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = state.draft,
                        onValueChange = onChange,
                        placeholder = { Text("关键词、JM 编号或链接", maxLines = 1) },
                        leadingIcon = { Glyph(Symbol.Search) },
                        trailingIcon = if (state.draft.isBlank()) null else {
                            {
                                IconButton(
                                    onClick = { onChange("") },
                                    modifier = Modifier.semantics { contentDescription = "清空搜索词" },
                                ) {
                                    Glyph(Symbol.Clear)
                                }
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submit() }),
                        singleLine = true,
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.weight(1f).semantics { contentDescription = "关键词、JM 编号或链接" },
                    )
                    Button(
                        onClick = submit,
                        enabled = state.draft.isNotBlank(),
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier.height(56.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                    ) { Text("搜索", maxLines = 1) }
                }
            }
            if (state.submitted == null && searches.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("最近搜索", style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = onClearSearches) { Text("清空历史") }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(searches, key = { "${it.mode}:${it.text}" }) { term ->
                            AssistChip(
                                onClick = {
                                    keyboard?.hide()
                                    focus.clearFocus()
                                    onRecentSearch(term)
                                    scope.launch { scroll.scrollToItem(0) }
                                },
                                label = {
                                    Text(
                                        if (term.mode == SearchMode.Tag) "标签 · ${term.text}" else term.text,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                modifier = Modifier.widthIn(max = 230.dp),
                            )
                        }
                    }
                }
            }
            if (state.submitted == null && recent != null) {
                item {
                    Text(
                        "上次阅读",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 12.dp),
                    )
                }
                item { ResumeCard(recent) { onContinue(recent) } }
            }
            if (!state.submitted.isNullOrBlank() && state.entries.isNotEmpty()) {
                item {
                    Text(
                        if (state.mode == SearchMode.Tag) "标签「${state.submitted}」" else "「${state.submitted}」的搜索结果",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                }
            }
            items(state.entries, key = ComicSummary::id) { comic ->
                ComicCard(comic) { onComic(comic.id) }
            }
            if (state.loading) {
                item { LoadingPanel("正在搜索") }
            } else if (state.error != null) {
                item {
                    val rejectedLink = state.mode == SearchMode.Keyword && state.submitted?.let(::looksLikeWebLink) == true
                    StatusPanel(state.error, "重试".takeUnless { rejectedLink }, onRetry)
                }
            } else if (state.submitted != null && state.entries.isEmpty()) {
                item { StatusPanel("没有找到漫画，换个关键词试试") }
            } else if (state.nextPage != null) {
                item {
                    FilledTonalButton(onClick = onNext, modifier = Modifier.fillMaxWidth()) {
                        Text("加载更多")
                    }
                }
            }
        }
    }
}

@Composable
internal fun ContinueScreen(
    recent: List<ReadingProgress>,
    onContinue: (ReadingProgress) -> Unit,
    modifier: Modifier = Modifier,
) {
    CenteredContent(modifier) {
        LazyColumn(
            contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 26.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            item { Text("继续阅读", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
            if (recent.isEmpty()) {
                item { StatusPanel("开始阅读后，可从这里回到上次的位置") }
            }
            items(recent, key = { it.comic.id }) { record ->
                ResumeCard(record) { onContinue(record) }
            }
        }
    }
}

@Composable
internal fun DetailScreen(
    state: LoadState<ComicDetail>,
    reading: ComicReading,
    downloaded: Set<String>,
    signedIn: Boolean,
    favoriteEnabled: Boolean,
    onRetry: () -> Unit,
    onRead: (ComicDetail, Chapter, ReadingPosition?) -> Unit,
    onMark: (ComicDetail, Chapter, Boolean) -> Unit,
    onDownload: (ComicDetail) -> Unit,
    onFavorite: (ComicSummary) -> Unit,
    onTag: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    CenteredContent(modifier) {
        when (state) {
            LoadState.Loading -> LoadingPanel("正在加载漫画详情")
            is LoadState.Failed -> StatusPanel(state.message, "重试", onRetry)
            is LoadState.Ready -> {
                val comic = state.data
                val resumeIndex = comic.chapters.indexOfFirst { it.id == reading.lastChapterId }
                val resumeChapter = comic.chapters.getOrNull(resumeIndex)
                val resumeReading = resumeChapter?.let { reading.chapters[it.id] }
                val continueChapter = comic.continueChapter(reading)
                val chapterGroups = remember(comic.chapters) { comic.chapters.chunked(CHAPTERS_PER_GROUP) }
                var chosenGroup by rememberSaveable(comic.summary.id) { mutableStateOf<Int?>(null) }
                var chapterToMark by remember(comic.summary.id) { mutableStateOf<Chapter?>(null) }
                var filter by rememberSaveable(comic.summary.id) { mutableStateOf(ChapterFilter.All) }
                val visibleGroups = remember(chapterGroups, filter, downloaded, reading.chapters) {
                    chapterGroups.map { chapters ->
                        when (filter) {
                            ChapterFilter.All -> chapters
                            ChapterFilter.Unread -> chapters.filter { reading.chapters[it.id]?.finished != true }
                            ChapterFilter.Downloaded -> chapters.filter { it.id in downloaded }
                        }
                    }
                }
                val requestedGroup = chosenGroup ?: (resumeIndex.coerceAtLeast(0) / CHAPTERS_PER_GROUP)
                val expandedGroup = if (requestedGroup == -1 || visibleGroups.getOrNull(requestedGroup)?.isNotEmpty() == true) {
                    requestedGroup
                } else visibleGroups.indexOfFirst { it.isNotEmpty() }
                val scroll = rememberLazyListState()
                val hasTags = comic.tags.isNotEmpty()
                val hasDescription = comic.description.isNotBlank()
                LazyColumn(
                    state = scroll,
                    contentPadding = PaddingValues(18.dp, 22.dp, 18.dp, 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(key = "comic-heading", contentType = "heading") {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Cover(comic.summary.cover, Modifier.size(98.dp, 134.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Text(
                                    comic.summary.title,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                ComicMeta(comic.summary)
                            }
                        }
                    }
                    if (hasTags) {
                        item(key = "comic-tags", contentType = "tags") {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                comic.tags.distinct().forEach { tag ->
                                    AssistChip(
                                        onClick = { onTag(tag) },
                                        label = { Text(tag, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    )
                                }
                            }
                        }
                    }
                    if (hasDescription) {
                        item(key = "comic-description", contentType = "description") { Description(comic.description) }
                    }
                    item(key = "comic-actions", contentType = "actions") {
                        if (comic.needsPurchase) {
                            StatusPanel("此作品需要在原服务购买后阅读")
                        }
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (!comic.needsPurchase && continueChapter != null) {
                                Button(
                                    onClick = { onRead(comic, continueChapter, reading.chapters[continueChapter.id]?.position) },
                                ) {
                                    Text(if (reading.lastChapterId != null || reading.chapters.isNotEmpty()) "继续阅读" else "开始阅读")
                                }
                            }
                            FilledTonalButton(
                                onClick = { onFavorite(comic.summary) },
                                enabled = favoriteEnabled,
                            ) {
                                Text(if (signedIn) "收藏" else "登录后可收藏")
                            }
                            if (!comic.needsPurchase && comic.chapters.isNotEmpty()) {
                                FilledTonalButton(onClick = { onDownload(comic) }) { Text("下载") }
                            }
                        }
                        if (!comic.needsPurchase && comic.chapters.isNotEmpty() && continueChapter == null) {
                            Text("已追到最新", Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.titleSmall)
                        }
                        if (resumeChapter != null && resumeReading != null) {
                            val progress = if (resumeReading.finished) "已读完" else "第 ${resumeReading.position.pageIndex + 1} 页"
                            Text(
                                "上次阅读「${resumeChapter.title}」 · $progress",
                                Modifier.padding(top = 6.dp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                    item(key = "chapter-directory", contentType = "directory") {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("章节目录 · ${comic.chapters.size} 章", style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            if (chapterGroups.isNotEmpty()) TextButton(onClick = {
                                filter = ChapterFilter.All
                                chosenGroup = chapterGroups.lastIndex
                                val overviewItems = 3 + (if (hasTags) 1 else 0) + (if (hasDescription) 1 else 0)
                                val groupHeaders = if (chapterGroups.size > 1) chapterGroups.size else 0
                                // https://developer.android.com/reference/kotlin/androidx/compose/foundation/lazy/LazyListState#requestScrollToItem(kotlin.Int,kotlin.Int)
                                scroll.requestScrollToItem(overviewItems + groupHeaders + chapterGroups.last().lastIndex)
                            }) { Text("跳到最新章") }
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (entry in ChapterFilter.entries) {
                                FilterChip(selected = filter == entry, onClick = { filter = entry }, label = { Text(entry.title) })
                            }
                        }
                    }
                    if (visibleGroups.all { it.isEmpty() }) {
                        item(key = "chapter-empty", contentType = "status") {
                            StatusPanel(when (filter) {
                                ChapterFilter.Unread -> "暂无未读章节"
                                ChapterFilter.Downloaded -> "暂无已下载章节"
                                ChapterFilter.All -> "暂无章节"
                            })
                        }
                    }
                    visibleGroups.forEachIndexed { groupIndex, chapters ->
                        if (chapters.isEmpty()) return@forEachIndexed
                        val expanded = chapterGroups.size == 1 || expandedGroup == groupIndex
                        if (chapterGroups.size > 1) {
                            val start = groupIndex * CHAPTERS_PER_GROUP + 1
                            val end = start + chapterGroups[groupIndex].lastIndex
                            item(key = "chapter-group-$start", contentType = "chapter-group") {
                                ChapterGroupHeader(start, end, expanded) {
                                    chosenGroup = if (expanded) -1 else groupIndex
                                }
                            }
                        }
                        if (expanded) {
                            items(chapters, key = Chapter::id, contentType = { "chapter" }) { chapter ->
                                ChapterRow(
                                    chapter, reading.chapters[chapter.id], enabled = !comic.needsPurchase,
                                    downloaded = chapter.id in downloaded,
                                    onLongPress = { chapterToMark = chapter },
                                ) {
                                    onRead(comic, chapter, null)
                                }
                            }
                        }
                    }
                }
                chapterToMark?.let { chapter ->
                    val mark = reading.chapters[chapter.id]
                    AlertDialog(
                        onDismissRequest = { chapterToMark = null },
                        title = { Text(chapter.title) },
                        text = {
                            Text(when {
                                mark?.finished == true -> "已读完"
                                mark != null -> "阅读中 · 第 ${mark.position.pageIndex + 1} 页"
                                else -> "未读"
                            })
                        },
                        dismissButton = {
                            TextButton(onClick = { chapterToMark = null }) { Text("取消") }
                        },
                        confirmButton = {
                            if (mark != null) {
                                TextButton(onClick = {
                                    onMark(comic, chapter, false)
                                    chapterToMark = null
                                }) { Text("标记未读") }
                            }
                            if (mark?.finished != true) {
                                TextButton(onClick = {
                                    onMark(comic, chapter, true)
                                    chapterToMark = null
                                }) { Text("标记已读") }
                            }
                        },
                    )
                }
            }
        }
    }
}

private enum class ChapterFilter(val title: String) {
    All("全部"), Unread("只看未读"), Downloaded("只看已下载"),
}

internal const val CHAPTERS_PER_GROUP = 10

@Composable
private fun ChapterGroupHeader(start: Int, end: Int, expanded: Boolean, onToggle: () -> Unit) {
    val range = if (start == end) "第 $start 章" else "第 $start–$end 章"
    GlassSurface(
        onClick = onToggle,
        material = if (expanded) LiquidMaterial.Tinted else LiquidMaterial.Frosted,
        modifier = Modifier.fillMaxWidth().semantics {
            stateDescription = if (expanded) "已展开" else "已折叠"
        },
        classicColor = if (expanded) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        cornerRadius = 18.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(range, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Glyph(Symbol.Forward, Modifier.rotate(if (expanded) -90f else 90f))
        }
    }
}

@Composable
internal fun ChapterRow(
    chapter: Chapter,
    reading: ChapterReading?,
    enabled: Boolean = true,
    current: Boolean = false,
    downloaded: Boolean = false,
    onLongPress: (() -> Unit)? = null,
    onOpen: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val container = when {
        reading?.finished == true -> colors.primaryContainer
        reading != null || current -> colors.tertiaryContainer
        else -> colors.surface
    }
    val ink = when {
        reading?.finished == true -> colors.onPrimaryContainer
        reading != null || current -> colors.onTertiaryContainer
        else -> colors.onSurface
    }
    GlassSurface(
        material = if (reading != null || current) LiquidMaterial.Tinted else LiquidMaterial.Frosted,
        classicColor = container,
        contentColor = ink,
        liquidTint = if (reading != null || current) container else null,
        cornerRadius = 18.dp,
    ) {
        Row(
            Modifier.fillMaxWidth().combinedClickable(
                enabled = enabled,
                role = Role.Button,
                onLongClickLabel = if (onLongPress != null) "调整阅读状态" else null,
                onLongClick = onLongPress,
                onClick = onOpen,
            ).padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(chapter.title, style = MaterialTheme.typography.bodyLarge)
                if (reading != null) {
                    val progress = if (reading.finished) "已读完" else "阅读中 · 第 ${reading.position.pageIndex + 1} 页"
                    Text(progress, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                }
            }
            if (current) Text("当前章", style = MaterialTheme.typography.labelMedium)
            if (downloaded) Text("已下载", style = MaterialTheme.typography.labelMedium)
            Glyph(Symbol.Forward, color = ink)
        }
    }
}

@Composable
private fun Description(text: String) {
    var expanded by remember(text) { mutableStateOf(false) }
    var overflows by remember(text) { mutableStateOf(false) }
    Column {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
        )
        if (overflows) {
            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) "收起简介" else "展开简介")
            }
        }
    }
}

@Composable
internal fun ComicCard(
    comic: ComicSummary,
    onManage: (() -> Unit)? = null,
    manageEnabled: Boolean = true,
    favorite: FavoriteCardActions? = null,
    onClick: () -> Unit,
) {
    GlassSurface(
        material = if (favorite?.selected == true) LiquidMaterial.Lens else LiquidMaterial.Frosted,
        classicColor = if (favorite?.selected == true) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        cornerRadius = 22.dp,
    ) {
        Row(
            Modifier.fillMaxWidth().comicCardAction(favorite, onClick).padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(comic.cover, Modifier.size(55.dp, 76.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(comic.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                ComicMeta(comic)
                favorite?.bookmark?.let { FavoriteReadingLabel(it) }
                favorite?.update?.let { FavoriteUpdateLabel(it) }
            }
            FavoriteQuickActions(favorite, Modifier.widthIn(max = 112.dp))
            when {
                favorite?.selected != null -> FavoriteSelectionBox(favorite.selected)
                onManage != null -> FavoriteManageButton(onManage, manageEnabled)
                favorite?.onResume == null && favorite?.onDownloadUpdate == null ->
                    Glyph(Symbol.Forward, Modifier.size(22.dp), MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ComicMeta(comic: ComicSummary) {
    if (comic.author.isNotBlank()) {
        Text(
            comic.author,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Text("JM${comic.id}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun ResumeCard(progress: ReadingProgress, onClick: () -> Unit) {
    GlassSurface(
        onClick = onClick,
        material = LiquidMaterial.Tinted,
        classicColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        cornerRadius = 22.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(progress.comic.cover, Modifier.size(47.dp, 64.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(progress.comic.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(
                    "${progress.chapter.title} · ${progress.position.readingLabel(progress.finished)}",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Glyph(Symbol.Forward, Modifier.size(21.dp))
        }
    }
}

@Composable
internal fun Cover(url: String?, modifier: Modifier) {
    Box(
        modifier.clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(Symbol.Book, Modifier.size(23.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        if (url != null) {
            // https://coil-kt.github.io/coil/compose/#asyncimage
            AsyncImage(model = url, contentDescription = null, modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop)
        }
    }
}

@Composable
internal fun CenteredContent(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.widthIn(max = 680.dp).fillMaxSize()) { content() }
    }
}

@Composable
internal fun LoadingPanel(label: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun StatusPanel(message: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        if (onAction != null && action != null) TextButton(onClick = onAction) { Text(action) }
    }
}
