package io.jmapp.reader

import java.net.SocketTimeoutException
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckInRegressionTest {
    @Test
    fun submittedCheckInWaitsForTheServerWithoutPostingAgain() = runBlocking {
        val delays = mutableListOf<Long>()
        var queries = 0
        var submissions = 0
        val confirmed = submitAndConfirmCheckIn(
            status = {
                queries++
                if (queries == 3) throw SocketTimeoutException()
                DailyStatus(8, queries >= 4, 2)
            },
            submit = { event ->
                assertEquals(8, event)
                submissions++
            },
            wait = { delays.add(it) },
        )
        assertEquals(true, confirmed.signedToday)
        assertEquals(1, submissions)
        assertEquals(listOf(0L, 1_000L, 2_000L), delays)
    }

    @Test
    fun aTimedOutSubmissionCanStillBeConfirmedByReadingTheCalendar() = runBlocking {
        var submitted = false
        val confirmed = submitAndConfirmCheckIn(
            status = { DailyStatus(8, submitted, 1) },
            submit = {
                submitted = true
                throw SocketTimeoutException()
            },
            wait = {},
        )
        assertEquals(true, confirmed.signedToday)
    }

    @Test
    fun unconfirmedSubmissionExposesRefreshAndReadsALimitedNumberOfTimes() {
        var queries = 0
        val delays = mutableListOf<Long>()
        val error = assertThrows(CheckInUnconfirmed::class.java) {
            runBlocking {
                submitAndConfirmCheckIn(
                    status = {
                        queries++
                        DailyStatus(8, false, 1)
                    },
                    submit = {},
                    wait = { delays.add(it) },
                )
            }
        }
        assertEquals(5, queries)
        assertEquals(listOf(0L, 1_000L, 2_000L, 4_000L), delays)
        assertEquals(CheckInAction.Refresh, checkInAction(error))
        assertEquals(CheckInAction.Retry, checkInAction(SocketTimeoutException()))
        assertEquals(CheckInAction.SignIn, checkInAction(SessionExpired()))
    }

    @Test
    fun aVisibleProfileRefreshesAtShanghaiMidnight() = runBlocking {
        val shanghai = dailyCheckInZone
        var current = ZonedDateTime.of(2026, 12, 31, 23, 59, 59, 500_000_000, shanghai)
        val dates = mutableListOf<LocalDate>()
        val delays = mutableListOf<Long>()
        refreshOnCheckInDateChange(
            now = { current },
            wait = { millis ->
                delays.add(millis)
                current = current.plusNanos(millis * 1_000_000)
            },
            refresh = {
                dates.add(current.toLocalDate())
                current.takeIf { dates.size < 2 }
            },
        )
        assertEquals(listOf(LocalDate.of(2026, 12, 31), LocalDate.of(2027, 1, 1)), dates)
        assertEquals(listOf(500L), delays)
        assertTrue(current.hour == 0 && current.minute == 0)
    }
}
