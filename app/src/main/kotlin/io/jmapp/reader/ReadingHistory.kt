
package io.jmapp.reader

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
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

internal class ReadingHistory(context: Context) {
    private val store = context.applicationContext.readerProgress
    private val historyKey = stringPreferencesKey("recently_read")

    private val data = store.data
        .catch { error ->
            if (error is IOException) emit(emptyPreferences()) else throw error
        }
    val records = data.map { load(it[historyKey]) }

    suspend fun readComic(comicId: String): ComicReading = withContext(Dispatchers.IO) {
        val values = data.first()
        val legacy = load(values[historyKey]).firstOrNull { it.comic.id == comicId }
        loadComic(comicId, values[chapterKey(comicId)], legacy)
    }

    fun observeBooks(comicIds: Set<String>) = data.map { values ->
        val recent = load(values[historyKey]).associateBy { it.comic.id }
        comicIds.associateWith { id -> loadComic(id, values[chapterKey(id)], recent[id]) }
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    suspend fun markChapter(comic: ComicDetail, chapter: Chapter, finished: Boolean) {
        store.edit { values ->
            val id = comic.summary.id
            val recent = load(values[historyKey])
            val previous = recent.firstOrNull { it.comic.id == id }
            val key = chapterKey(id)
            val book = loadComic(id, values[key], previous).withChapterMark(chapter, finished)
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
            val recent = load(preferences[historyKey])
            val comicId = progress.comic.id
            val chapterId = progress.chapter.id
            val key = chapterKey(comicId)
            val book = loadComic(comicId, preferences[key], recent.firstOrNull { it.comic.id == comicId })
            val reading = ChapterReading(progress.position, progress.finished || book.chapters[chapterId]?.finished == true)
            preferences[key] = book.copy(
                lastChapterId = if (updateRecent) chapterId else book.lastChapterId ?: chapterId,
                chapters = book.chapters + (chapterId to reading),
                lastChapterTitle = if (updateRecent || book.lastChapterId == null) progress.chapter.title else book.lastChapterTitle,
                lastReadAt = if (updateRecent) System.currentTimeMillis() else book.lastReadAt,
            ).toJson().toString()

            if (!updateRecent) return@edit
            val remaining = recent.filterNot { it.comic.id == comicId }
            // Preserve legacy progress for a title before it leaves the bounded recent list.
            remaining.drop(29).forEach { old ->
                val oldKey = chapterKey(old.comic.id)
                if (preferences[oldKey] == null) {
                    preferences[oldKey] = loadComic(old.comic.id, null, old).toJson().toString()
                }
            }
            val updated = listOf(progress.copy(finished = reading.finished)) + remaining.take(29)
            writeRecent(preferences, updated)
        }
    }

    private fun writeRecent(values: MutablePreferences, recent: List<ReadingProgress>) {
        values[historyKey] = JSONArray().apply { recent.forEach { put(it.toJson()) } }.toString()
    }

    private fun chapterKey(comicId: String) = stringPreferencesKey("chapters_$comicId")

    private fun loadComic(comicId: String, raw: String?, legacy: ReadingProgress?): ComicReading {
        val entry = try {
            raw?.let(::JSONObject)
        } catch (_: JSONException) {
            null
        }
        val chapters = buildMap {
            val stored = entry?.optJSONObject("chapters")
            if (stored == null) {
                if (legacy != null) put(legacy.chapter.id, ChapterReading(legacy.position, legacy.finished))
                return@buildMap
            }
            for (id in stored.keys()) {
                val mark = stored.optJSONObject(id) ?: continue
                if (id.isNotBlank()) put(id, ChapterReading(mark.readPosition(), mark.optBoolean("finished")))
            }
        }
        val last = entry?.optString("lastChapterId")?.takeIf(String::isNotBlank) ?: legacy?.chapter?.id
        val title = entry?.optString("lastChapterTitle").orEmpty()
            .ifBlank { legacy?.chapter?.takeIf { it.id == last }?.title.orEmpty() }
        return ComicReading(comicId, last, chapters, title, entry?.optLong("lastReadAt") ?: 0L)
    }

    private fun load(raw: String?): List<ReadingProgress> {
        if (raw.isNullOrBlank()) return emptyList()
        val entries = try {
            JSONArray(raw)
        } catch (_: JSONException) {
            return emptyList()
        }
        return (0 until entries.length()).mapNotNull { index ->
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
                ),
                chapter = Chapter(chapterId, entry.optString("chapterTitle")),
                position = entry.readPosition(),
                finished = entry.optBoolean("finished"),
            )
        }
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
        put("chapters", JSONObject().apply {
            chapters.forEach { (id, mark) ->
                put(id, JSONObject().apply { putReading(mark.position, mark.finished) })
            }
        })
    }

    private fun ReadingProgress.toJson() = JSONObject().apply {
        put("comicId", comic.id)
        put("title", comic.title)
        put("author", comic.author)
        put("cover", comic.cover.orEmpty())
        put("chapterId", chapter.id)
        put("chapterTitle", chapter.title)
        putReading(position, finished)
    }
}
