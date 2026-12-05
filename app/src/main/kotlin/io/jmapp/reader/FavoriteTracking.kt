package io.jmapp.reader

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class FavoriteUpdate(val comic: ComicDetail, val chapters: List<Chapter>, val cached: Boolean) {
    val first get() = chapters.first()
    val count get() = chapters.size
}

internal data class FavoriteCatalog(val comic: ComicDetail, val initialChapterId: String, val cached: Boolean = false) {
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
        return unread.takeIf(List<Chapter>::isNotEmpty)?.let { FavoriteUpdate(comic, it, cached) }
    }
}

internal data class FavoriteUpdateScope(val accountId: String, val folderId: Int, val revision: Int)

internal data class FavoriteTrackingState(
    val updateScope: FavoriteUpdateScope? = null,
    val catalogs: Map<String, FavoriteCatalog> = emptyMap(),
    val completed: Set<String> = emptySet(),
    val failed: Set<String> = emptySet(),
    val checking: Boolean = false,
) {
    fun isChecked(id: String) = id in completed
}

internal class FavoriteTracking(
    private val scope: CoroutineScope,
    private val library: LibraryPreferences,
    private val cache: ReaderDiskCache,
    private val loadCatalog: suspend (String) -> ComicDetail,
) {
    private val _state = MutableStateFlow(FavoriteTrackingState())
    val state = _state.asStateFlow()
    private var request: Job? = null
    private var requestedIds = emptySet<String>()

    fun check(updateScope: FavoriteUpdateScope, ids: Set<String>, retryFailures: Boolean, isCurrent: () -> Boolean) {
        val old = _state.value
        val replace = old.updateScope != updateScope
        if (!replace && requestedIds == ids && request?.isActive == true) return
        request?.cancel()
        requestedIds = ids
        val previous = if (replace) FavoriteTrackingState(updateScope) else old
        val pending = if (retryFailures) ids.filter { it in previous.failed } else ids.filterNot(previous::isChecked)
        val pendingIds = pending.toSet()
        _state.value = previous.copy(
            catalogs = previous.catalogs.filterKeys(ids::contains),
            completed = previous.completed.intersect(ids) - pendingIds,
            failed = previous.failed.intersect(ids) - pendingIds,
            checking = pending.isNotEmpty(),
        )
        if (pending.isEmpty()) return
        request = scope.launch {
            if (!retryFailures) {
                val cached = withContext(Dispatchers.IO) {
                    pending.mapNotNull { id -> readCached(updateScope.accountId, id)?.let { id to it } }.toMap()
                }
                if (!isCurrent()) return@launch
                _state.update { it.copy(catalogs = cached + it.catalogs) }
            }
            // https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/coroutine-scope.html
            for (batch in pending.chunked(2)) {
                if (!isCurrent()) break
                coroutineScope {
                    for (id in batch) launch checkComic@{
                        if (!isCurrent()) return@checkComic
                        val catalog = try {
                            val comic = loadCatalog(id)
                            ensureActive()
                            if (!isCurrent()) return@checkComic
                            val newest = comic.chapters.lastOrNull()?.id ?: throw SourceException("图源没有返回章节目录")
                            FavoriteCatalog(comic, library.favoriteBaseline(id, newest))
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            null
                        }
                        ensureActive()
                        if (!isCurrent()) return@checkComic
                        _state.update { current ->
                            val checked = current.copy(completed = current.completed + id)
                            if (catalog == null) checked.copy(failed = checked.failed + id)
                            else checked.copy(catalogs = checked.catalogs + (id to catalog))
                        }
                        if (catalog != null) withContext(Dispatchers.IO) { saveCached(updateScope.accountId, id, catalog) }
                    }
                }
            }
            _state.update { it.copy(checking = false) }
        }
    }

    private fun readCached(accountId: String, id: String): FavoriteCatalog? {
        val bytes = cache.read(cacheKey(accountId, id)) ?: return null
        return runCatching {
            val data = JSONObject(bytes.toString(Charsets.UTF_8))
            val age = System.currentTimeMillis() - data.getLong("checkedAt")
            if (age !in 0..TimeUnit.HOURS.toMillis(24)) return null
            val comic = decodeOfflineComic(data)
            val baseline = data.getString("baseline")
            if (comic.summary.id != id || comic.chapters.isEmpty() || baseline.isBlank()) return null
            FavoriteCatalog(comic, baseline, cached = true)
        }.getOrNull()
    }

    private fun saveCached(accountId: String, id: String, catalog: FavoriteCatalog) {
        val data = catalog.comic.encodeOfflineComic()
            .put("baseline", catalog.initialChapterId)
            .put("checkedAt", System.currentTimeMillis())
        cache.write(cacheKey(accountId, id), data.toString().toByteArray(Charsets.UTF_8), cache.generation)
    }

    private fun cacheKey(accountId: String, id: String) = "favorite-catalog:$accountId:$id"

    fun pause() {
        request?.cancel()
        request = null
        _state.update { it.copy(checking = false) }
    }
}
