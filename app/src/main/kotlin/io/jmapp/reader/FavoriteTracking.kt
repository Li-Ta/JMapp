package io.jmapp.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class FavoriteUpdate(val comic: ComicDetail, val chapters: List<Chapter>) {
    val first get() = chapters.first()
    val count get() = chapters.size
}

internal data class FavoriteCatalog(val comic: ComicDetail, val initialChapterId: String) {
    fun updatesSince(reading: ComicReading?): FavoriteUpdate? {
        val chapters = comic.chapters
        val lastRead = chapters.indexOfFirst { it.id == reading?.lastChapterId }
        val lastMarked = chapters.indexOfLast { it.id in reading?.chapters.orEmpty() }
        val baseline = chapters.indexOfFirst { it.id == initialChapterId }
        val start = when {
            lastRead >= 0 -> lastRead
            lastMarked >= 0 -> lastMarked
            else -> baseline
        }
        if (start < 0) return null
        val unread = chapters.asSequence().drop(start + 1)
            .filter { reading?.chapters?.get(it.id)?.finished != true }
            .toList()
        return unread.takeIf(List<Chapter>::isNotEmpty)?.let { FavoriteUpdate(comic, it) }
    }
}

internal data class FavoriteUpdateScope(val accountId: String, val folderId: Int, val revision: Int)

internal data class FavoriteTrackingState(
    val updateScope: FavoriteUpdateScope? = null,
    val catalogs: Map<String, FavoriteCatalog> = emptyMap(),
    val failed: Set<String> = emptySet(),
    val checking: Boolean = false,
) {
    fun isChecked(id: String) = id in catalogs || id in failed
}

internal class FavoriteTracking(
    private val scope: CoroutineScope,
    private val library: LibraryPreferences,
    private val loadCatalog: suspend (String) -> ComicDetail,
) {
    private val _state = MutableStateFlow(FavoriteTrackingState())
    val state = _state.asStateFlow()
    private var request: Job? = null
    private var requestedIds = emptySet<String>()

    fun check(updateScope: FavoriteUpdateScope, ids: Set<String>, isCurrent: () -> Boolean) {
        val old = _state.value
        val replace = old.updateScope != updateScope
        if (!replace && requestedIds == ids && request?.isActive == true) return
        request?.cancel()
        requestedIds = ids
        val previous = if (replace) FavoriteTrackingState(updateScope) else old
        val pending = ids.filterNot(previous::isChecked)
        _state.value = previous.copy(checking = pending.isNotEmpty())
        if (pending.isEmpty()) return
        request = scope.launch {
            for (id in pending) {
                if (!isCurrent()) break
                val catalog = try {
                    val comic = loadCatalog(id)
                    ensureActive()
                    if (!isCurrent()) break
                    val newest = comic.chapters.lastOrNull()?.id ?: throw SourceException("图源没有返回章节目录")
                    FavoriteCatalog(comic, library.favoriteBaseline(id, newest))
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
                ensureActive()
                if (!isCurrent()) break
                _state.update {
                    if (catalog == null) it.copy(failed = it.failed + id)
                    else it.copy(catalogs = it.catalogs + (id to catalog))
                }
            }
            _state.update { it.copy(checking = false) }
        }
    }

    fun pause() {
        request?.cancel()
        request = null
        _state.update { it.copy(checking = false) }
    }
}
