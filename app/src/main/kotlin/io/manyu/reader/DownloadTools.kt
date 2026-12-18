package io.manyu.reader

import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal fun OfflineChapter.verifyChecksum(index: Int, data: ByteArray) {
    val expected = checksums.getOrNull(index) ?: return
    if (digest(data) != expected) throw SourceException("第 ${index + 1} 页与原下载不一致，请检查下载")
}

internal fun List<DownloadTask>.inDownloadOrder(keys: List<OfflineKey>): List<DownloadTask> {
    // The worker may have completed an item or received new tasks while the editor was open.
    val ranks = keys.withIndex().associate { it.value to it.index }
    return sortedBy { ranks[it.key] ?: Int.MAX_VALUE }
}

internal fun estimateDownloadBytes(remaining: Int, done: Int, bytesDone: Long): Long {
    if (remaining <= 0) return 0
    val perPage = if (done > 0 && bytesDone > 0) bytesDone / done else 256L * 1024L
    return perPage.coerceAtLeast(1) * remaining
}

internal data class CbzExport(val comicId: String, val done: Int, val total: Int)

internal fun cbzName(title: String, comicId: String): String {
    val name = title.map { if (it.isISOControl() || it in "/\\:*?\"<>|") '_' else it }.joinToString("")
    return name.trim(' ', '.').take(80).trimEnd { it.isHighSurrogate() || it == ' ' || it == '.' }
        .ifBlank { "JM" + comicId.filter { it in '0'..'9' }.take(32) } + ".cbz"
}

private fun cbzExtension(mime: String): String =
    when (mime.lowercase()) {
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/gif" -> "gif"
        "image/webp" -> "webp"
        "image/avif" -> "avif"
        "image/heif", "image/heic" -> "heic"
        "image/bmp" -> "bmp"
        else -> throw SourceException("章节中的图片格式不支持导出")
    }

internal fun ZipOutputStream.writeCbzPage(chapter: Int, page: Int, mime: String, data: ByteArray) {
    val extension = cbzExtension(mime)
    val chapterNumber = chapter.toString().padStart(6, '0')
    val pageNumber = page.toString().padStart(6, '0')
    val entry = ZipEntry("$chapterNumber/$pageNumber.$extension").apply {
        method = ZipEntry.STORED
        size = data.size.toLong()
        crc = CRC32().apply { update(data) }.value
    }
    putNextEntry(entry)
    write(data)
    closeEntry()
}

internal suspend fun OfflineComic.writeCbz(
    openDestination: () -> OutputStream,
    readPage: suspend (OfflineChapter, Int) -> ByteArray,
    inspect: (ByteArray, Int) -> String = { bytes, page ->
        verifyOfflineImage(bytes)
        offlineImageMimeType(bytes, page)
    },
    onProgress: (Int) -> Unit,
) {
    // Check the complete source before writing any archive entries. Keeping only the
    // digest + MIME type avoids buffering an entire book or making a second file.
    val verified = mutableListOf<Pair<String, String>>()
    for (chapter in chapters) {
        for (page in 0 until chapter.pageCount) {
            currentCoroutineContext().ensureActive()
            val data = readPage(chapter, page)
            val hash = digest(data)
            if (chapter.checksums.getOrNull(page)?.let { it != hash } == true) {
                throw SourceException("第 ${chapterNumber(chapter)} 章第 ${page + 1} 页校验失败，请先检查下载")
            }
            val mime = inspect(data, page + 1)
            cbzExtension(mime) // Fail before opening or truncating the destination.
            verified += hash to mime
            onProgress(verified.size)
        }
    }
    currentCoroutineContext().ensureActive()
    ZipOutputStream(openDestination().buffered()).use { archive ->
        var done = 0
        for (chapter in chapters) {
            for (page in 0 until chapter.pageCount) {
                currentCoroutineContext().ensureActive()
                val data = readPage(chapter, page)
                val (hash, mime) = verified[done]
                if (digest(data) != hash) throw SourceException("原文件在导出过程中发生变化，请先检查下载")
                archive.writeCbzPage(chapterNumber(chapter), page + 1, mime, data)
                onProgress(verified.size + ++done)
            }
        }
    }
}
