
package io.manyu.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first

@Composable
internal fun HomeScreen(
    feed: HomeFeed,
    recommendations: RecommendationsState,
    weeklyPicks: LoadState<WeeklyPicksData>?,
    serialization: SerializationState,
    promotes: LoadState<List<PromoteSection>>?,
    layout: CatalogLayout,
    latest: ReadingProgress?,
    scroll: LazyGridState,
    onSelectFeed: (HomeFeed) -> Unit,
    onSelectWeeklyIssue: (String) -> Unit,
    onReloadWeekly: () -> Unit,
    onLoadMoreSerialization: () -> Unit,
    onReloadSerialization: () -> Unit,
    onReloadPromotes: () -> Unit,
    onSearch: () -> Unit,
    onRefresh: () -> Unit,
    onExplore: () -> Unit,
    onSubscriptions: () -> Unit,
    onComic: (String) -> Unit,
    onContinue: (ReadingProgress) -> Unit,
    modifier: Modifier = Modifier,
) {
    val options = LocalOptions.current
    val shelf = LocalCatalog.current
    val feeds = options.feeds
    val selected = remember(recommendations.comics, options, shelf) {
        personalized(recommendations.comics.filter(shelf::accepts), shelf, options)
    }
    val serial = remember(serialization.entries, shelf) { serialization.entries.filter(shelf::accepts) }
    SaveGridPosition("home-" + feed.name, scroll, when (feed) {
        HomeFeed.Serialization -> serial.isNotEmpty()
        HomeFeed.Weekly -> weeklyPicks is LoadState.Ready
        HomeFeed.Promote -> promotes is LoadState.Ready
        HomeFeed.Recommend -> !recommendations.refreshing
    })
    if (feed == HomeFeed.Serialization) {
        LoadMoreNearEnd(
            scroll, serial,
            serialization.nextPage != null && !serialization.loading && serialization.error == null,
            onLoadMoreSerialization,
        )
    }
    ComicGrid(layout, modifier, state = scroll) {
        item(key = "home-search", contentType = "search", span = { GridItemSpan(maxLineSpan) }) {
            GlassSurface(
                onClick = onSearch,
                material = LiquidMaterial.Tinted,
                classicColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                cornerRadius = 24.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 17.dp, vertical = 15.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(Symbol.Search)
                    Text("搜索漫画、标签、作者或链接", modifier = Modifier.weight(1f))
                    Glyph(Symbol.Forward, Modifier.size(20.dp))
                }
            }
        }
        item(key = "home-discover", span = { GridItemSpan(maxLineSpan) }) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton(onClick = onExplore, modifier = Modifier.weight(1f)) { Text("随便看看") }
                FilledTonalButton(onClick = onSubscriptions, modifier = Modifier.weight(1f)) { Text("我的订阅") }
            }
        }
        if (latest != null) {
            item(key = "home-resume", contentType = "resume", span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("上次阅读", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    ResumeCard(latest) { onContinue(latest) }
                }
            }
        }
        item(key = "home-feed-tabs", contentType = "feed-tabs", span = { GridItemSpan(maxLineSpan) }) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(feeds, key = HomeFeed::name) { entry ->
                    FilterChip(
                        selected = feed == entry,
                        onClick = { onSelectFeed(entry) },
                        label = { Text(entry.title, maxLines = 1) },
                    )
                }
            }
        }
        when (feed) {
            HomeFeed.Recommend -> {
                item(key = "home-recommendations", contentType = "heading", span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("推荐漫画", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        if (recommendations.comics.isNotEmpty()) {
                            TextButton(onClick = onRefresh, enabled = !recommendations.refreshing) {
                                Text(if (recommendations.refreshing) "刷新中" else "换一批")
                            }
                        }
                    }
                }
                val error = recommendations.error
                if (error != null || selected.isEmpty()) {
                    item(key = "home-recommendations-status", contentType = "status", span = { GridItemSpan(maxLineSpan) }) {
                        when {
                            recommendations.refreshing -> LoadingPanel("正在加载推荐")
                            error != null -> StatusPanel(
                                if (recommendations.comics.isEmpty()) error else "刷新失败 · 显示上次推荐",
                                "重试",
                                onRefresh,
                            )
                            else -> StatusPanel("暂无推荐", "刷新", onRefresh)
                        }
                    }
                }
                comicEntries(selected, layout, onComic)
            }
            HomeFeed.Weekly -> {
                when (weeklyPicks) {
                    null, LoadState.Loading -> item(key = "weekly-loading", span = { GridItemSpan(maxLineSpan) }) {
                        LoadingPanel("正在加载每周必看")
                    }
                    is LoadState.Failed -> item(key = "weekly-error", span = { GridItemSpan(maxLineSpan) }) {
                        StatusPanel(weeklyPicks.message, "重试", onReloadWeekly)
                    }
                    is LoadState.Ready -> {
                        val data = weeklyPicks.data
                        if (data.issues.isNotEmpty()) {
                            item(key = "weekly-issues", span = { GridItemSpan(maxLineSpan) }) {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(data.issues.take(15), key = WeeklyPickIssue::id) { issue ->
                                        FilterChip(
                                            selected = issue.id == data.selectedIssueId,
                                            onClick = { onSelectWeeklyIssue(issue.id) },
                                            label = { Text(issue.title, maxLines = 1) },
                                        )
                                    }
                                }
                            }
                        }
                        if (data.comics.isEmpty()) {
                            item(key = "weekly-empty", span = { GridItemSpan(maxLineSpan) }) {
                                StatusPanel("本期暂无每周必看漫画", "刷新", onReloadWeekly)
                            }
                        } else {
                            comicEntries(data.comics.filter(shelf::accepts), layout, onComic)
                        }
                    }
                }
            }
            HomeFeed.Serialization -> {
                item(key = "serial-heading", contentType = "heading", span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("连载更新", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                        TextButton(onClick = onReloadSerialization, enabled = !serialization.loading) {
                            Text("刷新")
                        }
                    }
                }
                comicEntries(serial, layout, onComic)
                item(key = "serial-footer", span = { GridItemSpan(maxLineSpan) }) {
                    when {
                        serialization.loading -> LoadingPanel("正在加载连载更新")
                        serialization.error != null -> StatusPanel(serialization.error, "重试", onLoadMoreSerialization)
                        serialization.entries.isEmpty() -> StatusPanel("暂无连载漫画", "刷新", onReloadSerialization)
                        serialization.nextPage != null -> FilledTonalButton(
                            onClick = onLoadMoreSerialization,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("加载更多") }
                    }
                }
            }
            HomeFeed.Promote -> {
                when (promotes) {
                    null, LoadState.Loading -> item(key = "promote-loading", span = { GridItemSpan(maxLineSpan) }) {
                        LoadingPanel("正在加载精选专题")
                    }
                    is LoadState.Failed -> item(key = "promote-error", span = { GridItemSpan(maxLineSpan) }) {
                        StatusPanel(promotes.message, "重试", onReloadPromotes)
                    }
                    is LoadState.Ready -> {
                        if (promotes.data.isEmpty()) {
                            item(key = "promote-empty", span = { GridItemSpan(maxLineSpan) }) {
                                StatusPanel("暂无精选专题", "刷新", onReloadPromotes)
                            }
                        } else {
                            promotes.data.forEach { section ->
                                item(key = "promote-title-${section.id}", contentType = "heading", span = { GridItemSpan(maxLineSpan) }) {
                                    Text(
                                        section.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                                comicEntries(
                                    comics = section.comics.filter(shelf::accepts).take(12),
                                    layout = layout,
                                    onOpen = onComic,
                                    keyPrefix = "promote-${section.id}-",
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CategoriesScreen(
    categories: LoadState<List<ComicCategory>>?,
    selected: CategoryState,
    layout: CatalogLayout,
    onReload: () -> Unit,
    onSelect: (ComicCategory) -> Unit,
    onSortOrder: (ComicSortOrder) -> Unit,
    onTimeRange: (ComicTimeRange) -> Unit,
    onLoadMore: () -> Unit,
    onComic: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    CenteredContent(modifier) {
        when (categories) {
            null, LoadState.Loading -> LoadingPanel("正在加载分类")
            is LoadState.Failed -> StatusPanel(categories.message, "重试", onReload)
            is LoadState.Ready -> Column(Modifier.fillMaxSize()) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 7.dp),
                ) {
                    items(categories.data, key = ComicCategory::id) { category ->
                        FilterChip(
                            selected = category == selected.selected,
                            onClick = { onSelect(category) },
                            label = { Text(category.title, maxLines = 1) },
                        )
                    }
                }
                SortAndTimeBar(
                    sortOrder = selected.sortOrder,
                    timeRange = selected.timeRange,
                    onSortOrder = onSortOrder,
                    onTimeRange = onTimeRange,
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp),
                )
                key(selected.selected?.id, selected.sortOrder, selected.timeRange, layout) {
                    val scroll = rememberLazyGridState()
                    val shelf = LocalCatalog.current
                    val shown = remember(shelf, selected.entries) { selected.entries.filter(shelf::accepts) }
                    SaveGridPosition("category-${selected.selected?.id}-${selected.sortOrder}", scroll, shown.isNotEmpty())
                    LoadMoreNearEnd(
                        scroll, shown,
                        selected.nextPage != null && !selected.loading && selected.error == null,
                        onLoadMore,
                    )
                    ComicGrid(layout, Modifier.weight(1f), state = scroll) {
                        comicEntries(shown, layout, onComic)
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            when {
                                selected.loading -> LoadingPanel("正在加载漫画")
                                selected.error != null -> StatusPanel(selected.error, "重试", onLoadMore)
                                selected.entries.isEmpty() -> StatusPanel("这个分类暂无漫画")
                                selected.nextPage != null -> FilledTonalButton(
                                    onClick = onLoadMore, modifier = Modifier.fillMaxWidth(),
                                ) { Text("加载更多") }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SortAndTimeBar(
    sortOrder: ComicSortOrder,
    timeRange: ComicTimeRange,
    onSortOrder: (ComicSortOrder) -> Unit,
    onTimeRange: (ComicTimeRange) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showSortMenu by remember { mutableStateOf(false) }
    var showTimeMenu by remember { mutableStateOf(false) }
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
            FilterChip(
                selected = sortOrder != ComicSortOrder.Latest,
                onClick = { showSortMenu = true },
                label = { Text("排序 · ${sortOrder.title}", maxLines = 1) },
            )
            DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                ComicSortOrder.entries.forEach { order ->
                    DropdownMenuItem(
                        text = { Text(order.title) },
                        onClick = {
                            showSortMenu = false
                            onSortOrder(order)
                        },
                    )
                }
            }
        }
        Box {
            FilterChip(
                selected = timeRange != ComicTimeRange.All,
                onClick = { showTimeMenu = true },
                label = { Text(timeRange.title, maxLines = 1) },
            )
            DropdownMenu(expanded = showTimeMenu, onDismissRequest = { showTimeMenu = false }) {
                ComicTimeRange.entries.forEach { range ->
                    DropdownMenuItem(
                        text = { Text(range.title) },
                        onClick = {
                            showTimeMenu = false
                            onTimeRange(range)
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun LoadMoreNearEnd(
    state: LazyGridState,
    comics: List<ComicSummary>,
    enabled: Boolean,
    onLoadMore: () -> Unit,
) {
    val canLoadMore by rememberUpdatedState(enabled)
    val loadMore by rememberUpdatedState(onLoadMore)
    val lastComics = remember(comics) { comics.takeLast(6).map(ComicSummary::id) }
    LaunchedEffect(state, lastComics) {
        if (lastComics.isEmpty()) return@LaunchedEffect
        // Wait for this batch's cards to be visible, even if the grid is still measuring the previous batch.
        // https://developer.android.com/reference/kotlin/androidx/compose/foundation/lazy/grid/LazyGridState#layoutInfo()
        snapshotFlow {
            canLoadMore && state.layoutInfo.visibleItemsInfo.any { (it.key as? String) in lastComics }
        }.first { it }
        loadMore()
    }
}

@Composable
internal fun ComicGrid(
    layout: CatalogLayout,
    modifier: Modifier,
    state: LazyGridState = rememberLazyGridState(),
    content: LazyGridScope.() -> Unit,
) {
    val bottomSpace = if (LocalUiStyle.current.isLiquid) 104.dp else 22.dp
    val options = LocalOptions.current
    val columns = options.number("ui.columns", 0).coerceIn(0, 6)
    val spacing = options.number("ui.spacing", 12).coerceIn(2, 22).dp
    CenteredContent(modifier) {
        LazyVerticalGrid(
            state = state,
            columns = if (columns > 0 && layout != CatalogLayout.List) GridCells.Fixed(columns) else when (layout) {
                CatalogLayout.Compact -> GridCells.Adaptive(100.dp)
                CatalogLayout.Large -> GridCells.Adaptive(145.dp)
                CatalogLayout.List -> GridCells.Fixed(1)
            },
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(18.dp, 16.dp, 18.dp, bottomSpace),
            horizontalArrangement = Arrangement.spacedBy(spacing),
            verticalArrangement = Arrangement.spacedBy(spacing),
            content = content,
        )
    }
}

internal fun LazyGridScope.comicEntries(
    comics: List<ComicSummary>,
    layout: CatalogLayout,
    onOpen: (String) -> Unit,
    onManage: ((ComicSummary) -> Unit)? = null,
    manageEnabled: Boolean = true,
    favoriteActions: ((ComicSummary) -> FavoriteCardActions)? = null,
    highlightedTags: Set<String> = emptySet(),
    keyPrefix: String = "",
) {
    items(comics, key = { "$keyPrefix${it.id}" }, contentType = { layout }) { comic ->
        val manage = onManage?.let { callback -> { callback(comic) } }
        val favorite = favoriteActions?.invoke(comic) ?: LocalCatalog.current.actions(comic)
        if (layout == CatalogLayout.List) {
            ComicCard(comic, manage, manageEnabled, favorite, highlightedTags) { onOpen(comic.id) }
        } else {
            GridComic(comic, layout, manage, manageEnabled, favorite, highlightedTags) { onOpen(comic.id) }
        }
    }
}

@Composable
private fun GridComic(
    comic: ComicSummary,
    layout: CatalogLayout,
    onManage: (() -> Unit)?,
    manageEnabled: Boolean,
    favorite: FavoriteCardActions?,
    highlightedTags: Set<String>,
    onClick: () -> Unit,
) {
    GlassSurface(
        material = if (favorite?.selected == true) LiquidMaterial.Lens else LiquidMaterial.Frosted,
        classicColor = if (favorite?.selected == true) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        cornerRadius = 18.dp,
    ) {
        Column(Modifier.comicCardAction(favorite, onClick)) {
            Box {
                Cover(comic.cover, Modifier.fillMaxWidth().aspectRatio(if (layout == CatalogLayout.Compact) 1f else 0.82f),
                    canReveal = favorite?.selected == null)
                CoverBadges(comic, Modifier.align(Alignment.BottomStart))
                if (onManage != null) {
                    FavoriteManageButton(onManage, manageEnabled, Modifier.align(Alignment.TopEnd).padding(2.dp))
                }
                favorite?.selected?.let { selected ->
                    Surface(Modifier.align(Alignment.TopEnd).padding(5.dp), shape = MaterialTheme.shapes.small) {
                        FavoriteSelectionBox(selected, Modifier.padding(6.dp))
                    }
                }
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 9.dp)) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        comic.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        minLines = 2,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (LocalOptions.current.flag("ui.author", true) && comic.author.isNotBlank()) {
                        Text(comic.author, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (LocalOptions.current.flag("ui.number", true)) Text("JM${comic.id}", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary)
                    if (LocalOptions.current.flag("ui.tags", true) && comic.tags.isNotEmpty()) {
                        ComicTagStrip(comic.tags, highlightedTags, maxVisible = if (layout == CatalogLayout.Compact) 2 else 4)
                    }
                    favorite?.bookmark?.let { FavoriteReadingLabel(it) }
                    favorite?.update?.let { FavoriteUpdateLabel(it) }
                }
            }
            FavoriteQuickActions(favorite, Modifier.padding(horizontal = 3.dp))
        }
    }
}
