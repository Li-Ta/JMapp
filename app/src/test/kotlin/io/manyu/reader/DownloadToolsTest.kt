package io.manyu.reader

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadToolsTest {
    private val chapters = listOf(Chapter("1", "a"), Chapter("2", "b"), Chapter("3", "c"))
    private val comic = ComicDetail(ComicSummary("1", "title", "author", null), "", emptyList(), chapters, false)
    private val location = DownloadLocation("private")

    @Test
    fun downloadsCanOverlapAndStillCommitInOrderFromCheckpoint() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val delivered = mutableListOf<Int>()
        var active = 0
        var peak = 0
        val pages = List(6) { index ->
            DownloadPage("$index") {
                require(index > 0) { "checkpointed page was requested again" }
                peak = maxOf(peak, ++active)
                if (index == 1) release.await()
                if (index == 2) release.complete(Unit)
                yield()
                active--
                byteArrayOf(index.toByte())
            }
        }
        withTimeout(3000) {
            fetchInOrder(pages, start = 1, concurrency = 2) { index, bytes ->
                assertEquals(index, bytes.single().toInt())
                delivered += index
            }
        }
        assertEquals(2, peak)
        assertEquals(listOf(1, 2, 3, 4, 5), delivered)
    }

    @Test
    fun neverWritesAPageAfterAnEarlierFailure() {
        val delivered = mutableListOf<Int>()
        val pages = List(5) { index ->
            DownloadPage("$index") {
                if (index == 1) throw IOException("broken")
                byteArrayOf(index.toByte())
            }
        }
        assertThrows(IOException::class.java) {
            runBlocking { fetchInOrder(pages, 0, 4) { index, _ -> delivered += index } }
        }
        assertEquals(listOf(0), delivered)
        val retry = pages.mapIndexed { index, page ->
            if (index == 1) DownloadPage("1") { byteArrayOf(1) } else page
        }
        runBlocking { fetchInOrder(retry, delivered.size, 2) { index, _ -> delivered += index } }
        assertEquals(listOf(0, 1, 2, 3, 4), delivered)
    }

    @Test
    fun queueReorderingKeepsNewTasksAndHonorsAutomaticWifiRequirement() {
        val tasks = chapters.map { DownloadTask(comic, it, location, wifiOnly = true) }
        val ordered = tasks.inDownloadOrder(listOf(tasks[1].key, OfflineKey("1", "99"), tasks[0].key))
        assertEquals(listOf("2", "1", "3"), ordered.map { it.chapter.id })
        val state = DownloadsState(location, connection = DownloadConnection.Other)
        assertFalse(state.canDownload(tasks.first()))
        assertTrue(state.canDownload(tasks.first().copy(allowMobile = true)))
        assertFalse(state.canDownload(tasks.first().copy(paused = true, allowMobile = true)))
    }

    @Test
    fun remainingBytesUseMeasuredAverageUntilComplete() {
        val task = DownloadTask(comic, chapters.first(), location, pagesDone = 2, pageCount = 10, bytesDone = 1000)
        assertEquals(4000L, task.estimatedRemainingBytes)
        assertEquals(4000L, estimateDownloadBytes(8, task.pagesDone, task.bytesDone))
        assertNull(task.copy(pagesDone = 10).estimatedRemainingBytes)
        assertNull(task.copy(pagesDone = 0).estimatedRemainingBytes)
    }

    @Test
    fun chapterManifestPreservesPageChecksumsAndOldManifestsStillLoad() {
        val folder = OfflineChapterFolder.Private(File("chapter"))
        val original = byteArrayOf(1, 2)
        val chapter = OfflineChapter(comic, chapters.first(), 1, 2, folder, 1,
            checksums = listOf(digest(original)), quality = DownloadQuality.Balanced)
        val data = chapter.encode()
        val loaded = requireNotNull(decodeOfflineChapter(data, 0) { folder })
        assertEquals(DownloadQuality.Balanced, loaded.quality)
        loaded.verifyChecksum(0, original)
        assertThrows(SourceException::class.java) { loaded.verifyChecksum(0, byteArrayOf(1, 9)) }
        data.remove("checksums")
        data.remove("quality")
        val legacy = requireNotNull(decodeOfflineChapter(data, 0) { folder })
        assertTrue(legacy.checksums.isEmpty())
        assertEquals(DownloadQuality.Original, legacy.quality)
    }

    @Test
    fun cbzCorruptionIsDetectedBeforeWritingAndValidatedExportPreservesChapterNumber() {
        val bytes = byteArrayOf(1, 2, 3)
        val saved = OfflineChapter(comic, chapters[2], 2, 6, OfflineChapterFolder.Private(File("book")), 1,
            checksums = List(2) { digest(bytes) })
        val book = OfflineComic(comic, listOf(saved))
        val out = ByteArrayOutputStream()
        var opened = false
        assertThrows(SourceException::class.java) {
            runBlocking {
                book.writeCbz({ opened = true; out }, { _, page -> if (page == 0) bytes else byteArrayOf(9) },
                    { _, _ -> "image/jpeg" }) {}
            }
        }
        assertFalse(opened)
        val progress = mutableListOf<Int>()
        runBlocking {
            book.writeCbz({ out }, { _, _ -> bytes }, { _, _ -> "image/jpeg" }) { progress += it }
        }
        assertEquals(listOf(1, 2, 3, 4), progress)
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use {
            assertEquals("000003/000001.jpg", it.nextEntry.name)
            assertArrayEquals(bytes, it.readBytes())
            assertEquals("000003/000002.jpg", it.nextEntry.name)
            assertArrayEquals(bytes, it.readBytes())
            assertNull(it.nextEntry)
        }
    }

    @Test
    fun mixedCatalogsExportWithoutDuplicatePathsAndRejectUnsupportedTypesBeforeOpening() {
        val entries = chapters.take(2).map {
            OfflineChapter(comic.copy(chapters = listOf(it)), it, 1, 1, OfflineChapterFolder.Private(File(it.id)), 1)
        }
        val book = OfflineComic(entries.first().comic, entries)
        assertEquals(chapters.take(2), book.comic.chapters)
        val output = ByteArrayOutputStream()
        val read: suspend (OfflineChapter, Int) -> ByteArray = { _, _ -> byteArrayOf(5) }
        var opened = false
        assertThrows(SourceException::class.java) {
            runBlocking { book.writeCbz({ opened = true; output }, read, { _, _ -> "text/plain" }) {} }
        }
        assertFalse(opened)
        runBlocking { book.writeCbz({ output }, read, { _, _ -> "image/png" }) {} }
        ZipInputStream(ByteArrayInputStream(output.toByteArray())).use {
            assertEquals("000001/000001.png", it.nextEntry.name)
            assertEquals("000002/000001.png", it.nextEntry.name)
            assertNull(it.nextEntry)
        }
        assertEquals("JM42.cbz", cbzName("...", "../42"))
    }

    @Test
    fun onlyManagedImageNamesAreMutableAndOversizedStreamsAreRejected() {
        assertTrue(isManagedPageName("000001.webp"))
        assertTrue(isManagedPageName("000002.JPG"))
        listOf("001.png", "000003.pdf", "../000004.jpg", "000005.png.tmp", "chapter.json").forEach {
            assertFalse(isManagedPageName(it))
        }
        val bytes = ByteArray(8193) { it.toByte() }
        assertArrayEquals(bytes, bytes.inputStream().readDownloadBytes(bytes.size))
        assertThrows(IOException::class.java) { bytes.inputStream().readDownloadBytes(bytes.size - 1) }
    }

    @Test
    fun cbzEntriesAreOrderedWithImageExtensionsAndPreserveBytes() {
        val output = ByteArrayOutputStream()
        val data = byteArrayOf(1, 2, 3)
        ZipOutputStream(output).use {
            it.writeCbzPage(1, 10, "image/jpeg", data)
            it.writeCbzPage(2, 1, "image/webp", data)
        }
        ZipInputStream(ByteArrayInputStream(output.toByteArray())).use {
            assertEquals("000001/000010.jpg", it.nextEntry.name)
            assertArrayEquals(data, it.readBytes())
            assertEquals("000002/000001.webp", it.nextEntry.name)
            assertArrayEquals(data, it.readBytes())
            assertNull(it.nextEntry)
        }
        assertEquals("a_b.cbz", cbzName("a/b", "1"))
    }
}
