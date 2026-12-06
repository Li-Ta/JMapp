package io.jmapp.reader

import io.github.jukomu.jmcomic.api.exception.ResponseException
import java.net.SocketTimeoutException
import java.time.Instant
import okhttp3.Cookie
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class SessionRecoveryTest {
    private val unauthorized = ResponseException("""{"code":401,"error":"請先登入會員"}""")

    @Test
    fun expiredSessionCookieIsDiscardedAfterOneDay() {
        val host = "jm-test.invalid"
        val midnight = Instant.parse("2026-12-05T16:00:00Z").toEpochMilli()
        val expired = Cookie.Builder().name("AVS").value("old-test-cookie").hostOnlyDomain(host)
            .expiresAt(midnight).secure().build()
        val valid = Cookie.Builder().name("other").value("test-cookie").hostOnlyDomain(host)
            .expiresAt(midnight + 60_000).secure().build()
        assertEquals(listOf(expired, valid), listOf(expired, valid).validForSession(host, midnight - 1))
        assertEquals(listOf(valid), listOf(expired, valid).validForSession(host, midnight))
    }

    @Test
    fun unauthorizedRequestRecoversOnceAndRetriesOnTheNewSession() = runBlocking {
        val requests = mutableListOf<String>()
        var recoveries = 0
        val result = requestWithSessionRecovery("expired", recover = { old, error ->
            assertEquals("expired", old)
            assertSame(unauthorized, error)
            recoveries++
            "fresh"
        }) { connection ->
            requests.add(connection)
            if (connection == "expired") throw unauthorized
            "ready"
        }
        assertEquals("ready", result)
        assertEquals(listOf("expired", "fresh"), requests)
        assertEquals(1, recoveries)
    }

    @Test
    fun temporaryConnectionErrorDoesNotRecoverOrInvalidateTheSession() {
        val timeout = SocketTimeoutException()
        var recoveries = 0
        val result = assertThrows(SocketTimeoutException::class.java) {
            runBlocking {
                requestWithSessionRecovery("active", recover = { active, _ ->
                    recoveries++
                    active
                }) { throw timeout }
            }
        }
        assertSame(timeout, result)
        assertEquals(0, recoveries)
    }

    @Test
    fun aSecondUnauthorizedResponseDoesNotLoopOrDiscardRememberedLogin() {
        var recoveries = 0
        val result = assertThrows(SourceException::class.java) {
            runBlocking {
                requestWithSessionRecovery("expired", recover = { _, _ ->
                    recoveries++
                    "fresh"
                }) { throw unauthorized }
            }
        }
        assertEquals(1, recoveries)
        assertFalse(result.requiresLogin())
    }
}
