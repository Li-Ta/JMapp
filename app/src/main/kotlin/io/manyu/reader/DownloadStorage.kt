package io.manyu.reader

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal enum class DownloadFailureType(val title: String) {
    Network("图源或网络"),
    Location("存放位置权限"),
    Other("其他失败"),
}

internal class DownloadAccessException(cause: Throwable? = null) :
    SourceException("存放位置无法访问，请重新授权", cause)

internal class DownloadSpaceException(val requiredBytes: Long, cause: Throwable? = null) :
    SourceException("存放位置空间不足", cause)

internal fun Exception.downloadFailureType(location: DownloadLocation): DownloadFailureType = when {
    this is DownloadAccessException || (this is SecurityException && location.tree != null) -> DownloadFailureType.Location
    isPageTimeout() || generateSequence<Throwable>(this) { it.cause }.take(8).any {
        it is SocketException || it is UnknownHostException || it is SSLException || it is ImageHttpError ||
            it is io.github.jukomu.jmcomic.api.exception.NetworkException
    } -> DownloadFailureType.Network
    else -> DownloadFailureType.Other
}

internal class DownloadStorage(private val context: Context) {
    private val volumes = context.getSystemService(StorageManager::class.java)

    // The UI shows free space, but a private download may also use reclaimable cache.
    fun availableBytes(location: DownloadLocation, estimate: Long = 0): Long? =
        if (location.tree == null && estimate > 0) privateBytes(estimate, allocate = false)
        else freeBytes(location.tree)

    fun <T> writePrivate(required: Long, write: () -> T): T =
        writeWithDownloadSpace(required, privateBytes(required, allocate = true), write)

    // Only ask Android to free cache for a known write, never for a chapter estimate.
    // The volume calls can block, so callers run on Dispatchers.IO.
    fun privateBytes(required: Long, allocate: Boolean): Long? =
        privateDownloadCapacity(required, freeBytes(null)) {
            val uuid = volumes.getUuidForPath(context.filesDir)
            val capacity = volumes.getAllocatableBytes(uuid)
            if (allocate && capacity >= required) volumes.allocateBytes(uuid, required)
            capacity
        }

    // https://developer.android.com/reference/android/os/StatFs#getAvailableBytes()
    private fun freeBytes(tree: Uri?): Long? = try {
        val folder = if (tree == null) context.filesDir else {
            val id = DocumentsContract.getTreeDocumentId(tree)
            when {
                tree.authority == EXTERNAL_STORAGE_DOCUMENTS && ':' in id -> mountFor(id.substringBefore(':'))
                tree.authority == DOWNLOADS_DOCUMENTS && id.startsWith("raw:") -> File(id.removePrefix("raw:"))
                tree.authority == DOWNLOADS_DOCUMENTS && id == "downloads" -> mountFor("primary")
                else -> null
            }
        }
        folder?.let { StatFs(it.absolutePath).availableBytes }
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: SecurityException) {
        null
    }

    private fun mountFor(id: String): File? {
        fun StorageVolume.matches() = if (id == "primary") isPrimary else uuid.equals(id, ignoreCase = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            volumes.storageVolumes.firstOrNull { it.matches() }?.directory?.let { return it }
        }
        return context.getExternalFilesDirs(null).filterNotNull().firstOrNull { volumes.getStorageVolume(it)?.matches() == true }
    }
}

// Avoid a slow volume query for every page. Unsupported volumes still get the free-space
// check and any failure at write time is handled by writeWithDownloadSpace.
internal inline fun privateDownloadCapacity(required: Long, free: Long?, query: () -> Long): Long? {
    if (free != null && free >= required) return free
    return try {
        query()
    } catch (_: IOException) {
        free
    } catch (_: SecurityException) {
        free
    } catch (_: IllegalArgumentException) {
        free
    } catch (_: UnsupportedOperationException) {
        free
    }
}

internal fun Throwable.isDownloadStorageFull(): Boolean = generateSequence(this) { it.cause }.take(8).any { error ->
    error is DownloadSpaceException ||
        (error is ErrnoException && (error.errno == OsConstants.ENOSPC || error.errno == OsConstants.EDQUOT)) ||
        error.message?.let { message ->
            message.contains("ENOSPC") || message.contains("No space left on device", ignoreCase = true) ||
                message.contains("Disk quota exceeded", ignoreCase = true)
        } == true
}

internal inline fun <T> writeWithDownloadSpace(required: Long, available: Long?, write: () -> T): T {
    if (available != null && available < required) throw DownloadSpaceException(required)
    try {
        return write()
    } catch (error: Exception) {
        if (error is DownloadSpaceException) throw error
        if (error.isDownloadStorageFull()) throw DownloadSpaceException(required, error)
        throw error
    }
}
