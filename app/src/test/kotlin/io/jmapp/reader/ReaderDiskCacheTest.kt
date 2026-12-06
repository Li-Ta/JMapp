package io.jmapp.reader

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderDiskCacheTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun evictionKeepsRecentlyReadImagesAndHonorsTheLimit() {
        val cache = ReaderDiskCache(temporary.newFolder())
        cache.limit(1)
        val image = ByteArray(400 * 1024) { 7 }
        cache.write("old-but-used", image, cache.generation)
        cache.write("unused", image, cache.generation)
        assertArrayEquals(image, cache.read("old-but-used"))
        cache.write("latest", image, cache.generation)
        assertNull(cache.read("unused"))
        assertArrayEquals(image, cache.read("old-but-used"))
        assertArrayEquals(image, cache.read("latest"))
        assertEquals(image.size * 2L, cache.bytesUsed())
    }

    @Test
    fun replacingAndRemovingAnEntrySurviveIndexRebuild() {
        val folder = temporary.newFolder()
        val cache = ReaderDiskCache(folder)
        cache.write("page", ByteArray(32), cache.generation)
        cache.write("page", ByteArray(64), cache.generation)
        val reopened = ReaderDiskCache(folder)
        assertEquals(64L, reopened.bytesUsed())
        reopened.remove("page")
        assertEquals(0L, reopened.bytesUsed())
    }

    @Test
    fun clearingPreventsOldInFlightWritesFromRepopulatingTheCache() {
        val cache = ReaderDiskCache(temporary.newFolder())
        val oldGeneration = cache.generation
        cache.write("page", ByteArray(32), oldGeneration)
        assertTrue(cache.clear())
        cache.write("page", ByteArray(64), oldGeneration)
        assertNull(cache.read("page"))
        cache.write("page", ByteArray(128), cache.generation)
        assertEquals(128L, cache.bytesUsed())
    }
}
