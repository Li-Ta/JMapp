package io.manyu.reader

import android.content.SharedPreferences
import java.io.IOException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class LibraryBackup(
    val searches: List<SearchTerm> = emptyList(),
    val blocked: List<String> = emptyList(),
    val presets: List<SavedTagPreset> = emptyList(),
) {
    fun withoutPrivate(hidden: Set<String>) =
        copy(searches = searches.filterNot { it.text.privateReference(hidden) })

    fun merge(other: LibraryBackup) = LibraryBackup(
        (searches + other.searches).distinctBy { it.historyKey() }.take(15),
        mergeTagLists(blocked, other.blocked),
        (presets + other.presets).distinctBy { it.id }.take(20),
    )

    fun encode() = JSONObject().put("searches", JSONArray(searches.map(::encodeSearchTerm)))
        .put("blocked", JSONArray(blocked)).put("presets", JSONArray(encodeTagPresets(presets)))

    companion object {
        fun decode(data: JSONObject): LibraryBackup {
            val searches = data.getJSONArray("searches")
            val presets = data.getJSONArray("presets")
            val blocked = data.getJSONArray("blocked")
            return LibraryBackup(decodeSearchTerms(searches.toString()), List(blocked.length(), blocked::getString),
                decodeTagPresets(presets.toString())).also {
                require(it.searches.size == searches.length() && it.presets.size == presets.length())
            }
        }
    }
}

internal fun ReadingHistorySnapshot.withoutPrivate(hidden: Set<String>) =
    copy(books = books.filterKeys { it !in hidden }, recent = recent.filterNot { it.comic.id in hidden })

// Explicit key/type allowlist. In particular, no account, draft, lock or network configuration.
private val lineSettings = setOf("discover.authors", "discover.words", "discover.ignored", "discover.fresh",
    "discover.reset", "search.aliases", "comment.keywords")
private val stringSettings = lineSettings + setOf("discover.subs", "search.filter", "reader.options", "comment.order",
    "comment.users", "comment.hidden", "fav.order", "ui.tabs", "ui.start", "ui.feeds", "ui.accent")
// Automatic deletion and background download permissions are device-specific,
// so they stay outside the allowlist even when restoring a 0.25.0 backup.
private val integerSettings = setOf("ui.columns", "ui.radius", "ui.spacing", "ui.font", "ui.opacity", "ui.frost",
    "download.concurrency", "download.retries", "discover.since", "privacy.delay")
private val flagSettings = setOf(
    "ui.guess", "ui.restore", "ui.recover", "ui.author", "ui.number", "ui.tags", "ui.dual", "ui.oled",
    "ui.static", "ui.lite", "ui.badge.saved", "ui.badge.offline", "ui.badge.reading", "ui.badge.update",
    "ui.badge.new", "privacy.read", "privacy.search", "privacy.blur", "privacy.hideRecent", "privacy.notices",
    "privacy.pause", "privacy.stats", "download.notify",
)
private val traceKey = Regex("reader\\.progress\\.[0-9]{1,32}")
private val discoveryIds = setOf("discover.ignored", "discover.fresh", "discover.reset")

private fun String.privateReference(hidden: Set<String>): Boolean =
    trim().replaceFirst(Regex("(?i)^JM\\s*"), "") in hidden

private fun String.excludeIds(hidden: Set<String>) = lineSequence()
    .filterNot { it.trim() in hidden }.joinToString("\n")

private fun String.publicSubscriptions(hidden: Set<String>): String {
    val subs = JSONObject(this)
    for (key in subs.keys().asSequence().toList()) {
        val sub = subs.getJSONObject(key)
        if (sub.optJSONObject("term")?.optString("text")?.privateReference(hidden) == true) {
            subs.remove(key)
            continue
        }
        for (name in listOf("seen", "fresh")) {
            if (sub.has(name)) sub.put(name, sub.getString(name).excludeIds(hidden))
        }
    }
    return subs.toString()
}

internal fun backupOptions(values: Map<String, *>, hidden: Set<String>): JSONObject {
    val json = JSONObject()
    for ((key, value) in values) {
        when {
            key in discoveryIds && value is String && hidden.isNotEmpty() -> json.put(key, value.excludeIds(hidden))
            key == "discover.subs" && value is String && hidden.isNotEmpty() -> json.put(key, value.publicSubscriptions(hidden))
            key in flagSettings && value is Boolean -> json.put(key, value)
            key in integerSettings && value is Int -> json.put(key, value)
            key in stringSettings && value is String -> json.put(key, value)
            traceKey.matches(key) && key.substringAfterLast('.') !in hidden && value is String -> json.put(key, value)
        }
    }
    return json
}

private fun JSONObject.asOptions(): Map<String, Any> = keys().asSequence().associateWith { get(it) }

internal fun mergeBackupOptions(
    existing: Map<String, *>, imported: JSONObject, replace: Boolean, hidden: Set<String>, preferLocalTrace: Set<String>,
): Map<String, Any> {
    val current = backupOptions(existing, emptySet()).asOptions()
        .filterKeys { !traceKey.matches(it) || it.substringAfterLast('.') !in hidden }
    val incoming = backupOptions(imported.asOptions(), hidden).asOptions()
    val result = current.filterKeys { !replace || it.startsWith("privacy.") }.toMutableMap()
    for ((key, value) in incoming) {
        val old = current[key]
        fun join(separator: String): String = ((old as? String).orEmpty().split(separator) + value.toString().split(separator))
            .filter(String::isNotBlank).distinct().joinToString(separator)
        result[key] = when {
            key == "privacy.stats" -> old != false && value == true
            key == "privacy.delay" -> minOf(old as? Int ?: 15, (value as Int).coerceAtLeast(0))
            key.startsWith("privacy.") -> old == true || value == true
            !replace && key in lineSettings -> join("\n")
            !replace && key == "comment.hidden" -> join(",")
            !replace && traceKey.matches(key) && key.substringAfterLast('.') in preferLocalTrace && old != null -> old
            key in setOf("discover.subs", "comment.users") -> {
                val data = JSONObject(value.toString())
                if (!replace && old is String) {
                    val previous = JSONObject(old)
                    for (name in previous.keys()) {
                        if (key == "discover.subs" && data.has(name)) {
                            val local = previous.getJSONObject(name)
                            val remote = data.getJSONObject(name)
                            for ((field, limit) in listOf("seen" to 300, "fresh" to 100)) {
                                if (!remote.has(field)) continue
                                val merged = (local.optString(field).lines() + remote.getString(field).lines())
                                    .filter(String::isNotBlank).distinct().take(limit)
                                local.put(field, merged.joinToString("\n"))
                            }
                        }
                        data.put(name, previous.get(name))
                    }
                }
                data.toString()
            }
            else -> value
        }
    }
    return result
}

// KTX edit(commit = true) discards the result. A restore or schedule change must report a failed disk write.
internal fun SharedPreferences.Editor.commitBackupSettings() {
    if (!commit()) throw IOException("Could not persist backup settings")
}

private fun SharedPreferences.restoreOptions(options: Map<String, Any>, hidden: Set<String>, initial: Map<String, *>) {
    val current = all
    val editor = edit()
    for (key in backupOptions(initial, hidden).keys()) {
        if (key !in options && current[key] == initial[key]) editor.remove(key)
    }
    options.forEach { (key, value) ->
        // Avoid reverting a privacy toggle or a reading session updated during the import.
        if (current[key] != initial[key]) return@forEach
        when (value) {
            is String -> editor.putString(key, value)
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
        }
    }
    editor.commitBackupSettings()
}

internal fun backupTasks(tasks: List<DownloadTask>, hidden: Set<String>) = JSONArray().apply {
    val visible = tasks.filterNot { it.key.comicId in hidden }.distinctBy { it.key }
    for (group in visible.withIndex().groupBy { it.value.key.comicId }.values) {
        // Older backups use "chapters" as the selection. Keep it narrow so older
        // clients never queue an entire book when restoring a partial selection.
        val comic = group.map { it.value }.downloadCatalog()
        val selection = group.map { it.value.chapter }
        val row = comic.copy(chapters = selection).encodeOfflineComic()
        row.put("catalog", comic.encodeOfflineComic().getJSONArray("chapters"))
        row.put("wifiOnly", group.any { it.value.wifiOnly })
        val items = row.getJSONArray("chapters")
        group.forEachIndexed { index, (position, task) ->
            items.getJSONObject(index).apply {
                put("position", position)
                put("wifiOnly", task.wifiOnly)
                if (task.quality != DownloadQuality.Original) put("quality", task.quality.name)
            }
        }
        put(row)
    }
}

internal fun decodeBackupTasks(data: JSONArray): List<ChapterDownloadRequest> {
    fun validId(id: String) = id.length in 1..32 && id.all { it in '0'..'9' }
    val tasks = mutableListOf<Pair<Int, ChapterDownloadRequest>>()
    repeat(data.length()) { index ->
        val row = data.getJSONObject(index)
        val selected = decodeOfflineComic(row)
        val ids = selected.chapters.mapTo(mutableSetOf(), Chapter::id)
        require(ids.isNotEmpty() && validId(selected.summary.id) && ids.all(::validId))
        require(selected.summary.cover?.startsWith("https://") != false)
        if (!row.has("catalog")) {
            tasks += index to ChapterDownloadRequest(selected, ids, wifiOnly = row.optBoolean("wifiOnly"))
        } else {
            val catalog = row.getJSONArray("catalog")
            val chapters = List(catalog.length()) {
                val entry = catalog.getJSONObject(it)
                Chapter(entry.getString("id"), entry.getString("title"))
            }
            val known = chapters.mapTo(mutableSetOf(), Chapter::id)
            require(known.size == chapters.size && known.all(::validId) && known.containsAll(ids))
            val comic = selected.copy(chapters = chapters)
            val items = row.getJSONArray("chapters")
            selected.chapters.forEachIndexed { item, chapter ->
                val entry = items.getJSONObject(item)
                tasks += entry.getInt("position") to ChapterDownloadRequest(
                    comic, setOf(chapter.id), entry.getBoolean("wifiOnly"),
                    quality = DownloadQuality.fromStored(entry.optString("quality")),
                )
            }
        }
    }
    return tasks.sortedBy { it.first }.map { it.second }
}

private fun Appearance.themeBackup() = JSONObject()
    .put("style", uiStyle.name).put("lastLiquid", lastLiquidStyle.name).put("theme", themeMode.name)
    .put("brightness", readerBrightness?.toDouble()).put("warm", readerWarmFilter.toDouble())
    .put("dim", readerDimFilter.toDouble()).put("speed", autoScrollSpeed.name)

private fun Appearance.restoreTheme(json: JSONObject) = copy(
    uiStyle = enumValueOf<UiStyle>(json.getString("style")),
    lastLiquidStyle = enumValueOf<UiStyle>(json.getString("lastLiquid")),
    themeMode = enumValueOf<ThemeMode>(json.getString("theme")),
    readerBrightness = if (json.has("brightness")) json.getDouble("brightness").toFloat() else null,
    readerWarmFilter = json.getDouble("warm").toFloat(),
    readerDimFilter = json.getDouble("dim").toFloat(),
    autoScrollSpeed = enumValueOf<AutoScrollSpeed>(json.getString("speed")),
)

internal data class DecodedBackup(
    val reading: ReadingBackupData,
    val library: LibraryBackup,
    val favorites: LocalShelf,
    val tasks: List<ChapterDownloadRequest>,
    val visits: List<Visit>,
    val follows: String,
    val options: JSONObject,
)

// The same validation is used before writing snapshots, restoring data, and
// overwriting an existing remote archive, including archives from older builds.
internal fun decodeFullBackup(data: JSONObject): DecodedBackup {
    require(data.getString("format") == "jmapp-data" && data.get("version") == 1)
    val reading = decodeReadingBackup(data.getJSONObject("reading").toString())
    val settings = reading.appearance.copy(defaults = reading.appearance.defaults.restoreTheme(data.getJSONObject("appearance")))
    val follows = data.getJSONArray("follows").toString()
    decodeFollows(follows)
    val options = data.getJSONObject("options")
    for (key in listOf("discover.subs", "comment.users")) {
        if (options.has(key)) JSONObject(options.getString(key))
    }
    return DecodedBackup(
        reading.copy(appearance = settings),
        LibraryBackup.decode(data.getJSONObject("library")),
        LocalShelf.decode(data.getJSONObject("favorites").toString()),
        decodeBackupTasks(data.getJSONArray("tasks")),
        data.getJSONArray("visits").let { rows -> List(rows.length()) { visitFrom(rows.getJSONArray(it)) } },
        follows, options,
    )
}

internal class DataBackup(private val app: ManyuApplication, private val journal: ReaderJournal) {
    private val history = ReadingHistory(app)
    private val appearance = AppearanceStore(app)
    private val library = LibraryPreferences(app)
    private val favorites = LocalFavorites(app)

    suspend fun snapshot(password: String): ByteArray {
        val shelf = favorites.shelf.first()
        val hidden = shelf.privateIds
        val settings = appearance.snapshot()
        val reading = ReadingBackupData(history.snapshot(), settings).withoutPrivate(hidden)
        val downloads = app.offline.state.first { !it.loading }
        if (downloads.queueLoadFailed) throw SourceException("未能读取下载队列，为保护原备份，本次未生成快照")
        val data = JSONObject().put("format", "jmapp-data").put("version", 1)
            .put("createdAt", System.currentTimeMillis())
            .put("reading", JSONObject(encodeReadingBackup(reading)))
            .put("appearance", settings.defaults.themeBackup())
            .put("library", library.backupData().withoutPrivate(hidden).encode())
            .put("options", backupOptions(app.extras.all, hidden))
            .put("favorites", shelf.json())
            .put("tasks", backupTasks(downloads.tasks, hidden))
            .put("follows", JSONArray(app.follows.backup(hidden)))
            .put("visits", JSONArray(journal.list().filterNot { it.comic in hidden }.map(Visit::json)))
        decodeFullBackup(data)
        return encryptBackup(data.toString(), password)
    }

    suspend fun restore(
        bytes: ByteArray, password: String, replace: Boolean, beforeWrite: suspend () -> Unit = {},
    ): String {
        // Authenticate and decode every section before writing any of the stores.
        val data = decodeFullBackup(JSONObject(decryptBackup(bytes, password)))
        val incoming = data.favorites
        val current = favorites.shelf.first()
        val merged = if (replace) current.replacePublic(incoming) else current.merge(incoming)
        val hidden = merged.privateIds
        val reading = data.reading.withoutPrivate(hidden)
        val settings = reading.appearance
        val tasks = data.tasks.filterNot { it.comic.summary.id in hidden }
        if (tasks.isNotEmpty()) {
            val queue = app.offline.state.first { !it.loading && !it.cancelling && (it.libraryVerified || !it.scanning) }
            if (queue.queueLoadFailed) throw SourceException("未能读取原下载队列，为避免丢失任务，本次未导入")
            if (!queue.libraryVerified || !queue.location.available) {
                throw SourceException("备份含有下载任务，请先在离线下载中检查存放位置并重新扫描，本次未导入")
            }
        }
        val visits = data.visits.filterNot { it.comic in hidden }
        val previous = history.snapshot()
        val newer = previous.books.filter { (id, book) ->
            book.lastReadAt >= (reading.history.books[id]?.lastReadAt ?: 0)
        }.keys
        val initial = app.extras.all
        val options = mergeBackupOptions(initial, data.options, replace, hidden, newer)
        val retainedHistory = if (!replace || hidden.isEmpty()) reading.history else mergeReadingHistory(
            reading.history,
            ReadingHistorySnapshot(previous.books.filterKeys { it in hidden }, previous.recent.filter { it.comic.id in hidden }),
        )
        val retainedSettings = if (!replace || hidden.isEmpty()) settings else
            settings.copy(books = settings.books + appearance.snapshot().books.filterKeys { it in hidden })
        val retainedVisits = if (!replace || hidden.isEmpty()) visits else journal.list().filter { it.comic in hidden } + visits
        if (!replace) {
            // Overwrite mode reads these stores when saving its rollback snapshot.
            library.backupData()
            app.follows.backup(hidden)
        }
        currentCoroutineContext().ensureActive()
        beforeWrite()
        currentCoroutineContext().ensureActive()
        var wroteShelf = false
        try {
            withContext(NonCancellable) {
                favorites.applyBackup(current, merged)
                wroteShelf = true
                history.merge(retainedHistory, replace)
                appearance.restore(retainedSettings, complete = true, replace = replace)
                library.restoreData(data.library.withoutPrivate(hidden), replace)
                app.extras.restoreOptions(options, hidden, initial)
                scheduleSubscriptions(app)
                app.follows.restore(data.follows, replace)
                journal.restore(retainedVisits, replace)
            }
            val added = if (tasks.isEmpty()) 0 else app.offline.restoreTasks(tasks)
            return "已${if (replace) "覆盖" else "合并"}数据，恢复 $added 个下载任务（已暂停）"
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!wroteShelf) throw e
            throw SourceException("部分数据已恢复，请检查剩余空间后重新导入。下载任务仅追加，不会移除原队列。", e)
        }
    }
}
