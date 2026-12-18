package io.manyu.reader

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import io.jmapp.reader.MainActivity
import io.jmapp.reader.SubscriptionJob
import androidx.core.content.edit
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal data class SearchRules(
    val minPages: Int = 0, val maxPages: Int = 0,
    val minChapters: Int = 0, val maxChapters: Int = 0,
    val status: Int = 0, val from: String = "", val until: String = "",
    val anyTags: String = "", val hideRead: Boolean = false, val hideSaved: Boolean = false,
) {
    val pages get() = minPages > 0 || maxPages > 0
    val details get() = pages || minChapters > 0 || maxChapters > 0 || status != 0 || from.isNotBlank() || until.isNotBlank()
    val valid get() = status in 0..2 && minPages >= 0 && minChapters >= 0 &&
        (maxPages == 0 || maxPages >= minPages) && (maxChapters == 0 || maxChapters >= minChapters) &&
        listOf(from, until).all { it.isBlank() || runCatching { LocalDate.parse(it) }.isSuccess } &&
        (from.isEmpty() || until.isEmpty() || from <= until)

    fun matches(d: ComicDetail): Boolean {
        if (pages) {
            val n = d.pageCount ?: return false
            if (n < minPages || (maxPages > 0 && n > maxPages)) return false
        }
        if (d.chapters.size < minChapters || (maxChapters > 0 && d.chapters.size > maxChapters)) return false
        if (status != 0 && d.completed != (status == 1)) return false
        if (from.isNotEmpty() || until.isNotEmpty()) {
            val date = Instant.ofEpochMilli(d.publishedAt ?: return false).atZone(ZoneId.systemDefault()).toLocalDate().toString()
            if (date < from || (until.isNotBlank() && date > until)) return false
        }
        return true
    }

    fun json(): JSONObject = JSONObject().put("min", minPages).put("max", maxPages)
        .put("minCh", minChapters).put("maxCh", maxChapters).put("status", status).put("from", from).put("until", until)
        .put("any", anyTags).put("read", hideRead).put("saved", hideSaved)
    companion object {
        fun parse(raw: String?): SearchRules {
            val j = jsonOrEmpty(raw)
            return SearchRules(j.optInt("min"), j.optInt("max"), j.optInt("minCh"), j.optInt("maxCh"), j.optInt("status"),
                j.optString("from"), j.optString("until"), j.optString("any"), j.optBoolean("read"), j.optBoolean("saved"))
                .takeIf { it.valid } ?: SearchRules()
        }
    }
}

internal fun jsonOrEmpty(raw: String?) = runCatching { JSONObject(raw ?: "{}") }.getOrElse { JSONObject() }

internal class TagAliases(raw: String) {
    private val table = buildMap {
        raw.lines().forEach { line ->
            val group = line.split('=', '＝').map { it.trim() }.filter { it.isNotBlank() }
            if (group.size >= 2) group.forEach { put(canonicalTagKey(it), group.first()) }
        }
    }
    fun resolve(tag: String): String = table[canonicalTagKey(tag)] ?: tag
    fun key(tag: String) = canonicalTagKey(resolve(tag))
    fun term(term: SearchTerm): SearchTerm = if (term.mode != SearchMode.Tag) term else SearchTerm.forTags(
        term.normalizedTags.map(::resolve), term.tagMatchMode, term.normalizedExcludedTags.map(::resolve), term.sortOrder, term.timeRange,
    )
}

internal fun personalized(comics: List<ComicSummary>, shelf: CatalogShelf, options: Options): List<ComicSummary> {
    if (!options.flag("ui.guess", true) || options.paused) return comics
    val since = options.number("discover.since")
    val reset = options.tokens("discover.reset")
    val signals = (shelf.history.values.map { it.comic } + shelf.local)
        .filterNot { it.id in reset && since != 0 }
    if (signals.isEmpty()) return comics
    val tags = signals.flatMap { it.tags }.groupingBy(::canonicalTagKey).eachCount()
    val authors = signals.flatMap { it.author.split('·') }.map(String::trim).filter(String::isNotEmpty).groupingBy { it }.eachCount()
    return comics.sortedByDescending { item ->
        item.tags.sumOf { tags[canonicalTagKey(it)] ?: 0 } +
            item.author.split('·').sumOf { authors[it.trim()] ?: 0 } * 3 - (if (item.id in shelf.history) 4 else 0)
    }
}

internal fun ComicReading.readAll(detail: ComicDetail) = detail.chapters.isNotEmpty() &&
    detail.chapters.all { chapters[it.id]?.finished == true }

internal data class Subscription(val id: String, val term: SearchTerm, val filter: SearchRules, val fresh: Set<String>) {
    fun matches(search: SearchTerm, rules: SearchRules) =
        term.historyKey() == search.historyKey() && term.timeRange == search.timeRange && filter == rules
}

internal fun recordSubscriptionPage(entry: JSONObject, ids: List<String>, added: MutableSet<String>) {
    val old = entry.optString("seen").lines().filter(String::isNotBlank)
    if (entry.has("seen")) {
        val unread = entry.optString("fresh").lines().filter(String::isNotBlank).toSet()
        val fresh = ids.filterNot { it in old || it in unread }
        // Preserve each subscription's own badges, but count each work once per check.
        added.addAll(fresh)
        entry.put("fresh", (unread + fresh).toList().takeLast(100).joinToString("\n"))
    }
    entry.put("seen", (ids + old).distinct().take(300).joinToString("\n"))
}

internal fun SearchPage.withSubscriptionPage(page: Int, response: SearchPage): SearchPage {
    val previous = if (page == 1) emptyList() else entries
    return response.copy(
        entries = (previous + response.entries).distinctBy(ComicSummary::id),
        nextPage = if (response.hasNext) response.nextPage ?: (page + 1) else null,
    )
}

internal class DiscoveryModel(
    private val app: ManyuApplication,
    private val scope: CoroutineScope,
    private val _notify: (String) -> Unit,
) {
    private val prefs = app.extras
    private val source get() = app.source
    private val history = ReadingHistory(app)
    private val favorites = LocalFavorites(app)
    private val blocked = LibraryPreferences(app).blockedTags
    val busy = MutableStateFlow(false)
    var cloudIds: Set<String> = emptySet()
    fun filters() = SearchRules.parse(prefs.getString("search.filter", null))
    fun alias() = TagAliases(prefs.getString("search.aliases", null).orEmpty())

    suspend fun filter(
        comics: List<ComicSummary>, rules: SearchRules = filters(), onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): List<ComicSummary> {
        if (comics.isEmpty()) return emptyList()
        val options = Options(prefs.all)
        val local = favorites.shelf.first()
        val aliases = alias()
        val excluded = blocked.first().map(aliases::key).toSet()
        val any = parseTagTokens(rules.anyTags).map(aliases::key).toSet()
        val shelf = CatalogShelf(hidden = local.privateIds, ignored = options.tokens("discover.ignored"),
            blockedAuthors = options.tokens("discover.authors"), blockedWords = options.tokens("discover.words"))
        val read = if (rules.hideRead) history.observeBooks(comics.map { it.id }.toSet()).first() else emptyMap()
        val candidates = comics.distinctBy { it.id }.filter { comic ->
            shelf.accepts(comic) && !(rules.hideSaved && (comic.id in local.ids || comic.id in cloudIds))
        }
        var failed = 0
        var processed = 0
        val result = mutableListOf<ComicSummary>()
        for (batch in candidates.chunked(3)) {
            currentCoroutineContext().ensureActive()
            val checked = coroutineScope {
                batch.map { item ->
                    async {
                        val marks = read[item.id]?.takeIf { it.chapters.values.any { chapter -> chapter.finished } }
                        val needsDetail = rules.details || marks != null || (item.tags.isEmpty() && (excluded.isNotEmpty() || any.isNotEmpty()))
                        val comic = if (needsDetail) {
                            val detail = try { source.searchDetail(item.id, rules.pages, false) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { return@async null to true }
                            if (!rules.matches(detail) || marks?.readAll(detail) == true) return@async null to false
                            detail.summary.copy(tags = detail.tags)
                        } else item
                        val keys = comic.tags.map(aliases::key)
                        val ok = shelf.accepts(comic) && keys.none { it in excluded } && (any.isEmpty() || keys.any { it in any })
                        comic.takeIf { ok } to false
                    }
                }.awaitAll()
            }
            failed += checked.count { it.second }
            result.addAll(checked.mapNotNull { it.first })
            processed += batch.size
            if (rules.details || rules.hideRead || any.isNotEmpty()) onProgress(processed, candidates.size)
        }
        if (failed > 0 && failed == candidates.size) throw SourceException("作品资料暂时无法加载，请重试")
        if (failed > 0) _notify("有 $failed 部作品暂时无法核对，已跳过")
        return result
    }

    fun subscriptions(): List<Subscription> {
        val root = jsonOrEmpty(prefs.getString("discover.subs", null))
        return root.keys().asSequence().mapNotNull { key ->
            val item = root.optJSONObject(key) ?: return@mapNotNull null
            val term = decodeSearchTerms(JSONArray().put(item.optJSONObject("term")).toString()).firstOrNull() ?: return@mapNotNull null
            val range = ComicTimeRange.entries.find { it.name == item.optString("timeRange") } ?: ComicTimeRange.All
            Subscription(key, term.copy(timeRange = range), SearchRules.parse(item.optString("filter")),
                item.optString("fresh").lines().filter(String::isNotBlank).toSet())
        }.toList()
    }

    private fun write(root: JSONObject) {
        val fresh = root.keys().asSequence().flatMap { root.optJSONObject(it)?.optString("fresh").orEmpty().lines() }
            .filter(String::isNotBlank).distinct().joinToString("\n")
        prefs.edit { putString("discover.subs", root.toString()); putString("discover.fresh", fresh) }
    }

    fun toggle(term: SearchTerm, rules: SearchRules = SearchRules()) {
        val root = jsonOrEmpty(prefs.getString("discover.subs", null))
        val current = subscriptions().firstOrNull { it.matches(term, rules) }
        if (current == null) {
            root.put(UUID.randomUUID().toString(), JSONObject().put("term", encodeSearchTerm(term))
                .put("timeRange", term.timeRange.name).put("filter", rules.json()))
        } else root.remove(current.id)
        write(root)
        scheduleSubscriptions(app)
        if (current == null) {
            _notify("已订阅，首次检查将建立基线")
            check()
        } else _notify("已取消订阅")
    }

    fun markSeen(id: String) {
        val root = jsonOrEmpty(prefs.getString("discover.subs", null))
        root.optJSONObject(id)?.remove("fresh")
        write(root)
    }

    suspend fun results(term: SearchTerm, page: Int, rules: SearchRules, previous: SearchPage? = null): SearchPage {
        val cursor = previous?.takeIf { page > 1 }
        val response = source.search(alias().term(term), page, recallPlan = cursor?.recallPlan,
            seenIds = cursor?.entries?.map { it.id }?.toSet().orEmpty(), globalBlockedTags = blocked.first())
        return response.copy(entries = filter(response.entries, rules))
    }

    fun check() {
        if (busy.value) return
        busy.value = true
        scope.launch {
            try {
                val (added, errors) = checkNow()
                _notify("新增 $added 部" + if (errors > 0) " · $errors 项暂时无法检查" else "")
            } finally { busy.value = false }
        }
    }

    suspend fun checkNow(): Pair<Int, Int> = checkLock.withLock {
        val added = mutableSetOf<String>()
        var failed = 0
        for (sub in subscriptions()) {
            try {
                val ids = results(sub.term, 1, sub.filter).entries.map { it.id }
                val root = jsonOrEmpty(prefs.getString("discover.subs", null))
                val entry = root.optJSONObject(sub.id) ?: continue
                recordSubscriptionPage(entry, ids, added)
                write(root)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { failed++ }
        }
        if (added.isNotEmpty()) notifyResults(app, added.size)
        added.size to failed
    }

    companion object { private val checkLock = Mutex() }
}

internal fun scheduleSubscriptions(context: Context) {
    val scheduler = context.getSystemService(JobScheduler::class.java) ?: return
    val enabled = jsonOrEmpty(context.extras.getString("discover.subs", null)).length() > 0
    if (!enabled) { scheduler.cancel(175); return }
    if (scheduler.getPendingJob(175) != null) return
    val job = JobInfo.Builder(175, ComponentName(context, SubscriptionJob::class.java))
        .setPeriodic(6 * 3600_000L).setPersisted(true).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build()
    try {
        if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
            android.util.Log.w("Manyu", "System declined the subscription check job")
        }
    } catch (_: RuntimeException) {
        android.util.Log.w("Manyu", "Could not schedule subscription checks")
    }
}

private fun notifyResults(context: Context, count: Int) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    if (!manager.areNotificationsEnabled()) return
    manager.createNotificationChannel(NotificationChannel("subscriptions", "作者与搜索订阅", NotificationManager.IMPORTANCE_DEFAULT))
    val intent = Intent(context, MainActivity::class.java).setAction("${BuildConfig.APPLICATION_ID}.SUBSCRIPTIONS")
    val notification = NotificationCompat.Builder(context, "subscriptions")
        .setSmallIcon(R.drawable.manyu_launcher_monochrome).setContentTitle(context.getString(R.string.app_name))
        .setContentText(if (context.extras.getBoolean("privacy.notices", false)) "有新的更新" else "订阅中发现 $count 部新作品")
        .setContentIntent(PendingIntent.getActivity(context, 175, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        .setAutoCancel(true).build()
    try { manager.notify(175, notification) } catch (_: SecurityException) { }
}

internal abstract class SubscriptionJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var work: Job? = null
    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch {
            try {
                val result = DiscoveryModel(application as ManyuApplication, this) { }.checkNow()
                ensureActive()
                jobFinished(params, result.second > 0)
            } catch (e: CancellationException) { throw e } catch (_: Exception) { jobFinished(params, true) }
        }
        return true
    }
    override fun onStopJob(params: JobParameters): Boolean { work?.cancel(); return true }
    override fun onDestroy() { scope.cancel(); super.onDestroy() }
}
