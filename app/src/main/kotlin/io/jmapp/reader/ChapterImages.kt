
package io.jmapp.reader

import android.util.Log
import io.github.jukomu.jmcomic.api.model.JmImage
import io.github.jukomu.jmcomic.core.constant.JmConstants
import io.github.jukomu.jmcomic.core.crypto.JmImageTool
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer

internal const val COVER_IMAGE_HOST = "cdn-msp2.jmapiproxy3.cc"
private const val SECOND_IMAGE_HOST = "cdn-msp3.jmapiproxy3.cc"
private const val MAX_IMAGE_BYTES = 32L * 1024 * 1024

internal class ChapterImages {
    private val http = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(6, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    private val publishedImageDomains = setOf(
        "jmapiproxy1.cc", "jmapiproxy2.cc", "jmapiproxy3.cc", "jmdanjonproxy.vip", "jmdanjonproxy.xyz",
    )
    private val imageHostLabel = Regex("cdn-msp[0-9]*")
    private val revisionQuery = Regex("[tv]=[0-9]+(?:&[tv]=[0-9]+)?")
    private val unavailableUntil = ConcurrentHashMap<String, Long>()
    @Volatile private var preferredHost = COVER_IMAGE_HOST

    fun cacheKey(image: JmImage): String {
        val address = image.downloadUrl.toHttpUrlOrNull()
        val resource = if (address != null && canUseMirrors(address, image)) {
            address.encodedPath + "?" + address.encodedQuery.orEmpty()
        } else {
            image.downloadUrl
        }
        return "${image.photoId()}:${image.scrambleId()}:$resource"
    }

    suspend fun fetch(image: JmImage, onBytesRead: ((Long) -> Unit)? = null): ByteArray {
        val original = image.downloadUrl.toHttpUrlOrNull()
            ?.takeIf { it.isHttps && it.username.isEmpty() && it.password.isEmpty() }
            ?: throw SourceException("图源返回了无效的图片地址")

        var last: IOException? = null
        var timeout: IOException? = null
        val urls = candidates(original, image)
        for (url in urls) {
            val bytes = try {
                read(url, onBytesRead)
            } catch (e: IOException) {
                if (e is ImageHttpError && !e.canRetry) throw e
                if (e.isPageTimeout()) timeout = e
                last = e
                if (urls.size > 1) unavailableUntil[url.host] = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
                Log.d("JMapp", "Image route unavailable at ${url.host} (${e.javaClass.simpleName})")
                continue
            }
            if (urls.size > 1) {
                preferredHost = url.host
                unavailableUntil.remove(url.host)
            }
            return if (image.isGif) bytes else JmImageTool.decryptImage(bytes, image)
        }
        throw timeout ?: last ?: SourceException("暂时无法获取这一页图片")
    }

    private fun candidates(original: HttpUrl, image: JmImage): List<HttpUrl> {
        if (!canUseMirrors(original, image)) return listOf(original)
        val now = System.nanoTime()
        val hosts = listOf(preferredHost, original.host, COVER_IMAGE_HOST, SECOND_IMAGE_HOST)
            .distinct().sortedBy { (unavailableUntil[it] ?: 0) > now }.take(3)
        return hosts.map { original.newBuilder().host(it).build() }
    }

    private fun canUseMirrors(original: HttpUrl, image: JmImage): Boolean {
        // Keep server-provided signed, nonstandard and third-party URLs intact.
        val standardHost = original.host in JmConstants.DEFAULT_IMAGE_DOMAINS ||
            (original.host.substringAfter('.') in publishedImageDomains &&
                imageHostLabel.matches(original.host.substringBefore('.')))
        val path = original.pathSegments
        val standardPath = path.size == 4 && path[0] == "media" && path[1] == "photos" &&
            path[2].isNotEmpty() && path[2].all { it in '0'..'9' } && path[3] == image.filename()
        val canMirror = original.encodedQuery?.let(revisionQuery::matches) ?: true
        return original.isHttps && original.username.isEmpty() && original.password.isEmpty() &&
            standardHost && standardPath && canMirror
    }

    // https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/suspend-cancellable-coroutine.html
    private suspend fun read(url: HttpUrl, onBytesRead: ((Long) -> Unit)?): ByteArray = suspendCancellableCoroutine { continuation ->
        val request = Request.Builder().url(url).build()
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWith(Result.failure(e))
            }
            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching {
                    response.use {
                        if (!it.isSuccessful) throw ImageHttpError(it.code)
                        val body = it.body ?: throw IOException("Image response is empty")
                        if (body.contentLength() > MAX_IMAGE_BYTES) throw ImageHttpError(413)
                        val source = body.source()
                        val image = Buffer()
                        while (true) {
                            val count = source.read(image, 64 * 1024L)
                            if (count == -1L) break
                            if (image.size > MAX_IMAGE_BYTES) throw ImageHttpError(413)
                            onBytesRead?.invoke(count)
                        }
                        if (image.size == 0L) throw IOException("Image response is empty")
                        image.readByteArray()
                    }
                })
            }
        })
    }

}

internal class ImageHttpError(val status: Int) : IOException("Image response code: $status") {
    val canRetry = status == 404 || status == 408 || status in 500..599
}

internal fun Throwable.isPageTimeout(): Boolean = generateSequence(this) { it.cause }.take(8).any { cause ->
    cause is SocketTimeoutException || cause is TimeoutException ||
        (cause is InterruptedIOException && cause.message.orEmpty().contains("timeout", ignoreCase = true)) ||
        cause.message == "Image response code: 408"
}
