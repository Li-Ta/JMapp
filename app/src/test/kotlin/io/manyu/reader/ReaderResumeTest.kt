package io.manyu.reader

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderResumeTest {
    private val chapter = Chapter("456", "第一章")
    private val comic = ComicDetail(
        ComicSummary("123", "测试漫画", "", null), "", emptyList(), listOf(chapter), false,
    )
    private val reader = Screen.Reader(comic, chapter, ReadingPosition(), Screen.Browse.Main)
    private val latest = ReadingPosition(11, 0.42f, 0.75f)
    private val book = ComicReading(
        comic.summary.id, chapter.id, mapOf(chapter.id to ChapterReading(latest)),
    )

    @Test
    fun rebuildingTheReaderAfterPageTwelveKeepsThePageAndOffset() {
        assertEquals(latest, reader.resumePosition(book))
    }

    @Test
    fun returningToPageOneIntentionallyStillWorks() {
        val movedBack = book.copy(chapters = mapOf(chapter.id to ChapterReading(ReadingPosition())))
        assertEquals(ReadingPosition(), reader.copy(start = latest).resumePosition(movedBack))
    }

    @Test
    fun anotherComicOrChapterCannotOverwriteTheRequestedPosition() {
        val requested = ReadingPosition(4)
        val opened = reader.copy(start = requested)
        assertEquals(requested, opened.resumePosition(book.copy(comicId = "999")))
        assertEquals(requested, opened.resumePosition(book.copy(chapters = mapOf("789" to ChapterReading(latest)))))
    }
}
