package io.jmapp.reader

import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal data class DailyStatus(val eventId: Int, val signedToday: Boolean?, val signedDays: Int)

internal val dailyCheckInZone: ZoneId = ZoneId.of("Asia/Shanghai")

internal class CheckInUnconfirmed : SourceException("签到已提交，服务尚未确认结果")

internal enum class CheckInAction(val label: String) {
    Refresh("刷新状态"), Retry("重试"), SignIn("重新登录"),
}

internal sealed interface DailyCheckInState {
    data object Loading : DailyCheckInState
    data class Ready(val status: DailyStatus) : DailyCheckInState
    data class Failed(val message: String, val action: CheckInAction) : DailyCheckInState
}

internal fun checkInAction(error: Exception): CheckInAction = when {
    error.requiresLogin() -> CheckInAction.SignIn
    error is CheckInUnconfirmed -> CheckInAction.Refresh
    else -> CheckInAction.Retry
}

// The calendar can lag behind the POST, even when the POST times out after recording a check-in.
internal suspend fun submitAndConfirmCheckIn(
    status: suspend () -> DailyStatus,
    submit: suspend (Int) -> Unit,
    wait: suspend (Long) -> Unit = { delay(it) },
): DailyStatus {
    val before = status()
    if (before.signedToday == true || before.eventId <= 0) return before

    val submissionFailure = try {
        submit(before.eventId)
        null
    } catch (error: Exception) {
        if (error is CancellationException || error.requiresLogin()) throw error
        error
    }
    for (waitMillis in listOf(0L, 1_000L, 2_000L, 4_000L)) {
        wait(waitMillis)
        val refreshed = try {
            status()
        } catch (error: Exception) {
            if (error is CancellationException || error.requiresLogin()) throw error
            null
        }
        if (refreshed?.signedToday == true) return refreshed
    }
    throw submissionFailure ?: CheckInUnconfirmed()
}

internal suspend fun refreshOnCheckInDateChange(
    now: () -> ZonedDateTime = { ZonedDateTime.now(dailyCheckInZone) },
    wait: suspend (Long) -> Unit = { delay(it) },
    refresh: suspend () -> ZonedDateTime?,
) {
    var refreshedOn: LocalDate? = null
    while (true) {
        var current = now()
        if (refreshedOn != current.toLocalDate()) {
            current = refresh() ?: return
            refreshedOn = current.toLocalDate()
        }
        val nextMidnight = current.toLocalDate().plusDays(1).atStartOfDay(dailyCheckInZone)
        // Check the wall clock periodically in case the device time changes while the page is open.
        // https://kotlinlang.org/api/kotlinx.coroutines/kotlinx-coroutines-core/kotlinx.coroutines/delay.html
        wait(Duration.between(current, nextMidnight).toMillis().coerceIn(1L, 60_000L))
    }
}
