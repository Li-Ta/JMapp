package io.jmapp.reader

import android.content.Context
import android.os.Build
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import android.system.ErrnoException
import android.system.OsConstants
import java.io.File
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
        it is SocketException || it is UnknownHostException || it is SSLException || it is ImageHttpError
    } -> DownloadFailureType.Network
    else -> DownloadFailureType.Other
}

internal class DownloadStorage(private val context: Context) {
    private val volumes = context.getSystemService(StorageManager::class.java)

    // https://developer.android.com/reference/android/os/StatFs#getAvailableBytes()
    fun availableBytes(location: DownloadLocation): Long? = try {
        val tree = location.tree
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
