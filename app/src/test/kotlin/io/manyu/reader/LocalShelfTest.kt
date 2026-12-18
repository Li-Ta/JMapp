package io.manyu.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.GeneralSecurityException

class LocalShelfTest {
    private val one = ComicSummary("12", "A 漫画", "Author", null, listOf("星空"))
    private val two = ComicSummary("34", "B 漫画", "作家", null)
    private val three = ComicSummary("56", "C 漫画", "作家", null)
    private val shelf = LocalShelf().add(listOf(one, two)).addFolder("书架")
    private val folder = shelf.folders.last()

    @Test
    fun folderIdTakesPriorityOverAnOlderNameOnAnotherDevice() {
        val source = shelf.addFolder("同名")
        val target = source.folders.last()
        val local = source.changeFolder(target.copy(name = "新名字"))
            .changeFolder(folder.copy(name = "同名"))
        val imported = local.merge(source.add(listOf(three), target.id))
        assertEquals(target.id, imported.books.first { it.id == three.id }.folderId)
    }

    @Test
    fun importPreservesDefaultCoverAndPinWithoutExposingLockedBooks() {
        val incoming = shelf.changeFolder(shelf.folders.first().copy(coverId = two.id, pinned = true))
        assertEquals(incoming, LocalShelf().merge(incoming))
        val locked = shelf.move(setOf(one.id), folder.id).seal(folder.deriveAccess("1234567"))
        val merged = locked.replacePublic(incoming)
        assertEquals(setOf(one.id), merged.privateIds)
        assertEquals(setOf(two.id), merged.ids)
        assertEquals(incoming.folders.first(), merged.folder(DEFAULT_LOCAL_FOLDER))
        val badCover = incoming.changeFolder(incoming.folders.first().copy(coverId = one.id))
        assertEquals(null, locked.replacePublic(badCover).folder(DEFAULT_LOCAL_FOLDER).coverId)
    }

    @Test
    fun malformedVaultAndDuplicateBookIdsRejectAnImport() {
        val damaged = shelf.json()
        damaged.getJSONArray("folders").getJSONObject(1).put("vault", "broken")
        assertThrows(Exception::class.java) { LocalShelf.decode(damaged.toString()) }
        val duplicate = shelf.json()
        duplicate.getJSONArray("books").apply { put(getJSONObject(0)) }
        assertThrows(IllegalArgumentException::class.java) { LocalShelf.decode(duplicate.toString()) }
    }

    @Test
    fun v24ListMigratesWithoutLosingItsOrder() {
        val legacy = LocalShelf.decode("""[{"id":"12","title":"A"},{"id":"34","title":"B"}]""")
        assertEquals(listOf("12", "34"), legacy.books.map { it.id })
        assertTrue(legacy.books.first().addedAt > legacy.books.last().addedAt)
        assertEquals(legacy, LocalShelf.decode(legacy.json().toString()))
    }

    @Test
    fun moveSeveralAndDeleteFolderPreservesBooksAndClearsOrphanCover() {
        val moved = shelf.move(shelf.ids, folder.id).changeFolder(folder.copy(coverId = one.id, pinned = true))
        assertEquals(folder.id, moved.sortedFolders.first().id)
        assertEquals(2, moved.inFolder(folder.id).size)
        val returned = moved.move(setOf(one.id), DEFAULT_LOCAL_FOLDER)
        assertEquals(null, returned.folder(folder.id).coverId)
        assertEquals(2, returned.deleteFolder(folder.id).inFolder(DEFAULT_LOCAL_FOLDER).size)
        assertEquals(setOf(two.id), moved.move(setOf(one.id), null).ids)
        assertThrows(IllegalArgumentException::class.java) { shelf.deleteFolder(DEFAULT_LOCAL_FOLDER) }
    }

    @Test
    fun privateFolderCanOnlyBeOpenedWithItsPasswordAndCannotBeReimportedPublicly() {
        val key = folder.deriveAccess("密码-123456")
        val sealed = shelf.move(setOf(one.id), folder.id).seal(key)
        assertEquals(setOf(two.id), sealed.ids)
        assertEquals(setOf(one.id), sealed.privateIds)
        val data = sealed.json().toString()
        assertFalse(data.contains(one.title))
        assertFalse(data.contains("密码-123456"))
        val restored = LocalShelf.decode(data)
        val locked = restored.folder(folder.id)
        assertThrows(GeneralSecurityException::class.java) { restored.open(locked.deriveAccess("654321")) }
        assertEquals(one, restored.open(locked.deriveAccess("密码-123456")).inFolder(folder.id).single().comic)
        assertEquals(restored, restored.merge(shelf))
        assertEquals(restored, restored.merge(restored))
        assertThrows(SourceException::class.java) { shelf.merge(restored) }
    }

    @Test
    fun canFilterByTitleTagAuthorNumberReadStateAndOnlyDownloaded() {
        val books = listOf(LocalBook(one, chapters = listOf("1", "2")), LocalBook(two), LocalBook(three))
        val reading = mapOf("12" to ComicReading("12", chapters = mapOf("1" to ChapterReading(ReadingPosition(), true))),
            "34" to ComicReading("34", chapters = mapOf("1" to ChapterReading(ReadingPosition(), true))))
        fun ids(filter: LocalBookFilter) = filter.apply(books, reading, emptyMap(), setOf("12")).map { it.id }
        for (query in listOf("a 漫", "星空", "author", "jm 12")) assertEquals(listOf("12"), ids(LocalBookFilter(query)))
        assertEquals(listOf("12"), ids(LocalBookFilter(read = LocalReadState.Reading, onlyDownloaded = true)))
        assertEquals(listOf("34"), ids(LocalBookFilter(read = LocalReadState.Finished)))
        assertEquals(listOf("56"), ids(LocalBookFilter(read = LocalReadState.Unread)))
    }

    @Test
    fun sortingAndUpdateBaselineAreStable() {
        val detail = ComicDetail(one, "", one.tags, listOf(Chapter("1", "第一章")), false, updatedAt = 10)
        val first = LocalBook(one, addedAt = 1).refresh(detail, 100)
        val second = LocalBook(two, addedAt = 2, updatedAt = 11)
        assertTrue(first.newChapters.isEmpty())
        val updated = first.refresh(detail.copy(chapters = detail.chapters + Chapter("2", "第二章"), updatedAt = 20), 200)
        val reading = mapOf("34" to ComicReading("34", lastReadAt = 300))
        fun ids(order: LocalBookOrder) = LocalBookFilter(order = order).apply(listOf(second, updated), reading, emptyMap(), emptySet())
        assertEquals(second, ids(LocalBookOrder.Added).first())
        assertEquals(second, ids(LocalBookOrder.Recent).first())
        assertEquals(updated, ids(LocalBookOrder.Updated).first())
        assertEquals(updated, ids(LocalBookOrder.Name).first())
        assertEquals(ids(LocalBookOrder.Randomized), ids(LocalBookOrder.Randomized))
        assertEquals(setOf("2"), updated.unreadUpdates(null, null))
    }
}
