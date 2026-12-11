
package io.jmapp.reader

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

internal data class ChapterReading(val position: ReadingPosition, val finished: Boolean = false)

internal data class ComicReading(
    val comicId: String = "",
    val lastChapterId: String? = null,
    val chapters: Map<String, ChapterReading> = emptyMap(),
    val lastChapterTitle: String = "",
    val lastReadAt: Long = 0L,
) {
    fun bookmark(): ReadingBookmark? = lastChapterId?.let { ReadingBookmark(lastChapterTitle, chapters[it]) }

    fun withChapterMark(chapter: Chapter, finished: Boolean): ComicReading {
        val previous = chapters[chapter.id]
        val marks = if (finished) {
            chapters + (chapter.id to ChapterReading(previous?.position ?: ReadingPosition(), true))
        } else {
            chapters - chapter.id
        }
        return copy(chapters = marks)
    }
}

internal data class ReadingBookmark(val chapterTitle: String, val mark: ChapterReading?)

internal fun ReadingPosition.readingLabel(finished: Boolean) =
    if (finished) "已读完" else "第 ${pageIndex + 1} 页"

internal fun ComicDetail.continueChapter(reading: ComicReading): Chapter? {
    val last = chapters.indexOfFirst { it.id == reading.lastChapterId }
    if (last >= 0 && reading.chapters[chapters[last].id]?.finished != true) return chapters[last]
    return chapters.asSequence().drop(last + 1).firstOrNull { reading.chapters[it.id]?.finished != true }
}

internal sealed interface LoadState<out T> {
    data object Loading : LoadState<Nothing>
    data class Ready<T>(val data: T) : LoadState<T>
    data class Failed(val message: String) : LoadState<Nothing>
}
