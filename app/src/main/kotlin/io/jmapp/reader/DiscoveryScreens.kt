
package io.jmapp.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun HomeScreen(
    recommendations: RecommendationsState,
    layout: CatalogLayout,
    latest: ReadingProgress?,
    onSearch: () -> Unit,
    onRefresh: () -> Unit,
    onComic: (String) -> Unit,
    onContinue: (ReadingProgress) -> Unit,
    modifier: Modifier = Modifier,
) {
    ComicGrid(layout, modifier) {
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
                    Text("搜索漫画、JM 编号或链接", modifier = Modifier.weight(1f))
                    Glyph(Symbol.Forward, Modifier.size(20.dp))
                }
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
        if (error != null || recommendations.comics.isEmpty()) {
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
        comicEntries(recommendations.comics, layout, onComic)
    }
}

@Composable
internal fun CategoriesScreen(
    categories: LoadState<List<ComicCategory>>?,
    selected: CategoryState,
    layout: CatalogLayout,
    onReload: () -> Unit,
    onSelect: (ComicCategory) -> Unit,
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
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 9.dp),
                ) {
                    items(categories.data, key = ComicCategory::id) { category ->
                        FilterChip(
                            selected = category == selected.selected,
                            onClick = { onSelect(category) },
                            label = { Text(category.title, maxLines = 1) },
                        )
                    }
                }
                key(selected.selected?.id, layout) {
                    ComicGrid(layout, Modifier.weight(1f)) {
                        comicEntries(selected.entries, layout, onComic)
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
internal fun ComicGrid(layout: CatalogLayout, modifier: Modifier, content: LazyGridScope.() -> Unit) {
    val bottomSpace = if (LocalUiStyle.current.isLiquid) 104.dp else 22.dp
    CenteredContent(modifier) {
        LazyVerticalGrid(
            columns = when (layout) {
                CatalogLayout.Compact -> GridCells.Adaptive(100.dp)
                CatalogLayout.Large -> GridCells.Adaptive(145.dp)
                CatalogLayout.List -> GridCells.Fixed(1)
            },
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(18.dp, 16.dp, 18.dp, bottomSpace),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp),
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
) {
    items(comics, key = ComicSummary::id, contentType = { layout }) { comic ->
        val manage = onManage?.let { callback -> { callback(comic) } }
        val favorite = favoriteActions?.invoke(comic)
        if (layout == CatalogLayout.List) ComicCard(comic, manage, manageEnabled, favorite) { onOpen(comic.id) }
        else GridComic(comic, layout, manage, manageEnabled, favorite) { onOpen(comic.id) }
    }
}

@Composable
private fun GridComic(
    comic: ComicSummary,
    layout: CatalogLayout,
    onManage: (() -> Unit)?,
    manageEnabled: Boolean,
    favorite: FavoriteCardActions?,
    onClick: () -> Unit,
) {
    GlassSurface(
        material = if (favorite?.selected == true) LiquidMaterial.Lens else LiquidMaterial.Frosted,
        classicColor = if (favorite?.selected == true) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        cornerRadius = 18.dp,
    ) {
        Column(Modifier.comicCardAction(favorite, onClick)) {
            Box {
                Cover(comic.cover, Modifier.fillMaxWidth().aspectRatio(if (layout == CatalogLayout.Compact) 1f else 0.82f))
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
                    Text("JM${comic.id}", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary)
                    favorite?.bookmark?.let { FavoriteReadingLabel(it) }
                    favorite?.update?.let { FavoriteUpdateLabel(it) }
                }
            }
            FavoriteQuickActions(favorite, Modifier.padding(horizontal = 3.dp))
        }
    }
}
