package io.manyu.reader

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadTaskBackupTest {
    private val chapters = listOf(Chapter("1", "a"), Chapter("2", "b"), Chapter("3", "c"))
    private val comic = ComicDetail(ComicSummary("17", "title", "author", null), "", emptyList(), chapters, false)
    private val path = DownloadLocation("/old/storage")

    @Test
    fun restoresInterleavedChaptersAndWifiRulesWithoutQueuingUnselectedPages() {
        val other = comic.copy(summary = comic.summary.copy(id = "18"))
        val tasks = listOf(
            DownloadTask(comic, chapters[2], path, wifiOnly = true, quality = DownloadQuality.Compact),
            DownloadTask(other, chapters[1], path, quality = DownloadQuality.Balanced),
            DownloadTask(comic, chapters[0], path),
        )
        val backup = backupTasks(tasks, emptySet())
        assertFalse(backup.toString().contains(path.path))
        assertEquals(listOf("3", "1"), decodeOfflineComic(backup.getJSONObject(0)).chapters.map(Chapter::id))
        val restored = decodeBackupTasks(JSONArray(backup.toString()))
        assertEquals(tasks.map { it.key }, restored.map { OfflineKey(it.comic.summary.id, it.chapterIds.single()) })
        assertEquals(listOf(true, false, false), restored.map { it.wifiOnly })
        assertEquals(tasks.map { it.quality }, restored.map { it.quality })
        assertTrue(restored.all { it.comic.chapters == chapters })
    }

    @Test
    fun taskCatalogKeepsOriginalChapterNumbersAcrossDifferentSnapshots() {
        val partial = comic.copy(chapters = listOf(chapters.last()))
        val tasks = listOf(DownloadTask(comic, chapters[0], path), DownloadTask(partial, chapters[2], path))
        assertEquals(chapters, tasks.downloadCatalog().chapters)
        assertEquals(chapters, tasks.reversed().downloadCatalog().chapters)
    }

    @Test
    fun oldSelectionsRemainValidAndInjectedCatalogIdsAreRejected() {
        val legacy = JSONArray().put(comic.encodeOfflineComic().put("wifiOnly", true))
        val restored = decodeBackupTasks(legacy).single()
        assertTrue(restored.wifiOnly)
        assertEquals(DownloadQuality.Original, restored.quality)
        assertEquals(setOf("1", "2", "3"), restored.chapterIds)
        val backup = backupTasks(listOf(DownloadTask(comic, chapters.last(), path)), emptySet())
        backup.getJSONObject(0).getJSONArray("catalog").getJSONObject(0).put("id", "../hidden")
        assertThrows(IllegalArgumentException::class.java) { decodeBackupTasks(backup) }
    }
}
