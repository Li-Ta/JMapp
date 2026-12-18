package io.manyu.reader

import androidx.datastore.core.okio.OkioStorage
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.PreferencesSerializer
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import okio.Path.Companion.toOkioPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LocalFavoritesTest {
    @get:Rule val temporary = TemporaryFolder()

    private val one = ComicSummary("13", "测试漫画", "作者", null)
    private val two = ComicSummary("27", "星光", "A · B", "https://example.org/cover.jpg", listOf("旅行", "科幻"))

    @Test
    fun favoritesSurviveReopeningAndOnlyRequestedEntriesAreRemoved() = runBlocking {
        val file = temporary.root.resolve("local.preferences_pb")
        open(file) {
            assertTrue(comics.first().isEmpty())
            setSaved(one, true)
            setSaved(two, true)
            setSaved(one.copy(title = "同一编号"), true)
        }
        open(file) {
            assertEquals(listOf(two, one), comics.first())
            setSaved(two, false)
            setSaved(two, false)
        }
        open(file) { assertEquals(listOf(one), comics.first()) }
    }

    @Test
    fun concurrentWritesPreserveBothFavorites() = runBlocking {
        open(temporary.root.resolve("local.preferences_pb")) {
            coroutineScope {
                launch { setSaved(one, true) }
                launch { setSaved(two, true) }
            }
            assertEquals(setOf(one, two), comics.first().toSet())
        }
    }

    @Test
    fun renamingLockedFolderKeepsTheBackupMergeableAndChangesStayEncrypted() = runBlocking {
        open(temporary.root.resolve("local.preferences_pb")) {
            val source = LocalShelf().addFolder("私密")
            val folder = source.folders.last()
            val key = folder.deriveAccess("密钥-123456")
            val locked = source.add(listOf(one), folder.id).seal(key)
            restore(locked.json())
            edit(listOf(key)) { it.changeFolder(it.folder(folder.id).copy(name = "改名", pinned = true)) }
            val renamed = shelf.first()
            assertEquals(locked.folder(folder.id).vault, renamed.folder(folder.id).vault)
            assertEquals(renamed, renamed.merge(locked))
            assertTrue(renamed.books.isEmpty())
            edit(listOf(key)) { it.add(listOf(two), folder.id) }
            val updated = shelf.first()
            assertFalse(updated.json().toString().contains(two.title))
            assertEquals(setOf(one.id, two.id), updated.open(key).ids)
        }
    }

    @Test
    fun changedFavoritesAbortAStaleReplacement() = runBlocking {
        open(temporary.root.resolve("local.preferences_pb")) {
            val expected = shelf.first()
            setSaved(one, true)
            val failure = runCatching { applyBackup(expected, LocalShelf().add(listOf(two))) }.exceptionOrNull()
            assertTrue(failure is SourceException)
            assertEquals(listOf(one), comics.first())
        }
    }

    @Test
    fun editRequiresLoadedStorageAndNoPendingWrite() {
        val loaded = LocalFavoritesState(comics = listOf(one), loading = false)
        assertEquals(setOf(one.id), loaded.ids)
        assertTrue(loaded.canEdit)
        assertFalse(LocalFavoritesState().canEdit)
        assertFalse(loaded.copy(saving = true).canEdit)
        assertFalse(loaded.copy(error = "读取失败").canEdit)
    }

    private suspend fun open(file: File, block: suspend LocalFavorites.() -> Unit) {
        val job = SupervisorJob()
        // Android stubs report API 0. Use JVM atomic replacement on Windows as on Android 8+.
        val store = PreferenceDataStoreFactory.create(
            storage = OkioStorage(FileSystem.SYSTEM, PreferencesSerializer) { file.toOkioPath() },
            scope = CoroutineScope(job + Dispatchers.IO),
        )
        try {
            LocalFavorites(store).block()
        } finally {
            job.cancelAndJoin()
        }
    }
}
