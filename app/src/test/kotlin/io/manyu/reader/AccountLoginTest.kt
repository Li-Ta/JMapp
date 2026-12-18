package io.manyu.reader

import io.github.jukomu.jmcomic.api.exception.ResponseException
import io.github.jukomu.jmcomic.api.model.JmUserInfo
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountLoginTest {
    private val host = "jm-test.invalid"
    private val settings = "https://$host/setting".toHttpUrl()
    private val login = "https://$host/login".toHttpUrl()
    private val root = "https://$host/".toHttpUrl()
    private val guest = Cookie.parse(settings, "AVS=guest; Path=/; Secure")!!
    private val route = Cookie.parse(settings, "route=one; Path=/; Secure")!!
    private val signedIn = Cookie.Builder().name("AVS").value("member").domain(host).path("/").build()

    @Test
    fun firstLoginAndRenewalKeepRouteCookiesButNeverSubmitGuestSessions() {
        for (sessionHost in listOf(null, host)) {
            val jar = SessionCookies(sessionHost, forLogin = true)
            jar.saveFromResponse(settings, listOf(guest, route))
            assertEquals(listOf(route), jar.loadForRequest(login))
        }
    }

    @Test
    fun aGuestCookieOrAnEmptyLoginCookieCannotEstablishASession() {
        val jar = SessionCookies(forLogin = true)
        jar.saveFromResponse(settings, listOf(guest, route))
        assertThrows(SourceException::class.java) { jar.authenticatedCookies(host) }
        jar.saveFromResponse(login, listOf(Cookie.parse(login, "AVS=; Path=/")!!))
        assertThrows(SourceException::class.java) { jar.authenticatedCookies(host) }
    }

    @Test
    fun sdkSessionSurvivesLateSettingsResponseAndReachesAccountRequestsOnlyOnItsHost() {
        val jar = SessionCookies(forLogin = true)
        jar.saveFromResponse(settings, listOf(guest, route))
        // The SDK writes the login response's "s" to the root URL.
        jar.saveFromResponse(root, listOf(signedIn))
        jar.saveFromResponse(settings, listOf(guest))
        val active = SessionCookies(host, jar.authenticatedCookies(host))
        active.saveFromResponse(settings, listOf(guest))
        assertEquals(setOf(route, signedIn), active.loadForRequest(root).toSet())
        assertTrue(active.loadForRequest("https://another.invalid/".toHttpUrl()).isEmpty())
    }

    @Test
    fun aLoginSetCookieAlsoWorksWithoutTheSdkCookie() {
        val jar = SessionCookies(host, forLogin = true)
        jar.saveFromResponse(login, listOf(signedIn))
        assertEquals(listOf(signedIn), jar.authenticatedCookies(host))
    }

    @Test
    fun aRetryDoesNotResendThePreviousAvs() {
        val jar = SessionCookies(host, forLogin = true)
        jar.saveFromResponse(login, listOf(guest, route))
        assertEquals(listOf(route), jar.loadForRequest(login))
        assertThrows(SourceException::class.java) { jar.authenticatedCookies(host) }
    }

    @Test
    fun sdkSessionReplacesAnOverlappingLoginSetCookie() {
        val other = Cookie.Builder().name("AVS").value("earlier").domain("example.invalid").build()
        val subdomain = "member.example.invalid"
        val subdomainJar = SessionCookies(subdomain, forLogin = true)
        subdomainJar.saveFromResponse("https://$subdomain/login".toHttpUrl(), listOf(other))
        val member = Cookie.Builder().name("AVS").value("member").domain(subdomain).build()
        subdomainJar.saveFromResponse("https://$subdomain/".toHttpUrl(), listOf(member))
        assertEquals(listOf(member), subdomainJar.authenticatedCookies(subdomain))
    }

    @Test
    fun ambiguousUnauthorizedResponsesDoNotRejectRememberedCredentialsOrExposeServerText() {
        for (error in listOf(
            ResponseException("private-detail", 401),
            ResponseException("""{"code":401,"error":"請先登入會員","data":"private-detail"}""", 200),
            ResponseException("""{"code":401,"message":"密碼錯誤太多次，請稍後再試"}""", 200),
            ResponseException("<html>密码错误</html>", 401),
            ResponseException("""{"error":"密码错误""", 401),
        )) {
            val failure = assertThrows(SourceException::class.java) { loginAccount("reader") { throw error } }
            assertFalse(failure is LoginRejected)
            assertFalse(failure.requiresLogin())
            assertFalse(failure.sourceMessage().contains("密码"))
            assertFalse(failure.sourceMessage().contains("private-detail"))
        }
    }

    @Test
    fun explicitPasswordErrorRejectsCredentialsEvenWithAnHttpSuccessStatus() {
        val response = ResponseException("""Request failed with code: 200, error message: {"code":401,"errorMsg":"帳號或密碼錯誤"}""", 200)
        assertThrows(LoginRejected::class.java) { loginAccount("reader") { throw response } }
        val escaped = ResponseException("""{"code":400,"error":"\u5bc6\u7801\u9519\u8bef"}""", 200)
        assertThrows(LoginRejected::class.java) { loginAccount("reader") { throw escaped } }
        assertThrows(LoginRejected::class.java) { loginAccount("reader") { user("", "密碼錯誤") } }
    }

    @Test
    fun verificationOrRateLimitGivesActionableAdviceAndKeepsCredentials() {
        val verification = ResponseException("""{"code":401,"errorMsg":"請輸入驗證碼"}""", 200)
        val failure = assertThrows(SourceException::class.java) { loginAccount("reader") { throw verification } }
        assertFalse(failure is LoginRejected)
        assertTrue(failure.sourceMessage().contains("验证"))
        val limited = assertThrows(SourceException::class.java) {
            loginAccount("reader") { throw ResponseException("too many requests", 429) }
        }
        assertTrue(limited.sourceMessage().contains("频繁"))
    }

    @Test
    fun missingOrInvalidUserIdNeverSignsInOrRejectsCredentials() {
        for (id in listOf("", "0", "00", "12-3")) {
            val failure = assertThrows(SourceException::class.java) { loginAccount("reader") { user(id) } }
            assertFalse(failure is LoginRejected)
            assertFalse(failure.sourceMessage().contains("密码"))
        }
    }

    @Test
    fun validUserIdAcceptsWhitespaceAndPreservesTheProfile() {
        assertEquals(Account("123", "reader", "Reader", "LV2"), loginAccount("reader") { user(" 123 ") })
    }

    private fun user(id: String, message: String = "") = JmUserInfo(
        id, "reader", "", false, "", "Reader", "", message, 0, 0, 2, "LV2", 0, 0, 0.0, 0,
    )
}
