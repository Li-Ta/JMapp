
package io.jmapp.reader

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import android.util.Log
import io.github.jukomu.jmcomic.api.enums.FavoriteFolderType
import io.github.jukomu.jmcomic.api.exception.ResponseException
import io.github.jukomu.jmcomic.api.model.FavoriteQuery
import io.github.jukomu.jmcomic.api.model.JmDailyCheckInStatus
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.KeyStore
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import org.json.JSONArray
import org.json.JSONObject

internal data class Account(
    val id: String,
    val username: String,
    val displayName: String,
    val level: String,
)

internal data class DailyStatus(val eventId: Int, val signedToday: Boolean?, val signedDays: Int)

internal val dailyCheckInZone: ZoneId = ZoneId.of("Asia/Shanghai")

internal class SessionExpired(cause: Throwable? = null) : SourceException("登录会话已过期，请重新登录", cause)

internal class FavoriteMoveUnconfirmed(cause: Exception) :
    IOException("已收藏，暂时无法确认移动结果，可以再试一次", cause)

private class RememberedLogin(val username: String, val password: String)

private class LoginRejected(cause: Throwable? = null) : SourceException("登录失败，请核对 JM 账号和密码", cause)

private data class AccountSession(
    val account: Account,
    val host: String,
    val cookies: List<Cookie>,
    val rememberedLogin: RememberedLogin? = null,
)

internal class AccountSource(context: Context) {
    private class ActiveSession(var saved: AccountSession, var cookies: SessionCookies) {
        var client: JmApiClient? = null
    }

    private data class AccountConnection(val session: ActiveSession, val account: Account, val api: JmApiClient)

    private val vault = SessionVault(context)
    private val lock = Mutex()
    private var restored = false
    private var active: ActiveSession? = null
    @Volatile private var favoriteOrder: FavoriteOrder? = null

    suspend fun restore(): Account? = withContext(Dispatchers.IO) {
        lock.withLock { activeSession()?.saved?.account }
    }

    suspend fun signIn(username: String, password: String, keepSignedIn: Boolean): Account = withContext(Dispatchers.IO) {
        lock.withLock {
            val authenticated = authenticate(username, password)
            val saved = if (keepSignedIn) {
                authenticated.copy(rememberedLogin = RememberedLogin(username, password))
            } else {
                authenticated
            }
            installSession(saved)
            saved.account
        }
    }

    // https://jmcomic-api-java.readthedocs.io/zh-cn/latest/features/user-checkin/#_1
    private fun authenticate(username: String, password: String, sessionHost: String? = null): AccountSession {
        val loginCookies = SessionCookies(sessionHost)
        return newJmClient(sessionHost = sessionHost, cookieJar = loginCookies).use { api ->
            val user = try {
                api.login(username, password)
            } catch (error: ResponseException) {
                if (error.requiresLogin()) throw LoginRejected(error)
                throw error
            }
            val userId = user.uid().orEmpty()
            if (userId.isEmpty() || userId.any { it !in '0'..'9' }) throw LoginRejected()
            val host = api.usedDomain ?: throw SourceException("服务没有返回有效的登录会话")
            val cookies = loginCookies.forHost(host)
            if (cookies.isEmpty()) throw SourceException("服务没有返回有效的登录会话")
            val name = user.username().orEmpty().ifBlank { username }
            AccountSession(
                account = Account(
                    id = userId,
                    username = name,
                    displayName = user.firstName().orEmpty().ifBlank { name },
                    level = user.levelName().orEmpty(),
                ),
                host = host,
                cookies = cookies,
            )
        }
    }

    suspend fun favorites(folder: Int, order: FavoriteOrder, page: Int): FavoritesPage = withContext(Dispatchers.IO) {
        favoriteOrder = order
        try {
            val query = FavoriteQuery.Builder().folderId(folder).page(page).build()
            accountRequest { connection -> connection.api.getFavorites(query).asFavorites(connection.api, page) }
        } finally {
            favoriteOrder = null
        }
    }

    suspend fun createFavoriteFolder(title: String): Unit = withContext(Dispatchers.IO) {
        val result = accountRequest { it.api.manageFavoriteFolder(FavoriteFolderType.ADD, "0", title, null) }
        if (!result.isOk) throw SourceException("图源没有确认创建目录，请刷新后查看")
    }

    // https://jmcomic-api-java.readthedocs.io/zh-cn/latest/features/favorite/
    suspend fun renameFavoriteFolder(folderId: Int, title: String): Unit = withContext(Dispatchers.IO) {
        require(folderId > 0)
        val result = accountRequest { it.api.manageFavoriteFolder(FavoriteFolderType.EDIT, folderId.toString(), title, null) }
        if (!result.isOk) throw SourceException("图源暂未确认重命名，请刷新目录后查看")
    }

    suspend fun deleteFavoriteFolder(folderId: Int): Unit = withContext(Dispatchers.IO) {
        require(folderId > 0)
        val result = accountRequest { it.api.manageFavoriteFolder(FavoriteFolderType.DELETE, folderId.toString(), null, null) }
        if (!result.isOk) throw SourceException("图源暂未确认删除，请刷新目录后查看")
    }

    suspend fun favoriteOptions(albumId: String): FavoriteOptions = withContext(Dispatchers.IO) {
        val folders = favorites(0, FavoriteOrder.Saved, 1).folders.filter { it.id > 0 }
        val saved = accountRequest { it.api.getAlbum(albumId).isFavorite }
        FavoriteOptions(saved, folders)
    }

    // v1.1.13 toggles the album first, then moves it through the folder API.
    // https://jmcomic-api-java.readthedocs.io/zh-cn/latest/features/favorite/
    suspend fun updateFavorite(albumId: String, folder: FavoriteFolder?, addIfMissing: Boolean = true) = withContext(Dispatchers.IO) {
        val before = accountRequest { it.api.getAlbum(albumId).isFavorite }
        val targetSaved = folder != null
        if (!before && targetSaved && !addIfMissing) throw SourceException("这部漫画已不在收藏中")
        if (before != targetSaved) {
            try {
                accountRequest { it.api.toggleAlbumFavorite(albumId, "0") }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // The request can succeed on the server even when the connection drops.
                val confirmed = try {
                    accountRequest { it.api.getAlbum(albumId).isFavorite } == targetSaved
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (!confirmed) throw error
            }
        }
        if (folder != null && folder.id > 0) {
            try {
                val result = accountRequest {
                    it.api.manageFavoriteFolder(FavoriteFolderType.MOVE, folder.id.toString(), null, albumId)
                }
                if (!result.isOk) throw SourceException("图源暂未确认目录变更")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                throw FavoriteMoveUnconfirmed(error)
            }
        }
    }

    suspend fun status(): DailyStatus = withContext(Dispatchers.IO) {
        dailyStatus()
    }

    private suspend fun dailyStatus(): DailyStatus = accountRequest {
        it.api.getDailyCheckInStatus(it.account.id).toDailyStatus()
    }

    // Always use the account ID from the authenticated session and confirm the result on the server.
    // https://jmcomic-api-java.readthedocs.io/zh-cn/latest/features/user-checkin/#_5
    suspend fun checkIn(): DailyStatus = withContext(Dispatchers.IO) {
        val before = dailyStatus()
        if (before.signedToday == true || before.eventId <= 0) return@withContext before

        val submissionFailure = try {
            accountRequest { it.api.doDailyCheckin(it.account.id, before.eventId.toString()) }
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.requiresLogin()) throw e
            e
        }

        // The calendar can lag behind the POST, even when the POST times out after recording a check-in.
        for (waitMillis in listOf(0L, 1_000L, 2_000L, 4_000L)) {
            delay(waitMillis)
            val refreshed = try {
                dailyStatus()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.requiresLogin()) throw e
                null
            }
            if (refreshed?.signedToday == true) return@withContext refreshed
        }
        throw submissionFailure ?: SourceException("签到已提交，服务暂未确认结果，请刷新状态")
    }

    suspend fun signOut(revokeRemote: Boolean = true): Unit = withContext(Dispatchers.IO) {
        val previous = lock.withLock { forgetSession() }
        previous?.client?.use { api ->
            if (revokeRemote) {
                try {
                    api.logout()
                } catch (_: Exception) {
                    // The local session has already been removed.
                }
            }
        }
    }

    suspend fun <T : Any> readWithAccount(load: (JmApiClient) -> T): T? = withContext(Dispatchers.IO) {
        val connection = openConnection() ?: return@withContext null
        requestWithSession(connection) { load(it.api) }
    }

    private suspend fun <T> accountRequest(load: (AccountConnection) -> T): T =
        requestWithSession(openConnection() ?: throw SessionExpired(), load)

    private suspend fun <T> requestWithSession(connection: AccountConnection, load: (AccountConnection) -> T): T {
        try {
            return load(connection)
        } catch (error: Exception) {
            if (error is CancellationException || !error.requiresLogin()) throw error
            val refreshed = lock.withLock {
                val session = active ?: throw SessionExpired(error)
                if (session !== connection.session) throw CancellationException("JM account changed")
                // Another request may have already renewed this session while this request was in flight.
                if (session.client === connection.api && !renewSession(session)) throw SessionExpired(error)
                connectionFor(session)
            }
            return try {
                load(refreshed)
            } catch (retryError: Exception) {
                if (retryError is CancellationException || !retryError.requiresLogin()) throw retryError
                throw SourceException("JM 暂时无法确认登录状态，请稍后重试")
            }
        }
    }

    private suspend fun openConnection(): AccountConnection? = lock.withLock {
        val session = activeSession() ?: return@withLock null
        if (session.cookies.forHost(session.saved.host).isEmpty() && !renewSession(session)) return@withLock null
        connectionFor(session)
    }

    private fun connectionFor(session: ActiveSession): AccountConnection {
        val host = session.saved.host
        val api = session.client ?: run {
            val sorting = Interceptor { chain -> chain.proceed(chain.request().withFavoriteOrder(host, favoriteOrder)) }
            newJmClient(host, sorting, cacheAlbums = false, cookieJar = session.cookies).also { session.client = it }
        }
        return AccountConnection(session, session.saved.account, api)
    }

    private fun renewSession(session: ActiveSession): Boolean {
        val saved = session.saved
        val login = saved.rememberedLogin ?: return false
        val authenticated = try {
            authenticate(login.username, login.password, saved.host).also {
                if (it.account.id != saved.account.id) throw LoginRejected()
            }
        } catch (error: LoginRejected) {
            forgetSession()?.client?.close()
            throw SessionExpired(error)
        } catch (error: Exception) {
            if (error is CancellationException || !error.requiresLogin()) throw error
            throw SourceException("暂时无法恢复登录，请稍后重试")
        }
        installSession(authenticated.copy(rememberedLogin = login), session)
        return true
    }

    private fun installSession(saved: AccountSession, reuse: ActiveSession? = null) {
        val previous = active
        val oldClient = previous?.client
        val cookies = persistentCookies(saved)
        previous?.cookies?.stopSavingAfter { vault.save(saved) } ?: vault.save(saved)
        active = reuse?.apply {
            this.saved = saved
            this.cookies = cookies
            client = null
        } ?: ActiveSession(saved, cookies)
        restored = true
        oldClient?.close()
    }

    private fun forgetSession(): ActiveSession? {
        val previous = active
        previous?.cookies?.stopSavingAfter(vault::clear) ?: vault.clear()
        active = null
        restored = true
        return previous
    }

    private fun activeSession(): ActiveSession? {
        if (!restored) {
            active = vault.read()?.let { ActiveSession(it, persistentCookies(it)) }
            restored = true
        }
        return active
    }

    private fun persistentCookies(session: AccountSession): SessionCookies =
        SessionCookies(session.host, session.cookies) { cookies ->
            try {
                vault.save(session.copy(cookies = cookies))
            } catch (_: Exception) {
                Log.w("JMapp", "Could not save updated JM session")
            }
        }
}

private val unauthorizedApiCode = Regex(""""code"\s*:\s*401\b""")

internal fun Exception.requiresLogin(): Boolean =
    generateSequence<Throwable>(this) { it.cause }.take(8).any { error ->
        when (error) {
            is SessionExpired -> true
            is ResponseException -> {
                val message = error.message.orEmpty()
                error.errorCode == 401 || unauthorizedApiCode.containsMatchIn(message) ||
                    message.contains("請先登入") || message.contains("请先登录")
            }
            else -> false
        }
    }

internal fun JmDailyCheckInStatus.toDailyStatus(today: LocalDate = LocalDate.now(dailyCheckInZone)): DailyStatus {
    val calendar = record().orEmpty().flatten()
    return DailyStatus(
        eventId = dailyId(),
        signedToday = calendar.firstOrNull { matchesDate(it.date().orEmpty(), today) }?.signed(),
        signedDays = calendar.count { it.signed() == true },
    )
}

private fun matchesDate(value: String, date: LocalDate): Boolean {
    val day = value.trim()
    if (day == date.format(DateTimeFormatter.BASIC_ISO_DATE)) return true
    val fields = day.replace('年', '-').replace('月', '-').removeSuffix("日")
        .replace('/', '-').split('-').map { it.toIntOrNull() ?: return false }
    return when (fields.size) {
        1 -> fields[0] == date.dayOfMonth
        2 -> fields[0] == date.monthValue && fields[1] == date.dayOfMonth
        3 -> fields[0] == date.year && fields[1] == date.monthValue && fields[2] == date.dayOfMonth
        else -> false
    }
}

private fun sessionUrl(host: String): HttpUrl? = "https://$host/".toHttpUrlOrNull()?.takeIf {
    it.host == host && it.username.isEmpty() && it.password.isEmpty()
}

private fun Cookie.belongsTo(host: String): Boolean = host == domain || (!hostOnly && host.endsWith(".$domain"))

private fun Collection<Cookie>.validFor(host: String): List<Cookie> {
    if (sessionUrl(host) == null) return emptyList()
    val now = System.currentTimeMillis()
    return filter { it.expiresAt > now && it.belongsTo(host) }
}

private class SessionCookies(
    private val host: String? = null,
    initial: List<Cookie> = emptyList(),
    private var onChange: ((List<Cookie>) -> Unit)? = null,
) : CookieJar {
    private var stored = initial.associateBy { it.key() }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!accepts(url)) return emptyList()
        val now = System.currentTimeMillis()
        return stored.values.filter { it.expiresAt > now && it.matches(url) }.sortedByDescending { it.path.length }
    }

    @Synchronized
    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!accepts(url)) return
        val now = System.currentTimeMillis()
        val updated = stored.toMutableMap()
        for (cookie in cookies.filter { it.belongsTo(url.host) }) {
            if (cookie.expiresAt > now) updated[cookie.key()] = cookie else updated.remove(cookie.key())
        }
        updated.values.removeAll { it.expiresAt <= now }
        if (updated != stored) {
            stored = updated
            onChange?.invoke(updated.values.toList())
        }
    }

    @Synchronized
    fun forHost(host: String): List<Cookie> = stored.values.validFor(host)

    @Synchronized
    fun stopSavingAfter(commit: () -> Unit) {
        commit()
        onChange = null
    }

    private fun accepts(url: HttpUrl): Boolean = url.isHttps && (host == null || url.host == host)

    private fun Cookie.key() = Triple(name, domain, path)
}

private class SessionVault(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "jm-session"))
    private val keyAlias = "jmapp-account-session"
    private val cipherName = "AES/GCM/NoPadding"

    // https://developer.android.com/privacy-and-security/keystore#UsingAndroidKeyStore
    private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(keyAlias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    fun save(session: AccountSession) {
        val user = session.account
        val contents = JSONObject()
            .put("id", user.id).put("username", user.username).put("displayName", user.displayName)
            .put("level", user.level).put("host", session.host)
            .put("cookies", JSONArray().apply { session.cookies.forEach { put(it.toString()) } })
        session.rememberedLogin?.let { login ->
            contents.put("rememberedLogin", JSONObject().put("username", login.username).put("password", login.password))
        }
        val cipher = Cipher.getInstance(cipherName)
        cipher.init(Cipher.ENCRYPT_MODE, checkNotNull(key(create = true)))
        val payload = JSONObject()
            .put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("data", Base64.encodeToString(cipher.doFinal(contents.toString().toByteArray(Charsets.UTF_8)), Base64.NO_WRAP))
            .toString().toByteArray(Charsets.UTF_8)
        val stream = file.startWrite()
        try {
            stream.write(payload)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    fun read(): AccountSession? {
        val bytes = try {
            file.readFully()
        } catch (_: FileNotFoundException) {
            return null
        }
        return try {
            decode(bytes)
        } catch (_: Exception) {
            Log.w("JMapp", "Could not read saved JM session")
            null
        }
    }

    private fun decode(bytes: ByteArray): AccountSession? {
        val sessionKey = key(create = false) ?: return null
        val outer = JSONObject(bytes.toString(Charsets.UTF_8))
        val cipher = Cipher.getInstance(cipherName)
        cipher.init(Cipher.DECRYPT_MODE, sessionKey, GCMParameterSpec(128, Base64.decode(outer.getString("iv"), Base64.NO_WRAP)))
        val data = JSONObject(cipher.doFinal(Base64.decode(outer.getString("data"), Base64.NO_WRAP)).toString(Charsets.UTF_8))
        val host = data.getString("host")
        val url = sessionUrl(host) ?: return null
        val headers = data.getJSONArray("cookies")
        val cookies = (0 until headers.length())
            .mapNotNull { index -> Cookie.parse(url, headers.getString(index)) }.validFor(host)
        val rememberedLogin = data.optJSONObject("rememberedLogin")?.let { login ->
            val username = login.optString("username")
            val password = login.optString("password")
            if (username.isNotBlank() && password.isNotEmpty()) RememberedLogin(username, password) else null
        }
        if (cookies.isEmpty() && rememberedLogin == null) return null
        val id = data.getString("id")
        if (id.isEmpty() || id.any { it !in '0'..'9' }) return null
        return AccountSession(
            Account(id, data.getString("username"), data.getString("displayName"), data.getString("level")),
            host,
            cookies,
            rememberedLogin,
        )
    }

    fun clear() {
        file.delete()
        if (file.baseFile.exists()) throw IOException("无法清除本地登录会话")
    }
}
