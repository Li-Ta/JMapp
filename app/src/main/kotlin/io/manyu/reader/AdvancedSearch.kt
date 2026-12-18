package io.manyu.reader

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit

@Composable
internal fun AdvancedSearchBar(model: ReaderViewModel, state: SearchState, onSubscribe: () -> Unit) {
    val options = LocalOptions.current
    val term = model.activeTerm()
    val active = model.discovery.filters()
    var open by rememberSaveable { mutableStateOf(false) }
    var jump by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable { mutableStateOf("") }
    val subscribed = remember(options, term, active) {
        term != null && model.discovery.subscriptions().any { it.matches(term, active) }
    }
    Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledTonalButton({ open = true }) { Text(if (active == SearchRules()) "高级筛选" else "已启用筛选") }
            if (term != null) {
                TextButton({ page = ""; jump = true }) { Text("跳页") }
                TextButton({
                    if (!subscribed) onSubscribe()
                    model.discovery.toggle(term, active)
                }) { Text(if (subscribed) "取消订阅" else if (term.mode == SearchMode.Author) "关注作者" else "订阅搜索") }
            }
        }
        if (state.submitted != null && state.scannedPages > 0) Note(
            "图源页码 ${state.startPage}–${state.startPage + state.scannedPages - 1} · 已去重 ${state.entries.size} 部"
        )
    }
    if (open) FilterDialog(active, { open = false }) { model.jumpSearch(1) }
    if (jump) AlertDialog(onDismissRequest = { jump = false }, title = { Text("跳到图源页码") },
        text = {
            OutlinedTextField(page, { page = it.filter(Char::isDigit).take(6) }, singleLine = true,
                label = { Text("起始页码") }, supportingText = { Text("从该页重新筛选，保留当前搜索条件") })
        },
        confirmButton = { TextButton({ model.jumpSearch(page.toInt()); jump = false },
            enabled = (page.toIntOrNull() ?: 0) in 1..100000) { Text("跳转") } },
        dismissButton = { TextButton({ jump = false }) { Text("取消") } })
}

@Composable
private fun CountFields(label: String, low: Int, high: Int, change: (Int, Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(low.takeIf { it != 0 }?.toString().orEmpty(),
            { change(it.filter(Char::isDigit).take(6).toIntOrNull() ?: 0, high) },
            label = { Text("最少$label") }, modifier = Modifier.weight(1f), singleLine = true)
        OutlinedTextField(high.takeIf { it != 0 }?.toString().orEmpty(),
            { change(low, it.filter(Char::isDigit).take(6).toIntOrNull() ?: 0) },
            label = { Text("最多$label") }, modifier = Modifier.weight(1f), singleLine = true)
    }
}

@Composable
private fun FilterDialog(initial: SearchRules, onClose: () -> Unit, search: () -> Unit) {
    val prefs = LocalContext.current.extras
    val options = LocalOptions.current
    var raw by rememberSaveable { mutableStateOf(initial.json().toString()) }
    var filter by remember { mutableStateOf(SearchRules.parse(raw)) }
    SideEffect { raw = filter.json().toString() }
    var aliases by rememberSaveable { mutableStateOf(options.text("search.aliases")) }
    var authors by rememberSaveable { mutableStateOf(options.text("discover.authors")) }
    var words by rememberSaveable { mutableStateOf(options.text("discover.words")) }
    AlertDialog(onDismissRequest = onClose, title = { Text("高级筛选") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Note("应用后会记住筛选条件。作品信息按需核对，资料不明的作品会被跳过。")
                CountFields("页数", filter.minPages, filter.maxPages) { a, b -> filter = filter.copy(minPages = a, maxPages = b) }
                CountFields("章节", filter.minChapters, filter.maxChapters) { a, b -> filter = filter.copy(minChapters = a, maxChapters = b) }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("全部", "完结", "连载").forEachIndexed { index, label ->
                        FilterChip(filter.status == index, { filter = filter.copy(status = index) }, { Text(label) })
                    }
                    FilterChip(filter.hideRead, { filter = filter.copy(hideRead = !filter.hideRead) }, { Text("隐藏已读") })
                    FilterChip(filter.hideSaved, { filter = filter.copy(hideSaved = !filter.hideSaved) }, { Text("隐藏已收藏") })
                }
                Note("收藏包括本机收藏和本次已加载的云端收藏。完结状态只使用图源明确提供的标记。")
                OutlinedTextField(filter.from, { filter = filter.copy(from = it.trim()) }, label = { Text("发布起日 YYYY-MM-DD") }, singleLine = true)
                OutlinedTextField(filter.until, { filter = filter.copy(until = it.trim()) }, label = { Text("发布止日 YYYY-MM-DD") }, singleLine = true)
                OutlinedTextField(filter.anyTags, { filter = filter.copy(anyTags = it) }, label = { Text("至少含一个标签") },
                    supportingText = { Text("空格分隔。与主搜索的必选和排除标签组合使用。") })
                OutlinedTextField(aliases, { aliases = it }, label = { Text("同义标签") },
                    supportingText = { Text("每行一组，例如 旅行=旅途。用第一个词检索。") })
                OutlinedTextField(authors, { authors = it }, label = { Text("屏蔽作者 · 每行一位") })
                OutlinedTextField(words, { words = it }, label = { Text("屏蔽标题关键词 · 每行一个") })
                TextButton({ filter = SearchRules() }) { Text("重置筛选，保留屏蔽和同义词") }
                if (!filter.valid) Text("请检查日期格式和范围上下限", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClose) { Text("取消") } },
        confirmButton = {
            TextButton({
                prefs.edit {
                    putString("search.filter", filter.json().toString())
                    putString("search.aliases", aliases)
                    putString("discover.authors", authors.lines().map(String::trim).filter(String::isNotBlank).distinct().joinToString("\n"))
                    putString("discover.words", words.lines().map(String::trim).filter(String::isNotBlank).distinct().joinToString("\n"))
                }
                onClose()
                search()
            }, enabled = filter.valid) { Text("应用") }
        })
}
