package io.manyu.reader

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Only identical keys share work. A clear detaches pending loads, so no old response
// can populate the new cache or make a post-clear request wait for the old route.
internal class SourceCache<K : Any, V : Any>(
    private val capacity: Int,
    private val lifetimeMs: Long,
    private val clock: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
) {
    private data class Entry<V>(val value: V, val created: Long)
    private val values = LinkedHashMap<K, Entry<V>>(capacity, 0.75f, true)
    private val loading = mutableMapOf<K, CompletableDeferred<V>>()
    private var generation = 0L

    suspend fun get(key: K, fresh: Boolean = false, fetch: suspend () -> V): V {
        while (true) {
            currentCoroutineContext().ensureActive()
            var owner = false
            val request = synchronized(values) {
                loading[key] ?: run {
                    if (!fresh) cached(key)?.let { return it }
                    owner = true
                    CompletableDeferred<V>().also { loading[key] = it }
                }
            }
            if (!owner) {
                try {
                    return request.await()
                } catch (_: CancellationException) {
                    // A cancelled prefetch must not cancel another screen's live request.
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }
            try {
                val result = fetch()
                currentCoroutineContext().ensureActive()
                synchronized(values) {
                    if (loading[key] === request) {
                        loading.remove(key)
                        put(key, result)
                    }
                }
                request.complete(result)
                return result
            } catch (error: Throwable) {
                synchronized(values) { if (loading[key] === request) loading.remove(key) }
                request.completeExceptionally(error)
                throw error
            }
        }
    }

    fun cached(key: K): V? = synchronized(values) {
        values[key]?.takeIf { clock() - it.created < lifetimeMs }?.value
    }

    private fun put(key: K, value: V) {
        values[key] = Entry(value, clock())
        if (values.size > capacity) values.remove(values.keys.first())
    }

    fun version(): Long = synchronized(values) { generation }

    fun putIfCurrent(key: K, value: V, version: Long) = synchronized(values) {
        if (generation == version) put(key, value)
    }

    fun clear() = synchronized(values) {
        values.clear()
        loading.clear()
        generation++
        Unit
    }

    fun size(): Int = synchronized(values) { values.size }
}

internal class RouteHealth {
    private var host = ""
    private var attempts = 0
    private var switchedAt: Long? = null

    @Synchronized
    fun record(domain: String, failed: Boolean, nowMs: Long): Boolean {
        if (domain != host || !failed) attempts = 0
        host = domain
        if (!failed || ++attempts < 2) return false
        if (switchedAt?.let { nowMs - it < 30_000L } == true) return false
        attempts = 0
        switchedAt = nowMs
        return true
    }
}

// In the SDK a completed probe returns milliseconds or -1 on failure. Only an
// absent measurement can fall back to the failure counter for that domain.
internal fun domainStatus(host: String, measured: Int?, failures: Int?, active: Boolean): DomainNode {
    val latency = measured?.takeIf { it in 0 until 60_000 }
    return DomainNode(host, latency, latency != null || (measured == null && failures == 0), active)
}

internal fun imageMemoryBudget(heapBytes: Long): Int =
    (heapBytes / 8).coerceIn(6L * 1024 * 1024, 24L * 1024 * 1024).toInt()

internal fun readerSampleSize(width: Int, height: Int, targetWidth: Int, heapBytes: Long): Int =
    pageSampleSize(width, height, targetWidth, (heapBytes / 64).coerceIn(1_250_000L, 5_000_000L))

internal fun pageSampleSize(width: Int, height: Int, targetWidth: Int, pixelLimit: Long): Int {
    var sample = 1
    while (sample < (1 shl 29) && (width / (sample * 2) >= targetWidth.coerceAtLeast(1) ||
            (width / sample).toLong() * (height / sample) > pixelLimit)
    ) sample *= 2
    return sample
}
