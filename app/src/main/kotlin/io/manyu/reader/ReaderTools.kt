package io.manyu.reader

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONObject

internal class ReaderSession {
    var sleepUntil by mutableLongStateOf(0L)
    var autoScrolling by mutableStateOf(false)

    fun setTimer(minutes: Int) {
        sleepUntil = if (minutes > 0) SystemClock.elapsedRealtime() + minutes.coerceAtMost(720) * 60_000L else 0L
    }

    companion object {
        val Saver = Saver<ReaderSession, Long>(
            save = { it.sleepUntil },
            restore = { deadline -> ReaderSession().apply { sleepUntil = deadline } },
        )
    }
}

internal enum class TapArea(val label: String) {
    Left("左侧"), Middle("中央"), Right("右侧"), Top("上方"), Bottom("下方"),
}

internal enum class TapCommand(val label: String) {
    Default("跟随模式"), Previous("向前一屏"), Next("向后一屏"), Menu("阅读菜单"),
    Immersive("沉浸切换"), Chapters("章节"), Comments("评论"), Nothing("无操作"),
}

internal fun readerTapArea(x: Float, y: Float): TapArea = when {
    y < 0.20f -> TapArea.Top
    y > 0.80f -> TapArea.Bottom
    x < 0.30f -> TapArea.Left
    x > 0.70f -> TapArea.Right
    else -> TapArea.Middle
}

internal data class ReaderOptions(
    val continuous: Boolean = true,
    val crop: Boolean = false,
    val twoPages: Boolean = false,
    val lockZoom: Boolean = false,
    val forwardOnly: Boolean = false,
    val lockRotation: Boolean = false,
    val doubleTap: Boolean = false,
    val floatingComments: Boolean = true,
    val speed: Int = 0,
    val areas: Map<TapArea, TapCommand> = emptyMap(),
) {
    fun command(area: TapArea, mode: ReaderMode): TapCommand {
        val assigned = areas[area] ?: TapCommand.Default
        if (assigned != TapCommand.Default) return assigned
        return when (area) {
            TapArea.Middle -> TapCommand.Menu
            TapArea.Top -> TapCommand.Previous
            TapArea.Bottom -> TapCommand.Next
            TapArea.Left -> if (mode == ReaderMode.HorizontalRtl) TapCommand.Next else TapCommand.Previous
            TapArea.Right -> if (mode == ReaderMode.HorizontalRtl) TapCommand.Previous else TapCommand.Next
        }
    }

    fun encode(): String = JSONObject()
        .put("continuous", continuous).put("crop", crop).put("twoPages", twoPages)
        .put("lockZoom", lockZoom).put("forwardOnly", forwardOnly).put("lockRotation", lockRotation)
        .put("doubleTap", doubleTap).put("floatingComments", floatingComments).put("speed", speed)
        .put("areas", JSONObject().apply { areas.forEach { (area, action) -> put(area.name, action.name) } })
        .toString()

    companion object {
        fun decode(raw: String?): ReaderOptions {
            val data = raw.asReaderJson() ?: return ReaderOptions()
            val areas = data.optJSONObject("areas")
            return ReaderOptions(
                continuous = data.optBoolean("continuous", true),
                crop = data.optBoolean("crop"),
                twoPages = data.optBoolean("twoPages"),
                lockZoom = data.optBoolean("lockZoom"),
                forwardOnly = data.optBoolean("forwardOnly"),
                lockRotation = data.optBoolean("lockRotation"),
                doubleTap = data.optBoolean("doubleTap"),
                floatingComments = data.optBoolean("floatingComments", true),
                speed = data.optInt("speed").takeIf { it in 10..320 } ?: 0,
                areas = buildMap {
                    for (area in TapArea.entries) {
                        val name = areas?.optString(area.name)
                        TapCommand.entries.firstOrNull { it.name == name }?.let { put(area, it) }
                    }
                },
            )
        }
    }
}

private fun String?.asReaderJson() = this?.let { runCatching { JSONObject(it) }.getOrNull() }

internal data class ReaderPlace(val chapterId: String, val position: ReadingPosition) {
    fun encode(): JSONObject = JSONObject()
        .put("id", chapterId).put("page", position.pageIndex)
        .put("offset", position.offsetFraction.toDouble()).put("ratio", position.aspectRatio.toDouble())

    companion object {
        fun decode(json: JSONObject?): ReaderPlace? {
            if (json == null) return null
            val chapter = json.optString("id").takeIf { it.isNotBlank() } ?: return null
            val page = json.optInt("page", -1).takeIf { it >= 0 } ?: return null
            val offset = json.optDouble("offset", 0.0).toFloat().takeIf { it in 0f..0.999f } ?: 0f
            val ratio = json.optDouble("ratio", 0.7).toFloat().takeIf { it in 0.04f..12f } ?: 0.7f
            return ReaderPlace(chapter, ReadingPosition(page, offset, ratio))
        }
    }
}

// A shorter placeholder would consume the offset and scroll past a long target page
// before its bitmap has a chance to load. Keep both measurements tied to one ratio.
internal fun ReadingPosition.onPage(lastIndex: Int): ReadingPosition {
    val index = pageIndex.coerceIn(0, lastIndex)
    return if (index == pageIndex) this else ReadingPosition(index)
}

internal fun ReadingPosition.offsetPixels(width: Int): Int {
    val height = (width / aspectRatio).roundToInt().coerceAtLeast(1)
    return (height * offsetFraction).roundToInt().coerceIn(0, height - 1)
}

internal fun ReadingPosition.inSpread(spread: Int, perSpread: Int, lastIndex: Int): ReadingPosition {
    if (pageIndex in 0..lastIndex && pageIndex / perSpread == spread) return this
    return ReadingPosition((spread * perSpread).coerceIn(0, lastIndex))
}

internal data class ReaderTrace(
    val current: ReaderPlace? = null,
    val previous: ReaderPlace? = null,
    val furthest: ReaderPlace? = null,
    val beforeJump: ReaderPlace? = null,
) {
    fun advance(place: ReaderPlace, order: Map<String, Int>): ReaderTrace {
        if (place.chapterId !in order || current == place) return this
        val newPage = current?.chapterId != place.chapterId || current.position.pageIndex != place.position.pageIndex
        val bigJump = current != null && when {
            current.chapterId != place.chapterId -> order[place.chapterId] != order[current.chapterId]?.plus(1)
            else -> abs(current.position.pageIndex - place.position.pageIndex) >= 5
        }
        val latest = maxOf(furthest ?: place, place, compareBy(
            { order[it.chapterId] ?: -1 }, { it.position.pageIndex }, { it.position.offsetFraction },
        ))
        return ReaderTrace(
            current = place,
            previous = if (newPage) current else previous,
            furthest = latest,
            beforeJump = if (bigJump) current else beforeJump,
        )
    }

    fun encode(): String = JSONObject()
        .put("current", current?.encode()).put("previous", previous?.encode())
        .put("furthest", furthest?.encode()).put("beforeJump", beforeJump?.encode()).toString()

    companion object {
        fun decode(raw: String?): ReaderTrace {
            val data = raw.asReaderJson() ?: return ReaderTrace()
            fun at(key: String) = ReaderPlace.decode(data.optJSONObject(key))
            return ReaderTrace(at("current"), at("previous"), at("furthest"), at("beforeJump"))
        }
    }
}

internal class ReaderToolStore(context: Context, comicId: String) {
    private val preferences = context.applicationContext.extras
    private val progressKey = "reader.progress.$comicId"

    fun options() = ReaderOptions.decode(preferences.getString("reader.options", null))
    fun history() = ReaderTrace.decode(preferences.getString(progressKey, null))
    fun update(options: ReaderOptions) = preferences.edit { putString("reader.options", options.encode()) }
    fun save(history: ReaderTrace) = preferences.edit { putString(progressKey, history.encode()) }
}

internal fun readerPrefetchCount(
    unmetered: Boolean,
    slowConnection: Boolean,
    fastReader: Boolean,
    availableMiB: Long,
    lowRamDevice: Boolean,
): Int = when {
    availableMiB < 16 -> 0
    slowConnection || lowRamDevice || availableMiB < 36 -> 1
    !unmetered -> if (fastReader) 2 else 1
    availableMiB < 64 -> 2
    fastReader && availableMiB >= 96 -> 6
    else -> 4
}

internal fun pageSpread(index: Int, count: Int, perSpread: Int, rtl: Boolean): List<Int> {
    val start = index * perSpread
    val pages = (start until minOf(count, start + perSpread)).toList()
    return if (rtl) pages.asReversed() else pages
}

// Match ContentScale.Fit: letterboxing is not part of the pannable image.
internal fun panLimit(viewport: Int, otherAxis: Int, ratio: Float, zoom: Float): Float {
    val fitted = minOf(viewport.toFloat(), otherAxis * ratio)
    return ((fitted * zoom - viewport) / 2f).coerceAtLeast(0f)
}
