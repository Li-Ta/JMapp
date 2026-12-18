
package io.manyu.reader

import android.graphics.Bitmap

internal data class ComicSummary(
    val id: String,
    val title: String,
    val author: String,
    val cover: String?,
    val tags: List<String> = emptyList(),
)

internal data class ComicDetail(
    val summary: ComicSummary,
    val description: String,
    val tags: List<String>,
    val chapters: List<Chapter>,
    val needsPurchase: Boolean,
    val commentCount: Int? = null,
    val pageCount: Int? = null,
    val updatedAt: Long? = null,
    val publishedAt: Long? = null,
    val completed: Boolean? = null,
    val related: List<ComicSummary> = emptyList(),
    val works: List<String> = emptyList(),
)

internal data class Chapter(val id: String, val title: String)

internal class MangaPage(
    val load: suspend (widthPixels: Int) -> Bitmap,
    val preload: (suspend (widthPixels: Int) -> Unit)?,
) {
    constructor(load: suspend (widthPixels: Int) -> Bitmap) : this(load, null)
}

internal data class ComicCategory(val id: String, val title: String, val code: String, val searchBySlug: Boolean)

internal enum class HomeFeed(val title: String) {
    Recommend("推荐"),
    Weekly("每周必看"),
    Serialization("连载更新"),
    Promote("精选专题"),
}

internal data class WeeklyPickIssue(val id: String, val title: String, val time: String)

internal data class WeeklyPicksData(
    val issues: List<WeeklyPickIssue>,
    val selectedIssueId: String?,
    val comics: List<ComicSummary>,
)

internal data class PromoteSection(
    val id: String,
    val title: String,
    val comics: List<ComicSummary>,
)

internal data class DomainNode(
    val host: String,
    val latencyMs: Int?,
    val reachable: Boolean,
    val active: Boolean,
)

internal data class SearchPage(
    val entries: List<ComicSummary>,
    val hasNext: Boolean,
    val nextPage: Int? = null,
    val recallPlan: TagRecallPlan? = null,
    val scannedPages: Int = 1,
)

internal data class ReadingPosition(
    val pageIndex: Int = 0,
    val offsetFraction: Float = 0f,
    val aspectRatio: Float = 0.7f,
)

internal data class ReadingProgress(
    val comic: ComicSummary,
    val chapter: Chapter,
    val position: ReadingPosition,
    val finished: Boolean = false,
)

// A completed chapter can be in progress again without becoming unread.
internal data class ChapterReading(
    val position: ReadingPosition,
    val finished: Boolean = false,
    val rereading: Boolean = false,
) {
    val atEnd: Boolean get() = finished && !rereading

    fun afterReading(previous: ChapterReading?): ChapterReading =
        if (!finished && previous?.finished == true) copy(finished = true, rereading = true) else this
}

internal data class ComicReading(
    val comicId: String = "",
    val lastChapterId: String? = null,
    val chapters: Map<String, ChapterReading> = emptyMap(),
    val lastChapterTitle: String = "",
    val lastReadAt: Long = 0L,
    val chapterTimes: Map<String, Long> = emptyMap(),
) {
    // A time without a chapter mark represents an explicit "mark unread".
    fun changedAt(id: String): Long = chapterTimes[id] ?: if (id in chapters) lastReadAt else -1L

    fun updatedTimes(ids: Collection<String>, now: Long): Map<String, Long> = buildMap {
        for (id in chapters.keys) put(id, lastReadAt)
        putAll(chapterTimes)
        for (id in ids) put(id, now)
    }

    fun bookmark(): ReadingBookmark? = lastChapterId?.let { ReadingBookmark(lastChapterTitle, chapters[it]) }

    fun withChapterMark(chapter: Chapter, finished: Boolean, now: Long = System.currentTimeMillis()): ComicReading {
        val previous = chapters[chapter.id]
        val marks = if (finished) {
            chapters + (chapter.id to ChapterReading(previous?.position ?: ReadingPosition(), true))
        } else {
            chapters - chapter.id
        }
        return copy(chapters = marks, chapterTimes = updatedTimes(listOf(chapter.id), now))
    }
}

internal data class ReadingBookmark(val chapterTitle: String, val mark: ChapterReading?)

internal fun ReadingPosition.readingLabel(finished: Boolean) =
    if (finished) "已读完" else "第 ${pageIndex + 1} 页"

internal fun ComicDetail.continueChapter(reading: ComicReading): Chapter? {
    val last = chapters.indexOfFirst { it.id == reading.lastChapterId }
    if (last >= 0 && reading.chapters[chapters[last].id]?.atEnd != true) return chapters[last]
    return chapters.asSequence().drop(last + 1).firstOrNull { reading.chapters[it.id]?.finished != true }
}

internal sealed interface LoadState<out T> {
    data object Loading : LoadState<Nothing>
    data class Ready<T>(val data: T) : LoadState<T>
    data class Failed(val message: String) : LoadState<Nothing>
}
