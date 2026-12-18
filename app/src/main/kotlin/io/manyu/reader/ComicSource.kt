
package io.manyu.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import io.github.jukomu.jmcomic.api.enums.Category
import io.github.jukomu.jmcomic.api.enums.ClientType
import io.github.jukomu.jmcomic.api.enums.ForumMode
import io.github.jukomu.jmcomic.api.enums.OrderBy
import io.github.jukomu.jmcomic.api.enums.SearchMainTag
import io.github.jukomu.jmcomic.api.exception.JmComicException
import io.github.jukomu.jmcomic.api.exception.ParseResponseException
import io.github.jukomu.jmcomic.api.exception.ResourceNotFoundException
import io.github.jukomu.jmcomic.api.exception.ResponseException
import io.github.jukomu.jmcomic.api.model.ForumQuery
import io.github.jukomu.jmcomic.api.model.JmAlbum
import io.github.jukomu.jmcomic.api.model.JmAlbumMeta
import io.github.jukomu.jmcomic.api.model.JmImage
import io.github.jukomu.jmcomic.api.model.SearchQuery
import io.github.jukomu.jmcomic.core.JmComic
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient
import io.github.jukomu.jmcomic.core.config.JmConfiguration
import io.github.jukomu.jmcomic.core.constant.JmConstants
import io.github.jukomu.jmcomic.core.net.OkHttpBuilder
import okhttp3.CookieJar
import okhttp3.Interceptor
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
import java.net.URI
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal interface ComicSource {
    suspend fun recommendations(): List<ComicSummary>
    suspend fun weeklyPicks(issueId: String? = null): WeeklyPicksData
    suspend fun serializationComics(page: Int): SearchPage
    suspend fun promoteSections(): List<PromoteSection>
    suspend fun categories(): List<ComicCategory>
    suspend fun tagCatalog(): List<TagGroup>
    suspend fun categoryComics(
        category: ComicCategory,
        page: Int,
        sortOrder: ComicSortOrder = ComicSortOrder.Latest,
        timeRange: ComicTimeRange = ComicTimeRange.All,
    ): SearchPage
    suspend fun search(
        term: SearchTerm,
        page: Int,
        recallPlan: TagRecallPlan? = null,
        seenIds: Set<String> = emptySet(),
        globalBlockedTags: List<String> = emptyList(),
        onTagProgress: ((TagScanProgress) -> Unit)? = null,
    ): SearchPage
    suspend fun detail(id: String): ComicDetail
    suspend fun pages(chapterId: String): List<MangaPage>
    suspend fun inspectDomains(reprobe: Boolean = false): List<DomainNode>
    suspend fun selectDomain(host: String?)
}

internal open class SourceException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal class JmComicSource(
    private val diskCache: ReaderDiskCache,
    private val account: AccountSource,
    private val privateReading: () -> Boolean = { false },
    private val privateSearch: () -> Boolean = { false },
) : ComicSource {
    private class ChapterRoute(val host: String? = null) {
        val answered = mutableSetOf<String>()
    }

    private val clientLock = Mutex()
    @Volatile
    private var currentClient: JmApiClient? = null
    @Volatile
    private var preferredHost: String? = null
    @Volatile
    private var lastServingHost: String? = null
    private val imageSlots = Semaphore(3)
    private val metadataSlots = Semaphore(3)
    private val imagePriority = ImageRequestPriority()
    private val imageLocks = Array(16) { Mutex() }
    private val chapterImages = ChapterImages()
    private val detailCache = SourceCache<String, ComicDetail>(96, 120_000L)
    private val searches = SourceCache<Pair<SearchTerm, Int>, SearchPage>(32, 60_000L)
    private val routeLatencies = SourceCache<Unit, Map<String, Int>>(1, 20_000L)
    private val routeHealth = RouteHealth()
    private val monitorRoutes = Interceptor { chain ->
        val request = chain.request()
        val host = request.url.host
        if (request.method != "GET" || currentClient == null) return@Interceptor chain.proceed(request)
        // The SDK rotates its own known hosts on IOException, HTTP 403 and 5xx. Treat a
        // public GET that times out upstream the same way. Never replay an account write.
        try {
            chain.proceed(request).also { response ->
                if (response.code == 408 && preferredHost == null) {
                    response.close()
                    throw SocketTimeoutException("HTTP 408")
                }
                if (response.isSuccessful) lastServingHost = host
                recordRoute(host, response.code == 403 || response.code in 500..599)
            }
        } catch (error: IOException) {
            if (!chain.call().isCanceled()) recordRoute(host, true)
            throw error
        }
    }

    // Evict stale pooled connections on repeated errors. Calling useDomain here would
    // pin the next host, disabling the SDK's automatic failover on subsequent requests.
    private fun recordRoute(host: String, failed: Boolean) {
        if (preferredHost != null || !routeHealth.record(host, failed, android.os.SystemClock.elapsedRealtime())) return
        currentClient?.recoverNetwork()
    }
    // JmApiClient executes these calls synchronously on the caller's IO thread.
    // https://square.github.io/okhttp/features/interceptors/
    private val chapterRoute = ThreadLocal<ChapterRoute>()
    private val chapterRouting = Interceptor { chain ->
        val route = chapterRoute.get()
        val request = chain.request()
        val endpoint = request.url.pathSegments.singleOrNull()
        if (route == null || endpoint !in chapterEndpoints) {
            chain.proceed(request)
        } else {
            val routed = route.host?.let { host ->
                request.newBuilder().url(request.url.newBuilder().host(host).build()).build()
            } ?: request
            chain.proceed(routed).also {
                if (endpoint != JmConstants.API_CHAPTER_VIEW_TEMPLATE) route.answered.add(it.request.url.host)
            }
        }
    }
    private val images = object : LruCache<String, Bitmap>(imageMemoryBudget(Runtime.getRuntime().maxMemory())) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val albumTagsCache = SourceCache<String, List<String>>(2048, Long.MAX_VALUE)
    private var imageGeneration = 0L
    private val numberQuery = Regex("^(?:JM\\s*)?([0-9]+)$", RegexOption.IGNORE_CASE)

    // The app owns all public metadata caches. Use one uncached client, so opening the
    // first chapter reuses discovery, connection pooling and host health from the catalog.
    private suspend fun client(): JmApiClient = clientLock.withLock {
        currentClient ?: newJmClient(cacheAlbums = false, routing = chapterRouting, interceptor = monitorRoutes)
            .also { api ->
                // Keep every discovered host available when returning to automatic selection.
                preferredHost?.let { host ->
                    if (runCatching { api.useDomain(host) }.isFailure) preferredHost = null
                }
                currentClient = api
            }
    }

    // https://jmcomic-api-java.readthedocs.io/zh-cn/latest/features/discovery/
    override suspend fun recommendations(): List<ComicSummary> = withContext(Dispatchers.IO) {
        val api = client()
        api.getRandomRecommend().orEmpty()
            .ifEmpty { api.getLatest(1).content().orEmpty() }
            .map { it.summary(api) }.filter { it.id.isNotBlank() }.distinctBy(ComicSummary::id)
    }

    override suspend fun weeklyPicks(issueId: String?): WeeklyPicksData = withContext(Dispatchers.IO) {
        val api = client()
        val list = api.getWeeklyPicksList()
        val issues = list.categories().orEmpty().mapNotNull { cat ->
            val id = cat.id().orEmpty().trim()
            val title = cat.title().orEmpty().trim()
            if (id.isEmpty() || title.isEmpty()) return@mapNotNull null
            WeeklyPickIssue(id, title, cat.time().orEmpty().trim())
        }
        val targetId = issueId?.takeIf { wanted -> issues.any { it.id == wanted } } ?: issues.firstOrNull()?.id
        val comics = if (targetId != null) {
            api.getWeeklyPicksDetail(targetId).list().orEmpty()
                .map { it.summary(api) }
                .filter { it.id.isNotBlank() }
                .distinctBy(ComicSummary::id)
        } else {
            emptyList()
        }
        WeeklyPicksData(issues = issues, selectedIssueId = targetId, comics = comics)
    }

    override suspend fun serializationComics(page: Int): SearchPage = withContext(Dispatchers.IO) {
        val api = client()
        val result = api.getSerialization(page)
        SearchPage(
            entries = result.content().orEmpty().map { it.summary(api) }.filter { it.id.isNotBlank() }.distinctBy(ComicSummary::id),
            hasNext = page < result.totalPages(),
            nextPage = (page + 1).takeIf { page < result.totalPages() },
        )
    }

    override suspend fun promoteSections(): List<PromoteSection> = withContext(Dispatchers.IO) {
        val api = client()
        val categories = api.getPromote().orEmpty()
        categories.mapNotNull { section ->
            val id = section.id().orEmpty().trim()
            val title = section.title().orEmpty().trim()
            if (title.isEmpty()) return@mapNotNull null
            val rawContent = section.content().orEmpty()
            val comics = rawContent.mapNotNull { item ->
                val comicId = item["id"]?.toString()?.trim().orEmpty()
                if (comicId.isEmpty()) return@mapNotNull null
                val name = item["name"]?.toString()?.trim().orEmpty().ifBlank { "JM$comicId" }
                val author = item["author"]?.toString()?.trim().orEmpty()
                val image = item["image"]?.toString()?.trim()
                ComicSummary(
                    id = comicId,
                    title = name,
                    author = author,
                    cover = api.coverImage(comicId, image),
                )
            }.distinctBy(ComicSummary::id).ifEmpty {
                runCatching {
                    api.getPromoteList(section, 1).content().orEmpty()
                        .map { it.summary(api) }
                        .filter { it.id.isNotBlank() }
                        .distinctBy(ComicSummary::id)
                }.getOrDefault(emptyList())
            }
            if (comics.isEmpty()) return@mapNotNull null
            PromoteSection(id.ifEmpty { title }, title, comics)
        }
    }

    override suspend fun inspectDomains(reprobe: Boolean): List<DomainNode> = withContext(Dispatchers.IO) {
        val api = client()
        val latencies = routeLatencies.get(Unit, fresh = reprobe) {
            if (reprobe) {
                try {
                    api.reprobeDomains()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // Keep the previous latency results when the network is temporarily unavailable.
                    android.util.Log.w("Manyu", "Could not refresh domain latencies")
                }
            }
            runCatching { api.domainLatency }.getOrDefault(emptyMap())
        }
        val states = runCatching { api.domainStates }.getOrDefault(emptyMap())
        val used = api.usedDomain ?: lastServingHost?.takeIf { it in states || it in latencies }
        val hosts = (states.keys + latencies.keys + listOfNotNull(used, preferredHost))
            .filter(String::isNotBlank)
            .distinct()
        hosts.map { host ->
            domainStatus(host, latencies[host], states[host], (used ?: preferredHost) == host)
        }.sortedWith(
            compareByDescending<DomainNode> { it.active }
                .thenByDescending { it.reachable }
                .thenBy { it.latencyMs ?: Int.MAX_VALUE }
                .thenBy { it.host },
        )
    }

    override suspend fun selectDomain(host: String?) = withContext(Dispatchers.IO) {
        val cleaned = host?.trim()?.takeIf(String::isNotEmpty)
        clientLock.withLock {
            if (cleaned == preferredHost) return@withLock
            val api = currentClient
            if (cleaned == null) api?.useAutoDomain() else api?.useDomain(cleaned)
            preferredHost = cleaned
            lastServingHost = null
            clearDetails()
            clearSearches()
        }
    }

    override suspend fun categories(): List<ComicCategory> = withContext(Dispatchers.IO) {
        val categories = client().getCategoriesList().categories().orEmpty().mapNotNull { item ->
            val all = item.id() == "0"
            val code = if (all) Category.ALL.value else item.slug().orEmpty()
            if (code.isBlank() || (!all && item.name().isNullOrBlank())) return@mapNotNull null
            ComicCategory(item.id(), if (all) "全部" else item.name(), code, item.type() == "search")
        }.distinctBy(ComicCategory::id)
        if (categories.isEmpty()) throw SourceException("图源没有返回分类")
        categories
    }

    override suspend fun tagCatalog(): List<TagGroup> = withContext(Dispatchers.IO) {
        val api = client()
        val groups = mutableListOf<TagGroup>()
        val hot = runCatching { api.getHotTags().orEmpty() }.getOrDefault(emptyList())
            .map(::normalizeTagToken)
            .filter(String::isNotBlank)
            .distinctBy(::canonicalTagKey)
        if (hot.isNotEmpty()) {
            groups += TagGroup("热门标签", hot)
        }
        val blocks = runCatching { api.getCategoriesList().blocks().orEmpty() }.getOrDefault(emptyList())
        for (block in blocks) {
            val title = block.title().orEmpty().trim()
            val tags = block.content().orEmpty()
                .map(::normalizeTagToken)
                .filter(String::isNotBlank)
                .distinctBy(::canonicalTagKey)
            if (title.isNotBlank() && tags.isNotEmpty()) {
                groups += TagGroup(title, tags)
            }
        }
        if (groups.isEmpty()) throw SourceException("图源暂时没有返回标签列表，可直接手动输入标签")
        groups
    }

    override suspend fun categoryComics(
        category: ComicCategory,
        page: Int,
        sortOrder: ComicSortOrder,
        timeRange: ComicTimeRange,
    ): SearchPage =
        withContext(Dispatchers.IO) {
            val api = client()
            val query = SearchQuery.Builder()
                .page(page)
                .orderBy(sortOrder.apiValue)
                .time(timeRange.apiValue)
            val filter = Category.values().firstOrNull { it.value == category.code }
            val result = if (filter != null) {
                api.getCategories(query.category(filter).build())
            } else if (category.searchBySlug) {
                api.search(query.text(category.code).build())
            } else {
                throw SourceException("暂时无法筛选这个分类")
            }
            SearchPage(
                entries = result.content().orEmpty().map { it.summary(api) }.filter { it.id.isNotBlank() },
                hasNext = page < result.totalPages(),
            )
        }

    override suspend fun search(
        term: SearchTerm,
        page: Int,
        recallPlan: TagRecallPlan?,
        seenIds: Set<String>,
        globalBlockedTags: List<String>,
        onTagProgress: ((TagScanProgress) -> Unit)?,
    ): SearchPage {
        // Tag scanning depends on the live cursor and previously seen IDs.
        if (term.mode == SearchMode.Tag || privateSearch()) {
            return querySearch(term, page, recallPlan, seenIds, globalBlockedTags, onTagProgress)
        }
        return searches.get(term to page) {
            querySearch(term, page, recallPlan, seenIds, globalBlockedTags, onTagProgress)
        }
    }

    private suspend fun querySearch(
        term: SearchTerm,
        page: Int,
        recallPlan: TagRecallPlan?,
        seenIds: Set<String>,
        globalBlockedTags: List<String>,
        onTagProgress: ((TagScanProgress) -> Unit)?,
    ): SearchPage =
        withContext(Dispatchers.IO) {
            val tagVersion = if (!privateSearch()) albumTagsCache.version() else null
            val api = client()
            val allExcluded = mergeTagLists(term.normalizedExcludedTags, globalBlockedTags)
            if (term.mode == SearchMode.Tag) {
                val requiredTags = term.normalizedTags
                if (requiredTags.isEmpty()) {
                    return@withContext SearchPage(emptyList(), false)
                }
                return@withContext scanMatchingTagPages(
                    requiredTags = requiredTags,
                    matchMode = term.tagMatchMode,
                    startPage = page,
                    excludedTags = allExcluded,
                    preferredPlan = recallPlan,
                    alreadySeenIds = seenIds,
                    onProgress = onTagProgress,
                    fetchPage = { plan, rawPage ->
                        val response = api.search(
                            SearchQuery.Builder()
                                .text(plan.queryText)
                                .mainTag(plan.mainTag)
                                .orderBy(term.sortOrder.apiValue)
                                .time(term.timeRange.apiValue)
                                .page(rawPage)
                                .build(),
                        )
                        val candidates = response.content().orEmpty().map { meta ->
                            val inline = meta.tags().orEmpty().filter(String::isNotBlank)
                            if (tagVersion != null && inline.isNotEmpty() && !meta.id().isNullOrBlank() && !privateSearch()) {
                                albumTagsCache.putIfCurrent(meta.id(), inline, tagVersion)
                            }
                            RawTagCandidate(meta.summary(api), inline)
                        }
                        RawTagSearchPage(
                            candidates = candidates,
                            hasNext = rawPage < response.totalPages(),
                        )
                    },
                    fetchAlbumTags = { albumId ->
                        albumTagsCache.cached(albumId) ?: detail(albumId).tags
                    },
                )
            }
            if (term.mode == SearchMode.Author) {
                val response = api.search(
                    SearchQuery.Builder()
                        .text(term.text)
                        .mainTag(SearchMainTag.AUTHOR)
                        .orderBy(term.sortOrder.apiValue)
                        .time(term.timeRange.apiValue)
                        .page(page)
                        .build(),
                )
                return@withContext SearchPage(
                    entries = response.content().orEmpty().map { it.summary(api) },
                    hasNext = page < response.totalPages(),
                )
            }
            val id = numberQuery.matchEntire(term.text)?.groupValues?.get(1)
            if (id != null) {
                return@withContext SearchPage(listOf(detail(id).summary), false)
            }
            val query = SearchQuery.Builder()
                .text(term.text)
                .orderBy(term.sortOrder.apiValue)
                .time(term.timeRange.apiValue)
                .page(page)
            val response = api.search(query.build())
            SearchPage(
                entries = response.content().orEmpty().map { it.summary(api) },
                hasNext = page < response.totalPages(),
            )
        }

    override suspend fun detail(id: String): ComicDetail = loadDetail(id, fresh = false)

    suspend fun updatedDetail(id: String): ComicDetail = loadDetail(id, fresh = true)

    // v1.1.13 only populates total_page on comic_read. Read manifests, never image bytes.
    suspend fun searchDetail(id: String, loadPages: Boolean, loadUpdate: Boolean): ComicDetail =
        withContext(Dispatchers.IO) {
            metadataSlots.withPermit {
                val detail = detail(id)
                val needTotal = loadPages && detail.pageCount == null
                if (!needTotal && !loadUpdate) return@withPermit detail
                val api = client()
                var count: Int? = if (needTotal) 0 else detail.pageCount
                var updated = detail.updatedAt
                for (chapter in detail.chapters.asReversed()) {
                    currentCoroutineContext().ensureActive()
                    val manifest = try {
                        api.getComicRead(chapter.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (needTotal) count = null
                        break
                    }
                    if (chapter == detail.chapters.last() && loadUpdate) {
                        updated = jmTimeMillis(manifest.addTime()) ?: updated
                    }
                    if (!needTotal) break
                    val pages = manifest.pageCount().takeIf { it > 0 } ?: manifest.images().orEmpty().size
                    if (pages <= 0) {
                        count = null
                        break
                    }
                    count = count?.plus(pages)
                }
                detail.copy(pageCount = count, updatedAt = updated)
            }
        }

    // https://jmcomic-api-java.readthedocs.io/zh-cn/latest/features/comment/
    suspend fun comments(albumId: String, page: Int = 1): CommentsPage = withContext(Dispatchers.IO) {
        val query = ForumQuery.album(albumId).mode(ForumMode.ALL).page(page).build()
        val result = try {
            client().getComments(query)
        } catch (error: Exception) {
            if (error is CancellationException || !error.requiresLogin()) throw error
            account.readWithAccount { it.getComments(query) } ?: throw SourceException("请先登录 JM 账号查看评论", error)
        }
        result.asCommentsPage(page)
    }

    private suspend fun loadDetail(id: String, fresh: Boolean): ComicDetail {
        if (privateReading() || privateSearch()) return queryDetail(id)
        return detailCache.get(id, fresh) { queryDetail(id) }
    }

    private suspend fun queryDetail(id: String): ComicDetail = withContext(Dispatchers.IO) {
        val tagVersion = if (!privateReading() && !privateSearch()) albumTagsCache.version() else null
        val api = client()
        val album = api.getAlbum(id)
        val tags = album.tags().orEmpty().filter { it.isNotBlank() }
        if (tagVersion != null && !privateReading() && !privateSearch()) {
            albumTagsCache.putIfCurrent(album.id(), tags, tagVersion)
        }
        val chapters = album.orderedChapters()
        val published = jmTimeMillis(album.addTime())
        ComicDetail(
            summary = album.summary(api),
            description = album.description().orEmpty().trim(),
            tags = tags,
            chapters = chapters,
            needsPurchase = album.price()?.toBigDecimalOrNull()?.signum() == 1,
            commentCount = album.commentCount().takeIf { it >= 0 },
            pageCount = album.pageCount().takeIf { it > 0 },
            publishedAt = published,
            updatedAt = published.takeIf { chapters.size == 1 },
            completed = completionFromTags(tags),
            related = album.relatedAlbums().orEmpty().map { it.summary(api) }
                .filter { it.id.isNotBlank() && it.id != album.id() }.distinctBy(ComicSummary::id),
            works = album.works().orEmpty().map { it.trim() }.filter(String::isNotEmpty).distinct(),
        )
    }

    override suspend fun pages(chapterId: String): List<MangaPage> = withContext(Dispatchers.IO) {
        val cacheAllowed = !privateReading()
        chapterManifest(chapterId).map { image ->
            MangaPage(
                load = { width -> loadPage(image, width, visible = true, cacheAllowed = cacheAllowed) },
                preload = if (!cacheAllowed) null else { width -> loadPage(image, width, visible = false, cacheAllowed = true) },
            )
        }
    }

    // https://jmcomic-api-java.readthedocs.io/zh-cn/latest/features/comic/
    suspend fun albumIdForChapter(chapterId: String): String = withContext(Dispatchers.IO) {
        val photo = try {
            client().getPhoto(chapterId)
        } catch (error: Exception) {
            if (!error.requiresLogin()) throw error
            account.readWithAccount { it.getPhoto(chapterId) } ?: throw SourceException("这一章需要登录 JM 账号", error)
        }
        photo.albumId()?.takeIf { id ->
            id.length in 1..32 && id.all { it in '0'..'9' } && id.any { it != '0' }
        } ?: chapterId
    }

    suspend fun downloadPages(chapterId: String, onBytesRead: ((Long) -> Unit)? = null): List<DownloadPage> = withContext(Dispatchers.IO) {
        chapterManifest(chapterId).map { image ->
            val fetch: suspend () -> ByteArray = {
                withContext(Dispatchers.IO) {
                    val key = chapterImages.cacheKey(image)
                    diskCache.read(key) ?: imagePriority.background {
                        diskCache.read(key) ?: chapterImages.fetch(image, onBytesRead)
                    }
                }
            }
            val url = image.downloadUrl.toHttpUrlOrNull()
            val page = listOf(image.photoId(), image.scrambleId(), image.filename(), url?.encodedPath, url?.queryParameter("v"))
            DownloadPage(digest(page.joinToString("\n")), fetch)
        }
    }

    private suspend fun chapterManifest(chapterId: String): List<JmImage> {
        // The SDK also caches empty chapter responses. Each manifest lookup needs a fresh list.
        val guest = try {
            publicChapter(client(), chapterId)
        } catch (error: Exception) {
            if (!error.requiresLogin()) throw error
            Result.failure(error)
        }
        val pages = guest.getOrNull().orEmpty().ifEmpty {
            val memberPages = try {
                account.readWithAccount { it.readChapterImages(chapterId) }
            } catch (error: Exception) {
                if (error.requiresLogin()) throw SessionExpired(error)
                throw error
            }
            memberPages ?: run {
                val error = guest.exceptionOrNull()
                if (error is Exception && error.requiresLogin()) {
                    throw SourceException("这一章需要登录 JM 账号，请在个人中心登录后重试", error)
                }
                if (error != null) throw error
                emptyList()
            }
        }
        if (pages.isEmpty()) throw SourceException("图源暂未返回这一章的图片，请重试")
        return pages.sortedBy { it.sortOrder() }.map { it.resolveAddress() }
    }

    private fun publicChapter(api: JmApiClient, chapterId: String): Result<List<JmImage>> {
        val first = ChapterRoute()
        val pages = readOnRoute(api, chapterId, first)
        if (pages.isNotEmpty() || first.answered.isEmpty()) return Result.success(pages)
        val alternate = runCatching { api.domainStates }.getOrDefault(emptyMap()).entries
            .filter { (host, _) -> host !in first.answered }
            .minWithOrNull(compareBy({ it.value }, { it.key }))?.key
            ?: return Result.success(pages)
        return try {
            Result.success(readOnRoute(api, chapterId, ChapterRoute(alternate)))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    private fun readOnRoute(api: JmApiClient, chapterId: String, route: ChapterRoute): List<JmImage> {
        chapterRoute.set(route)
        try {
            return api.readChapterImages(chapterId)
        } finally {
            chapterRoute.remove()
        }
    }

    private suspend fun loadPage(image: JmImage, width: Int, visible: Boolean, cacheAllowed: Boolean): Bitmap =
        withContext(Dispatchers.IO) {
            val diskKey = chapterImages.cacheKey(image)
            val memoryKey = "$diskKey:$width"
            val lock = imageLocks[diskKey.hashCode() and imageLocks.lastIndex]
            val cache = cacheAllowed && !privateReading()
            val generation = diskCache.generation
            val memoryVersion = synchronized(images) { imageGeneration }
            images.get(memoryKey)?.let { return@withContext it }
            val load: suspend () -> Bitmap = {
                lock.withLock {
                    images.get(memoryKey) ?: imageSlots.withPermit {
                        val saved = (if (cache && !privateReading()) diskCache.read(diskKey) else null)?.let { bytes ->
                            try {
                                decodePage(bytes, width)
                            } catch (_: IOException) {
                                diskCache.remove(diskKey)
                                null
                            }
                        }
                        val bitmap = saved ?: run {
                            val bytes = chapterImages.fetch(image)
                            decodePage(bytes, width).also { if (cache && !privateReading()) diskCache.write(diskKey, bytes, generation) }
                        }
                        if (cache && !privateReading()) synchronized(images) {
                            if (diskCache.generation == generation && memoryVersion == imageGeneration) images.put(memoryKey, bitmap)
                        }
                        bitmap
                    }
                }
            }
            if (visible) imagePriority.visible(load) else imagePriority.background(load)
        }

    fun clearImageMemory() = synchronized(images) {
        imageGeneration++
        images.evictAll()
    }
    fun imageBytes() = images.size().toLong()
    fun detailCount() = detailCache.size()
    fun searchCount() = searches.size() + albumTagsCache.size()
    fun clearDetails() = detailCache.clear()
    fun clearSearches() {
        searches.clear()
        albumTagsCache.clear()
    }

    private companion object {
        val chapterEndpoints = setOf(JmConstants.API_COMIC_READ, JmConstants.API_CHAPTER, JmConstants.API_CHAPTER_VIEW_TEMPLATE)
    }
}

private fun JmApiClient.readChapterImages(chapterId: String): List<JmImage> {
    val readImages = try {
        getComicRead(chapterId).images().orEmpty()
    } catch (error: JmComicException) {
        val canUseChapter = error is ParseResponseException || error is ResourceNotFoundException ||
            (error is ResponseException && error.errorCode == 404)
        if (!canUseChapter) throw error
        emptyList()
    }
    if (readImages.isNotEmpty()) return readImages
    return try {
        getPhoto(chapterId).images().orEmpty()
    } catch (_: ResourceNotFoundException) {
        emptyList()
    } catch (error: ResponseException) {
        if (error.errorCode != 404) throw error
        emptyList()
    }
}

private fun JmAlbum.orderedChapters(): List<Chapter> = photoMetas().orEmpty()
    .filter { !it.id().isNullOrBlank() }.distinctBy { it.id() }.sortedBy { it.sortOrder() }
    .mapIndexed { index, chapter ->
        Chapter(chapter.id(), chapter.title().orEmpty().trim().ifBlank { "第 ${index + 1} 章" })
    }.ifEmpty { listOf(Chapter(id(), "全一章")) }

// https://jmcomic-api-java.readthedocs.io/zh-cn/latest/android/
internal fun newJmClient(
    sessionHost: String? = null,
    interceptor: Interceptor? = null,
    cacheAlbums: Boolean = true,
    cookieJar: CookieJar? = null,
    routing: Interceptor? = null,
): JmApiClient {
    val options = JmConfiguration.Builder()
        .clientType(ClientType.API)
        .timeout(Duration.ofSeconds(12))
        .imageTimeout(Duration.ofSeconds(18))
        .retryTimes(1)
    if (sessionHost != null) options.apiDomains(listOf(sessionHost))
    if (!cacheAlbums) options.cacheSize(0)
    val configuration = options.build()
    val useDefaultHttp = interceptor == null && cookieJar == null && routing == null
    val client = if (useDefaultHttp) {
        JmComic.newApiClientAsync(configuration).get(30, TimeUnit.SECONDS)
    } else {
        val context = OkHttpBuilder.build(configuration)
        val http = context.client.newBuilder().apply {
            routing?.let { interceptors().add(0, it) }
            interceptor?.let(::addInterceptor)
            cookieJar?.let { cookieJar(it).followSslRedirects(false) }
        }.build()
        JmApiClient(configuration, http, context.cookieManager, context.domainManager)
    }
    try {
        // Discovery can replace the domain list during initialization.
        if (sessionHost != null) client.useDomain(sessionHost)
        if (!useDefaultHttp) client.initializeAsync().get(30, TimeUnit.SECONDS)
        return client
    } catch (e: Exception) {
        client.close()
        throw e
    }
}

private fun JmImage.resolveAddress(): JmImage {
    // The reader endpoint can return an absolute URL in the image field. Preserve it.
    val suppliedAddress = filename().httpsImage() ?: return this
    val address = try {
        URI(suppliedAddress)
    } catch (_: Exception) {
        throw SourceException("图源返回了无效的图片地址")
    }
    val file = address.path.orEmpty().substringAfterLast('/')
    if (address.host == null || address.userInfo != null || file.isBlank()) {
        throw SourceException("图源返回了无效的图片地址")
    }
    return JmImage(photoId(), scrambleId(), file, suppliedAddress, null, sortOrder())
}

internal fun decodePage(bytes: ByteArray, width: Int): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
        throw SourceException("图源返回了无法读取的图片")
    }

    val sampleSize = readerSampleSize(bounds.outWidth, bounds.outHeight, width, Runtime.getRuntime().maxMemory())
    val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        ?: throw SourceException("图片解码失败")
}

private fun JmAlbum.summary(api: JmApiClient) = ComicSummary(
    id = id(),
    title = title().orEmpty().trim().ifBlank { "JM${id()}" },
    author = authors().orEmpty().filter { it.isNotBlank() }.joinToString(" · "),
    cover = api.coverImage(id(), image()),
)

internal fun JmAlbumMeta.summary(api: JmApiClient) = ComicSummary(
    id = id(),
    title = title().orEmpty().trim().ifBlank { "JM${id()}" },
    author = authors().orEmpty().filter { it.isNotBlank() }.joinToString(" · "),
    cover = api.coverImage(id(), image()),
)

private fun JmApiClient.coverImage(albumId: String, supplied: String?): String? =
    supplied.httpsImage() ?: albumId.takeIf { it.isNotEmpty() && it.all { digit -> digit in '0'..'9' } }
        ?.let { getAlbumCoverUrl(it, COVER_IMAGE_HOST, "_3x4") }

private fun String?.httpsImage(): String? = when {
    this == null -> null
    startsWith("https://") -> this
    startsWith("//") -> "https:$this"
    else -> null
}

internal fun Exception.sourceMessage(): String {
    val causes = generateSequence<Throwable>(this) { it.cause }.take(8).toList()
    return when {
        this is SourceException -> message.orEmpty()
        causes.any { it is UnknownHostException } -> "无法连接图源，请检查网络"
        causes.any { it is SSLException } -> "图源的 HTTPS 连接失败"
        causes.any { it is SocketTimeoutException || it is TimeoutException } -> "图源响应超时，请重试"
        else -> "图源暂时无法返回内容，请重试"
    }
}
