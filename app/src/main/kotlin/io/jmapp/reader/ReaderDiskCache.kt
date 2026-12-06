package io.jmapp.reader

import android.content.Context
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

// https://developer.android.com/training/data-storage/app-specific#internal-access-cache
internal class ReaderDiskCache(private val directory: File) {
    constructor(context: Context) : this(File(context.cacheDir, "reader-pages"))

    private val entryName = Regex("[0-9a-f]{64}")
    private val entries = LinkedHashMap<String, Long>(16, 0.75f, true)
    private var indexed = false
    private var totalBytes = 0L
    private var sizeLimit = DEFAULT_READER_CACHE_MIB * MIB

    @Volatile
    var generation = 0L
        private set

    @Synchronized
    fun limit(mib: Int) {
        sizeLimit = mib * MIB
        ensureIndex()
        trimTo(sizeLimit)
    }

    @Synchronized
    fun read(key: String): ByteArray? {
        ensureIndex()
        val entry = entry(key)
        if (!entry.isFile || entry.length() !in 1..MAX_ENTRY_BYTES) {
            removeEntry(entry)
            return null
        }
        return try {
            entry.readBytes().also { bytes ->
                recordSize(entry.name, bytes.size.toLong())
                entry.setLastModified(System.currentTimeMillis())
            }
        } catch (_: IOException) {
            removeEntry(entry)
            null
        }
    }

    @Synchronized
    fun write(key: String, bytes: ByteArray, expectedGeneration: Long) {
        if (expectedGeneration != generation || bytes.size.toLong() !in 1..minOf(sizeLimit, MAX_ENTRY_BYTES)) return
        if (!directory.isDirectory && !directory.mkdirs()) return
        ensureIndex()
        val entry = entry(key)
        val pending = File(directory, entry.name + ".partial")
        try {
            pending.writeBytes(bytes)
            Files.move(pending.toPath(), entry.toPath(), StandardCopyOption.REPLACE_EXISTING)
            recordSize(entry.name, bytes.size.toLong())
            // Reclaim space in batches instead of evicting again on the next image write.
            if (totalBytes > sizeLimit) trimTo(maxOf(sizeLimit * 9 / 10, bytes.size.toLong()))
        } catch (_: IOException) {
            if (!entry.isFile) removeEntry(entry)
            // Keep displaying the image if cache storage is unavailable.
        } finally {
            pending.delete()
        }
    }

    @Synchronized
    fun remove(key: String) {
        ensureIndex()
        removeEntry(entry(key))
    }

    @Synchronized
    fun bytesUsed(): Long {
        // Android can reclaim cache files outside this process. Reconcile on an explicit size query.
        rebuildIndex()
        return totalBytes
    }

    @Synchronized
    fun clear(): Boolean {
        generation++
        ownedFiles().forEach(File::delete)
        rebuildIndex()
        return ownedFiles().isEmpty()
    }

    private fun ensureIndex() {
        if (!indexed) rebuildIndex()
    }

    private fun rebuildIndex() {
        entries.clear()
        totalBytes = 0L
        val files = ownedFiles()
        files.filter { it.name.endsWith(".partial") }.forEach(File::delete)
        files.filter { entryName.matches(it.name) }.sortedBy(File::lastModified).forEach { file ->
            val bytes = file.length()
            if (bytes in 1..MAX_ENTRY_BYTES) recordSize(file.name, bytes) else file.delete()
        }
        indexed = true
    }

    private fun recordSize(name: String, bytes: Long) {
        totalBytes += bytes - (entries.put(name, bytes) ?: 0L)
    }

    private fun removeEntry(file: File) {
        if (!file.exists() || file.delete()) totalBytes -= entries.remove(file.name) ?: 0L
    }

    private fun trimTo(target: Long) {
        val oldest = entries.iterator()
        while (totalBytes > target && oldest.hasNext()) {
            val (name, bytes) = oldest.next()
            val file = File(directory, name)
            if (!file.exists() || file.delete()) {
                totalBytes -= bytes
                oldest.remove()
            }
        }
    }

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
