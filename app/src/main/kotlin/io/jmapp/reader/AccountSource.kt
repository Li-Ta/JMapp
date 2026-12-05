
package io.jmapp.reader

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import io.github.jukomu.jmcomic.api.enums.FavoriteFolderType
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
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.Interceptor
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject

internal data class Account(
    val id: String,
    val username: String,
    val displayName: String,
    val level: String,
)

internal data class DailyStatus(val eventId: Int, val signedToday: Boolean?, val signedDays: Int)

internal class SessionExpired : IOException("登录会话已过期，请重新登录")

internal class FavoriteMoveUnconfirmed(cause: Exception) :
    IOException("已收藏，暂时无法确认移动结果，可以再试一次", cause)

private data class AccountSession(val account: Account, val host: String, val cookies: List<Cookie>)

internal class AccountSource(context: Context) {
    private val vault = SessionVault(context)
    private var session: AccountSession? = null
    private var client: JmApiClient? = null
    @Volatile private var favoriteOrder: FavoriteOrder? = null

    suspend fun restore(): Account? = withContext(Dispatchers.IO) {
        session = vault.read()
        session?.account
    }

    // https://jmcomic-api-java.readthedocs.io/zh-cn/latest/features/user-checkin/#_1
    suspend fun signIn(username: String, password: String): Account = withContext(Dispatchers.IO) {
        val authenticated = newJmClient().use { api ->
            val user = api.login(username, password)
            val userId = user.uid().orEmpty()
            if (userId.isEmpty() || userId.any { it !in '0'..'9' }) {
                throw SourceException("登录失败，请核对 JM 账号和密码")
            }
            val host = api.usedDomain ?: throw SourceException("服务没有返回有效的登录会话")
            val name = user.username().orEmpty().ifBlank { username }
            val cookies = api.cookies.validFor(host)
            if (cookies.isEmpty()) throw SourceException("服务没有返回有效的登录会话")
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
        vault.save(authenticated)
        client?.close()
        client = null
        session = authenticated
        authenticated.account
    }

    suspend fun favorites(folder: Int, order: FavoriteOrder, page: Int): FavoritesPage = withContext(Dispatchers.IO) {
        val api = accountClient()
        favoriteOrder = order
        try {
            api.getFavorites(FavoriteQuery.Builder().folderId(folder).page(page).build()).asFavorites(api, page)
        } finally {
            favoriteOrder = null
        }
    }

    suspend fun createFavoriteFolder(title: String): Unit = withContext(Dispatchers.IO) {
        val result = accountClient().manageFavoriteFolder(FavoriteFolderType.ADD, "0", title, null)
        if (!result.isOk) throw SourceException("图源没有确认创建目录，请刷新后查看")
    }

    // https://jmcomic-api-java.readthedocs.io/zh-cn/latest/features/favorite/
    suspend fun renameFavoriteFolder(folderId: Int, title: String): Unit = withContext(Dispatchers.IO) {
        require(folderId > 0)
        val result = accountClient().manageFavoriteFolder(FavoriteFolderType.EDIT, folderId.toString(), title, null)
        if (!result.isOk) throw SourceException("图源暂未确认重命名，请刷新目录后查看")
    }

    suspend fun deleteFavoriteFolder(folderId: Int): Unit = withContext(Dispatchers.IO) {
        require(folderId > 0)
        val result = accountClient().manageFavoriteFolder(FavoriteFolderType.DELETE, folderId.toString(), null, null)
        if (!result.isOk) throw SourceException("图源暂未确认删除，请刷新目录后查看")
    }

    suspend fun favoriteOptions(albumId: String): FavoriteOptions = withContext(Dispatchers.IO) {
        val api = accountClient()
        val saved = api.getAlbum(albumId).isFavorite
        val folders = favorites(0, FavoriteOrder.Saved, 1).folders.filter { it.id > 0 }
        FavoriteOptions(saved, folders)
    }

    // v1.1.13 toggles the album first, then moves it through the folder API.
    // https://jmcomic-api-java.readthedocs.io/zh-cn/latest/features/favorite/
    suspend fun updateFavorite(albumId: String, folder: FavoriteFolder?, addIfMissing: Boolean = true) = withContext(Dispatchers.IO) {
        val api = accountClient()
        val before = api.getAlbum(albumId).isFavorite
        val targetSaved = folder != null
        if (!before && targetSaved && !addIfMissing) throw SourceException("这部漫画已不在收藏中")
        if (before != targetSaved) {
            try {
                api.toggleAlbumFavorite(albumId, "0")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // The request can succeed on the server even when the connection drops.
                val confirmed = try {
                    api.getAlbum(albumId).isFavorite == targetSaved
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
                val result = api.manageFavoriteFolder(FavoriteFolderType.MOVE, folder.id.toString(), null, albumId)
                if (!result.isOk) throw SourceException("图源暂未确认目录变更")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                throw FavoriteMoveUnconfirmed(error)
            }
        }
    }

    suspend fun status(): DailyStatus = withContext(Dispatchers.IO) {
        val account = session?.account ?: throw SessionExpired()
        accountClient().getDailyCheckInStatus(account.id).toDailyStatus()
    }

    // Always use the account ID from the authenticated session and confirm the result on the server.
    // https://jmcomic-api-java.readthedocs.io/zh-cn/latest/features/user-checkin/#_5
    suspend fun checkIn(): DailyStatus = withContext(Dispatchers.IO) {
        val account = session?.account ?: throw SessionExpired()
        val api = accountClient()
        val before = api.getDailyCheckInStatus(account.id).toDailyStatus()
        if (before.signedToday == true || before.eventId <= 0) return@withContext before

        try {
            api.doDailyCheckin(account.id, before.eventId.toString())
        } catch (e: Exception) {
            // A timeout or duplicate response can arrive after the server records the request.
            val refreshed = runCatching { api.getDailyCheckInStatus(account.id).toDailyStatus() }.getOrNull()
            if (refreshed?.signedToday == true) return@withContext refreshed
            throw e
        }
        val after = runCatching { api.getDailyCheckInStatus(account.id).toDailyStatus() }.getOrNull()
        if (after?.signedToday != true) {
            throw SourceException("签到已提交，服务暂未确认结果，请刷新状态")
        }
        after
    }

    suspend fun signOut(): Unit = withContext(Dispatchers.IO) {
        vault.clear()
        session = null
        val active = client
        client = null
        if (active != null) {
            try {
                active.logout()
            } catch (_: Exception) {
                // Clearing the local session also works when the service is unreachable.
            } finally {
                active.close()
            }
        }
    }

    private fun accountClient(): JmApiClient {
        val saved = session ?: throw SessionExpired()
        val available = saved.cookies.validFor(saved.host)
        if (available.isEmpty()) throw SessionExpired()
        val sorting = Interceptor { chain -> chain.proceed(chain.request().withFavoriteOrder(saved.host, favoriteOrder)) }
        return client ?: newJmClient(saved.host, sorting, cacheAlbums = false).also {
            it.setCookies(available)
            client = it
        }
    }
}

internal fun JmDailyCheckInStatus.toDailyStatus(today: LocalDate = LocalDate.now(ZoneId.of("Asia/Shanghai"))): DailyStatus {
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

private fun List<Cookie>.validFor(host: String): List<Cookie> {
    val url = "https://$host/".toHttpUrlOrNull() ?: return emptyList()
    if (url.host != host || url.username.isNotEmpty() || url.password.isNotEmpty()) return emptyList()
    val now = System.currentTimeMillis()
    return filter { it.expiresAt > now && it.matches(url) }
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
            .toString().toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance(cipherName)
        cipher.init(Cipher.ENCRYPT_MODE, checkNotNull(key(create = true)))
        val payload = JSONObject()
            .put("iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .put("data", Base64.encodeToString(cipher.doFinal(contents), Base64.NO_WRAP))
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
        val recovered = runCatching { decode(bytes) }.getOrNull()
        if (recovered == null) clear()
        return recovered
    }

    private fun decode(bytes: ByteArray): AccountSession? {
        val sessionKey = key(create = false) ?: return null
        val outer = JSONObject(bytes.toString(Charsets.UTF_8))
        val cipher = Cipher.getInstance(cipherName)
        cipher.init(Cipher.DECRYPT_MODE, sessionKey, GCMParameterSpec(128, Base64.decode(outer.getString("iv"), Base64.NO_WRAP)))
        val data = JSONObject(cipher.doFinal(Base64.decode(outer.getString("data"), Base64.NO_WRAP)).toString(Charsets.UTF_8))
        val host = data.getString("host")
        val url = "https://$host/".toHttpUrlOrNull() ?: return null
        val headers = data.getJSONArray("cookies")
        val cookies = (0 until headers.length())
            .mapNotNull { index -> Cookie.parse(url, headers.getString(index)) }.validFor(host)
        if (cookies.isEmpty()) return null
        val id = data.getString("id")
        if (id.isEmpty() || id.any { it !in '0'..'9' }) return null
        return AccountSession(
            Account(id, data.getString("username"), data.getString("displayName"), data.getString("level")),
            host,
            cookies,
        )
    }

    fun clear() {
        file.delete()
        if (file.baseFile.exists()) throw IOException("无法清除本地登录会话")
    }
}
