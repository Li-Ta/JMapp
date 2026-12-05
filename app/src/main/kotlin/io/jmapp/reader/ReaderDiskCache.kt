package io.jmapp.reader

import android.content.Context
import java.io.File
import java.io.IOException
import java.security.MessageDigest

// https://developer.android.com/training/data-storage/app-specific#internal-access-cache
internal class ReaderDiskCache(context: Context) {
    private val directory = File(context.cacheDir, "reader-pages")
    private val entryName = Regex("[0-9a-f]{64}")
    private var sizeLimit = DEFAULT_READER_CACHE_MIB * MIB

    @Volatile
    var generation = 0L
        private set

    @Synchronized
    fun limit(mib: Int) {
        sizeLimit = mib * MIB
        ownedFiles().filter { it.name.endsWith(".partial") }.forEach(File::delete)
        trim()
    }

    @Synchronized
    fun read(key: String): ByteArray? {
        val entry = entry(key)
        if (!entry.isFile) return null
        if (entry.length() !in 1..MAX_ENTRY_BYTES) {
            entry.delete()
            return null
        }
        return try {
            entry.readBytes().also { entry.setLastModified(System.currentTimeMillis()) }
        } catch (_: IOException) {
            entry.delete()
            null
        }
    }

    @Synchronized
    fun write(key: String, bytes: ByteArray, expectedGeneration: Long) {
        if (expectedGeneration != generation || bytes.size.toLong() !in 1..minOf(sizeLimit, MAX_ENTRY_BYTES)) return
        if (!directory.isDirectory && !directory.mkdirs()) return
        val entry = entry(key)
        val pending = File(directory, entry.name + ".partial")
        try {
            pending.writeBytes(bytes)
            if (pending.renameTo(entry)) trim()
        } catch (_: IOException) {
            // Keep displaying the image if cache storage is unavailable.
        } finally {
            pending.delete()
        }
    }

    @Synchronized
    fun remove(key: String) {
        entry(key).delete()
    }

    @Synchronized
    fun bytesUsed(): Long = entries().sumOf(File::length)

    @Synchronized
    fun clear(): Boolean {
        generation++
        ownedFiles().forEach(File::delete)
        return ownedFiles().isEmpty()
    }

    private fun trim() {
        val files = entries()
        var bytes = files.sumOf(File::length)
        if (bytes <= sizeLimit) return
        for (file in files.sortedBy(File::lastModified)) {
            val length = file.length()
            if (file.delete()) bytes -= length
            if (bytes <= sizeLimit) break
        }
    }

    private fun entries(): List<File> =
        ownedFiles().filter { entryName.matches(it.name) }

    private fun ownedFiles(): List<File> =
        directory.listFiles()?.filter { it.isFile && entryName.matches(it.name.removeSuffix(".partial")) }.orEmpty()

    private fun entry(key: String): File {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        return File(directory, hash.joinToString("") { "%02x".format(it.toInt() and 0xff) })
    }

    private companion object {
        const val MAX_ENTRY_BYTES = 48 * MIB
    }
}
