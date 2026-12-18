package io.manyu.reader

import android.graphics.Bitmap
import androidx.core.graphics.scale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class PageBounds(val x: Int, val y: Int, val width: Int, val height: Int)

// Only trim contiguous uniform white/black bands. Leave a sample of padding before the first artwork.
internal fun blankEdgeBounds(width: Int, height: Int, pixels: IntArray): PageBounds? {
    if (width < 24 || height < 24 || pixels.size != width * height) return null
    fun tone(rgb: Int): Int {
        val red = rgb shr 16 and 255
        val green = rgb shr 8 and 255
        val blue = rgb and 255
        return when {
            minOf(red, green, blue) >= 244 -> 1
            maxOf(red, green, blue) <= 11 -> -1
            else -> 0
        }
    }
    fun margin(length: Int, breadth: Int, index: (Int, Int) -> Int): Int {
        val base = tone(pixels[index(0, breadth / 2)])
        if (base == 0) return 0
        for (depth in 0..length / 5) {
            for (along in 0 until breadth) {
                if (tone(pixels[index(depth, along)]) != base) return (depth - 1).coerceAtLeast(0)
            }
        }
        return 0
    }
    val top = margin(height, width) { row, x -> row * width + x }
    val bottom = margin(height, width) { row, x -> (height - 1 - row) * width + x }
    val left = margin(width, height) { col, y -> y * width + col }
    val right = margin(width, height) { col, y -> y * width + width - 1 - col }
    if (top + left + right + bottom == 0) return null
    return PageBounds(left, top, width - left - right, height - top - bottom)
}

internal suspend fun Bitmap.readerBounds(): PageBounds? = withContext(Dispatchers.Default) {
    val w = minOf(width, 180)
    val h = minOf(height, 240)
    val pixels = IntArray(w * h)
    val small = this@readerBounds.scale(w, h, true)
    try {
        small.getPixels(pixels, 0, w, 0, 0, w, h)
    } finally {
        if (small !== this@readerBounds) small.recycle()
    }
    val bounds = blankEdgeBounds(w, h, pixels) ?: return@withContext null
    // Return a source rectangle for the painter. Do not allocate a second page-sized bitmap.
    val x = (width * (bounds.x.toFloat() / w)).roundToInt()
    val y = (height * (bounds.y.toFloat() / h)).roundToInt()
    PageBounds(
        x, y,
        (width * (bounds.width.toFloat() / w)).roundToInt().coerceIn(1, width - x),
        (height * (bounds.height.toFloat() / h)).roundToInt().coerceIn(1, height - y),
    )
}
