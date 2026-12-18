package io.manyu.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.graphics.scale
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class DownloadQuality(val title: String, val maxWidth: Int, val webpQuality: Int) {
    Original("原画质", 0, 100),
    Balanced("均衡", 1440, 88),
    Compact("省空间", 960, 75);

    companion object {
        fun fromStored(value: String): DownloadQuality = entries.find { it.name == value } ?: Original
    }
}

private val downloadImageEncoding = Dispatchers.Default.limitedParallelism(1)

internal suspend fun ByteArray.forDownloadQuality(quality: DownloadQuality): ByteArray =
    if (quality == DownloadQuality.Original) this
    else withContext(downloadImageEncoding) { compressDownloadImage(quality) }

private fun ByteArray.compressDownloadImage(quality: DownloadQuality): ByteArray {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(this, 0, size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || !canCompressDownloadImage(bounds.outMimeType)) return this

    // A fixed decode budget keeps the size choice reproducible for later page repairs.
    val options = BitmapFactory.Options().apply {
        inSampleSize = pageSampleSize(bounds.outWidth, bounds.outHeight, quality.maxWidth, 4_000_000L)
    }
    val decoded = BitmapFactory.decodeByteArray(this, 0, size, options) ?: return this
    try {
        val bitmap = if (decoded.width > quality.maxWidth) {
            val height = (decoded.height.toDouble() * quality.maxWidth / decoded.width).roundToInt().coerceAtLeast(1)
            decoded.scale(quality.maxWidth, height)
        } else decoded
        try {
            val output = ByteArrayOutputStream()
            @Suppress("DEPRECATION")
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY
                else Bitmap.CompressFormat.WEBP
            return if (bitmap.compress(format, quality.webpQuality, output) && output.size() < size) output.toByteArray()
                else this
        } finally {
            if (bitmap !== decoded) bitmap.recycle()
        }
    } finally {
        decoded.recycle()
    }
}

private fun ByteArray.canCompressDownloadImage(mime: String?): Boolean = when (mime) {
    "image/jpeg" -> true
    "image/png" -> !isAnimatedPng()
    "image/webp" -> !isAnimatedWebp()
    else -> false
}

private fun ByteArray.isAnimatedWebp(): Boolean {
    // The animation flag is only present in a VP8X chunk.
    val extendedWebp = size > 20 && ByteBuffer.wrap(this).getInt(12) == 0x56503858
    return extendedWebp && (this[20].toInt() and 0x02) != 0
}

private fun ByteArray.isAnimatedPng(): Boolean {
    if (size < 8) return false
    val chunks = ByteBuffer.wrap(this)
    chunks.position(8)
    while (chunks.remaining() >= 12) {
        val length = chunks.int
        when (chunks.int) {
            0x6163544C -> return true // acTL
            0x49444154 -> return false // IDAT
        }
        if (length < 0 || length > chunks.remaining() - 4) return false
        chunks.position(chunks.position() + length + 4)
    }
    return false
}
