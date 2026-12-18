package io.manyu.reader

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchDownloadsTest {
    private fun book(id: String) = ComicSummary(id, "作品$id", "作者", null)
    private fun detail(id: String) = ComicDetail(
        book(id), "", emptyList(), listOf(Chapter("1", "上"), Chapter("2", "下")), false,
    )
    private val first = SearchState(
        mode = SearchMode.Author, submitted = "作者", entries = listOf(book("a"), book("b")),
        nextPage = 2, scannedPages = 1, selection = SearchSelection(),
    )

    @Test
    fun manualSelectionSurvivesPagingWithoutSelectingNewCards() {
        val selected = SearchSelection().toggle("b").toggle("a").toggle("b")
        val state = first.copy(selection = selected).withResults(2, SearchPage(listOf(book("c")), false))
        val retained = requireNotNull(state.selection)
        assertEquals(listOf(book("a")), retained.selectedFrom(state.entries))
        assertTrue(retained.toggle("a").ids.isEmpty())
    }

    @Test
    fun authorSelectAllIncludesLaterPagesAndSkipsDuplicatesAndHiddenResults() {
        val all = first.selectAllDownloads()
        assertTrue(all.selection!!.loadingAll)
        val more = all.withResults(2, SearchPage(emptyList(), true))
        assertEquals(3, more.nextPage)
        assertTrue(more.selection!!.loadingAll)
        val last = more.withResults(3, SearchPage(listOf(book("b"), book("c")), false))
        val selection = requireNotNull(last.selection)
        assertFalse(selection.loadingAll)
        assertNull(last.nextPage)
        assertEquals(3, last.scannedPages)
        assertEquals(listOf("a", "b", "c"), last.entries.map { it.id })
        val visible = last.entries.filter(CatalogShelf(hidden = setOf("b"))::accepts)
        assertEquals(listOf(book("a"), book("c")), selection.selectedFrom(visible))
        assertEquals(listOf(book("c")), selection.toggle("a").selectedFrom(visible))
    }

    @Test
    fun stoppingSelectAllPreservesSelectionsAndOtherSearchesOnlySelectLoadedCards() {
        val selection = first.selectAllDownloads().selection!!.copy(loadingAll = false)
        val stopped = first.copy(selection = selection).withResults(2, SearchPage(listOf(book("c")), true))
        assertEquals(setOf("a", "b"), stopped.selection!!.ids)
        for (mode in listOf(SearchMode.Keyword, SearchMode.Tag)) {
            assertEquals(selection, first.copy(mode = mode).selectAllDownloads().selection)
        }
        assertNull(SearchState().withResults(1, SearchPage(listOf(book("a")), true)).selection)
    }

    @Test
    fun batchChecksEachBookOnceAndOnlyAddsMissingReadableChapters() = runBlocking {
        val progress = mutableListOf<Int>()
        val books = listOf("a", "locked", "bad", "empty", "b", "a", "c").map(::book)
        val requests = resolveBatchDownloads(books, { id ->
            when (id) {
                "locked" -> detail(id).copy(needsPurchase = true)
                "bad" -> throw IOException()
                "empty" -> detail(id).copy(chapters = emptyList())
                else -> detail(id)
            }
        }) { progress.add(it) }
        assertEquals((1..6).toList(), progress)
        assertEquals(listOf("a", "b", "c"), requests.map { it.comic.summary.id })
        val occupied = setOf(OfflineKey("a", "1"), OfflineKey("b", "1"), OfflineKey("b", "2"))
        val pending = requests.pendingChapters(occupied)
        assertEquals(listOf("a", "c"), pending.map { it.comic.summary.id })
        assertEquals(listOf(setOf("2"), setOf("1", "2")), pending.map { it.chapterIds })
        assertTrue(requests.pendingChapters(occupied + setOf(OfflineKey("a", "2"),
            OfflineKey("c", "1"), OfflineKey("c", "2"))).isEmpty())
    }

    @Test
    fun dismissingTheDialogCancelsPreparation() {
        assertThrows(CancellationException::class.java) {
            runBlocking { resolveBatchDownloads(first.entries, { throw CancellationException() }) {} }
        }
    }
}
