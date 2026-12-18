package io.manyu.reader

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

internal fun jmTimeMillis(value: String?): Long? {
    val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    text.toLongOrNull()?.let { epoch ->
        return when (epoch) {
            in 1L..9_999_999_999L -> epoch * 1_000
            in 1_000_000_000_000L..9_999_999_999_999L -> epoch
            else -> null
        }
    }
    val date = text.replace('/', '-').replace(' ', 'T')
    return runCatching {
        when {
            date.length == 10 -> LocalDate.parse(date).atStartOfDay().toInstant(ZoneOffset.ofHours(8))
            date.endsWith('Z') || date.contains('+') -> Instant.parse(date)
            else -> LocalDateTime.parse(date).toInstant(ZoneOffset.ofHours(8))
        }.toEpochMilli()
    }.getOrNull()
}

internal fun completionFromTags(tags: List<String>): Boolean? {
    val indicators = tags.mapNotNull {
        when (it.trim()) {
            "完结", "完結", "已完结", "已完結", "完结篇", "完結篇", "全一话", "全一話" -> true
            "连载", "連載", "连载中", "連載中" -> false
            else -> null
        }
    }
    return indicators.distinct().singleOrNull()
}
