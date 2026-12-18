
package io.manyu.reader

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

// Save chapter and position together so the home screen always resumes a coherent record.
// https://developer.android.com/topic/libraries/architecture/datastore#preferences-datastore
private val Context.readerProgress by preferencesDataStore(name = "reading_progress")
private val historyKey = stringPreferencesKey("recently_read")
private const val CHAPTERS_PREFIX = "chapters_"
private const val RECENT_LIMIT = 300

internal data class ReadingHistorySnapshot(
    val books: Map<String, ComicReading>,
    val recent: List<ReadingProgress>,
)

internal fun mergeReadingHistory(local: ReadingHistorySnapshot, backup: ReadingHistorySnapshot): ReadingHistorySnapshot {
    val books = local.books.toMutableMap()
    for ((id, imported) in backup.books) {
        val current = books[id]
        if (current == null) {
            books[id] = imported
            continue
        }
        val preferred = if (imported.lastReadAt > current.lastReadAt) imported else current
        val marks = mutableMapOf<String, ChapterReading>()
        val times = mutableMapOf<String, Long>()
        val keys = current.chapters.keys + imported.chapters.keys + current.chapterTimes.keys + imported.chapterTimes.keys
        for (key in keys) {
            val localTime = current.changedAt(key)
            val remoteTime = imported.changedAt(key)
            val source = when {
                localTime > remoteTime -> current
                remoteTime > localTime -> imported
                else -> preferred
            }
            source.chapters[key]?.let { marks[key] = it }
            times[key] = maxOf(localTime, remoteTime)
        }
        books[id] = preferred.copy(chapters = marks, chapterTimes = times)
    }
    val recent = (local.recent + backup.recent).groupBy { it.comic.id }.map { (id, records) ->
        val book = books[id]
        val chapterId = book?.lastChapterId ?: records.first().chapter.id
        val base = records.firstOrNull { it.chapter.id == chapterId } ?: records.first()
        val title = book?.lastChapterTitle.orEmpty().ifBlank {
            base.chapter.title.takeIf { base.chapter.id == chapterId } ?: "JM$chapterId"
        }
        val mark = book?.chapters?.get(chapterId)
        base.copy(chapter = Chapter(chapterId, title), position = mark?.position ?: ReadingPosition(), finished = mark?.atEnd == true)
    }.sortedByDescending { books[it.comic.id]?.lastReadAt ?: 0L }.take(RECENT_LIMIT)
    return ReadingHistorySnapshot(books, recent)
}

internal fun ReadingHistorySnapshot.expiredIds(before: Long): Set<String> = books.filterValues {
    maxOf(it.lastReadAt, it.chapterTimes.values.maxOrNull() ?: 0L) in 1L until before
}.keys

internal class ReadingHistory(context: Context) {
    private val store = context.applicationContext.readerProgress

    private val data = store.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
    val records = data.map { it[historyKey] }.distinctUntilChanged().map(::load).flowOn(Dispatchers.IO)

    suspend fun snapshot(): ReadingHistorySnapshot = store.data.first().readingSnapshot()

    suspend fun prune(before: Long): Set<String> {
        var removed = emptySet<String>()
        store.edit { current ->
            val snapshot = current.readingSnapshot()
            removed = snapshot.expiredIds(before)
            if (removed.isNotEmpty()) {
                removed.forEach { current.remove(chapterKey(it)) }
                writeRecent(current, snapshot.recent.filterNot { it.comic.id in removed })
            }
        }
        return removed
    }

    suspend fun forget(ids: Set<String>) = store.edit { current ->
        ids.forEach { current.remove(chapterKey(it)) }
        writeRecent(current, readRecent(current[historyKey]).filterNot { it.comic.id in ids })
    }

    suspend fun merge(backup: ReadingHistorySnapshot, replace: Boolean = false) {
        store.edit { current ->
            if (replace) current.clear()
            val merged = if (replace) backup else mergeReadingHistory(current.readingSnapshot(), backup)
            for ((id, book) in merged.books) {
                current[chapterKey(id)] = book.toJson().toString()
            }
            writeRecent(current, merged.recent)
        }
    }

    suspend fun readComic(comicId: String): ComicReading = withContext(Dispatchers.IO) {
        val values = store.data.first()
        val legacy = readRecent(values[historyKey]).firstOrNull { it.comic.id == comicId }
        readBook(comicId, values[chapterKey(comicId)], legacy)
    }

    fun observeBooks(comicIds: Set<String>) = data.map { values ->
        val recent = load(values[historyKey]).associateBy { it.comic.id }
        comicIds.associateWith { id -> loadComic(id, values[chapterKey(id)], recent[id]) }
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    suspend fun markBooksRead(works: List<ComicDetail>) = withContext(Dispatchers.IO) {
        store.edit { values ->
            val recent = readRecent(values[historyKey])
            val marked = mutableMapOf<String, Map<String, ChapterReading>>()
            for (work in works) {
                val id = work.summary.id
                val key = chapterKey(id)
                val book = readBook(id, values[key], recent.firstOrNull { it.comic.id == id })
                val chapters = work.chapters.associate { chapter ->
                    chapter.id to ChapterReading(book.chapters[chapter.id]?.position ?: ReadingPosition(), finished = true)
                }
                marked[id] = chapters
                values[key] = book.copy(
                    chapters = book.chapters + chapters,
                    chapterTimes = book.updatedTimes(chapters.keys, System.currentTimeMillis()),
                ).toJson().toString()
            }
            writeRecent(values, recent.map { entry ->
                if (marked[entry.comic.id]?.containsKey(entry.chapter.id) == true) entry.copy(finished = true) else entry
            })
        }
    }

    suspend fun markChapter(comic: ComicDetail, chapter: Chapter, finished: Boolean) {
        store.edit { values ->
            val id = comic.summary.id
            val recent = readRecent(values[historyKey])
            val previous = recent.firstOrNull { it.comic.id == id }
            val key = chapterKey(id)
            val book = readBook(id, values[key], previous).withChapterMark(chapter, finished)
            values[key] = book.toJson().toString()
            if (previous?.chapter?.id == chapter.id) {
                writeRecent(values, recent.map {
                    if (it.comic.id != id) it else it.copy(
                        position = if (finished) it.position else ReadingPosition(),
                        finished = finished,
                    )
                })
            }
        }
    }

    suspend fun record(progress: ReadingProgress, updateRecent: Boolean) {
        store.edit { preferences ->
            val recent = readRecent(preferences[historyKey])
            val comicId = progress.comic.id
            val chapterId = progress.chapter.id
            val key = chapterKey(comicId)
            val book = readBook(comicId, preferences[key], recent.firstOrNull { it.comic.id == comicId })
            val reading = ChapterReading(progress.position, progress.finished).afterReading(book.chapters[chapterId])
            val now = System.currentTimeMillis()
            preferences[key] = book.copy(
                lastChapterId = if (updateRecent) chapterId else book.lastChapterId ?: chapterId,
                chapters = book.chapters + (chapterId to reading),
                lastChapterTitle = if (updateRecent || book.lastChapterId == null) progress.chapter.title else book.lastChapterTitle,
                lastReadAt = if (updateRecent) now else book.lastReadAt,
                chapterTimes = book.updatedTimes(listOf(chapterId), now),
            ).toJson().toString()

            if (!updateRecent) return@edit
            val remaining = recent.filterNot { it.comic.id == comicId }
            // Preserve legacy progress for a title before it leaves the bounded recent list.
            remaining.drop(RECENT_LIMIT - 1).forEach { old ->
                val oldKey = chapterKey(old.comic.id)
                if (preferences[oldKey] == null) {
                    preferences[oldKey] = readBook(old.comic.id, null, old).toJson().toString()
                }
            }
            val updated = listOf(progress.copy(finished = reading.atEnd)) + remaining.take(RECENT_LIMIT - 1)
            writeRecent(preferences, updated)
        }
    }

    private fun writeRecent(values: MutablePreferences, recent: List<ReadingProgress>) {
        values[historyKey] = recent.toJsonArray().toString()
    }
}

private fun chapterKey(comicId: String) = stringPreferencesKey("$CHAPTERS_PREFIX$comicId")

internal fun Preferences.readingSnapshot(): ReadingHistorySnapshot {
    val recent = readRecent(this[historyKey])
    val legacy = recent.associateBy { it.comic.id }
    val ids = asMap().keys.mapNotNull { key ->
        key.name.takeIf { it.startsWith(CHAPTERS_PREFIX) }?.removePrefix(CHAPTERS_PREFIX)
    }.toSet() + legacy.keys
    return ReadingHistorySnapshot(ids.associateWith { id -> readBook(id, this[chapterKey(id)], legacy[id]) }, recent)
}

internal fun ReadingHistorySnapshot.toJson(): JSONObject = JSONObject()
    .put("books", JSONObject().apply { books.forEach { (id, book) -> put(id, book.toJson()) } })
    .put("recent", recent.toJsonArray())

internal fun decodeReadingHistorySnapshot(json: JSONObject): ReadingHistorySnapshot {
    val recent = checkedRecent(json.getJSONArray("recent"))
    val legacy = recent.associateBy { it.comic.id }
    val rawBooks = json.getJSONObject("books")
    val books = buildMap {
        for (id in rawBooks.keys()) {
            put(id, checkedComic(id, rawBooks.getJSONObject(id), legacy[id]))
        }
        for ((id, progress) in legacy) if (id !in this) put(id, decodeComic(id, null, progress))
    }
    return ReadingHistorySnapshot(books, recent)
}

// UI lists may show surviving rows. A write or backup must never persist that lossy view.
private fun readRecent(raw: String?) = if (raw == null) emptyList() else checkedRecent(JSONArray(raw))

private fun checkedRecent(raw: JSONArray): List<ReadingProgress> {
    require(raw.length() <= RECENT_LIMIT)
    val ids = mutableSetOf<String>()
    for (i in 0 until raw.length()) {
        val row = raw.getJSONObject(i)
        require(ids.add(row.getString("comicId")) && row.getString("comicId").isNotBlank())
        require(row.getString("chapterId").isNotBlank())
        row.checkReadingFields()
    }
    return loadRecent(raw)
}

private fun JSONObject.checkReadingFields() {
    if (has("page")) require(nonNegativeInteger("page") < Int.MAX_VALUE)
    if (has("offset")) require((get("offset") as? Number)?.toDouble()?.let { it in 0.0..1.0 } == true)
    if (has("ratio")) require((get("ratio") as? Number)?.toDouble()?.let { it.isFinite() && it > 0 } == true)
    if (has("finished")) require(get("finished") is Boolean)
    if (has("rereading")) require(get("rereading") is Boolean)
}

private fun JSONObject.nonNegativeInteger(key: String): Long {
    val value = get(key)
    require(value is Int || value is Long)
    return (value as Number).toLong().also { require(it >= 0) }
}

private fun readBook(id: String, raw: String?, legacy: ReadingProgress?): ComicReading {
    require(id.isNotBlank())
    return if (raw == null) decodeComic(id, null, legacy) else checkedComic(id, JSONObject(raw), legacy)
}

private fun checkedComic(id: String, entry: JSONObject, legacy: ReadingProgress?): ComicReading {
    require(id.isNotBlank())
    val marks = entry.getJSONObject("chapters")
    for (chapterId in marks.keys()) {
        require(chapterId.isNotBlank())
        marks.getJSONObject(chapterId).checkReadingFields()
    }
    if (entry.has("lastReadAt")) entry.nonNegativeInteger("lastReadAt")
    if (entry.has("chapterTimes")) {
        val times = entry.getJSONObject("chapterTimes")
        for (chapterId in times.keys()) {
            require(chapterId.isNotBlank())
            times.nonNegativeInteger(chapterId)
        }
    }
    return decodeComic(id, entry, legacy)
}

private fun loadComic(comicId: String, raw: String?, legacy: ReadingProgress?): ComicReading {
    val entry = try {
        raw?.let(::JSONObject)
    } catch (_: JSONException) {
        null
    }
    return decodeComic(comicId, entry, legacy)
}

private fun decodeComic(comicId: String, entry: JSONObject?, legacy: ReadingProgress?): ComicReading {
    val chapters = buildMap {
        val stored = entry?.optJSONObject("chapters")
        if (stored == null) {
            if (legacy != null) put(legacy.chapter.id, ChapterReading(legacy.position, legacy.finished))
            return@buildMap
        }
        for (id in stored.keys()) {
            val mark = stored.optJSONObject(id) ?: continue
            val completed = mark.optBoolean("finished")
            if (id.isNotBlank()) put(id, ChapterReading(mark.readPosition(), completed, completed && mark.optBoolean("rereading")))
        }
    }
    val last = entry?.optString("lastChapterId")?.takeIf(String::isNotBlank) ?: legacy?.chapter?.id
    val title = entry?.optString("lastChapterTitle").orEmpty()
        .ifBlank { legacy?.chapter?.takeIf { it.id == last }?.title.orEmpty() }
    val times = buildMap {
        val saved = entry?.optJSONObject("chapterTimes") ?: return@buildMap
        for (id in saved.keys()) if (id.isNotBlank()) {
            val time = saved.optLong(id, -1)
            if (time >= 0L) put(id, time)
        }
    }
    return ComicReading(comicId, last, chapters, title, entry?.optLong("lastReadAt")?.coerceAtLeast(0) ?: 0L, times)
}

private fun load(raw: String?): List<ReadingProgress> {
    if (raw.isNullOrBlank()) return emptyList()
    return try {
        loadRecent(JSONArray(raw)).distinctBy { it.comic.id }.take(RECENT_LIMIT)
    } catch (_: JSONException) {
        emptyList()
    }
}

private fun loadRecent(entries: JSONArray): List<ReadingProgress> =
    (0 until entries.length()).mapNotNull { index ->
        val entry = entries.optJSONObject(index) ?: return@mapNotNull null
        val comicId = entry.optString("comicId")
        val chapterId = entry.optString("chapterId")
        if (comicId.isBlank() || chapterId.isBlank()) return@mapNotNull null
        ReadingProgress(
            comic = ComicSummary(
                id = comicId,
                title = entry.optString("title"),
                author = entry.optString("author"),
                cover = entry.optString("cover").ifBlank { null },
                tags = entry.optJSONArray("tags")?.let { arr -> List(arr.length()) { arr.optString(it) } }.orEmpty(),
            ),
            chapter = Chapter(chapterId, entry.optString("chapterTitle")),
            position = entry.readPosition(),
            finished = entry.optBoolean("finished"),
        )
    }

private fun JSONObject.readPosition() = ReadingPosition(
    pageIndex = optInt("page").coerceAtLeast(0),
    offsetFraction = optDouble("offset", 0.0).toFloat()
        .takeIf { it.isFinite() }?.coerceIn(0f, 0.999f) ?: 0f,
    aspectRatio = optDouble("ratio", 0.7).toFloat()
        .takeIf { it in 0.04f..12f } ?: 0.7f,
)

private fun JSONObject.putReading(position: ReadingPosition, finished: Boolean) {
    put("page", position.pageIndex)
    put("offset", position.offsetFraction.toDouble())
    put("ratio", position.aspectRatio.toDouble())
    put("finished", finished)
}

private fun ComicReading.toJson() = JSONObject().apply {
    put("lastChapterId", lastChapterId.orEmpty())
    put("lastChapterTitle", lastChapterTitle)
    put("lastReadAt", lastReadAt)
    if (chapterTimes.isNotEmpty()) put("chapterTimes", JSONObject(chapterTimes))
    put("chapters", JSONObject().apply {
        chapters.forEach { (id, mark) ->
            put(id, JSONObject().apply {
                putReading(mark.position, mark.finished)
                if (mark.rereading) put("rereading", true)
            })
        }
    })
}

private fun List<ReadingProgress>.toJsonArray() = JSONArray().apply {
    for (record in this@toJsonArray) {
        put(JSONObject().apply {
            put("comicId", record.comic.id)
            put("title", record.comic.title)
            put("author", record.comic.author)
            put("cover", record.comic.cover.orEmpty())
            put("tags", JSONArray(record.comic.tags))
            put("chapterId", record.chapter.id)
            put("chapterTitle", record.chapter.title)
            putReading(record.position, record.finished)
        })
    }
}
