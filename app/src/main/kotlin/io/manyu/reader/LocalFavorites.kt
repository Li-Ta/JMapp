package io.manyu.reader

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val Context.localFavoritesStore by preferencesDataStore(name = "local_favorites")
private val comicsKey = stringPreferencesKey("comics")

internal class LocalFavorites(private val store: DataStore<Preferences>) {
    constructor(context: Context) : this(context.applicationContext.localFavoritesStore)

    val shelf = store.data.map { LocalShelf.decode(it[comicsKey]) }.flowOn(Dispatchers.IO)
    val comics = shelf.map { it.books.map(LocalBook::comic) }
    val privateIds = shelf.map { it.privateIds }.distinctUntilChanged()

    suspend fun backup(): JSONObject = withContext(Dispatchers.IO) { backupLock.withLock { shelf.first().json() } }

    // Called by the full restore while holding backupLock.
    suspend fun applyBackup(expected: LocalShelf, merged: LocalShelf) {
        store.edit { prefs ->
            if (LocalShelf.decode(prefs[comicsKey]) != expected) throw SourceException("本机收藏已变化，请重新导入")
            if (merged != expected) prefs[comicsKey] = merged.json().toString()
        }
    }

    suspend fun restore(data: JSONObject, replace: Boolean = false) {
        val incoming = withContext(Dispatchers.IO) { LocalShelf.decode(data.toString()) }
        edit { if (replace) it.replacePublic(incoming) else it.merge(incoming) }
    }

    suspend fun edit(access: List<FolderAccess> = emptyList(), transform: (LocalShelf) -> LocalShelf) = backupLock.withLock {
        withContext(Dispatchers.IO) {
            store.edit { prefs ->
                val current = LocalShelf.decode(prefs[comicsKey])
                val open = access.fold(current) { state, key -> state.open(key) }
                val next = access.fold(transform(open)) { state, key ->
                    // Pinning or renaming a folder doesn't change the private payload.
                    // Keep its vault stable so other devices can recognize the same copy.
                    val folder = state.folder(key.id)
                    if (folder.coverId == open.folder(key.id).coverId && state.inFolder(key.id) == open.inFolder(key.id)) {
                        val original = current.folder(key.id)
                        state.copy(
                            folders = state.folders.map {
                                if (it.id == key.id) it.copy(coverId = null, vault = requireNotNull(original.vault)) else it
                            },
                            books = state.books.filterNot { it.folderId == key.id },
                        )
                    } else state.seal(key)
                }
                require(next.books.none { it.id in next.privateIds })
                if (next != current) prefs[comicsKey] = next.json().toString()
            }
            Unit
        }
    }

    suspend fun setSaved(comic: ComicSummary, saved: Boolean) {
        require(comic.id.isNotBlank())
        edit {
            when {
                comic.id in it.privateIds -> throw SourceException("此操作需在对应的收藏夹中完成")
                saved -> it.add(listOf(comic))
                comic.id in it.ids -> it.move(setOf(comic.id), null)
                else -> it
            }
        }
    }
}

internal data class LocalFavoritesState(
    val shelf: LocalShelf = LocalShelf(),
    val comics: List<ComicSummary> = shelf.books.map(LocalBook::comic),
    val loading: Boolean = true,
    val saving: Boolean = false,
    val error: String? = null,
) {
    val ids: Set<String> = comics.mapTo(mutableSetOf(), ComicSummary::id)
    val privateIds: Set<String> get() = shelf.privateIds
    val canEdit: Boolean get() = !loading && !saving && error == null
}

internal data class ShelfProgress(val label: String, val completed: Int, val size: Int)

internal class LocalFavoritesViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ManyuApplication
    private val favorites = LocalFavorites(application)
    private val history = ReadingHistory(application)
    private val _state = MutableStateFlow(LocalFavoritesState())
    val state = _state.asStateFlow()
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val messages = _messages.asSharedFlow()
    private val _progress = MutableStateFlow<ShelfProgress?>(null)
    val progress = _progress.asStateFlow()
    private var observer: Job? = null
    private var batch: Job? = null

    init { retry() }

    fun retry() {
        if (observer?.isActive == true) return
        _state.value = LocalFavoritesState()
        observer = viewModelScope.launch {
            favorites.shelf.catch {
                _state.update { it.copy(loading = false, error = "无法读取本机收藏，请重试") }
            }.collect { shelf ->
                _state.update { LocalFavoritesState(shelf = shelf, loading = false, saving = it.saving) }
            }
        }
    }

    private fun save(action: suspend () -> String) {
        if (!state.value.canEdit) return
        _state.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                _messages.tryEmit(action())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _messages.tryEmit(when (e) {
                    is SourceException -> e.message ?: "无法更新本机收藏"
                    is java.security.GeneralSecurityException -> "密码不正确或收藏夹数据受损"
                    else -> "无法更新本机收藏，请重试"
                })
            } finally {
                _state.update { it.copy(saving = false) }
            }
        }
    }

    fun setSaved(comic: ComicSummary, saved: Boolean) = save {
        favorites.setSaved(comic, saved)
        if (saved) fillMetadata(comic)
        if (saved) "已加入本机收藏" else "已从本机收藏移除"
    }

    private fun fillMetadata(comic: ComicSummary) {
        // The shelf write must stay available offline. The chapter baseline can be filled later.
        viewModelScope.launch {
            try {
                val detail = app.source.detail(comic.id)
                if (detail.summary.id != comic.id || detail.chapters.isEmpty()) return@launch
                favorites.edit { shelf ->
                    shelf.copy(books = shelf.books.map { item ->
                        if (item.id == comic.id && item.chapters.isEmpty()) item.refresh(detail, System.currentTimeMillis()) else item
                    })
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Manual update checks retry missing metadata.
            }
        }
    }

    fun copyFromCloud(comics: List<ComicSummary>) = save {
        var added = 0
        favorites.edit { original ->
            original.add(comics).also { added = it.books.size - original.books.size }
        }
        "已复制 $added 部到本机默认收藏，跳过 ${comics.size - added} 部重复收藏"
    }

    fun exportFile(uri: Uri) = save {
        withContext(Dispatchers.IO) {
            val backup = favorites.backup().put("format", "jmapp-favorites")
            val bytes = backup.toString().toByteArray()
            if (bytes.size > 32 * 1024 * 1024) throw SourceException("收藏备份超过 32 MB")
            app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
                ?: throw SourceException("无法写入收藏备份")
            "已导出本机收藏与目录"
        }
    }

    fun importFile(uri: Uri) = save {
        withContext(Dispatchers.IO) {
            val data = try {
                val bytes = java.io.ByteArrayOutputStream()
                val input = app.contentResolver.openInputStream(uri) ?: throw SourceException("无法读取收藏备份")
                input.use {
                    val buffer = ByteArray(8192)
                    while (true) {
                        val size = it.read(buffer)
                        if (size < 0) break
                        require(bytes.size() + size <= 32 * 1024 * 1024)
                        bytes.write(buffer, 0, size)
                    }
                }
                JSONObject(bytes.toByteArray().decodeToString(throwOnInvalidSequence = true)).also {
                    require(it.optString("format") == "jmapp-favorites")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                throw SourceException("无法读取备份，请选择不超过 32 MB 的本机收藏文件")
            }
            favorites.restore(data)
            "已合并本机收藏与目录"
        }
    }

    fun change(message: String, access: List<FolderAccess> = emptyList(), action: (LocalShelf) -> LocalShelf) = save {
        favorites.edit(access, action)
        message
    }

    fun cancelBatch() { batch?.cancel() }

    fun check(books: List<LocalBook>, loadTime: Boolean, force: Boolean = true) {
        val now = System.currentTimeMillis()
        val pending = books.filter { force || now - it.checkedAt !in 0..3_600_000L || loadTime && it.updatedAt == 0L }
        if (pending.isEmpty()) return
        runBatch("检查更新", pending, loadTime) { changes ->
            val byId = changes.associateBy { it.summary.id }
            favorites.edit { shelf ->
                shelf.copy(books = shelf.books.map { book -> byId[book.id]?.let { book.refresh(it, now) } ?: book })
            }
        }
    }

    fun markRead(books: List<LocalBook>) {
        runBatch("标为已读", books, allowOffline = true) { works ->
            history.markBooksRead(works)
            val byId = works.associateBy { it.summary.id }
            favorites.edit { shelf ->
                shelf.copy(books = shelf.books.map { book ->
                    val detail = byId[book.id]
                    if (detail == null) book else book.copy(chapters = detail.chapters.map { it.id }, newChapters = emptySet())
                })
            }
        }
    }

    fun download(books: List<LocalBook>, submit: (List<ChapterDownloadRequest>) -> Unit) {
        runBatch("获取下载目录", books, downloadable = true) { works ->
            submit(works.map { ChapterDownloadRequest(it, it.chapters.mapTo(mutableSetOf(), Chapter::id)) })
        }
    }

    private fun runBatch(
        label: String,
        books: List<LocalBook>,
        loadTime: Boolean = false,
        allowOffline: Boolean = false,
        downloadable: Boolean = false,
        finish: suspend (List<ComicDetail>) -> Unit,
    ) {
        if (batch?.isActive == true || books.isEmpty()) return
        batch = viewModelScope.launch {
            val details = mutableListOf<ComicDetail>()
            try {
                for ((index, book) in books.withIndex()) {
                    _progress.value = ShelfProgress(label, index, books.size)
                    if (index > 0) delay(180)
                    if (book.id !in state.value.ids) continue
                    val comic = try {
                        if (loadTime) app.source.searchDetail(book.id, loadPages = false, loadUpdate = true)
                        else app.source.updatedDetail(book.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (allowOffline) app.offline.savedComic(book.id) else null
                    }
                    if (comic?.summary?.id == book.id && comic.chapters.isNotEmpty() && (!downloadable || !comic.needsPurchase)) {
                        details.add(comic)
                    }
                }
                val current = details.filter { it.summary.id in state.value.ids }
                if (current.isNotEmpty()) finish(current)
                val skipped = books.size - current.size
                if (!downloadable || skipped > 0) {
                    _messages.tryEmit("${label}完成 ${current.size} 部" + if (skipped > 0) "，跳过或失败 $skipped 部" else "")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _messages.tryEmit("暂时无法完成操作，请重试")
            } finally {
                _progress.value = null
            }
        }
    }
}
