
package io.manyu.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.blur
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
    model: ReaderViewModel,
    onSubscribe: () -> Unit,
    layout: CatalogLayout,
    tagCatalog: LoadState<List<TagGroup>>?,
    tagPresets: List<SavedTagPreset>,
    blockedTags: List<String>,
    recent: ReadingProgress?,
    searches: List<SearchTerm>,
    onModeChange: (SearchMode) -> Unit,
    onChange: (String) -> Unit,
    onSearch: () -> Unit,
    onSortOrder: (ComicSortOrder) -> Unit,
    onTimeRange: (ComicTimeRange) -> Unit,
    onToggleTag: (String) -> Unit,
    onToggleExcludedTag: (String) -> Unit,
    onAddTagsFromDraft: (Boolean) -> Unit,
    onRemoveTag: (String) -> Unit,
    onRemoveExcludedTag: (String) -> Unit,
    onClearSelectedTags: () -> Unit,
    onTagMatchMode: (TagMatchMode) -> Unit,
    onSavePreset: () -> Unit,
    onApplyPreset: (SavedTagPreset) -> Unit,
    onDeletePreset: (String) -> Unit,
    onManageBlockedTags: () -> Unit,
    onReloadTagCatalog: () -> Unit,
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
    val scroll = rememberLazyGridState()
    var showTagPicker by rememberSaveable(state.submitted, state.mode) { mutableStateOf(state.submitted == null) }
    val shelf = LocalCatalog.current
    val results = remember(state.entries, shelf) { state.entries.filter(shelf::accepts) }
    val selection = state.selection
    val loadingAll = selection?.loadingAll == true
    LaunchedEffect(loadingAll, state.loading, state.nextPage) {
        if (loadingAll && !state.loading && state.nextPage != null) onNext()
    }
    SaveGridPosition("results-${state.mode}-${state.submitted?.hashCode()}", scroll, results.isNotEmpty())
    var appliedJump by rememberSaveable { mutableIntStateOf(state.jumpRevision) }
    LaunchedEffect(state.jumpRevision) {
        if (appliedJump != state.jumpRevision) {
            appliedJump = state.jumpRevision
            scroll.requestScrollToItem(0)
        }
    }
    var activeTagGroup by rememberSaveable { mutableIntStateOf(0) }
    var pickAsExcluded by rememberSaveable { mutableStateOf(false) }

    if (state.mode != SearchMode.Tag && state.submitted != null && !loadingAll) {
        LoadMoreNearEnd(
            scroll, results,
            state.nextPage != null && !state.loading && state.error == null,
            onNext,
        )
    }
    LaunchedEffect(state.submitted == null, scroll) {
        if (state.submitted == null) scroll.scrollToItem(0)
    }
    val previewTagCount = remember(state.selectedTags, state.draft, pickAsExcluded) {
        if (pickAsExcluded) state.selectedTags.size
        else mergeTagLists(state.selectedTags, parseTagTokens(state.draft)).size
    }
    val canSubmit = if (state.mode == SearchMode.Tag) previewTagCount > 0 else state.draft.isNotBlank()
    val submit = {
        if (canSubmit) {
            keyboard?.hide()
            focus.clearFocus()
            onSearch()
            scope.launch { scroll.scrollToItem(0) }
        }
    }
    val highlightedTagKeys = remember(state.mode, state.submittedTags) {
        if (state.mode == SearchMode.Tag) {
            state.submittedTags.map(::canonicalTagKey).filter(String::isNotEmpty).toSet()
        } else {
            emptySet()
        }
    }

    ComicGrid(layout = layout, modifier = modifier, state = scroll) {
        item(key = "search-title", span = { GridItemSpan(maxLineSpan) }) {
            AdvancedSearchBar(model, state, onSubscribe)
        }
        item(key = "search-mode", span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.mode == SearchMode.Keyword,
                        onClick = { onModeChange(SearchMode.Keyword) },
                        label = { Text("关键词 / 编号") },
                    )
                    FilterChip(
                        selected = state.mode == SearchMode.Tag,
                        onClick = { onModeChange(SearchMode.Tag) },
                        label = { Text("按标签组合") },
                    )
                    FilterChip(
                        selected = state.mode == SearchMode.Author,
                        onClick = { onModeChange(SearchMode.Author) },
                        label = { Text("按作者") },
                    )
                }
                SortAndTimeBar(
                    sortOrder = state.sortOrder,
                    timeRange = state.timeRange,
                    onSortOrder = onSortOrder,
                    onTimeRange = onTimeRange,
                )
            }
        }
        if (state.mode != SearchMode.Tag) {
            item(key = "text-input", span = { GridItemSpan(maxLineSpan) }) {
                val placeholder = if (state.mode == SearchMode.Author) "输入作者或社团名" else "关键词、JM 编号或链接"
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = state.draft,
                        onValueChange = onChange,
                        placeholder = { Text(placeholder, maxLines = 1) },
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
                        modifier = Modifier.weight(1f).semantics { contentDescription = placeholder },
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
        } else {
            if (tagPresets.isNotEmpty()) {
                item(key = "tag-presets", span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("快捷标签组合", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(tagPresets, key = SavedTagPreset::id) { preset ->
                                InputChip(
                                    selected = false,
                                    onClick = {
                                        keyboard?.hide()
                                        focus.clearFocus()
                                        onApplyPreset(preset)
                                        scope.launch { scroll.scrollToItem(0) }
                                    },
                                    label = {
                                        val prefix = if (preset.matchMode == TagMatchMode.ExactOnly) "仅含 · " else ""
                                        Text("$prefix${preset.name}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    },
                                    trailingIcon = {
                                        IconButton(
                                            onClick = { onDeletePreset(preset.id) },
                                            modifier = Modifier.size(20.dp),
                                        ) {
                                            Glyph(Symbol.Clear, Modifier.size(14.dp))
                                        }
                                    },
                                    modifier = Modifier.widthIn(max = 260.dp),
                                )
                            }
                        }
                    }
                }
            }
            item(key = "tag-builder", span = { GridItemSpan(maxLineSpan) }) {
                TagSearchComposer(
                    state = state,
                    blockedTagsCount = blockedTags.size,
                    previewTagCount = previewTagCount,
                    pickAsExcluded = pickAsExcluded,
                    showTagPicker = showTagPicker,
                    onPickAsExcluded = { pickAsExcluded = it },
                    onToggleTagPicker = { showTagPicker = !showTagPicker },
                    onDraftChange = onChange,
                    onAddDraftTags = { onAddTagsFromDraft(pickAsExcluded) },
                    onRemoveTag = onRemoveTag,
                    onRemoveExcludedTag = onRemoveExcludedTag,
                    onClearSelected = onClearSelectedTags,
                    onMatchMode = onTagMatchMode,
                    onSavePreset = onSavePreset,
                    onManageBlocked = onManageBlockedTags,
                    onSubmit = submit,
                )
            }
            if (state.submitted == null || showTagPicker) {
                item(key = "tag-catalog", span = { GridItemSpan(maxLineSpan) }) {
                    TagCatalogPanel(
                        catalog = tagCatalog,
                        draftFilter = state.draft,
                        selectedTags = state.selectedTags,
                        excludedTags = state.excludedTags,
                        pickAsExcluded = pickAsExcluded,
                        activeGroupIndex = activeTagGroup,
                        onSelectGroup = { activeTagGroup = it },
                        onToggleTag = { tag ->
                            if (pickAsExcluded) onToggleExcludedTag(tag) else onToggleTag(tag)
                        },
                        onPickSuggestion = { tag ->
                            if (pickAsExcluded) onToggleExcludedTag(tag) else onToggleTag(tag)
                            onChange("")
                        },
                        onReload = onReloadTagCatalog,
                    )
                }
            }
        }
        if (state.submitted == null && searches.isNotEmpty()) {
            item(key = "recent-searches", span = { GridItemSpan(maxLineSpan) }) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("最近搜索", style = MaterialTheme.typography.titleMedium)
                        TextButton(onClick = onClearSearches) { Text("清空历史") }
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(searches, key = SearchTerm::historyKey) { term ->
                            AssistChip(
                                onClick = {
                                    keyboard?.hide()
                                    focus.clearFocus()
                                    onRecentSearch(term)
                                    scope.launch { scroll.scrollToItem(0) }
                                },
                                label = {
                                    Text(
                                        term.displayLabel(),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                modifier = Modifier.widthIn(max = 260.dp),
                            )
                        }
                    }
                }
            }
        }
        if (state.submitted == null && state.mode == SearchMode.Keyword && recent != null) {
            item(key = "recent-reading-title", span = { GridItemSpan(maxLineSpan) }) {
                Text(
                    "上次阅读",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            item(key = "recent-reading-card", span = { GridItemSpan(maxLineSpan) }) {
                ResumeCard(recent) { onContinue(recent) }
            }
        }
        if (!state.submitted.isNullOrBlank() && state.entries.isNotEmpty()) {
            item(key = "result-heading", span = { GridItemSpan(maxLineSpan) }) {
                val heading = when (state.mode) {
                    SearchMode.Tag -> {
                        val tagsText = state.submittedTags.joinToString(" + ").ifBlank { state.submitted }
                        val excludedText = if (state.submittedExcludedTags.isNotEmpty()) {
                            " · 排除 ${state.submittedExcludedTags.joinToString("、")}"
                        } else ""
                        "${state.tagMatchMode.title} · 「$tagsText」$excludedText · 已匹配 ${state.entries.size} 部"
                    }
                    SearchMode.Author -> "作者「${state.submitted}」的作品 · ${results.size} 部"
                    SearchMode.Keyword -> "「${state.submitted}」的搜索结果"
                }
                Text(
                    heading,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        comicEntries(
            comics = results,
            layout = layout,
            onOpen = onComic,
            favoriteActions = selection?.let {
                { comic ->
                    FavoriteCardActions(
                        bookmark = null,
                        selected = comic.id in it.ids,
                        onSelect = { model.toggleSearchDownload(comic.id) },
                        onResume = null,
                        longClickLabel = "切换下载选择",
                    )
                }
            },
            highlightedTags = highlightedTagKeys,
        )
        if (state.loading) {
            item(key = "search-loading", span = { GridItemSpan(maxLineSpan) }) {
                val label = when {
                    state.detailProgress != null -> state.detailProgress
                    state.mode == SearchMode.Tag && state.scanProgress != null ->
                        "正在筛选第 ${state.scanProgress.currentPage}/${state.scanProgress.maxPages} 页 · 本批已找到 ${state.scanProgress.matchedCount} 部"
                    state.mode == SearchMode.Tag -> "正在精准校验漫画标签"
                    else -> "正在搜索"
                }
                LoadingPanel(label)
            }
        } else if (state.error != null) {
            item(key = "search-error", span = { GridItemSpan(maxLineSpan) }) {
                val rejectedLink = state.mode == SearchMode.Keyword && state.submitted?.let(::looksLikeWebLink) == true
                StatusPanel(state.error, "重试".takeUnless { rejectedLink }, onRetry)
            }
        } else if (state.submitted != null && results.isEmpty()) {
            item(key = "search-empty", span = { GridItemSpan(maxLineSpan) }) {
                when {
                    state.nextPage != null -> StatusPanel(
                        "已筛选前 ${state.scannedPages} 页，暂未找到符合条件的漫画",
                        "继续向后筛选",
                        onNext,
                    )
                    state.mode == SearchMode.Tag && state.tagMatchMode == TagMatchMode.ExactOnly -> StatusPanel(
                        "没有找到标签严格仅有这些的漫画，可切换为「同时包含」试试",
                        "切换为同时包含",
                    ) { onTagMatchMode(TagMatchMode.AllRequired) }
                    state.mode == SearchMode.Tag && state.submittedTags.size > 1 -> StatusPanel(
                        "没有找到同时包含这些标签的漫画，可减少或更换标签试试",
                    )
                    state.mode == SearchMode.Tag -> StatusPanel("没有找到带有该标签的漫画，换个标签试试")
                    state.mode == SearchMode.Author -> StatusPanel("没有找到该作者的漫画")
                    else -> StatusPanel("没有找到漫画，换个关键词试试")
                }
            }
        } else if (state.nextPage != null) {
            item(key = "search-next", span = { GridItemSpan(maxLineSpan) }) {
                FilledTonalButton(onClick = onNext, modifier = Modifier.fillMaxWidth()) {
                    Text(if (state.mode == SearchMode.Tag) "继续筛选更多" else "加载更多")
                }
            }
        }
    }
}

@Composable
private fun TagSearchComposer(
    state: SearchState,
    blockedTagsCount: Int,
    previewTagCount: Int,
    pickAsExcluded: Boolean,
    showTagPicker: Boolean,
    onPickAsExcluded: (Boolean) -> Unit,
    onToggleTagPicker: () -> Unit,
    onDraftChange: (String) -> Unit,
    onAddDraftTags: () -> Unit,
    onRemoveTag: (String) -> Unit,
    onRemoveExcludedTag: (String) -> Unit,
    onClearSelected: () -> Unit,
    onMatchMode: (TagMatchMode) -> Unit,
    onSavePreset: () -> Unit,
    onManageBlocked: () -> Unit,
    onSubmit: () -> Unit,
) {
    GlassSurface(
        material = LiquidMaterial.Frosted,
        classicColor = MaterialTheme.colorScheme.surface,
        cornerRadius = 20.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (state.selectedTags.isEmpty()) "包含标签" else "包含标签 · ${state.selectedTags.size} 个",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (previewTagCount > 0) {
                        TextButton(onClick = onSavePreset, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                            Text("存为预设")
                        }
                    }
                    if (state.selectedTags.isNotEmpty() || state.excludedTags.isNotEmpty()) {
                        TextButton(onClick = onClearSelected, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                            Text("清空")
                        }
                    }
                }
            }
            if (state.selectedTags.isEmpty()) {
                Text(
                    "从下方点选标签，或手动输入多个标签精准组合",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    state.selectedTags.forEach { tag ->
                        InputChip(
                            selected = true,
                            onClick = { onRemoveTag(tag) },
                            label = { Text(tag, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            trailingIcon = { Glyph(Symbol.Clear, Modifier.size(16.dp)) },
                        )
                    }
                }
            }
            if (state.excludedTags.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "本次排除 · ${state.excludedTags.size} 个",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        state.excludedTags.forEach { tag ->
                            InputChip(
                                selected = true,
                                onClick = { onRemoveExcludedTag(tag) },
                                label = { Text("排除 · $tag", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                trailingIcon = { Glyph(Symbol.Clear, Modifier.size(16.dp)) },
                            )
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (mode in TagMatchMode.entries) {
                        FilterChip(
                            selected = state.tagMatchMode == mode,
                            onClick = { onMatchMode(mode) },
                            label = { Text(mode.title) },
                        )
                    }
                }
                TextButton(
                    onClick = onManageBlocked,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                ) {
                    Text(if (blockedTagsCount > 0) "屏蔽词($blockedTagsCount)" else "全局屏蔽")
                }
            }
            Text(
                state.tagMatchMode.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = !pickAsExcluded,
                    onClick = { onPickAsExcluded(false) },
                    label = { Text("添加为包含") },
                )
                FilterChip(
                    selected = pickAsExcluded,
                    onClick = { onPickAsExcluded(true) },
                    label = { Text("添加为排除") },
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = state.draft,
                    onValueChange = onDraftChange,
                    placeholder = {
                        Text(
                            if (pickAsExcluded) "输入要排除的标签（空格/逗号分隔）" else "输入标签（空格/逗号可一次加多个）",
                            maxLines = 1,
                        )
                    },
                    trailingIcon = if (state.draft.isBlank()) null else {
                        {
                            IconButton(
                                onClick = { onDraftChange("") },
                                modifier = Modifier.semantics { contentDescription = "清空标签输入" },
                            ) {
                                Glyph(Symbol.Clear)
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (state.draft.isNotBlank()) onAddDraftTags() else onSubmit()
                        },
                    ),
                    singleLine = true,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.weight(1f).semantics { contentDescription = "输入自定义标签" },
                )
                FilledTonalButton(
                    onClick = onAddDraftTags,
                    enabled = state.draft.isNotBlank(),
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.height(54.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp),
                ) { Text(if (pickAsExcluded) "排除" else "添加", maxLines = 1) }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onSubmit,
                    enabled = previewTagCount > 0,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        when {
                            previewTagCount >= 2 -> "组合搜索（$previewTagCount 个标签）"
                            else -> "按标签搜索"
                        },
                        maxLines = 1,
                    )
                }
                if (state.submitted != null) {
                    TextButton(onClick = onToggleTagPicker) {
                        Text(if (showTagPicker) "收起标签库" else "选更多标签")
                    }
                }
            }
        }
    }
}

@Composable
private fun TagCatalogPanel(
    catalog: LoadState<List<TagGroup>>?,
    draftFilter: String,
    selectedTags: List<String>,
    excludedTags: List<String>,
    pickAsExcluded: Boolean,
    activeGroupIndex: Int,
    onSelectGroup: (Int) -> Unit,
    onToggleTag: (String) -> Unit,
    onPickSuggestion: (String) -> Unit,
    onReload: () -> Unit,
) {
    val selectedKeys = remember(selectedTags) {
        selectedTags.map(::canonicalTagKey).filter(String::isNotEmpty).toSet()
    }
    val excludedKeys = remember(excludedTags) {
        excludedTags.map(::canonicalTagKey).filter(String::isNotEmpty).toSet()
    }
    GlassSurface(
        material = LiquidMaterial.Frosted,
        classicColor = MaterialTheme.colorScheme.surface,
        cornerRadius = 20.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                if (pickAsExcluded) "图源标签库（点击设为排除）" else "图源标签库（点击加入包含）",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
            )
            when (catalog) {
                null, LoadState.Loading -> LoadingPanel("正在加载热门与分类标签")
                is LoadState.Failed -> StatusPanel(catalog.message, "重试", onReload)
                is LoadState.Ready -> {
                    val groups = catalog.data
                    val filterKey = canonicalTagKey(draftFilter)
                    if (filterKey.isNotEmpty()) {
                        val suggestions = remember(groups, filterKey) {
                            groups.asSequence()
                                .flatMap { it.tags.asSequence() }
                                .distinctBy(::canonicalTagKey)
                                .filter { canonicalTagKey(it).contains(filterKey) }
                                .take(24)
                                .toList()
                        }
                        if (suggestions.isEmpty()) {
                            Text(
                                "图源标签库未匹配到「${draftFilter.trim()}」，可直接点击右侧按钮按自定义标签使用",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                suggestions.forEach { tag ->
                                    val key = canonicalTagKey(tag)
                                    val isExc = key in excludedKeys
                                    val isInc = key in selectedKeys
                                    FilterChip(
                                        selected = if (pickAsExcluded) isExc else isInc,
                                        onClick = { onPickSuggestion(tag) },
                                        label = {
                                            Text(
                                                if (isExc) "× $tag" else tag,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    } else if (groups.isNotEmpty()) {
                        val safeIndex = activeGroupIndex.coerceIn(0, groups.lastIndex)
                        if (groups.size > 1) {
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(groups.indices.toList(), key = { groups[it].title }) { index ->
                                    FilterChip(
                                        selected = safeIndex == index,
                                        onClick = { onSelectGroup(index) },
                                        label = { Text(groups[index].title, maxLines = 1) },
                                    )
                                }
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            groups[safeIndex].tags.forEach { tag ->
                                val key = canonicalTagKey(tag)
                                val isExc = key in excludedKeys
                                val isInc = key in selectedKeys
                                FilterChip(
                                    selected = if (pickAsExcluded) isExc else isInc,
                                    onClick = { onToggleTag(tag) },
                                    label = {
                                        Text(
                                            if (isExc) "× $tag" else tag,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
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
internal fun BlockedTagsDialog(
    blockedTags: List<String>,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
    onClose: () -> Unit,
) {
    var draft by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("全局屏蔽标签") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "命中任意屏蔽标签的作品在标签搜索中会自动过滤掉。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        placeholder = { Text("输入要屏蔽的标签", maxLines = 1) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = {
                            onAdd(draft)
                            draft = ""
                        },
                        enabled = draft.isNotBlank(),
                    ) { Text("添加") }
                }
                if (blockedTags.isEmpty()) {
                    Text("暂未设置全局屏蔽标签", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        blockedTags.forEach { tag ->
                            InputChip(
                                selected = true,
                                onClick = { onRemove(tag) },
                                label = { Text(tag, maxLines = 1) },
                                trailingIcon = { Glyph(Symbol.Clear, Modifier.size(16.dp)) },
                            )
                        }
                    }
                }
            }
        },
        dismissButton = if (blockedTags.isNotEmpty()) {
            { TextButton(onClick = onClear) { Text("全部清空") } }
        } else null,
        confirmButton = { TextButton(onClick = onClose) { Text("完成") } },
    )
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
    model: ReaderViewModel,
    reading: ComicReading,
    downloaded: Set<String>,
    signedIn: Boolean,
    favoriteEnabled: Boolean,
    local: LocalFavoritesState,
    onLocalFavorite: (ComicSummary, Boolean) -> Unit,
    onRetryLocal: () -> Unit,
    onSubscribe: () -> Unit,
    onRetry: () -> Unit,
    onRead: (ComicDetail, Chapter, ReadingPosition?) -> Unit,
    onMark: (ComicDetail, Chapter, Boolean) -> Unit,
    onDownload: (ComicDetail) -> Unit,
    onFavorite: (ComicSummary) -> Unit,
    onTag: (String) -> Unit,
    onAuthor: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val wide = LocalWindowInfo.current.containerSize.width >= with(LocalDensity.current) { 840.dp.roundToPx() } &&
        LocalOptions.current.flag("ui.dual", true)
    Row(modifier) {
        if (wide && state is LoadState.Ready) {
            ToolsColumn(Modifier.weight(0.8f)) {
                Cover(state.data.summary.cover, Modifier.fillMaxWidth().height(310.dp))
                RelatedComics(model, state.data, onSubscribe)
            }
        }
        CenteredContent(Modifier.weight(1f)) {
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
                            if (!wide) Cover(comic.summary.cover, Modifier.size(98.dp, 134.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Text(
                                    comic.summary.title,
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.Bold,
                                )
                                val authors = remember(comic.summary.author) {
                                    comic.summary.author.split("·").map(String::trim).filter(String::isNotEmpty).distinct()
                                }
                                if (authors.isNotEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        authors.forEach { authorName ->
                                            Surface(
                                                onClick = { onAuthor(authorName) },
                                                color = MaterialTheme.colorScheme.secondaryContainer,
                                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                                shape = MaterialTheme.shapes.small,
                                            ) {
                                                Text(
                                                    "作者 · $authorName",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                                )
                                            }
                                        }
                                    }
                                }
                                Text(
                                    "JM${comic.summary.id}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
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
                            if (signedIn) {
                                FilledTonalButton(onClick = { onFavorite(comic.summary) }, enabled = favoriteEnabled) {
                                    Text("云端收藏")
                                }
                            }
                            LocalFavoriteButton(comic.summary.copy(tags = comic.tags), local, onLocalFavorite, onRetryLocal)
                            if (!comic.needsPurchase && comic.chapters.isNotEmpty()) {
                                FilledTonalButton(
                                    onClick = { onDownload(comic) },
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                ) { Text("下载") }
                            }
                        }
                        if (!comic.needsPurchase && comic.chapters.isNotEmpty() && continueChapter == null) {
                            Text("已追到最新", Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.titleSmall)
                        }
                        if (resumeChapter != null && resumeReading != null) {
                            val progress = resumeReading.position.readingLabel(resumeReading.atEnd)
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
                    if (!wide) item(key = "related", contentType = "related") { RelatedComics(model, comic, onSubscribe) }
                }
                chapterToMark?.let { chapter ->
                    val mark = reading.chapters[chapter.id]
                    AlertDialog(
                        onDismissRequest = { chapterToMark = null },
                        title = { Text(chapter.title) },
                        text = {
                            Text(when {
                                mark?.atEnd == true -> "已读完"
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
                    val progress = if (reading.atEnd) "已读完" else "阅读中 · 第 ${reading.position.pageIndex + 1} 页"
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
    highlightedTags: Set<String> = emptySet(),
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
            Cover(comic.cover, Modifier.size(55.dp, 76.dp), canReveal = favorite?.selected == null)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(comic.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                ComicMeta(comic)
                if (LocalOptions.current.flag("ui.tags", true) && comic.tags.isNotEmpty()) {
                    ComicTagStrip(comic.tags, highlightedTags)
                }
                CoverBadges(comic)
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
internal fun ComicTagStrip(tags: List<String>, highlightedKeys: Set<String>, maxVisible: Int = 6) {
    val visible = tags.take(maxVisible)
    val overflow = tags.size - visible.size
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        visible.forEach { tag ->
            val matched = canonicalTagKey(tag) in highlightedKeys
            Surface(
                color = if (matched) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                contentColor = if (matched) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                shape = MaterialTheme.shapes.small,
            ) {
                Text(
                    tag,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (matched) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        if (overflow > 0) {
            Text(
                "+$overflow",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun ComicMeta(comic: ComicSummary) {
    if (LocalOptions.current.flag("ui.author", true) && comic.author.isNotBlank()) {
        Text(
            comic.author,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    if (LocalOptions.current.flag("ui.number", true)) Text("JM${comic.id}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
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
internal fun Cover(url: String?, modifier: Modifier, canReveal: Boolean = true) {
    val options = LocalOptions.current
    var revealed by remember(url, options.flag("privacy.blur")) { mutableStateOf(false) }
    val hidden = !revealed && options.flag("privacy.blur")
    Box(
        modifier.clip(RoundedCornerShape(options.number("ui.radius", 10).coerceIn(0, 28).dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (hidden && canReveal) Modifier.clickable(onClickLabel = "显示封面") { revealed = true } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(Symbol.Book, Modifier.size(23.dp), MaterialTheme.colorScheme.onSurfaceVariant)
        if (hidden) {
            if (url != null && android.os.Build.VERSION.SDK_INT >= 31) {
                AsyncImage(model = url, contentDescription = null, modifier = Modifier.fillMaxSize().blur(38.dp),
                    contentScale = ContentScale.Crop)
            }
            if (canReveal) Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f), shape = MaterialTheme.shapes.small) {
                Text("显示", Modifier.padding(5.dp), style = MaterialTheme.typography.labelSmall)
            }
        } else if (url != null) {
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
