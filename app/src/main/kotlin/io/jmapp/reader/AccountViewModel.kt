
package io.jmapp.reader

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class AccountState(
    val account: Account? = null,
    val busy: Boolean = true,
    val daily: DailyCheckInState? = null,
    val lastConfirmedCheckIn: Long? = null,
    val message: String? = null,
    val loginExpired: Boolean = false,
)

internal class AccountViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as JMappApplication
    private val source = app.account
    private val library = LibraryPreferences(application)
    private val favoriteTracking = FavoriteTracking(viewModelScope, library, app.diskCache, app.source::updatedDetail)
    val favoriteCatalogs = favoriteTracking.state
    private val _state = MutableStateFlow(AccountState())
    val state = _state.asStateFlow()
    private val _favorites = MutableStateFlow(FavoritesState())
    val favorites = _favorites.asStateFlow()
    private var favoriteRevision = 0
    private val _favoriteEditor = MutableStateFlow<FavoriteEditor?>(null)
    val favoriteEditor = _favoriteEditor.asStateFlow()
    private val _favoriteMessages = MutableSharedFlow<String>(extraBufferCapacity = 1)
    val favoriteMessages = _favoriteMessages.asSharedFlow()

    init {
        viewModelScope.launch {
            try {
                val account = source.restore()
                if (account != null) restoreFavoriteView(account)
                _state.value = AccountState(
                    account = account,
                    busy = false,
                    lastConfirmedCheckIn = account?.let { library.lastConfirmedCheckIn(it.id) },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _state.value = AccountState(busy = false, message = "暂时无法恢复登录，请重新登录")
            }
        }
    }

    fun signIn(username: String, password: String, keepSignedIn: Boolean) {
        if (username.isBlank() || password.isEmpty() || _state.value.account != null) return
        operation(fail = { e -> _state.update { it.copy(message = e.sourceMessage()) } }) {
            val account = source.signIn(username.trim(), password, keepSignedIn)
            restoreFavoriteView(account)
            val lastConfirmed = library.lastConfirmedCheckIn(account.id)
            _state.update { it.copy(account = account, daily = null, lastConfirmedCheckIn = lastConfirmed, loginExpired = false) }
        }
    }

    fun signOut() = endSession(revokeRemote = true)

    fun clearExpiredSession() = endSession(revokeRemote = false)

    private fun endSession(revokeRemote: Boolean) {
        if (_state.value.account == null) return
        val message = if (revokeRemote) "退出登录失败，请重试" else "暂时无法清除旧会话，请重试"
        operation(fail = { _state.update { it.copy(message = message) } }) {
            clearAccount(revokeRemote)
        }
    }

    fun refreshDaily() {
        fetchDaily(source::status)
    }

    suspend fun refreshDailyWhileVisible(accountId: String) = refreshOnCheckInDateChange {
        refreshDailyWhenIdle(accountId)
    }

    private suspend fun refreshDailyWhenIdle(accountId: String): ZonedDateTime? {
        while (true) {
            state.first { !it.busy || it.account?.id != accountId }
            val current = state.value
            if (current.account?.id != accountId) return null
            if (!current.busy) {
                val now = ZonedDateTime.now(dailyCheckInZone)
                refreshDaily()
                return now
            }
        }
    }

    fun checkIn() {
        val daily = (_state.value.daily as? DailyCheckInState.Ready)?.status ?: return
        if (daily.eventId > 0 && daily.signedToday != true) fetchDaily(source::checkIn)
    }

    fun refreshFavorites(refreshFolders: Boolean = true): Boolean =
        fetchFavorites(_favorites.value, 1, refreshFolders = refreshFolders)

    fun checkFavoriteUpdates(scope: FavoriteUpdateScope, retryFailures: Boolean = false) {
        val comics = favoritesForUpdates(scope) ?: return favoriteTracking.pause()
        val ids = comics.mapTo(mutableSetOf(), ComicSummary::id)
        // A new favorite list invalidates the chapter checks started for the previous list.
        favoriteTracking.check(scope, ids, retryFailures) { favoritesForUpdates(scope) === comics }
    }

    fun pauseFavoriteUpdates() = favoriteTracking.pause()

    private fun favoritesForUpdates(scope: FavoriteUpdateScope): List<ComicSummary>? {
        val account = _state.value
        val current = _favorites.value
        return current.comics.takeIf {
            account.account?.id == scope.accountId && !account.busy &&
                current.folderId == scope.folderId && current.updateRevision == scope.revision && current.readyForUpdateCheck
        }
    }

    fun selectFavoriteFolder(id: Int) {
        val current = _favorites.value
        if (id == current.folderId || current.folders.none { it.id == id }) return
        fetchFavorites(current.withoutLoadedFavorites().copy(folderId = id), 1)
    }

    fun selectFavoriteOrder(order: FavoriteOrder) {
        val current = _favorites.value
        if (order == current.order) return
        fetchFavorites(current.withoutLoadedFavorites().copy(order = order), 1)
    }

    fun moreFavorites() {
        val current = _favorites.value
        current.nextPage?.let { fetchFavorites(current, it) }
    }

    fun createFavoriteFolder(title: String) {
        if (title.isBlank()) return
        val current = _favorites.value
        fetchFavorites(current, 1, refreshFolders = true) { source.createFavoriteFolder(title.trim()) }
    }

    fun renameFavoriteFolder(folderId: Int, title: String) {
        val current = _favorites.value
        val folder = current.folders.firstOrNull { it.id == folderId && it.id > 0 } ?: return
        val name = title.trim()
        if (name.isEmpty() || name == folder.title) return
        fetchFavorites(current, 1, refreshFolders = true) { source.renameFavoriteFolder(folder.id, name) }
    }

    fun startFavoriteSelection() {
        if (!_state.value.busy && _favorites.value.comics.isNotEmpty()) {
            _favorites.update { it.copy(selecting = true) }
        }
    }

    fun toggleFavoriteSelection(id: String) {
        if (_state.value.busy) return
        _favorites.update { current ->
            if (current.comics.none { it.id == id }) current
            else current.copy(
                selecting = true,
                selectedIds = if (id in current.selectedIds) current.selectedIds - id else current.selectedIds + id,
                batchMessage = null,
            )
        }
    }

    fun clearFavoriteSelection() {
        if (!_state.value.busy) _favorites.update {
            it.copy(selecting = false, selectedIds = emptySet(), batchMessage = null)
        }
    }

    fun submitFavoriteBatch(folder: FavoriteFolder?) {
        val current = _favorites.value
        if (_state.value.account == null || current.selectedIds.isEmpty()) return
        if (folder != null && (folder.id <= 0 || folder.id == current.folderId || folder !in current.folders)) return
        operation(fail = { error ->
            handleAccountError(error) { message -> _favorites.update { it.copy(batchMessage = message) } }
        }) {
            val changed = mutableSetOf<String>()
            for (id in current.selectedIds) {
                try {
                    source.updateFavorite(id, folder, addIfMissing = false)
                    changed.add(id)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (error.requiresLogin()) throw error
                }
            }
            val failed = current.selectedIds - changed
            val action = if (folder == null) "取消收藏" else "移动到「${folder.title}」"
            if (failed.isEmpty()) {
                invalidateFavorites()
                _favoriteMessages.tryEmit("${changed.size} 部漫画已$action")
            } else {
                val leaving = if (folder == null || current.folderId > 0) changed else emptySet()
                _favorites.update {
                    it.copy(
                        comics = it.comics.filterNot { comic -> comic.id in leaving },
                        nextPage = it.nextPage.takeIf { leaving.isEmpty() },
                        selectedIds = failed,
                        batchMessage = "成功 ${changed.size} 部，失败 ${failed.size} 部。可重试选中的失败项。",
                    )
                }
            }
        }
    }

    fun deleteFavoriteFolder(folderId: Int) {
        val account = _state.value.account ?: return
        val current = _favorites.value
        val folder = current.folders.firstOrNull { it.id == folderId && it.id > 0 } ?: return
        operation(fail = { error ->
            handleAccountError(error) { message ->
                _favorites.update { it.copy(error = message) }
            }
        }) {
            source.deleteFavoriteFolder(folder.id)
            val nextFolder = current.folderId.takeUnless { it == folder.id } ?: 0
            _favorites.update {
                it.copy(folderId = nextFolder, folders = it.folders.filterNot { entry -> entry.id == folder.id })
                    .withoutLoadedFavorites()
            }
            saveFavoriteView(account.id, nextFolder, current.order)
            _favoriteMessages.tryEmit("已删除「${folder.title}」")
        }
    }

    fun editFavorite(comic: ComicSummary) {
        if (_state.value.account == null || _state.value.busy) return
        _favoriteEditor.value = FavoriteEditor(comic)
        retryFavoriteEditor()
    }

    fun retryFavoriteEditor() {
        val editor = _favoriteEditor.value ?: return
        if (_state.value.busy) return
        _favoriteEditor.value = editor.copy(error = null)
        operation(fail = { error ->
            handleAccountError(error) { message ->
                _favoriteEditor.update { it?.copy(error = message) }
            }
        }) {
            val options = source.favoriteOptions(editor.comic.id)
            _favoriteEditor.update { it?.copy(options = options) }
        }
    }

    fun closeFavoriteEditor() {
        if (_favoriteEditor.value?.saving != true) _favoriteEditor.value = null
    }

    fun submitFavorite(folder: FavoriteFolder?) {
        val editor = _favoriteEditor.value ?: return
        val options = editor.options ?: return
        if (_state.value.account == null || _state.value.busy) return
        if (folder == null && !options.saved) return
        if (folder != null && folder.id != 0 && folder !in options.folders) return
        _favoriteEditor.value = editor.copy(saving = true, error = null)
        operation(fail = { error ->
            handleAccountError(error) { message ->
                if (error is FavoriteMoveUnconfirmed) {
                    invalidateFavorites()
                    _favoriteEditor.value = editor.copy(options = options.copy(saved = true), error = error.message)
                } else {
                    _favoriteEditor.value = editor.copy(error = message)
                }
            }
        }) {
            source.updateFavorite(editor.comic.id, folder)
            invalidateFavorites()
            _favoriteEditor.value = null
            val message = when {
                folder == null -> "已取消收藏"
                folder.id == 0 -> "已收藏"
                options.saved -> "已移动到「${folder.title}」"
                else -> "已收藏到「${folder.title}」"
            }
            _favoriteMessages.tryEmit(message)
        }
    }

    private suspend fun restoreFavoriteView(account: Account) {
        val selection = library.favoriteView(account.id)
        _favorites.value = FavoritesState(folderId = selection.folderId, order = selection.order)
    }

    private fun invalidateFavorites() {
        _favorites.update { it.withoutLoadedFavorites() }
    }

    private fun FavoritesState.withoutLoadedFavorites() =
        copy(comics = emptyList(), nextPage = null, attempted = false, loading = false, error = null,
            selecting = false, selectedIds = emptySet(), batchMessage = null)

    private suspend fun saveFavoriteView(accountId: String, folderId: Int, order: FavoriteOrder) {
        try {
            library.saveFavoriteView(accountId, FavoriteView(folderId, order))
        } catch (_: IOException) {
            Log.w("JMapp", "Favorite view preference could not be saved")
        }
    }

    private fun fetchFavorites(
        request: FavoritesState,
        page: Int,
        refreshFolders: Boolean = false,
        before: suspend () -> Unit = {},
    ): Boolean {
        val account = _state.value.account ?: return false
        if (_state.value.busy) return false
        favoriteTracking.pause()
        val revision = if (page == 1) ++favoriteRevision else request.updateRevision
        _favorites.value = request.copy(attempted = true, loading = true, error = null, updateRevision = revision)
        operation(fail = { error ->
            handleAccountError(error) { message ->
                _favorites.update { it.copy(loading = false, error = message) }
            }
        }) {
            before()
            val needsFolderList = refreshFolders || request.folders.none { it.id == request.folderId }
            val overview = if (request.folderId > 0 && needsFolderList) {
                source.favorites(0, request.order, 1)
            } else {
                null
            }
            val folderId = if (overview != null && overview.folders.none { it.id == request.folderId }) 0 else request.folderId
            if (page == 1) saveFavoriteView(account.id, folderId, request.order)
            val result = if (folderId == 0 && overview != null) overview else source.favorites(folderId, request.order, page)
            _favorites.update {
                val comics = if (page == 1) result.comics else it.comics + result.comics
                val folders = overview?.folders ?: if (result.folders.size > 1 || folderId == 0) result.folders else it.folders
                it.copy(
                    folderId = folderId,
                    loading = false,
                    comics = comics.distinctBy(ComicSummary::id),
                    folders = folders,
                    nextPage = result.nextPage,
                )
            }
        }
        return true
    }

    private fun fetchDaily(load: suspend () -> DailyStatus) {
        val accountId = _state.value.account?.id ?: return
        operation(fail = { error ->
            handleAccountError(error) { message ->
                _state.update { it.copy(daily = DailyCheckInState.Failed(message, checkInAction(error))) }
            }
        }) {
            _state.update { it.copy(daily = DailyCheckInState.Loading) }
            val daily = load()
            val confirmedAt = System.currentTimeMillis().takeIf { daily.signedToday == true }
            _state.update {
                it.copy(daily = DailyCheckInState.Ready(daily), lastConfirmedCheckIn = confirmedAt ?: it.lastConfirmedCheckIn)
            }
            if (confirmedAt != null) {
                try {
                    library.saveConfirmedCheckIn(accountId, confirmedAt)
                } catch (_: IOException) {
                    Log.w("JMapp", "Could not save the last check-in confirmation")
                }
            }
        }
    }

    private suspend fun clearAccount(revokeRemote: Boolean) {
        source.signOut(revokeRemote)
        _favorites.value = FavoritesState()
        _favoriteEditor.value = null
        _state.value = AccountState(
            busy = false,
            message = "登录会话已过期，请重新登录".takeUnless { revokeRemote },
            loginExpired = !revokeRemote,
        )
    }

    private suspend fun handleAccountError(error: Exception, show: (String) -> Unit) {
        if (error.requiresLogin()) {
            try {
                clearAccount(revokeRemote = false)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                show("登录会话已过期，请重新登录")
            }
        } else {
            show(error.sourceMessage())
        }
    }

    private fun operation(fail: suspend (Exception) -> Unit, work: suspend () -> Unit) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e)
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }
}
