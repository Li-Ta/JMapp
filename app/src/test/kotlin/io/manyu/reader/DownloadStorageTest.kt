package io.manyu.reader

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class DownloadStorageTest {
    @Test fun freeSpaceCoversTheNextPageWithoutCallingStorageManager() {
        assertEquals(64L, privateDownloadCapacity(64L, 64L) { error("unexpected volume query") })
    }

    @Test fun reclaimableSpaceCanMakeAWritePossible() {
        val capacity = privateDownloadCapacity(64L, 32L) { 96L }
        assertEquals("saved", writeWithDownloadSpace(64L, capacity) { "saved" })
    }

    @Test fun failedAllocationDoesNotLetTheWriterRunOnAFullVolume() {
        val capacity = privateDownloadCapacity(64L, 32L) { throw IOException("allocation failed") }
        val failure = assertThrows(DownloadSpaceException::class.java) {
            writeWithDownloadSpace(64L, capacity) { error("unexpected write") }
        }
        assertEquals(64L, failure.requiredBytes)
    }

    @Test fun unknownSpaceStillDetectsAFullDiskDuringTheWrite() {
        val capacity = privateDownloadCapacity(64L, null) { throw UnsupportedOperationException() }
        assertNull(capacity)
        val full = IOException("ENOSPC")
        val failure = assertThrows(DownloadSpaceException::class.java) {
            writeWithDownloadSpace(64L, capacity) { throw full }
        }
        assertSame(full, failure.cause)
        val unrelated = IOException("other failure")
        assertSame(unrelated, assertThrows(IOException::class.java) {
            writeWithDownloadSpace(64L, capacity) { throw unrelated }
        })
    }
}
