package io.manyu.reader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceCacheTest {
    @Test
    fun concurrentMissesShareLoadAndClearsDiscardInFlightResults() = runBlocking {
        val cache = SourceCache<String, Int>(5, 2000)
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        var loads = 0
        val first = async {
            cache.get("same") {
                started.complete(Unit)
                finish.await()
                ++loads
            }
        }
        started.await()
        val second = async { cache.get("same") { ++loads } }
        finish.complete(Unit)
        assertEquals(1, first.await())
        assertEquals(1, second.await())
        assertEquals(1, loads)

        val pending = CompletableDeferred<Unit>()
        val loaded = CompletableDeferred<Unit>()
        val stale = async { cache.get("late") { pending.complete(Unit); loaded.await(); 42 } }
        pending.await()
        cache.clear()
        loaded.complete(Unit)
        assertEquals(42, stale.await())
        assertEquals(0, cache.size())
    }

    @Test
    fun clearDetachesQueuedReadersAndDoesNotBlockNewLoadsOfTheSameKey() = runBlocking {
        val cache = SourceCache<String, Int>(5, 60_000)
        val finish = CompletableDeferred<Unit>()
        val old = async(start = CoroutineStart.UNDISPATCHED) { cache.get("key") { finish.await(); 1 } }
        val queued = async(start = CoroutineStart.UNDISPATCHED) { cache.get("key") { 2 } }
        val version = cache.version()
        cache.clear()
        val replacement = withTimeout(2000) { cache.get("key") { 3 } }
        assertEquals(3, replacement)
        cache.putIfCurrent("tag", 42, version)
        assertNull(cache.cached("tag"))
        finish.complete(Unit)
        assertEquals(1, old.await())
        assertEquals(1, queued.await())
        assertEquals(3, cache.cached("key"))
    }

    @Test
    fun collidingKeysCanLoadIndependentlyAndCancelledOwnerAllowsRetry() = runBlocking {
        val cache = SourceCache<String, Int>(5, 60_000)
        assertEquals("Aa".hashCode(), "BB".hashCode())
        val suspended = CompletableDeferred<Unit>()
        val old = async(start = CoroutineStart.UNDISPATCHED) { cache.get("Aa") { suspended.await(); 1 } }
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { cache.get("Aa") { 2 } }
        assertEquals(3, withTimeout(2000) { cache.get("BB") { 3 } })
        old.cancel()
        assertEquals(2, withTimeout(2000) { waiting.await() })
        assertEquals(2, cache.cached("Aa"))
    }

    @Test
    fun simultaneousForcedRefreshesShareOneRequest() = runBlocking {
        val cache = SourceCache<String, Int>(5, 60_000)
        cache.get("id") { 1 }
        val finish = CompletableDeferred<Unit>()
        val owner = async(start = CoroutineStart.UNDISPATCHED) { cache.get("id", true) { finish.await(); 2 } }
        val second = async(start = CoroutineStart.UNDISPATCHED) { cache.get("id", true) { 3 } }
        finish.complete(Unit)
        assertEquals(2, owner.await())
        assertEquals(2, second.await())
        assertEquals(2, cache.cached("id"))
    }

    @Test
    fun expirationCapacityAndForcedRefresh() = runBlocking {
        var now = 0L
        val cache = SourceCache<String, Int>(2, 100) { now }
        cache.get("one") { 1 }
        cache.get("two") { 2 }
        assertEquals(1, cache.get("one") { 3 })
        cache.get("three") { 3 }
        assertEquals(2, cache.size())
        assertEquals(4, cache.get("two") { 4 })
        assertEquals(5, cache.get("two", fresh = true) { 5 })
        now += 100
        assertEquals(6, cache.get("two") { 6 })
    }

    @Test
    fun failedProbesOverrideOldHealthAndUnknownHostsAreNotAssumedReachable() {
        val failed = domainStatus("a", -1, 0, true)
        assertTrue(failed.active)
        assertNull(failed.latencyMs)
        assertFalse(failed.reachable)
        assertFalse(domainStatus("b", null, null, false).reachable)
        assertTrue(domainStatus("b", null, 0, false).reachable)
        assertTrue(domainStatus("c", 43, 2, false).reachable)
        assertFalse(domainStatus("c", 60_000, 0, false).reachable)
    }

    @Test
    fun aSuccessOrDifferentHostResetsTheFailoverCounterAndRapidSwitchesAreLimited() {
        val tracker = RouteHealth()
        assertFalse(tracker.record("a", true, 1L))
        assertFalse(tracker.record("a", false, 2L))
        assertFalse(tracker.record("a", true, 3L))
        assertFalse(tracker.record("b", true, 4L))
        assertTrue(tracker.record("b", true, 5L))
        assertFalse(tracker.record("c", true, 6L))
        assertFalse(tracker.record("c", true, 7L))
        assertTrue(tracker.record("c", true, 31_000L))
    }

    @Test
    fun readerBitmapLimitsShrinkOnSmallHeaps() {
        val mib = 1024L * 1024L
        assertEquals(8 * mib, imageMemoryBudget(64 * mib).toLong())
        assertEquals(24 * mib, imageMemoryBudget(512 * mib).toLong())
        assertEquals(2, readerSampleSize(1500, 2100, 1300, 64 * mib))
        assertEquals(1, readerSampleSize(1500, 2100, 1300, 512 * mib))
        assertEquals(8, readerSampleSize(2048, 2700, 240, 512 * mib))
    }

    @Test
    fun diagnosticsOnlyIncludeApprovedEventsAndNeverExceptionPayloads() {
        val t = "2026-12-13T12:33:40"
        assertEquals("$t  界面 阅读器", diagnosticEvent("$t 界面 Reader"))
        assertEquals("$t  模式 竖向滚动", diagnosticEvent("$t 模式 Vertical"))
        assertEquals("$t  加载失败 IOException", diagnosticEvent("$t 加载失败 IOException"))
        assertEquals("$t  加载失败 其他错误", diagnosticEvent("$t 加载失败 IOException text JM123"))
        assertNull(diagnosticEvent("$t 界面 Search query"))
        assertNull(diagnosticEvent("$t 模式 Vertical JM123"))
        assertNull(diagnosticEvent("$t 评论 username"))
        assertNull(diagnosticEvent("username 界面 Reader"))
    }
}
