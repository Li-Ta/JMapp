
package io.jmapp.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import io.github.jukomu.jmcomic.api.enums.Category
import io.github.jukomu.jmcomic.api.enums.ClientType
import io.github.jukomu.jmcomic.api.enums.OrderBy
import io.github.jukomu.jmcomic.api.enums.SearchMainTag
import io.github.jukomu.jmcomic.api.exception.JmComicException
import io.github.jukomu.jmcomic.api.exception.ParseResponseException
import io.github.jukomu.jmcomic.api.exception.ResourceNotFoundException
import io.github.jukomu.jmcomic.api.exception.ResponseException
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

internal interface ComicSource {
    suspend fun recommendations(): List<ComicSummary>
    suspend fun categories(): List<ComicCategory>
    suspend fun categoryComics(category: ComicCategory, page: Int): SearchPage
    suspend fun search(term: SearchTerm, page: Int): SearchPage
    suspend fun detail(id: String): ComicDetail
    suspend fun pages(chapterId: String): List<MangaPage>
}

internal open class SourceException(message: String, cause: Throwable? = null) : IOException(message, cause)

internal class JmComicSource(private val diskCache: ReaderDiskCache, private val account: AccountSource) : ComicSource {
    private class ChapterRoute(val host: String? = null) {
        val answered = mutableSetOf<String>()
    }

    private val clientLock = Mutex()
    private var currentClient: JmApiClient? = null
    private var uncachedClient: JmApiClient? = null
    private val imageSlots = Semaphore(3)
    private val imagePriority = ImageRequestPriority()
    private val imageLocks = Array(16) { Mutex() }
    private val chapterImages = ChapterImages()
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
    private val images = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val numberQuery = Regex("^(?:JM\\s*)?([0-9]+)$", RegexOption.IGNORE_CASE)

    private suspend fun client(): JmApiClient = clientLock.withLock {
        currentClient ?: newJmClient().also { currentClient = it }
    }

    private suspend fun uncachedClient(): JmApiClient = clientLock.withLock {
        uncachedClient ?: newJmClient(cacheAlbums = false, routing = chapterRouting).also { uncachedClient = it }
    }

    // https://jmcomic-api-java.readthedocs.io/zh-cn/latest/features/discovery/
    override suspend fun recommendations(): List<ComicSummary> = withContext(Dispatchers.IO) {
        val api = client()
        api.getRandomRecommend().orEmpty()
            .ifEmpty { api.getLatest(1).content().orEmpty() }
            .map { it.summary(api) }.filter { it.id.isNotBlank() }.distinctBy(ComicSummary::id)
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

    override suspend fun categoryComics(category: ComicCategory, page: Int): SearchPage =
        withContext(Dispatchers.IO) {
            val api = client()
            val query = SearchQuery.Builder().page(page).orderBy(OrderBy.LATEST)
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

    override suspend fun search(term: SearchTerm, page: Int): SearchPage =
        withContext(Dispatchers.IO) {
            val api = client()
            val id = if (term.mode == SearchMode.Keyword) numberQuery.matchEntire(term.text)?.groupValues?.get(1) else null
            if (id != null) {
                return@withContext SearchPage(listOf(api.getAlbum(id).summary(api)), false)
            }
            val query = SearchQuery.Builder().text(term.text).page(page)
            if (term.mode == SearchMode.Tag) query.mainTag(SearchMainTag.TAG)
            val response = api.search(query.build())
            SearchPage(
                entries = response.content().orEmpty().map { it.summary(api) },
                hasNext = page < response.totalPages(),
            )
        }

    override suspend fun detail(id: String): ComicDetail = loadDetail(id, fresh = false)

    suspend fun updatedDetail(id: String): ComicDetail = loadDetail(id, fresh = true)

    private suspend fun loadDetail(id: String, fresh: Boolean): ComicDetail = withContext(Dispatchers.IO) {
        val api = if (fresh) uncachedClient() else client()
        val album = api.getAlbum(id)
        ComicDetail(
            summary = album.summary(api),
            description = album.description().orEmpty().trim(),
            tags = album.tags().orEmpty().filter { it.isNotBlank() },
            chapters = album.orderedChapters(),
            needsPurchase = album.price()?.toBigDecimalOrNull()?.signum() == 1,
        )
    }

    override suspend fun pages(chapterId: String): List<MangaPage> = withContext(Dispatchers.IO) {
        chapterManifest(chapterId).map { image ->
            MangaPage(
                load = { width -> loadPage(image, width, visible = true) },
                preload = { width -> loadPage(image, width, visible = false) },
            )
        }
    }

    // https://jmcomic-api-java.readthedocs.io/zh-cn/latest/features/comic/
    suspend fun albumIdForChapter(chapterId: String): String = withContext(Dispatchers.IO) {
        val photo = try {
            uncachedClient().getPhoto(chapterId)
        } catch (error: Exception) {
            if (!error.requiresLogin()) throw error
            val member = account.readingClient() ?: throw SourceException("这一章需要登录 JM 账号", error)
            member.getPhoto(chapterId)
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
            publicChapter(uncachedClient(), chapterId)
        } catch (error: Exception) {
            if (!error.requiresLogin()) throw error
            Result.failure(error)
        }
        val pages = guest.getOrNull().orEmpty().ifEmpty {
            val member = account.readingClient()
            if (member != null) {
                try {
                    member.readChapterImages(chapterId)
                } catch (error: Exception) {
                    if (error.requiresLogin()) throw SessionExpired(error)
                    throw error
                }
            } else {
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

    private suspend fun loadPage(image: JmImage, width: Int, visible: Boolean): Bitmap =
        withContext(Dispatchers.IO) {
            val diskKey = chapterImages.cacheKey(image)
            val memoryKey = "$diskKey:$width"
            val lock = imageLocks[diskKey.hashCode() and imageLocks.lastIndex]
            images.get(memoryKey)?.let { return@withContext it }
            val load: suspend () -> Bitmap = {
                lock.withLock {
                    images.get(memoryKey) ?: imageSlots.withPermit {
                        val generation = diskCache.generation
                        val saved = diskCache.read(diskKey)?.let { bytes ->
                            try {
                                decodePage(bytes, width)
                            } catch (_: IOException) {
                                diskCache.remove(diskKey)
                                null
                            }
                        }
                        val bitmap = saved ?: run {
                            val bytes = chapterImages.fetch(image)
                            decodePage(bytes, width).also { diskCache.write(diskKey, bytes, generation) }
                        }
                        if (diskCache.generation == generation) images.put(memoryKey, bitmap)
                        bitmap
                    }
                }
            }
            if (visible) imagePriority.visible(load) else imagePriority.background(load)
        }

    fun clearImageMemory() = images.evictAll()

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

    var sampleSize = 1
    while (
        bounds.outWidth / (sampleSize * 2) >= width ||
        (bounds.outWidth / sampleSize).toLong() * (bounds.outHeight / sampleSize) > 5_000_000
    ) {
        sampleSize *= 2
    }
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
