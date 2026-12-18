package io.manyu.reader

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.database.sqlite.transaction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

internal data class Visit(
    val started: Long, val comic: String, val author: String, val tags: String, val chapter: String,
    val page: Int, val seconds: Int, val pages: Int,
) {
    val time get() = Instant.ofEpochMilli(started).atZone(ZoneId.systemDefault())
    val day get() = time.toLocalDate()
    fun json() = JSONArray(listOf(started, comic, author, tags, chapter, page, seconds, pages))
}

internal fun visitFrom(row: JSONArray): Visit {
    val visit = Visit(row.getLong(0), row.getString(1), row.getString(2), row.getString(3), row.getString(4),
        row.getInt(5), row.getInt(6), row.getInt(7))
    require(visit.started > 0 && visit.comic.isNotBlank() && visit.seconds in 0..86400 && visit.pages >= 0 && visit.page > 0)
    return visit
}

// The database is local to this installation. Only resumed reader intervals contribute to totals.
internal class ReaderJournal(context: Context) : SQLiteOpenHelper(context, "reader-journal.db", null, 1) {
    private val prefs = context.getSharedPreferences("reader-runtime", 0)
    private val options = context.extras
    val interrupted = mutableStateOf(prefs.getString("unfinished", null))
    val revision = MutableStateFlow(0)
    private val writes = Mutex()
    var generation by mutableLongStateOf(0L)
        private set

    private suspend fun write(action: () -> Unit) = withContext(Dispatchers.IO) {
        writes.withLock { action() }
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE visits(started INTEGER PRIMARY KEY, comic TEXT, author TEXT, tags TEXT, chapter TEXT, page INTEGER, seconds INTEGER, pages INTEGER)")
        db.execSQL("CREATE INDEX visits_comic ON visits(comic)")
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) = Unit

    fun current(id: String?) {
        prefs.edit { putString("unfinished", id) }
        interrupted.value = null
    }
    fun trace(event: String) {
        if (!options.getBoolean("privacy.diagnostics", false) || options.getBoolean("privacy.read", false) ||
            options.getBoolean("privacy.search", false) || options.getBoolean("privacy.pause", false)) return
        val line = java.time.LocalDateTime.now().withNano(0).toString() + " " + event.take(70)
        val trace = (traceLines() + line).takeLast(60)
        prefs.edit { putString("trace", trace.joinToString("\n")) }
    }
    fun traceLines() = prefs.getString("trace", "").orEmpty().lines().filter(String::isNotBlank)
    fun clearTrace() { prefs.edit { remove("trace") } }

    suspend fun list(): List<Visit> = withContext(Dispatchers.IO) {
        readableDatabase.rawQuery("SELECT * FROM visits ORDER BY started DESC", null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(Visit(cursor.getLong(0), cursor.getString(1), cursor.getString(2), cursor.getString(3),
                    cursor.getString(4), cursor.getInt(5), cursor.getInt(6), cursor.getInt(7)))
            }
        }
    }
    private fun SQLiteDatabase.upsert(visit: Visit, replace: Boolean) {
        val conflict = if (replace) "REPLACE" else "IGNORE"
        with(visit) {
            execSQL("INSERT OR $conflict INTO visits VALUES (?,?,?,?,?,?,?,?)",
                arrayOf<Any>(started, comic, author, tags, chapter, page, seconds, pages))
        }
    }
    suspend fun put(visit: Visit, session: Long) = write {
        // A reader's final save can arrive after the user has cleared the journal.
        if (session != generation) return@write
        writableDatabase.upsert(visit, true)
        revision.value++
    }
    suspend fun restore(visits: List<Visit>, replace: Boolean) = write {
        writableDatabase.transaction {
            if (replace) delete("visits", null, null)
            visits.forEach { upsert(it, false) }
        }
        if (replace) generation++
        revision.value++
    }
    suspend fun prune(before: Long) = write {
        writableDatabase.delete("visits", "started < ?", arrayOf(before.toString()))
        revision.value++
    }
    suspend fun remove(ids: Set<String>) = write {
        ids.chunked(400).forEach { batch ->
            writableDatabase.delete("visits", "comic IN (${batch.joinToString { "?" }})", batch.toTypedArray())
        }
        if (interrupted.value in ids) current(null)
        generation++
        revision.value++
    }
}

@Composable
internal fun TrackReading(model: ReaderViewModel, screen: Screen.Reader, visible: Boolean) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val options = LocalOptions.current
    val journal = model.journal
    val id = screen.comic.summary.id
    val enabled = visible && !options.paused
    val count = options.flag("privacy.stats", true)
    DisposableEffect(screen, enabled) {
        if (enabled) journal.current(id)
        onDispose { if (enabled) journal.current(null) }
    }
    val session = journal.generation
    LaunchedEffect(lifecycle, screen, enabled, count, session) {
        if (!enabled) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val started = System.currentTimeMillis()
            val clock = SystemClock.elapsedRealtime()
            val viewed = mutableSetOf<Int>()
            var page = screen.resumePosition(model.comicReading.value).pageIndex
            suspend fun save() {
                val seconds = ((SystemClock.elapsedRealtime() - clock) / 1000L).coerceIn(0, 86400).toInt()
                try {
                    journal.put(Visit(started, id, if (count) screen.comic.summary.author else "",
                        if (count) screen.comic.tags.joinToString("\n") else "", screen.chapter.title, page + 1,
                        if (count) seconds else 0, if (count) viewed.size else 0), session)
                } catch (_: android.database.SQLException) { journal.trace("统计写入失败") }
            }
            try {
                launch {
                    model.comicReading.map { it.chapters[screen.chapter.id]?.position?.pageIndex }.filterNotNull()
                        .collectLatest { index ->
                            page = index
                            viewed.add(index)
                            delay(750)
                            save()
                        }
                }
                while (isActive) {
                    viewed.add(page)
                    save()
                    delay(15000L)
                }
            } finally { withContext(NonCancellable) { save() } }
        }
    }
}

@Composable
internal fun RecoveryPrompt(model: ReaderViewModel, destination: Screen, local: LocalFavoritesState) {
    val id = model.journal.interrupted.value ?: return
    if (local.loading || local.error != null || destination != Screen.Browse.Main) return
    if (id in local.privateIds || LocalOptions.current.paused || !LocalOptions.current.flag("ui.recover", true)) return
    val dismiss = { model.journal.current(null) }
    AlertDialog(
        onDismissRequest = dismiss, title = { Text("继续上次中断的阅读？") },
        text = { Text("上次阅读没有正常结束，可以从最近保存的位置继续。") },
        dismissButton = { TextButton(dismiss) { Text("不用了") } },
        confirmButton = { TextButton({ dismiss(); model.showDetail(id, continueWhenReady = true) }) { Text("继续阅读") } },
    )
}

@Composable
private fun visits(journal: ReaderJournal): List<Visit> {
    val revision by journal.revision.collectAsStateWithLifecycle()
    return produceState(emptyList<Visit>(), journal, revision) {
        value = try { journal.list() } catch (_: android.database.SQLException) { emptyList() }
    }.value
}

internal fun dayLabel(date: LocalDate?, today: LocalDate = LocalDate.now()) = when {
    date == null -> "更早"
    date == today -> "今天"
    date == today.minusDays(1) -> "昨天"
    date >= today.minusDays(6) -> "最近七天"
    else -> "更早"
}

@Composable
internal fun HistoryScreen(model: ReaderViewModel, recent: List<ReadingProgress>, onContinue: (ReadingProgress) -> Unit, modifier: Modifier) {
    val entries = visits(model.journal)
    val grouped = remember(entries) { entries.groupBy(Visit::comic) }
    var query by rememberSaveable { mutableStateOf("") }
    var authorOnly by rememberSaveable { mutableStateOf(false) }
    val ids = remember(recent) { recent.mapTo(mutableSetOf()) { it.comic.id } }
    var selected by remember(query, authorOnly, ids) { mutableStateOf(emptySet<String>()) }
    var expanded by rememberSaveable { mutableStateOf<String?>(null) }
    var confirm by remember(query, authorOnly, ids) { mutableStateOf(false) }
    val books by remember(ids) { model.observeReading(ids) }.collectAsStateWithLifecycle(emptyMap())
    val results = remember(query, recent, authorOnly) {
        recent.filter {
            it.comic.author.contains(query, true) ||
                !authorOnly && (it.comic.title.contains(query, true) || ("JM" + it.comic.id).contains(query, true))
        }
    }
    val format = remember { DateTimeFormatter.ofPattern("MM-dd HH:mm") }
    CenteredContent(modifier) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                OutlinedTextField(query, { query = it }, singleLine = true, label = { Text("搜索书名、作者或编号") }, modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(authorOnly, { authorOnly = !authorOnly }, { Text("只搜作者") })
                    TextButton({ selected = results.map { it.comic.id }.toSet() }) { Text("全选结果") }
                    if (selected.isNotEmpty()) {
                        TextButton({ selected = emptySet() }) { Text("取消选择") }
                        TextButton({ confirm = true }) { Text("删除 ${selected.size} 项") }
                    }
                }
            }
            if (results.isEmpty()) item { StatusPanel("暂无匹配的阅读记录") }
            results.groupBy { record ->
                val last = books[record.comic.id]?.lastReadAt ?: 0L
                dayLabel(last.takeIf { it > 0L }?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).toLocalDate() })
            }.forEach { (group, records) ->
                item { Text(group, style = MaterialTheme.typography.titleMedium) }
                items(records, key = { it.comic.id }) { record ->
                    val id = record.comic.id
                    Column {
                        ResumeCard(record) { onContinue(record) }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(id in selected, { selected = if (it) selected + id else selected - id })
                            TextButton({ expanded = if (expanded == id) null else id }) { Text("阅读明细") }
                            TextButton({ selected = setOf(id); confirm = true }) { Text("删除") }
                        }
                        if (expanded == id) {
                            val sessions = grouped[id].orEmpty()
                            if (sessions.isEmpty()) Note("旧记录仅保留最近一次的进度")
                            sessions.forEach { Note("${it.time.format(format)} · ${it.chapter} · 第 ${it.page} 页") }
                        }
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false }, title = { Text("删除 ${selected.size} 部作品的阅读记录？") },
        text = { Text("同时移除续读位置、章节标记和对应统计，收藏及下载会保留。") },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
        confirmButton = { TextButton({ model.forgetRecords(selected); selected = emptySet(); confirm = false }) { Text("删除") } },
    )
}

internal fun readingStreak(days: Set<LocalDate>, today: LocalDate): Int {
    var d = if (today in days) today else today.minusDays(1)
    var length = 0
    while (d in days) { length++; d = d.minusDays(1) }
    return length
}

@Composable
internal fun StatsScreen(journal: ReaderJournal, hidden: Set<String>, modifier: Modifier) {
    val raw = visits(journal)
    val data = remember(raw, hidden) { raw.filter { it.comic !in hidden && it.pages > 0 } }
    val today = LocalDate.now()
    val days = remember(data) { data.groupBy(Visit::day).mapValues { (_, rows) -> rows.sumOf { it.seconds.toLong() } } }
    val month = data.filter { it.day.year == today.year && it.day.month == today.month }
    var ask by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var clearFailed by remember { mutableStateOf(false) }
    fun top(strings: List<String>) = strings.map(String::trim).filter(String::isNotBlank).groupingBy { it }.eachCount()
        .entries.sortedByDescending { it.value }.take(5).joinToString(" · ") { it.key }.ifBlank { "暂无" }
    fun duration(seconds: Long) = "${seconds / 3600} 小时 ${seconds / 60 % 60} 分钟"
    ToolsColumn(modifier) {
        ToolsGroup("累计阅读") {
            Text(duration(days.values.sum()), style = MaterialTheme.typography.headlineMedium)
            Text("${data.distinctBy(Visit::comic).size} 部  ·  ${data.sumOf { it.pages.toLong() }} 页  ·  连续 ${readingStreak(days.keys, today)} 天")
            Note("只计算阅读页在前台的时间。每次阅读同一章节时，重复翻看的页面只计一次。")
        }
        ToolsGroup("最近七天") {
            val week = (6 downTo 0).map { today.minusDays(it.toLong()) }
            val peak = week.maxOf { days[it] ?: 0L }.coerceAtLeast(1L)
            week.forEach { date ->
                val time = days[date] ?: 0L
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(date.format(DateTimeFormatter.ofPattern("MM/dd")))
                    LinearProgressIndicator({ time.toFloat() / peak }, Modifier.weight(1f))
                    Text(if (time in 1..59) "<1 分" else "${time / 60} 分")
                }
            }
        }
        ToolsGroup("${today.monthValue} 月阅读报告") {
            Text("${month.distinctBy(Visit::comic).size} 部作品 · " + duration(month.sumOf { it.seconds.toLong() }))
            Text("常读作者  " + top(month.flatMap { it.author.split('·') }))
            Text("常读标签  " + top(month.flatMap { it.tags.lines() }))
        }
        ToolsGroup("数据管理") {
            ToggleSetting("privacy.stats", "记录本机统计", true)
            TextButton({ ask = true }) { Text("清空统计与阅读明细") }
            if (clearFailed) Note("暂时无法清空统计和明细，请稍后重试。")
        }
    }
    if (ask) AlertDialog(onDismissRequest = { ask = false }, title = { Text("清空所有统计和阅读明细？") },
        text = { Text("保留续读记录、收藏与下载。") }, dismissButton = { TextButton({ ask = false }) { Text("取消") } },
        confirmButton = { TextButton({
            scope.launch {
                try { journal.restore(emptyList(), true); clearFailed = false }
                catch (_: android.database.SQLException) { clearFailed = true }
            }
            ask = false
        }) { Text("清空") } })
}
