package io.manyu.reader

import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import java.io.File
import org.json.JSONException
import org.junit.Assert.*
import org.junit.Test

class ProgressRegressionTest {
    private val first = Chapter("101", "Chapter A")
    private val second = Chapter("102", "Chapter B")
    private val comic = ComicDetail(ComicSummary("10", "Demo", "", null), "", emptyList(), listOf(first, second), false)
    private val finished = ChapterReading(ReadingPosition(35), true)
    private val reread = ChapterReading(ReadingPosition(7, 0.4f)).afterReading(finished)
    private fun book(mark: ChapterReading) = ComicReading("10", first.id, mapOf(first.id to mark), first.title, 10L)
    private fun saved(c: Chapter) = OfflineChapter(comic, c, 36, 100, OfflineChapterFolder.Private(File("fixture")), 1)

    @Test fun returningToACompletedChapterKeepsReadStatusAndResumesIt() {
        assertTrue(reread.finished)
        assertFalse(reread.atEnd)
        assertEquals(first, comic.continueChapter(book(reread)))
        assertEquals(second, comic.continueChapter(book(finished.afterReading(reread))))
        assertTrue(book(reread).withChapterMark(first, true).chapters.getValue(first.id).atEnd)
    }

    @Test fun downloadsResumeTheRevisitedChapterWithoutChangingUnreadCount() {
        val folder = OfflineComic(comic, listOf(saved(first), saved(second)))
        assertEquals(first, folder.resumeChapter(book(reread))?.chapter)
        assertEquals(second, folder.resumeChapter(book(finished))?.chapter)
        assertEquals(1, folder.unreadCount(book(reread)))
        assertEquals(second, OfflineComic(comic, listOf(saved(second))).resumeChapter(book(reread))?.chapter)
    }

    @Test fun newAndOldBackupsDistinguishRereadingFromFinishing() {
        val recent = ReadingProgress(comic.summary, first, reread.position)
        val local = ReadingHistorySnapshot(mapOf("10" to book(reread)), listOf(recent))
        val data = local.toJson()
        assertEquals(local, decodeReadingHistorySnapshot(data))
        assertFalse(mergeReadingHistory(local, local).recent.single().finished)
        data.getJSONObject("books").getJSONObject("10").getJSONObject("chapters").getJSONObject("101").remove("rereading")
        assertTrue(decodeReadingHistorySnapshot(data).books.getValue("10").chapters.getValue("101").atEnd)
    }

    @Test fun duplicateHistoryRowsCannotReachAKeyedList() {
        val recent = ReadingProgress(comic.summary, first, reread.position)
        val data = ReadingHistorySnapshot(mapOf("10" to book(reread)), listOf(recent, recent)).toJson()
        assertThrows(IllegalArgumentException::class.java) { decodeReadingHistorySnapshot(data) }
    }

    @Test fun differentDevicesDoNotRollBackAnotherChapterWhenMerging() {
        val deviceA = book(finished).copy(
            lastChapterId = second.id, lastReadAt = 100,
            chapters = mapOf(first.id to finished, second.id to ChapterReading(ReadingPosition(9))),
            chapterTimes = mapOf(first.id to 10L, second.id to 100L),
        )
        val deviceB = book(reread).copy(lastReadAt = 50, chapterTimes = mapOf(first.id to 50L))
        val a = ReadingHistorySnapshot(mapOf("10" to deviceA), emptyList())
        val b = ReadingHistorySnapshot(mapOf("10" to deviceB), emptyList())
        val merged = mergeReadingHistory(a, b)
        assertEquals(merged, mergeReadingHistory(b, a))
        assertEquals(merged, decodeReadingHistorySnapshot(merged.toJson()))
        assertEquals(second.id, merged.books.getValue("10").lastChapterId)
        assertEquals(reread, merged.books.getValue("10").chapters[first.id])
        assertEquals(9, merged.books.getValue("10").chapters.getValue(second.id).position.pageIndex)
    }

    @Test fun explicitUnreadMarkWinsOverOlderSyncedChapter() {
        val original = ReadingHistorySnapshot(mapOf("10" to book(finished)), emptyList())
        val cleared = book(finished).withChapterMark(first, false, 50)
        val edited = ReadingHistorySnapshot(mapOf("10" to cleared), emptyList())
        val restored = decodeReadingHistorySnapshot(edited.toJson())
        assertEquals(edited, mergeReadingHistory(restored, original))
        assertEquals(edited, mergeReadingHistory(original, restored))
    }

    @Test fun localSnapshotsDistinguishMissingLegacyAndDamagedRecords() {
        val key = stringPreferencesKey("recently_read")
        val chapters = stringPreferencesKey("chapters_10")
        assertTrue(preferencesOf().readingSnapshot().books.isEmpty())
        val legacy = key to """[{"comicId":"10","chapterId":"101","page":7}]"""
        assertEquals(7, preferencesOf(legacy).readingSnapshot().books.getValue("10").chapters.getValue("101").position.pageIndex)
        assertThrows(JSONException::class.java) { preferencesOf(key to "[").readingSnapshot() }
        assertThrows(JSONException::class.java) { preferencesOf(legacy, chapters to "{").readingSnapshot() }
        assertThrows(JSONException::class.java) { preferencesOf(legacy, chapters to "{}").readingSnapshot() }
        assertThrows(IllegalArgumentException::class.java) {
            preferencesOf(legacy, chapters to """{"chapters":{"101":{"page":"broken"}}}""").readingSnapshot()
        }
    }

    @Test fun invalidBackupPositionsAndChangeTimesCannotSilentlyResetProgress() {
        val json = ReadingHistorySnapshot(mapOf("10" to book(finished)), emptyList()).toJson()
        val stored = json.getJSONObject("books").getJSONObject("10")
        val mark = stored.getJSONObject("chapters").getJSONObject("101")
        mark.put("page", Int.MAX_VALUE)
        assertThrows(IllegalArgumentException::class.java) { decodeReadingHistorySnapshot(json) }
        mark.put("page", 7)
        stored.put("chapterTimes", org.json.JSONObject().put("101", -2))
        assertThrows(IllegalArgumentException::class.java) { decodeReadingHistorySnapshot(json) }
    }

    @Test fun retentionDoesNotDeleteRecentlyEditedChapterMarks() {
        val old = book(finished)
        val edited = old.withChapterMark(first, false, 50L)
        val snapshot = ReadingHistorySnapshot(mapOf("10" to edited, "11" to old.copy(comicId = "11")), emptyList())
        assertEquals(setOf("11"), snapshot.expiredIds(40L))
    }

    @Test fun incognitoPositionSurvivesRecompositionOnlyForThisReader() {
        val reader = Screen.Reader(comic, first, ReadingPosition(2), Screen.Browse.Main)
        reader.temporaryPosition = reread.position
        assertEquals(reread.position, reader.temporaryPosition)
        assertNull(reader.copy(chapter = second).temporaryPosition)
        assertFalse(reader.toString().contains("temporaryPosition"))
    }
}
