
package io.jmapp.reader

import android.app.Application
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class MainTab(val title: String) {
    Home("首页"), Categories("分类"), Profile("个人中心")
}

internal sealed interface Screen {
    sealed interface Browse : Screen {
        data object Main : Browse
        data class Search(val returnTo: SearchReturn? = null) : Browse
        data object History : Browse
        data object Favorites : Browse
        data object FollowUpdates : Browse
        data object Downloads : Browse
        data class DownloadFolder(val comic: ComicSummary) : Browse
        data object About : Browse
    }

    data class Detail(
        val id: String,
        val origin: Browse,
        val continueWhenReady: Boolean = false,
        val openChapterId: String? = null,
        val resolveSharedChapter: Boolean = false,
    ) : Screen

    data class Reader(
        val comic: ComicDetail,
        val chapter: Chapter,
        val start: ReadingPosition,
        val returnTo: Screen,
    ) : Screen {
        val offlineOnly: Boolean get() = returnTo is Browse.DownloadFolder || returnTo == Browse.Downloads
    }
}

internal fun Screen.stateKeys(tab: MainTab): List<String> {
    fun childOf(parent: Screen, key: String): List<String> {
        val parentKeys = parent.stateKeys(tab)
        return parentKeys + "${parentKeys.size}:$key"
    }

    return when (this) {
        Screen.Browse.Main -> listOf("main:${tab.name}")
        is Screen.Browse.Search -> childOf(returnTo?.detail ?: Screen.Browse.Main, "search")
        Screen.Browse.History -> childOf(Screen.Browse.Main, "history")
        Screen.Browse.Favorites -> childOf(Screen.Browse.Main, "favorites")
        Screen.Browse.FollowUpdates -> childOf(Screen.Browse.Main, "follow-updates")
        Screen.Browse.Downloads -> childOf(Screen.Browse.Main, "downloads")
        is Screen.Browse.DownloadFolder -> childOf(Screen.Browse.Downloads, "download-folder:${comic.id}")
        Screen.Browse.About -> childOf(Screen.Browse.Main, "about")
        is Screen.Detail -> childOf(origin, "detail:$id")
        is Screen.Reader -> childOf(returnTo, "reader:${chapter.id}")
    }
}

internal data class SearchState(
    val draft: String = "",
    val submitted: String? = null,
    val mode: SearchMode = SearchMode.Keyword,
    val selectedTags: List<String> = emptyList(),
    val excludedTags: List<String> = emptyList(),
    val submittedTags: List<String> = emptyList(),
    val submittedExcludedTags: List<String> = emptyList(),
    val tagMatchMode: TagMatchMode = TagMatchMode.AllRequired,
    val sortOrder: ComicSortOrder = ComicSortOrder.Latest,
    val timeRange: ComicTimeRange = ComicTimeRange.All,
    val recallPlan: TagRecallPlan? = null,
    val entries: List<ComicSummary> = emptyList(),
    val nextPage: Int? = null,
    val scannedPages: Int = 0,
    val scanProgress: TagScanProgress? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

internal data class SerializationState(
    val entries: List<ComicSummary> = emptyList(),
    val nextPage: Int? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

internal data class DomainDiagnosticsState(
    val nodes: List<DomainNode> = emptyList(),
    val preferredHost: String? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

internal data class SearchReturn(val detail: Screen.Detail, val search: SearchState)

internal data class ReaderCacheInfo(
    val limitMib: Int = DEFAULT_READER_CACHE_MIB,
    val bytes: Long = 0,
    val message: String? = null,
)

internal data class RecommendationsState(
    val comics: List<ComicSummary> = emptyList(),
    val refreshing: Boolean = true,
    val error: String? = null,
)

internal data class CategoryState(
    val selected: ComicCategory? = null,
    val sortOrder: ComicSortOrder = ComicSortOrder.Latest,
    val timeRange: ComicTimeRange = ComicTimeRange.All,
    val entries: List<ComicSummary> = emptyList(),
    val nextPage: Int? = null,
    val loading: Boolean = false,
    val error: String? = null,
)

internal class ReaderViewModel(application: Application) : AndroidViewModel(application) {
    private data class PrefetchedChapter(
        val key: OfflineKey,
        val pages: List<MangaPage>,
        val expiresAt: Long,
    )

    private val app = application as JMappApplication
    private val diskCache = app.diskCache
    private val source = app.source
    private val offline = app.offline
    val downloads = offline.state
    val canPrefetchChapter = app.downloadNetwork.allowsPrefetch
    private val library = LibraryPreferences(application)
    val offlineOrder = library.offlineOrder.distinctUntilChanged()
    private val _offlineFilter = MutableStateFlow(OfflineLibraryFilter())
    val offlineFilter = _offlineFilter.asStateFlow()
    private val history = ReadingHistory(application)
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val messages = _messages.asSharedFlow()
    val followedComics = app.follows.comics
    private val _checkingFollows = MutableStateFlow(false)
    val checkingFollows = _checkingFollows.asStateFlow()
    private val _addingFollowDownloads = MutableStateFlow<Set<OfflineKey>>(emptySet())
    val addingFollowDownloads = _addingFollowDownloads.asStateFlow()
    private val _readerScroll = MutableSharedFlow<Int>(extraBufferCapacity = 4)
    val readerScroll = _readerScroll.asSharedFlow()
    private val appearanceStore = AppearanceStore(application)
    private val readingBackup = ReadingBackup(application.contentResolver, history, appearanceStore)
    private val _readingBackupBusy = MutableStateFlow(false)
    val readingBackupBusy = _readingBackupBusy.asStateFlow()
    val appearance = appearanceStore.states.stateIn(viewModelScope, SharingStarted.Eagerly, Appearance())
    val recent = history.records.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val _comicReading = MutableStateFlow(ComicReading())
    val comicReading = _comicReading.asStateFlow()
    val recentSearches = library.recentSearches.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val blockedTags = library.blockedTags.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val tagPresets = library.tagPresets.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val preferredDomain = library.preferredDomain.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val _readerCache = MutableStateFlow(ReaderCacheInfo())
    val readerCache = _readerCache.asStateFlow()

    private val _tab = MutableStateFlow(MainTab.Home)
    val tab = _tab.asStateFlow()
    private val _homeFeed = MutableStateFlow(HomeFeed.Recommend)
    val homeFeed = _homeFeed.asStateFlow()
    private val _screen = MutableStateFlow<Screen>(Screen.Browse.Main)
    val screen = _screen.asStateFlow()

    private val _recommendations = MutableStateFlow(RecommendationsState())
    val recommendations = _recommendations.asStateFlow()
    private val _weeklyPicks = MutableStateFlow<LoadState<WeeklyPicksData>?>(null)
    val weeklyPicks = _weeklyPicks.asStateFlow()
    private val _serialization = MutableStateFlow(SerializationState())
    val serialization = _serialization.asStateFlow()
    private val _promotes = MutableStateFlow<LoadState<List<PromoteSection>>?>(null)
    val promotes = _promotes.asStateFlow()
    private val _domains = MutableStateFlow(DomainDiagnosticsState())
    val domains = _domains.asStateFlow()
    private val _categories = MutableStateFlow<LoadState<List<ComicCategory>>?>(null)
    val categories = _categories.asStateFlow()
    private val _category = MutableStateFlow(CategoryState())
    val category = _category.asStateFlow()
    private val _search = MutableStateFlow(SearchState())
    val search = _search.asStateFlow()
    private val _tagCatalog = MutableStateFlow<LoadState<List<TagGroup>>?>(null)
    val tagCatalog = _tagCatalog.asStateFlow()
    private val _detail = MutableStateFlow<LoadState<ComicDetail>>(LoadState.Loading)
    val detail = _detail.asStateFlow()
    private val _pages = MutableStateFlow<LoadState<List<MangaPage>>>(LoadState.Loading)
    val pages = _pages.asStateFlow()
    private val _saveMessage = MutableStateFlow<String?>(null)
    val saveMessage = _saveMessage.asStateFlow()

    private var homeJob: Job? = null
    private var weeklyJob: Job? = null
    private var serializationJob: Job? = null
    private var promoteJob: Job? = null
    private var domainJob: Job? = null
    private var categoryJob: Job? = null
    private var tagCatalogJob: Job? = null
    private var searchJob: Job? = null
    private var detailJob: Job? = null
    private var chapterJob: Job? = null
    private var prefetchedChapter: PrefetchedChapter? = null
    private val readingOperations = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        viewModelScope.launch {
            library.preferredDomain.distinctUntilChanged().collect { host ->
                _domains.update { it.copy(preferredHost = host) }
                runCatching { source.selectDomain(host) }
            }
        }
        refreshHome()
        viewModelScope.launch {
            library.cacheLimit.distinctUntilChanged().collect { limit ->
                val bytes = withContext(Dispatchers.IO) {
                    diskCache.limit(limit)
                    diskCache.bytesUsed()
                }
                _readerCache.update { it.copy(limitMib = limit, bytes = bytes) }
            }
        }
        viewModelScope.launch {
            for (operation in readingOperations) operation()
        }
    }

    fun selectTab(tab: MainTab) {
        _tab.value = tab
        if (tab == MainTab.Categories && _categories.value == null) loadCategories()
    }

    fun showSearch() {
        searchJob?.cancel()
        _search.value = SearchState()
        _screen.value = Screen.Browse.Search()
    }
    fun showHistory() { _screen.value = Screen.Browse.History }
    fun showFavorites() { _screen.value = Screen.Browse.Favorites }
    fun showFollowUpdates() { _screen.value = Screen.Browse.FollowUpdates }
    fun showAbout() { _screen.value = Screen.Browse.About }
    fun showDownloads() {
        _screen.value = Screen.Browse.Downloads
        offline.refresh()
    }
    fun showDownloadFolder(comic: ComicSummary) { _screen.value = Screen.Browse.DownloadFolder(comic) }
    fun rescanDownloads() = offline.refresh()
    fun inspectDownload(comicId: String) = offline.inspectComic(comicId)
    fun enqueueRepairs(issues: List<OfflineRepairIssue>) {
        viewModelScope.launch {
            val message = try {
                val added = offline.enqueueRepairs(issues)
                if (added > 0) "已加入 $added 页补下载" else "所选章节已在下载队列中"
            } catch (error: CancellationException) {
                throw error
            } catch (error: SourceException) {
                error.message.orEmpty()
            } catch (_: Exception) {
                "暂时无法加入补下载队列，请重试"
            }
            _messages.emit(message)
        }
    }
    fun enqueueDownloads(requests: List<ChapterDownloadRequest>) {
        if (requests.isEmpty()) return
        viewModelScope.launch {
            _messages.emit(enqueueMessage(requests))
        }
    }

    private suspend fun enqueueMessage(requests: List<ChapterDownloadRequest>): String = try {
        val added = offline.enqueue(requests)
        if (added > 0) "已加入 $added 章下载" else "所选章节已下载或已在队列中"
    } catch (error: CancellationException) {
        throw error
    } catch (error: SourceException) {
        error.message.orEmpty()
    } catch (_: Exception) {
        "暂时无法加入下载队列，请检查手机存储空间后重试"
    }
    fun setDownloadWifiOnly(enabled: Boolean) = offline.setWifiOnly(enabled)
    fun allowMobileDownloads(keys: Set<OfflineKey>) = offline.allowMobile(keys)
    fun prioritizeDownload(task: DownloadTask) = offline.prioritize(task)
    fun prioritizeDownloadComic(comicId: String) = offline.prioritizeComic(comicId)
    fun continueDownload(task: DownloadTask) = offline.resume(task)
    fun continueAllDownloads() = offline.resumeAll()
    fun continueDownloadComic(comicId: String) = offline.resumeComic(comicId)
    fun retryNetworkDownloads() = offline.retryNetworkFailures()
    fun recheckDownloadSpace(location: DownloadLocation) = offline.recheckSpace(location)
    fun pauseDownload(task: DownloadTask) = offline.pause(task)
    fun pauseAllDownloads() = offline.pauseAll()
    fun pauseDownloadComic(comicId: String) = offline.pauseComic(comicId)
    fun discardDownload(task: DownloadTask) = offline.discard(task)
    fun cancelDownloads() = offline.cancelPending()
    fun removeDownload(chapter: OfflineChapter) = offline.remove(chapter)
    fun cleanDownloads(plan: DownloadCleanup) = offline.clean(plan)
    fun selectDownloadLocation(tree: Uri?) = offline.selectLocation(tree)
    fun reauthorizeDownloadLocation(expected: Uri, selected: Uri) = offline.reauthorizeLocation(expected, selected)
    fun transferExistingDownloads(type: DownloadTransfer) = offline.transferExisting(type)
    fun observeReading(comicIds: Set<String>) = history.observeBooks(comicIds)
    fun followNotificationsEnabled() = app.follows.notificationsEnabled()
    fun setFollowedComics(comics: List<ComicSummary>, enabled: Boolean) {
        viewModelScope.launch {
            try {
                app.follows.setFollowed(comics, enabled)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _messages.emit("暂时无法保存追更设置")
            }
        }
    }

    fun refreshFollowUpdates() {
        if (_checkingFollows.value) return
        _checkingFollows.value = true
        viewModelScope.launch {
            try {
                val retry = app.follows.check()
                if (retry) _messages.emit("部分漫画暂时无法检查，请重试")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _messages.emit("暂时无法检查追更，请重试")
            } finally {
                _checkingFollows.value = false
            }
        }
    }

    fun downloadFollowedChapter(comicId: String, chapterId: String) {
        val key = OfflineKey(comicId, chapterId)
        if (key in _addingFollowDownloads.value) return
        _addingFollowDownloads.update { it + key }
        viewModelScope.launch {
            try {
                val comic = source.updatedDetail(comicId)
                val message = when {
                    comic.needsPurchase -> "购买这部漫画后可下载"
                    comic.chapters.none { it.id == chapterId } -> "目录已更新，请刷新追更总览"
                    else -> enqueueMessage(listOf(ChapterDownloadRequest(comic, setOf(chapterId))))
                }
                _messages.emit(message)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                _messages.emit(error.sourceMessage())
            } finally {
                _addingFollowDownloads.update { it - key }
            }
        }
    }

    fun exportReadingBackup(uri: Uri) = runReadingBackup("已导出") { readingBackup.export(uri) }

    fun importReadingBackup(uri: Uri) = runReadingBackup("已导入") { readingBackup.restore(uri) }

    private fun runReadingBackup(success: String, work: suspend () -> Int) {
        if (_readingBackupBusy.value) return
        _readingBackupBusy.value = true
        viewModelScope.launch {
            try {
                val books = afterReadingWrites(work)
                _messages.emit(if (books > 0) "$success $books 部漫画的阅读记录和阅读设置" else "$success 阅读设置")
            } catch (error: CancellationException) {
                throw error
            } catch (error: SourceException) {
                _messages.emit(error.message.orEmpty())
            } catch (_: Exception) {
                _messages.emit("暂时无法读取或保存阅读备份，请检查文件后重试")
            } finally {
                _readingBackupBusy.value = false
            }
        }
    }

    fun selectCatalogLayout(layout: CatalogLayout) = updateAppearance { appearanceStore.selectCatalog(layout) }
    fun selectUiStyle(style: UiStyle) = updateAppearance { appearanceStore.selectUiStyle(style) }
    fun setLiquidUiEnabled(enabled: Boolean) = updateAppearance { appearanceStore.setLiquidMode(enabled) }
    fun selectThemeMode(mode: ThemeMode) = updateAppearance { appearanceStore.selectThemeMode(mode) }
    fun setReaderBrightness(brightness: Float?) = updateAppearance { appearanceStore.setReaderBrightness(brightness) }
    fun setReaderWarmFilter(level: Float) = updateAppearance { appearanceStore.setReaderWarmFilter(level) }
    fun setReaderDimFilter(level: Float) = updateAppearance { appearanceStore.setReaderDimFilter(level) }
    fun setAutoScrollSpeed(speed: AutoScrollSpeed) = updateAppearance { appearanceStore.setAutoScrollSpeed(speed) }
    fun setPrivacyScreenSecure(enabled: Boolean) = updateAppearance { appearanceStore.setPrivacyScreenSecure(enabled) }
    fun setPrivacyLock(enabled: Boolean, pin: String? = null) = updateAppearance { appearanceStore.setPrivacyLock(enabled, pin) }
    fun readerPreferences(comicId: String) = appearanceStore.readerPreferences(comicId)
    fun setReaderWidth(comicId: String, width: ReaderWidth?) =
        updateAppearance { appearanceStore.setReaderWidth(comicId, width) }
    fun setReaderMode(comicId: String, mode: ReaderMode) =
        updateAppearance { appearanceStore.setReaderMode(comicId, mode) }
    fun setVolumeKeyScroll(enabled: Boolean) = updateAppearance { appearanceStore.setVolumeKeyScroll(enabled) }
    fun setKeepReaderAwake(enabled: Boolean) = updateAppearance { appearanceStore.setKeepReaderAwake(enabled) }
    fun moveReaderByScreen(direction: Int) { _readerScroll.tryEmit(direction) }

    fun refreshReaderCache() {
        viewModelScope.launch {
            val bytes = withContext(Dispatchers.IO) { diskCache.bytesUsed() }
            _readerCache.update { it.copy(bytes = bytes, message = null) }
        }
    }

    fun setReaderCacheLimit(mib: Int) {
        viewModelScope.launch {
            try {
                library.setCacheLimit(mib)
                _readerCache.update { it.copy(message = null) }
            } catch (_: IOException) {
                _readerCache.update { it.copy(message = "暂时无法保存缓存上限") }
            }
        }
    }

    fun clearReaderCache() {
        viewModelScope.launch {
            val (cleared, bytes) = withContext(Dispatchers.IO) {
                val cleared = diskCache.clear()
                source.clearImageMemory()
                cleared to diskCache.bytesUsed()
            }
            _readerCache.update { it.copy(bytes = bytes, message = if (cleared) "阅读缓存已清理" else "部分缓存未能清理，请重试") }
            offline.recheckSpace()
        }
    }

    private fun updateAppearance(write: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                write()
            } catch (_: IOException) {
                Log.w("JMapp", "Display preference could not be saved")
            }
        }
    }

    fun refreshHome() {
        if (homeJob?.isActive == true) return
        _recommendations.update { it.copy(refreshing = true, error = null) }
        homeJob = viewModelScope.launch {
            if (_recommendations.value.comics.isEmpty()) {
                val cached = library.savedRecommendations()
                _recommendations.update { it.copy(comics = cached) }
            }
            request(
                load = {
                    val latest = source.recommendations()
                    if (latest.isNotEmpty()) {
                        try {
                            library.saveRecommendations(latest)
                        } catch (_: IOException) {
                            Log.w("JMapp", "Home recommendations could not be saved")
                        }
                    }
                    latest
                },
                success = { latest ->
                    _recommendations.update { current ->
                        if (latest.isEmpty()) current.copy(refreshing = false, error = "暂无新推荐")
                        else RecommendationsState(comics = latest, refreshing = false)
                    }
                },
                failure = { message -> _recommendations.update { it.copy(refreshing = false, error = message) } },
            )
        }
    }

    fun loadCategories() {
        if (_categories.value == LoadState.Loading) return
        _categories.value = LoadState.Loading
        viewModelScope.launch {
            request(
                load = source::categories,
                success = { items ->
                    _categories.value = LoadState.Ready(items)
                    items.firstOrNull()?.let(::selectCategory)
                },
                failure = { _categories.value = LoadState.Failed(it) },
            )
        }
    }

    fun selectHomeFeed(feed: HomeFeed) {
        _homeFeed.value = feed
        when (feed) {
            HomeFeed.Recommend -> if (_recommendations.value.comics.isEmpty() && !_recommendations.value.refreshing) refreshHome()
            HomeFeed.Weekly -> if (_weeklyPicks.value == null) loadWeeklyPicks(null)
            HomeFeed.Serialization -> if (_serialization.value.entries.isEmpty() && !_serialization.value.loading) loadSerialization(reset = true)
            HomeFeed.Promote -> if (_promotes.value == null) loadPromotes()
        }
    }

    fun loadWeeklyPicks(issueId: String?) {
        weeklyJob?.cancel()
        _weeklyPicks.value = LoadState.Loading
        weeklyJob = viewModelScope.launch {
            request(
                load = { source.weeklyPicks(issueId) },
                success = { _weeklyPicks.value = LoadState.Ready(it) },
                failure = { _weeklyPicks.value = LoadState.Failed(it) },
            )
        }
    }

    fun loadSerialization(reset: Boolean = false) {
        val current = _serialization.value
        if (!reset && current.loading) return
        val page = if (reset) 1 else (current.nextPage ?: if (current.error != null) 1 else return)
        serializationJob?.cancel()
        _serialization.value = if (reset) SerializationState(loading = true) else current.copy(loading = true, error = null)
        serializationJob = viewModelScope.launch {
            request(
                load = { source.serializationComics(page) },
                success = { result ->
                    _serialization.update { state ->
                        state.copy(
                            entries = (state.entries + result.entries).distinctBy(ComicSummary::id),
                            nextPage = result.nextPage ?: (page + 1).takeIf { result.hasNext },
                            loading = false,
                        )
                    }
                },
                failure = { message -> _serialization.update { it.copy(loading = false, error = message) } },
            )
        }
    }

    fun loadPromotes() {
        promoteJob?.cancel()
        _promotes.value = LoadState.Loading
        promoteJob = viewModelScope.launch {
            request(
                load = source::promoteSections,
                success = { _promotes.value = LoadState.Ready(it) },
                failure = { _promotes.value = LoadState.Failed(it) },
            )
        }
    }

    fun inspectDomains(reprobe: Boolean = false) {
        domainJob?.cancel()
        _domains.update { it.copy(loading = true, error = null) }
        domainJob = viewModelScope.launch {
            request(
                load = { source.inspectDomains(reprobe = reprobe) },
                success = { nodes -> _domains.update { it.copy(nodes = nodes, loading = false, error = null) } },
                failure = { message -> _domains.update { it.copy(loading = false, error = message) } },
            )
        }
    }

    fun selectDomain(host: String?) {
        viewModelScope.launch {
            try {
                library.setPreferredDomain(host)
                source.selectDomain(host)
                _messages.emit(if (host == null) "已切换为自动优选线路" else "已切换线路至 $host")
                inspectDomains(reprobe = false)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _messages.emit("线路切换失败，请重试")
            }
        }
    }

    fun selectCategory(category: ComicCategory) {
        val current = _category.value
        if (current.selected == category && current.error == null) return
        _category.value = CategoryState(selected = category, sortOrder = current.sortOrder, timeRange = current.timeRange)
        loadCategoryPage(category, 1, current.sortOrder, current.timeRange)
    }

    fun setCategorySortOrder(order: ComicSortOrder) {
        val current = _category.value
        if (current.sortOrder == order) return
        val category = current.selected
        _category.value = CategoryState(selected = category, sortOrder = order, timeRange = current.timeRange)
        if (category != null) loadCategoryPage(category, 1, order, current.timeRange)
    }

    fun setCategoryTimeRange(range: ComicTimeRange) {
        val current = _category.value
        if (current.timeRange == range) return
        val category = current.selected
        _category.value = CategoryState(selected = category, sortOrder = current.sortOrder, timeRange = range)
        if (category != null) loadCategoryPage(category, 1, current.sortOrder, range)
    }

    fun loadMoreCategory() {
        val current = _category.value
        val category = current.selected ?: return
        if (current.loading) return
        val page = current.nextPage ?: if (current.error != null) 1 else return
        loadCategoryPage(category, page, current.sortOrder, current.timeRange)
    }

    private fun loadCategoryPage(category: ComicCategory, page: Int, sortOrder: ComicSortOrder, timeRange: ComicTimeRange) {
        categoryJob?.cancel()
        _category.update { it.copy(loading = true, error = null) }
        categoryJob = viewModelScope.launch {
            request(
                load = { source.categoryComics(category, page, sortOrder, timeRange) },
                success = { result ->
                    _category.update {
                        it.copy(
                            entries = (it.entries + result.entries).distinctBy(ComicSummary::id),
                            nextPage = (page + 1).takeIf { result.hasNext },
                            loading = false,
                        )
                    }
                },
                failure = { message -> _category.update { it.copy(loading = false, error = message) } },
            )
        }
    }

    fun loadTagCatalog(force: Boolean = false) {
        if (!force && (_tagCatalog.value == LoadState.Loading || _tagCatalog.value is LoadState.Ready)) return
        tagCatalogJob?.cancel()
        _tagCatalog.value = LoadState.Loading
        tagCatalogJob = viewModelScope.launch {
            request(
                load = source::tagCatalog,
                success = { groups -> _tagCatalog.value = LoadState.Ready(groups) },
                failure = { message -> _tagCatalog.value = LoadState.Failed(message) },
            )
        }
    }

    fun selectSearchMode(mode: SearchMode) {
        val current = _search.value
        if (current.mode == mode) {
            if (mode == SearchMode.Tag && _tagCatalog.value == null) loadTagCatalog()
            return
        }
        searchJob?.cancel()
        if (mode == SearchMode.Tag && _tagCatalog.value == null) loadTagCatalog()
        _search.value = SearchState(
            mode = mode,
            selectedTags = if (mode == SearchMode.Tag) current.selectedTags else emptyList(),
            excludedTags = if (mode == SearchMode.Tag) current.excludedTags else emptyList(),
            tagMatchMode = current.tagMatchMode,
            sortOrder = current.sortOrder,
            timeRange = current.timeRange,
        )
    }

    fun editSearch(text: String) {
        val current = _search.value
        if (current.mode != SearchMode.Tag && text.isBlank()) {
            searchJob?.cancel()
            _search.value = SearchState(
                draft = text,
                mode = current.mode,
                tagMatchMode = current.tagMatchMode,
                sortOrder = current.sortOrder,
                timeRange = current.timeRange,
            )
        } else {
            _search.update { it.copy(draft = text) }
        }
    }

    fun toggleSearchTag(tag: String) {
        val cleaned = normalizeTagToken(tag)
        if (cleaned.isEmpty()) return
        val key = canonicalTagKey(cleaned)
        _search.update { current ->
            val exists = current.selectedTags.any { canonicalTagKey(it) == key }
            val updated = if (exists) {
                current.selectedTags.filterNot { canonicalTagKey(it) == key }
            } else {
                mergeTagLists(current.selectedTags, listOf(cleaned))
            }
            val cleanedExcluded = if (!exists) current.excludedTags.filterNot { canonicalTagKey(it) == key } else current.excludedTags
            current.copy(mode = SearchMode.Tag, selectedTags = updated, excludedTags = cleanedExcluded)
        }
    }

    fun toggleExcludedTag(tag: String) {
        val cleaned = normalizeTagToken(tag)
        if (cleaned.isEmpty()) return
        val key = canonicalTagKey(cleaned)
        _search.update { current ->
            val exists = current.excludedTags.any { canonicalTagKey(it) == key }
            val updated = if (exists) {
                current.excludedTags.filterNot { canonicalTagKey(it) == key }
            } else {
                mergeTagLists(current.excludedTags, listOf(cleaned))
            }
            val cleanedSelected = if (!exists) current.selectedTags.filterNot { canonicalTagKey(it) == key } else current.selectedTags
            current.copy(mode = SearchMode.Tag, selectedTags = cleanedSelected, excludedTags = updated)
        }
    }

    fun addSearchTagsFromDraft(asExcluded: Boolean = false) {
        val current = _search.value
        val parsed = parseTagTokens(current.draft)
        if (parsed.isEmpty()) return
        val parsedKeys = parsed.map(::canonicalTagKey).toSet()
        _search.update { state ->
            if (asExcluded) {
                state.copy(
                    mode = SearchMode.Tag,
                    draft = "",
                    selectedTags = state.selectedTags.filterNot { canonicalTagKey(it) in parsedKeys },
                    excludedTags = mergeTagLists(state.excludedTags, parsed),
                )
            } else {
                state.copy(
                    mode = SearchMode.Tag,
                    draft = "",
                    selectedTags = mergeTagLists(state.selectedTags, parsed),
                    excludedTags = state.excludedTags.filterNot { canonicalTagKey(it) in parsedKeys },
                )
            }
        }
    }

    fun removeSearchTag(tag: String) {
        val key = canonicalTagKey(tag)
        val remaining = _search.value.selectedTags.filterNot { canonicalTagKey(it) == key }
        if (remaining.isEmpty()) {
            searchJob?.cancel()
            _search.update {
                SearchState(
                    draft = it.draft,
                    mode = SearchMode.Tag,
                    excludedTags = it.excludedTags,
                    tagMatchMode = it.tagMatchMode,
                    sortOrder = it.sortOrder,
                    timeRange = it.timeRange,
                )
            }
        } else {
            _search.update { it.copy(selectedTags = remaining) }
        }
    }

    fun removeExcludedTag(tag: String) {
        val key = canonicalTagKey(tag)
        _search.update { it.copy(excludedTags = it.excludedTags.filterNot { item -> canonicalTagKey(item) == key }) }
    }

    fun clearSelectedTags() {
        searchJob?.cancel()
        _search.update {
            SearchState(
                mode = SearchMode.Tag,
                tagMatchMode = it.tagMatchMode,
                sortOrder = it.sortOrder,
                timeRange = it.timeRange,
            )
        }
    }

    fun setTagMatchMode(matchMode: TagMatchMode) {
        val current = _search.value
        if (current.tagMatchMode == matchMode) return
        _search.update { it.copy(tagMatchMode = matchMode) }
        if (current.mode == SearchMode.Tag && current.submittedTags.isNotEmpty()) {
            startSearch(
                SearchTerm.forTags(
                    tags = current.submittedTags,
                    matchMode = matchMode,
                    excludedTags = current.submittedExcludedTags,
                    sortOrder = current.sortOrder,
                    timeRange = current.timeRange,
                ),
            )
        }
    }

    fun setSearchSortOrder(order: ComicSortOrder) {
        val current = _search.value
        if (current.sortOrder == order) return
        _search.update { it.copy(sortOrder = order) }
        current.submittedTerm()?.copy(sortOrder = order)?.let(::startSearch)
    }

    fun setSearchTimeRange(range: ComicTimeRange) {
        val current = _search.value
        if (current.timeRange == range) return
        _search.update { it.copy(timeRange = range) }
        current.submittedTerm()?.copy(timeRange = range)?.let(::startSearch)
    }

    fun saveCurrentTagPreset(customName: String? = null) {
        val current = _search.value
        val include = mergeTagLists(current.selectedTags, parseTagTokens(current.draft))
        if (include.isEmpty()) return
        val exclude = current.excludedTags
        val name = customName?.trim().orEmpty().ifBlank {
            val base = include.joinToString(" + ")
            if (exclude.isNotEmpty()) "$base -${exclude.joinToString(" -")}" else base
        }
        val id = "${current.tagMatchMode.name}:${include.map(::canonicalTagKey).sorted().joinToString("|")}:-${exclude.map(::canonicalTagKey).sorted().joinToString("|")}"
        viewModelScope.launch {
            try {
                library.saveTagPreset(SavedTagPreset(id, name, include, exclude, current.tagMatchMode))
                _messages.emit("已收藏快捷组合「$name」")
            } catch (_: IOException) {
                _messages.emit("暂时无法保存标签预设")
            }
        }
    }

    fun deleteTagPreset(id: String) {
        viewModelScope.launch {
            runCatching { library.deleteTagPreset(id) }
        }
    }

    fun applyTagPreset(preset: SavedTagPreset) {
        val current = _search.value
        startSearch(
            SearchTerm.forTags(
                tags = preset.includeTags,
                matchMode = preset.matchMode,
                excludedTags = preset.excludeTags,
                sortOrder = current.sortOrder,
                timeRange = current.timeRange,
            ),
        )
    }

    fun addBlockedTags(raw: String) {
        val parsed = parseTagTokens(raw)
        if (parsed.isEmpty()) return
        viewModelScope.launch {
            try {
                library.addBlockedTags(parsed)
                _messages.emit("已屏蔽标签：${parsed.joinToString("、")}")
            } catch (_: IOException) {
                _messages.emit("暂时无法保存屏蔽标签")
            }
        }
    }

    fun removeBlockedTag(tag: String) {
        viewModelScope.launch { runCatching { library.removeBlockedTag(tag) } }
    }

    fun clearBlockedTags() {
        viewModelScope.launch { runCatching { library.clearBlockedTags() } }
    }

    fun submitSearch() {
        val current = _search.value
        when (current.mode) {
            SearchMode.Tag -> {
                val tags = mergeTagLists(current.selectedTags, parseTagTokens(current.draft))
                if (tags.isEmpty()) return
                startSearch(
                    SearchTerm.forTags(
                        tags = tags,
                        matchMode = current.tagMatchMode,
                        excludedTags = current.excludedTags,
                        sortOrder = current.sortOrder,
                        timeRange = current.timeRange,
                    ),
                )
            }
            SearchMode.Author -> {
                val author = current.draft.trim()
                if (author.isEmpty()) return
                startSearch(SearchTerm.forAuthor(author, current.sortOrder, current.timeRange))
            }
            SearchMode.Keyword -> {
                startSearch(SearchTerm(current.draft, SearchMode.Keyword, sortOrder = current.sortOrder, timeRange = current.timeRange))
            }
        }
    }

    fun searchTag(tag: String) {
        val detail = _screen.value as? Screen.Detail ?: return
        val cleaned = normalizeTagToken(tag)
        if (cleaned.isEmpty()) return
        _screen.value = Screen.Browse.Search(SearchReturn(detail, _search.value))
        if (_tagCatalog.value == null) loadTagCatalog()
        startSearch(
            SearchTerm.forTags(
                tags = listOf(cleaned),
                matchMode = _search.value.tagMatchMode,
                sortOrder = _search.value.sortOrder,
                timeRange = _search.value.timeRange,
            ),
        )
    }

    fun searchAuthor(author: String) {
        val detail = _screen.value as? Screen.Detail ?: return
        val cleaned = author.trim()
        if (cleaned.isEmpty()) return
        _screen.value = Screen.Browse.Search(SearchReturn(detail, _search.value))
        startSearch(SearchTerm.forAuthor(cleaned, _search.value.sortOrder, _search.value.timeRange))
    }

    fun startSearch(term: SearchTerm) {
        val currentSort = term.sortOrder
        val currentTime = term.timeRange
        if (term.mode == SearchMode.Tag) {
            val tags = term.normalizedTags
            if (tags.isEmpty()) return
            val excluded = term.normalizedExcludedTags
            if (_tagCatalog.value == null) loadTagCatalog()
            val normalized = SearchTerm.forTags(tags, term.tagMatchMode, excluded, currentSort, currentTime)
            _search.value = SearchState(
                draft = "",
                submitted = normalized.text,
                mode = SearchMode.Tag,
                selectedTags = tags,
                excludedTags = excluded,
                submittedTags = tags,
                submittedExcludedTags = excluded,
                tagMatchMode = normalized.tagMatchMode,
                sortOrder = currentSort,
                timeRange = currentTime,
            )
            updateSearchHistory { library.recordSearch(normalized) }
            searchPage(normalized, page = 1, recallPlan = null, seenIds = emptySet())
            return
        }
        val text = term.text.trim()
        if (text.isEmpty()) return
        if (term.mode == SearchMode.Author) {
            val normalized = SearchTerm.forAuthor(text, currentSort, currentTime)
            _search.value = SearchState(
                draft = text,
                submitted = text,
                mode = SearchMode.Author,
                tagMatchMode = _search.value.tagMatchMode,
                sortOrder = currentSort,
                timeRange = currentTime,
            )
            updateSearchHistory { library.recordSearch(normalized) }
            searchPage(normalized, page = 1, recallPlan = null, seenIds = emptySet())
            return
        }
        val link = parseJmLink(text)
        if (link != null) {
            searchJob?.cancel()
            _search.value = SearchState(
                draft = "JM${link.id}",
                mode = SearchMode.Keyword,
                tagMatchMode = _search.value.tagMatchMode,
                sortOrder = currentSort,
                timeRange = currentTime,
            )
            openJmLink(link)
            return
        }
        if (looksLikeWebLink(text)) {
            searchJob?.cancel()
            _search.value = SearchState(
                draft = text,
                submitted = text,
                mode = SearchMode.Keyword,
                tagMatchMode = _search.value.tagMatchMode,
                sortOrder = currentSort,
                timeRange = currentTime,
                error = "未识别到 JM 漫画链接",
            )
            return
        }
        val normalized = SearchTerm(text = text, mode = SearchMode.Keyword, sortOrder = currentSort, timeRange = currentTime)
        _search.value = SearchState(
            draft = text,
            submitted = text,
            mode = SearchMode.Keyword,
            tagMatchMode = _search.value.tagMatchMode,
            sortOrder = currentSort,
            timeRange = currentTime,
        )
        updateSearchHistory { library.recordSearch(normalized) }
        searchPage(normalized, page = 1, recallPlan = null, seenIds = emptySet())
    }

    fun clearSearchHistory() = updateSearchHistory(library::clearSearches)

    fun setOfflineFilter(filter: OfflineLibraryFilter) { _offlineFilter.value = filter }

    fun setOfflineOrder(order: OfflineLibraryOrder) {
        viewModelScope.launch {
            try {
                library.setOfflineOrder(order)
            } catch (_: IOException) {
                _messages.tryEmit("暂时无法保存离线库排序")
            }
        }
    }

    private fun updateSearchHistory(write: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                write()
            } catch (_: IOException) {
                Log.w("JMapp", "Search history could not be saved")
            }
        }
    }

    fun nextPage() {
        val current = _search.value
        val term = current.submittedTerm() ?: return
        val page = current.nextPage ?: return
        if (!current.loading) {
            searchPage(
                term = term,
                page = page,
                recallPlan = current.recallPlan,
                seenIds = current.entries.mapTo(mutableSetOf(), ComicSummary::id),
            )
        }
    }

    fun retrySearch() {
        val current = _search.value
        val term = current.submittedTerm() ?: return
        if (!current.loading) {
            searchPage(
                term = term,
                page = current.nextPage ?: 1,
                recallPlan = current.recallPlan,
                seenIds = current.entries.mapTo(mutableSetOf(), ComicSummary::id),
            )
        }
    }

    private fun SearchState.submittedTerm(): SearchTerm? = when (mode) {
        SearchMode.Keyword -> submitted?.let { SearchTerm(it, SearchMode.Keyword, sortOrder = sortOrder, timeRange = timeRange) }
        SearchMode.Author -> submitted?.let { SearchTerm.forAuthor(it, sortOrder, timeRange) }
        SearchMode.Tag -> submittedTags.takeIf { it.isNotEmpty() }?.let {
            SearchTerm.forTags(it, tagMatchMode, submittedExcludedTags, sortOrder, timeRange)
        }
    }

    private fun searchPage(term: SearchTerm, page: Int, recallPlan: TagRecallPlan?, seenIds: Set<String>) {
        if (term.mode == SearchMode.Keyword && looksLikeWebLink(term.text)) return
        searchJob?.cancel()
        _search.update { it.copy(loading = true, error = null, scanProgress = null) }
        val globalBlocked = blockedTags.value
        searchJob = viewModelScope.launch {
            request(
                load = {
                    source.search(
                        term = term,
                        page = page,
                        recallPlan = recallPlan,
                        seenIds = seenIds,
                        globalBlockedTags = globalBlocked,
                        onTagProgress = { progress ->
                            _search.update { it.copy(scanProgress = progress) }
                        },
                    )
                },
                success = { result ->
                    _search.update {
                        it.copy(
                            entries = (it.entries + result.entries).distinctBy(ComicSummary::id),
                            nextPage = result.nextPage ?: (page + 1).takeIf { result.hasNext },
                            recallPlan = result.recallPlan ?: it.recallPlan,
                            scannedPages = it.scannedPages + result.scannedPages,
                            scanProgress = null,
                            loading = false,
                        )
                    }
                },
                failure = { message -> _search.update { it.copy(loading = false, scanProgress = null, error = message) } },
            )
        }
    }

    fun openJmLink(link: JmLink) {
        showDetail(link.id, openChapterId = link.id.takeIf { link.isChapter }, resolveSharedChapter = link.isChapter)
    }

    fun showDetail(
        id: String,
        continueWhenReady: Boolean = false,
        openChapterId: String? = null,
        resolveSharedChapter: Boolean = false,
    ) {
        val origin = when (val current = _screen.value) {
            is Screen.Browse -> current
            is Screen.Detail -> current.origin
            is Screen.Reader -> when (val previous = current.returnTo) {
                is Screen.Detail -> previous.origin
                is Screen.Browse -> previous
                is Screen.Reader -> Screen.Browse.Main
            }
        }
        loadDetail(Screen.Detail(id, origin, continueWhenReady, openChapterId, resolveSharedChapter))
    }

    private fun loadDetail(destination: Screen.Detail) {
        detailJob?.cancel()
        _detail.value = LoadState.Loading
        if (_comicReading.value.comicId != destination.id) _comicReading.value = ComicReading(destination.id)
        _screen.value = destination
        detailJob = viewModelScope.launch {
            request(
                load = {
                    val comicId = if (destination.resolveSharedChapter) {
                        offline.state.value.saved.firstOrNull { it.chapter.id == destination.id }?.key?.comicId
                            ?: source.albumIdForChapter(destination.id)
                    } else destination.id
                    val comic = detailWithDownloads(comicId, destination.openChapterId != null)
                    Triple(destination.copy(id = comic.summary.id, resolveSharedChapter = false), comic, readSavedComic(comic.summary.id))
                },
                success = { (resolved, comic, saved) ->
                    _comicReading.update { open ->
                        if (open.comicId != saved.comicId) saved else saved.copy(
                            lastChapterId = open.lastChapterId ?: saved.lastChapterId,
                            chapters = saved.chapters + open.chapters,
                            lastChapterTitle = open.lastChapterTitle.ifBlank { saved.lastChapterTitle },
                        )
                    }
                    _screen.value = resolved
                    _detail.value = LoadState.Ready(comic)
                    val requested = when {
                        destination.openChapterId != null -> comic.chapters.firstOrNull { it.id == destination.openChapterId }
                        destination.continueWhenReady -> comic.continueChapter(_comicReading.value)
                        else -> null
                    }
                    requested?.let { showReader(comic, it) }
                },
                failure = { _detail.value = LoadState.Failed(it) },
            )
        }
    }

    private suspend fun detailWithDownloads(id: String, fresh: Boolean): ComicDetail =
        try {
            if (fresh) source.updatedDetail(id) else source.detail(id)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            offline.savedComic(id) ?: throw error
        }

    fun openDownload(download: OfflineChapter) {
        val folder = _screen.value as? Screen.Browse.DownloadFolder ?: return
        if (folder.comic.id != download.key.comicId) return
        openOffline(folder, folder.comic) { available, _ ->
            available.chapters.firstOrNull { it.key == download.key }
        }
    }

    fun resumeDownload(comic: ComicSummary) {
        val current = _screen.value
        if (current != Screen.Browse.Downloads && (current as? Screen.Browse.DownloadFolder)?.comic?.id != comic.id) return
        openOffline(current, comic) { available, reading -> available.resumeChapter(reading) }
    }

    private fun openOffline(
        origin: Screen,
        summary: ComicSummary,
        select: (OfflineComic, ComicReading) -> OfflineChapter?,
    ) {
        detailJob?.cancel()
        detailJob = viewModelScope.launch {
            val reading = readSavedComic(summary.id)
            if (_screen.value != origin) return@launch
            _comicReading.value = reading
            val chapters = offline.state.value.saved.filter { it.key.comicId == summary.id }
            val newest = chapters.firstOrNull() ?: return@launch
            val picked = select(OfflineComic(newest.comic, chapters), reading)
            if (picked != null) {
                val comic = newest.comic.takeIf { it.chapters.any { chapter -> chapter.id == picked.chapter.id } } ?: picked.comic
                showReader(comic, picked.chapter)
            } else if (origin == Screen.Browse.Downloads) showDownloadFolder(summary)
        }
    }

    fun showReader(comic: ComicDetail, chapter: Chapter, startAt: ReadingPosition? = null) {
        if (comic.needsPurchase) return
        val returnTo = when (val current = _screen.value) {
            is Screen.Detail -> current.copy(continueWhenReady = false, openChapterId = null)
            is Screen.Reader -> current.returnTo
            is Screen.Browse.DownloadFolder -> current
            Screen.Browse.Downloads -> current
            is Screen.Browse -> return
        }
        val previous = _comicReading.value.takeIf { it.comicId == comic.summary.id }?.chapters?.get(chapter.id)
        val destination = Screen.Reader(comic, chapter, startAt ?: previous?.position ?: ReadingPosition(), returnTo)
        if (destination.offlineOnly && offline.state.value.saved.none { it.key == OfflineKey(comic.summary.id, chapter.id) }) return
        loadChapter(destination)
        _screen.value = destination
    }

    fun loadChapter(destination: Screen.Reader) {
        chapterJob?.cancel()
        val key = OfflineKey(destination.comic.summary.id, destination.chapter.id)
        val prefetched = prefetchedChapter?.takeIf { it.key == key && it.expiresAt > SystemClock.elapsedRealtime() }
        prefetchedChapter = null
        _pages.value = LoadState.Loading
        chapterJob = viewModelScope.launch {
            request(
                load = {
                    offline.pages(key) ?: run {
                        if (destination.offlineOnly) throw SourceException("这一章尚未下载")
                        prefetched?.pages ?: source.pages(destination.chapter.id)
                    }
                },
                success = { _pages.value = LoadState.Ready(it) },
                failure = { _pages.value = LoadState.Failed(it) },
            )
        }
    }

    suspend fun prefetchNextChapter(destination: Screen.Reader, next: Chapter, widthPixels: Int) {
        if (destination.offlineOnly || _screen.value !== destination || !canPrefetchChapter.value) return
        val key = OfflineKey(destination.comic.summary.id, next.id)
        if (downloads.value.saved.any { it.key == key }) return
        val cached = prefetchedChapter?.takeIf { it.key == key && it.expiresAt > SystemClock.elapsedRealtime() }
        val pages = cached?.pages ?: source.pages(next.id)
        currentCoroutineContext().ensureActive()
        if (_screen.value !== destination || !canPrefetchChapter.value || pages.isEmpty()) return
        prefetchedChapter = cached ?: PrefetchedChapter(key, pages, SystemClock.elapsedRealtime() + 120_000L)
        pages.first().preload?.invoke(widthPixels)
    }

    fun savePosition(comic: ComicSummary, chapter: Chapter, reading: ChapterReading) {
        val open = _comicReading.value.takeIf { it.comicId == comic.id }
        val previous = open?.chapters?.get(chapter.id)
        val mark = reading.copy(finished = reading.finished || previous?.finished == true)
        // A disposed chapter can report its final position after a different chapter opens.
        val updateRecent = when (val screen = _screen.value) {
            is Screen.Detail -> screen.id == comic.id
            is Screen.Reader -> screen.comic.summary.id == comic.id && screen.chapter.id == chapter.id
            is Screen.Browse.DownloadFolder -> screen.comic.id == comic.id
            Screen.Browse.Downloads -> open != null
            is Screen.Browse -> false
        }
        val alreadyLatest = open?.lastChapterId == chapter.id && recent.value.firstOrNull()?.comic?.id == comic.id
        if (mark == previous && (!updateRecent || alreadyLatest) && _saveMessage.value == null) return
        if (open != null) {
            _comicReading.value = open.copy(
                lastChapterId = if (updateRecent) chapter.id else open.lastChapterId ?: chapter.id,
                chapters = open.chapters + (chapter.id to mark),
                lastChapterTitle = if (updateRecent || open.lastChapterId == null) chapter.title else open.lastChapterTitle,
            )
        }
        writeReading { history.record(ReadingProgress(comic, chapter, mark.position, mark.finished), updateRecent) }
    }

    fun markChapter(comic: ComicDetail, chapter: Chapter, finished: Boolean) {
        if (_comicReading.value.comicId != comic.summary.id || chapter !in comic.chapters) return
        _comicReading.update { it.withChapterMark(chapter, finished) }
        writeReading { history.markChapter(comic, chapter, finished) }
    }

    private fun writeReading(write: suspend () -> Unit) {
        readingOperations.trySend {
            try {
                write()
                _saveMessage.value = null
            } catch (_: IOException) {
                _saveMessage.value = "阅读进度暂时无法保存"
            }
        }
    }

    private suspend fun readSavedComic(id: String): ComicReading = afterReadingWrites { history.readComic(id) }

    // Resume and backup reads both need to see the chapter marks already queued for writing.
    private suspend fun <T> afterReadingWrites(work: suspend () -> T): T {
        val result = CompletableDeferred<Result<T>>()
        readingOperations.send { result.complete(runCatching { work() }) }
        return result.await().getOrThrow()
    }

    fun goBack() {
        when (val destination = _screen.value) {
            is Screen.Reader -> {
                chapterJob?.cancel()
                prefetchedChapter = null
                _screen.value = destination.returnTo
            }
            is Screen.Detail -> {
                detailJob?.cancel()
                _screen.value = destination.origin
            }
            is Screen.Browse.Search -> {
                val previous = destination.returnTo
                if (previous == null) {
                    _screen.value = Screen.Browse.Main
                } else {
                    searchJob?.cancel()
                    _search.value = previous.search.copy(loading = false)
                    loadDetail(previous.detail.copy(continueWhenReady = false))
                }
            }
            is Screen.Browse.DownloadFolder -> {
                detailJob?.cancel()
                _screen.value = Screen.Browse.Downloads
            }
            Screen.Browse.Downloads -> {
                detailJob?.cancel()
                _screen.value = Screen.Browse.Main
            }
            Screen.Browse.History, Screen.Browse.Favorites, Screen.Browse.FollowUpdates, Screen.Browse.About ->
                _screen.value = Screen.Browse.Main
            Screen.Browse.Main -> Unit
        }
    }

    private suspend fun <T> request(
        load: suspend () -> T,
        success: (T) -> Unit,
        failure: (String) -> Unit,
    ) {
        try {
            success(load())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("JMapp", "Data request failed (${e.javaClass.simpleName})")
            failure(e.sourceMessage())
        }
    }
}
