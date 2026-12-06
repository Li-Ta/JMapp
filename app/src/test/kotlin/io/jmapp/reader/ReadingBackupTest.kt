package io.jmapp.reader

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingBackupTest {
    private val comic = ComicSummary("101", "备份测试", "作者", null)
    private val first = Chapter("201", "第一章")
    private val second = Chapter("202", "第二章")
    private val fifthPage = ReadingPosition(4, 0.25f, 0.8f)

    @Test
    fun progressReadMarksAndReaderSettingsRoundTrip() {
        val snapshot = history(first, fifthPage, time = 500)
        val appearance = ReadingAppearanceSnapshot(
            Appearance(CatalogLayout.List, ReaderWidth.Narrow, volumeKeyScroll = false, keepReaderAwake = true),
            mapOf(comic.id to ReaderPreferences(ReaderWidth.Wide, ReaderMode.Horizontal)),
        )
        val backup = ReadingBackupData(snapshot, appearance)
        assertEquals(backup, decodeReadingBackup(encodeReadingBackup(backup)))
    }

    @Test
    fun mergeKeepsNewerResumeAndPreservesMarksFromBothCopies() {
        val older = history(first, fifthPage, time = 100)
        val newer = history(second, ReadingPosition(9), time = 200)
        val merged = mergeReadingHistory(newer, older)
        assertEquals(second.id, merged.books.getValue(comic.id).lastChapterId)
        assertEquals(setOf(first.id, second.id), merged.books.getValue(comic.id).chapters.keys)
        assertEquals(second, merged.recent.single().chapter)
        assertEquals(9, merged.recent.single().position.pageIndex)
        assertEquals(merged, mergeReadingHistory(merged, older))
        assertEquals(merged, mergeReadingHistory(older, newer))
    }

    @Test
    fun aNewerIncompleteChapterMarkWinsOverAnOlderReadMark() {
        val older = history(first, ReadingPosition(20), time = 100, finished = true)
        val newer = history(first, fifthPage, time = 200)
        val merged = mergeReadingHistory(older, newer)
        assertFalse(merged.recent.single().finished)
        assertEquals(fifthPage, merged.recent.single().position)
        assertTrue(older.recent.single().finished)
    }

    @Test
    fun aFutureBackupVersionIsRejectedBeforeImport() {
        val snapshot = history(first, fifthPage, time = 500)
        val backup = ReadingBackupData(snapshot, ReadingAppearanceSnapshot(Appearance(), emptyMap()))
        val foreign = JSONObject(encodeReadingBackup(backup)).put("version", 2)
        assertThrows(IllegalArgumentException::class.java) { decodeReadingBackup(foreign.toString()) }
    }

    private fun history(chapter: Chapter, position: ReadingPosition, time: Long, finished: Boolean = false): ReadingHistorySnapshot {
        val book = ComicReading(comic.id, chapter.id, mapOf(chapter.id to ChapterReading(position, finished)), chapter.title, time)
        return ReadingHistorySnapshot(mapOf(comic.id to book), listOf(ReadingProgress(comic, chapter, position, finished)))
    }
}
