package io.jmapp.reader

import android.graphics.ImageDecoder
import android.os.Build
import java.nio.ByteBuffer

internal data class OfflineRepairTarget(val folderId: String, val chapterPages: Int, val pages: List<Int>)

internal data class OfflineRepairIssue(val chapter: OfflineChapter, val damaged: List<Int>)

internal data class OfflineInspection(
    val comicId: String,
    val scanned: Int = 0,
    val total: Int,
    val checking: Boolean = true,
    val issues: List<OfflineRepairIssue> = emptyList(),
    val inaccessible: List<String> = emptyList(),
)

// https://developer.android.com/reference/android/graphics/ImageDecoder
internal fun verifyOfflineImage(bytes: ByteArray) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize((maxOf(info.size.width, info.size.height) / 256).coerceAtLeast(1))
            decoder.setOnPartialImageListener { false }
        }.recycle()
    } else {
        decodePage(bytes, 64).recycle()
    }
}
