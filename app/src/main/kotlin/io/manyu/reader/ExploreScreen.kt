package io.manyu.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun ExploreScreen(
    model: ReaderViewModel, modifier: Modifier,
) {
    val prefs = LocalContext.current.extras
    val options = LocalOptions.current
    val shelf = LocalCatalog.current
    val recs by model.recommendations.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var source by rememberSaveable { mutableIntStateOf(0) }
    var unread by rememberSaveable { mutableStateOf(false) }
    var finished by rememberSaveable { mutableStateOf(false) }
    var minimum by rememberSaveable { mutableStateOf("") }
    var tags by rememberSaveable { mutableStateOf("") }
    var candidates by remember(source, unread, finished, minimum, tags) { mutableStateOf<List<ComicSummary>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember(source, unread, finished, minimum, tags) { mutableStateOf("") }
    val suggestedTags = remember(shelf) {
        (shelf.local + shelf.history.values.map { it.comic }).flatMap { it.tags }
            .groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(8).map { it.key }
    }
    val picks = remember(shelf, recs, options, candidates) {
        personalized(candidates.ifEmpty { recs.comics }.filter(shelf::accepts), shelf, options)
    }
    ComicGrid(model.appearance.collectAsStateWithLifecycle().value.catalog, modifier) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            ToolsGroup("随便看看") {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("随机推荐", "喜欢的标签", "本机收藏").forEachIndexed { index, name ->
                        FilterChip(source == index, { source = index }, { Text(name) }, enabled = !busy)
                    }
                }
                if (source == 1) {
                    OutlinedTextField(tags, { tags = it }, enabled = !busy, label = { Text("任一标签 · 用空格分隔") }, modifier = Modifier.fillMaxWidth())
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        suggestedTags.forEach { tag ->
                            AssistChip(onClick = { tags = mergeTagLists(parseTagTokens(tags), listOf(tag)).joinToString(" ") },
                                label = { Text(tag) }, enabled = !busy)
                        }
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(unread, { unread = !unread }, { Text("排除看过的") }, enabled = !busy)
                    FilterChip(finished, { finished = !finished }, { Text("只看已完结") }, enabled = !busy)
                }
                OutlinedTextField(minimum, { minimum = it.filter(Char::isDigit).take(6) }, label = { Text("最低页数 · 可留空") },
                    singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                Button(onClick = {
                    busy = true
                    message = "查找符合条件的作品…"
                    val from = source
                    val skipViewed = unread
                    val query = parseTagTokens(tags).ifEmpty { suggestedTags }.randomOrNull()
                    val rules = SearchRules(minPages = minimum.toIntOrNull() ?: 0, status = if (finished) 1 else 0)
                    scope.launch {
                        try {
                            val pool = when (from) {
                                2 -> shelf.local.shuffled()
                                1 -> {
                                    if (query == null) throw SourceException("请先选择一个标签")
                                    model.discovery.results(SearchTerm.forTags(listOf(query)), 1, SearchRules()).entries
                                }
                                else -> model.randomPool()
                            }.filter(shelf::accepts).shuffled()
                            val readings = if (skipViewed) model.readingsFor(pool.map { it.id }.toSet()) else emptyMap()
                            val possible = pool.filter { readings[it.id]?.chapters.isNullOrEmpty() }
                            var found = emptyList<ComicSummary>()
                            for (batch in possible.chunked(if (rules.details) 3 else 30)) {
                                found = model.discovery.filter(batch, rules)
                                if (found.isNotEmpty()) break
                            }
                            candidates = found
                            val choice = found.randomOrNull()
                            if (choice == null) message = "本批没有符合条件的作品，可以调整筛选或再试一次。"
                            else {
                                message = ""
                                model.showDetail(choice.id)
                            }
                        } catch (e: CancellationException) { throw e }
                        catch (e: Exception) { message = e.sourceMessage() }
                        finally { busy = false }
                    }
                }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(if (busy) "正在筛选" else "随机打开一部") }
                if (message.isNotBlank()) Note(message)
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            ToolsGroup("推荐偏好") {
                ToggleSetting("ui.guess", "根据本机收藏、已读作者和标签排序", true)
                Note("长按封面可以标记不感兴趣。只对图源返回的候选作品在本机排序。")
                FlowRow {
                    TextButton({ model.refreshHome(); candidates = emptyList(); message = "" },
                        enabled = !busy && !recs.refreshing) { Text("换一批") }
                    TextButton({
                        prefs.edit {
                            putString("discover.reset", (shelf.history.keys + shelf.local.map { it.id }).joinToString("\n"))
                            putInt("discover.since", 1)
                            remove("discover.ignored")
                        }
                        model.notifyUser("已重置推荐偏好，收藏和阅读历史保留")
                    }) { Text("重置推荐偏好") }
                    TextButton({ model.showTool(ToolPage.Subscriptions) }) { Text("作者与搜索订阅") }
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text(if (options.flag("ui.guess", true)) "猜你喜欢" else "推荐作品", style = MaterialTheme.typography.titleMedium)
        }
        comicEntries(picks, model.appearance.value.catalog, onOpen = { model.showDetail(it) })
    }
}

@Composable
internal fun RelatedComics(model: ReaderViewModel, comic: ComicDetail, onSubscribe: () -> Unit) {
    val shelf = LocalCatalog.current
    val opts = LocalOptions.current
    val authors = remember(comic.summary.author) { comic.summary.author.split('·').map(String::trim).filter(String::isNotBlank) }
    val subscriptions = remember(opts) { model.discovery.subscriptions() }
    var group by rememberSaveable(comic.summary.id) { mutableIntStateOf(0) }
    var data by remember(comic.summary.id) { mutableStateOf(comic.related) }
    var error by remember(comic.summary.id) { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    val items = remember(data, shelf, opts) {
        personalized(data.filter { it.id != comic.summary.id && shelf.accepts(it) }.distinctBy { it.id }, shelf, opts)
    }
    val buttons = remember(comic) {
        buildList {
            add("相关推荐" to null)
            authors.firstOrNull()?.let { add("同作者" to SearchTerm.forAuthor(it)) }
            comic.works.firstOrNull()?.let { add("同系列原作" to SearchTerm(it)) }
            comic.tags.take(4).forEach { add(it to SearchTerm.forTags(listOf(it))) }
        }
    }
    LaunchedEffect(group, comic.summary.id) {
        val term = buttons.getOrNull(group)?.second
        error = null
        data = if (term == null) comic.related else emptyList()
        if (term != null) {
            loading = true
            try { data = model.discovery.results(term, 1, SearchRules()).entries }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.sourceMessage() }
            finally { loading = false }
        }
    }
    ToolsGroup("更多作品") {
        authors.forEach { author ->
            val selected = subscriptions.any { it.matches(SearchTerm.forAuthor(author), SearchRules()) }
            Row {
                TextButton({
                    if (!selected) onSubscribe()
                    model.discovery.toggle(SearchTerm.forAuthor(author))
                }) {
                    Text((if (selected) "取消关注 · " else "关注 · ") + author, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(buttons.size) { i -> FilterChip(group == i, { group = i }, { Text(buttons[i].first) }) }
        }
        when {
            loading -> LoadingPanel("正在加载")
            error != null -> StatusPanel(error.orEmpty())
            items.isEmpty() -> Note("暂无匹配作品，可选择其他标签。")
            else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(items.take(12), key = { it.id }) { entry ->
                    GlassSurface(onClick = { model.openRelated(entry.id) }, modifier = Modifier.width(118.dp)) {
                        Column {
                            Cover(entry.cover, Modifier.fillMaxWidth().height(140.dp))
                            Text(entry.title, Modifier.padding(6.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SubscriptionsScreen(
    model: ReaderViewModel, local: LocalFavoritesViewModel, submit: (List<ChapterDownloadRequest>) -> Unit,
    notification: () -> Unit, modifier: Modifier,
) {
    val opts = LocalOptions.current
    val engine = model.discovery
    val shelf = LocalCatalog.current
    val subs = remember(opts) { engine.subscriptions() }
    var name by rememberSaveable { mutableStateOf("") }
    val checking by engine.busy.collectAsStateWithLifecycle()
    var active by rememberSaveable { mutableStateOf<String?>(null) }
    val selection = subs.find { it.id == active }
    var onlyNew by rememberSaveable { mutableStateOf(false) }
    var updateOrder by rememberSaveable { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    var page by remember(selection, updateOrder, reload) { mutableIntStateOf(1) }
    var results by remember(selection, updateOrder, reload) { mutableStateOf(SearchPage(emptyList(), false)) }
    var msg by remember(selection, updateOrder, reload, page, retry) { mutableStateOf("") }
    var loading by remember(selection, updateOrder, reload, page, retry) { mutableStateOf(selection != null) }
    val show = remember(results, selection, onlyNew, shelf) {
        results.entries.filter {
            shelf.accepts(it) && (selection?.filter?.hideSaved != true || it.id !in shelf.saved) &&
                (!onlyNew || selection?.fresh?.contains(it.id) == true)
        }
    }
    var confirm by remember(show, selection) { mutableStateOf(false) }
    val requestedPage = page
    LaunchedEffect(selection, requestedPage, reload, updateOrder, retry) {
        val sub = selection ?: return@LaunchedEffect
        try {
            val response = engine.results(sub.term, requestedPage, sub.filter, results)
            val combined = results.withSubscriptionPage(requestedPage, response)
            val sorted = if (updateOrder) combined.copy(entries = model.sortByUpdated(combined.entries)) else combined
            ensureActive()
            results = sorted
        } catch (e: CancellationException) { throw e } catch (e: Exception) { msg = e.sourceMessage() }
        finally { loading = false }
    }
    val layout = model.appearance.collectAsStateWithLifecycle().value.catalog
    ComicGrid(layout, modifier) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            ToolsGroup("作者与搜索订阅") {
                Note("首次检查建立基线。此后在系统允许的网络和调度条件下约每 6 小时检查最新一页。")
                OutlinedTextField(name, { name = it }, label = { Text("作者名") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                FlowRow {
                    TextButton({
                        notification()
                        engine.toggle(SearchTerm.forAuthor(name.trim()))
                        name = ""
                    }, enabled = name.isNotBlank() && subs.none { it.matches(SearchTerm.forAuthor(name.trim()), SearchRules()) }) {
                        Text("关注作者")
                    }
                    TextButton({ notification(); engine.check() }, enabled = !checking && subs.isNotEmpty()) { Text(if (checking) "检查中" else "检查更新") }
                    TextButton({ model.showSearch() }) { Text("去搜索并订阅") }
                }
                if (subs.isEmpty()) Note("还没有订阅。可以关注作者，也可以在搜索页保存当前筛选条件。")
                subs.forEach { sub ->
                    Row {
                        TextButton({ active = sub.id; onlyNew = false; reload++ }, modifier = Modifier.weight(1f)) {
                            val range = if (sub.term.timeRange == ComicTimeRange.All) "" else " · " + sub.term.timeRange.title
                            Text(sub.term.displayLabel() + range + if (sub.fresh.isNotEmpty()) " · ${sub.fresh.size} 新作" else "",
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                        TextButton({ engine.toggle(sub.term, sub.filter); if (active == sub.id) active = null }) { Text("取消订阅") }
                    }
                }
            }
        }
        if (selection != null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Text(selection.term.displayLabel(), style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(!updateOrder, { updateOrder = false; reload++ }, { Text("最新发布") })
                        FilterChip(updateOrder, { updateOrder = true; reload++ }, { Text("按更新时间") })
                        FilterChip(onlyNew, { onlyNew = !onlyNew }, { Text("只看新作") })
                    }
                    FlowRow {
                        TextButton({ local.copyFromCloud(show) }, enabled = !loading && show.isNotEmpty()) { Text("收藏已显示的 ${show.size} 部") }
                        TextButton({ confirm = true }, enabled = !loading && show.isNotEmpty()) { Text("批量下载") }
                        TextButton({ engine.markSeen(selection.id); onlyNew = false }) { Text("清除新作标记") }
                    }
                    if (msg.isNotBlank()) StatusPanel(msg, "重试") { retry++ }
                    if (loading) LoadingPanel("正在加载作品")
                    else if (msg.isBlank() && show.isEmpty()) Note(if (onlyNew) "已加载的作品中暂无新作" else "暂无符合条件的作品")
                }
            }
            comicEntries(show, layout, onOpen = { model.showDetail(it) })
            if (results.nextPage != null && !loading && msg.isBlank()) item(span = { GridItemSpan(maxLineSpan) }) {
                TextButton({ page = results.nextPage ?: page }, Modifier.fillMaxWidth()) { Text("加载更多") }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("下载当前显示的 ${show.size} 部作品？") },
        text = { Text("将下载其中可阅读的全部章节，可能消耗较多流量和存储空间。可在离线下载中暂停或取消。") },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
        confirmButton = { TextButton({ confirm = false; model.downloadBatch(show, submit) }) { Text("确认下载") } })
}
