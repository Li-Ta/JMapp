package io.jmapp.reader

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class OfflineAndFollowTest {
    @Test
    fun offlineSearchFindsTitleAuthorAndJmNumber() {
        val books = listOf(book("173", "星空旅行", "Alice"), book("275", "月亮日记", "Ming"))
        assertEquals(listOf(books[0]), OfflineLibraryFilter("星空").apply(books, emptyMap()))
        assertEquals(listOf(books[0]), OfflineLibraryFilter("alice").apply(books, emptyMap()))
        assertEquals(listOf(books[1]), OfflineLibraryFilter("jm 275 ").apply(books, emptyMap()))
        assertEquals(emptyList<OfflineComic>(), OfflineLibraryFilter("深海").apply(books, emptyMap()))
    }

    @Test
    fun unreadFilterCanBeCombinedWithASearch() {
        val books = listOf(book("11", "星球 A", "A"), book("12", "星球 B", "B"))
        val read = ComicReading("11", chapters = mapOf("111" to ChapterReading(ReadingPosition(), true)))
        assertEquals(listOf(books[1]), OfflineLibraryFilter("星球", unreadOnly = true).apply(books, mapOf("11" to read)))
    }

    @Test
    fun followingEstablishesABaselineAndShowsNewChaptersOnlyOnce() {
        val summary = ComicSummary("12", "追更测试", "作者", null)
        val first = Chapter("51", "第一章")
        val second = Chapter("52", "第二章")
        val detail = ComicDetail(summary, "", emptyList(), listOf(first), false)
        val subscribed = FollowedComic(summary.id, summary.title, "token", emptySet())
        val baseline = subscribed.recordChapters(detail, 100)
        assertEquals(setOf(first.id), baseline.seen)
        assertEquals(emptyList<FollowedChapterUpdate>(), baseline.updates)

        val extended = detail.copy(chapters = listOf(first, second, second))
        val withUpdate = baseline.recordChapters(extended, 200)
        assertEquals(listOf(FollowedChapterUpdate(second, 200)), withUpdate.updates)
        assertSame(withUpdate, withUpdate.recordChapters(extended, 300))
    }

    private fun book(id: String, title: String, author: String): OfflineComic {
        val chapter = Chapter(id + "1", "第一章")
        val detail = ComicDetail(ComicSummary(id, title, author, null), "", emptyList(), listOf(chapter), false)
        val saved = OfflineChapter(detail, chapter, 1, 100, OfflineChapterFolder.Private(File("offline/$id")), 1)
        return OfflineComic(detail, listOf(saved))
    }
}
