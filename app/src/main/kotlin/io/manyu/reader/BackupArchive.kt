package io.manyu.reader

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

private const val BACKUP_LIMIT = 24 * 1024 * 1024
private val magic = "JMAPP-DATA-1\n".toByteArray()

internal fun InputStream.readBackup(limit: Int = BACKUP_LIMIT + 65_536): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(16384)
    while (true) {
        val n = read(buffer)
        if (n == -1) return out.toByteArray()
        if (out.size() + n > limit) throw SourceException("备份超出 24 MB 限制")
        out.write(buffer, 0, n)
    }
}

private fun backupCipher(mode: Int, password: String, salt: ByteArray, iv: ByteArray): Cipher {
    if (password.isBlank() || password.length !in 8..256) throw SourceException("请填写 8 至 256 位备份密码")
    val spec = PBEKeySpec(password.toCharArray(), salt, 310_000, 256)
    val key = try {
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    } finally {
        spec.clearPassword()
    }
    return Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        updateAAD(magic)
        key.fill(0)
    }
}

internal fun encryptBackup(data: String, password: String): ByteArray {
    val plain = data.toByteArray()
    if (plain.size > BACKUP_LIMIT) throw SourceException("备份超出 24 MB 限制")
    val packed = ByteArrayOutputStream()
    GZIPOutputStream(packed).use { it.write(plain) }
    val random = SecureRandom()
    val salt = ByteArray(16).also(random::nextBytes)
    val iv = ByteArray(12).also(random::nextBytes)
    val cipher = backupCipher(Cipher.ENCRYPT_MODE, password, salt, iv)
    return magic + salt + iv + cipher.doFinal(packed.toByteArray())
}

internal fun decryptBackup(data: ByteArray, password: String): String {
    val offset = magic.size
    if (data.size < offset + 44 || !data.copyOfRange(0, offset).contentEquals(magic)) {
        throw SourceException("无法识别完整备份，请选择本应用导出的 .jmb 文件")
    }
    val salt = data.copyOfRange(offset, offset + 16)
    val iv = data.copyOfRange(offset + 16, offset + 28)
    val packed = try {
        val cipher = backupCipher(Cipher.DECRYPT_MODE, password, salt, iv)
        cipher.doFinal(data, offset + 28, data.size - offset - 28)
    } catch (_: GeneralSecurityException) {
        throw SourceException("备份密码不正确或文件已损坏")
    }
    return GZIPInputStream(ByteArrayInputStream(packed)).use {
        it.readBackup(BACKUP_LIMIT).decodeToString(throwOnInvalidSequence = true)
    }
}

internal data class DavConfig(val address: String, val user: String, val password: String) {
    override fun toString() = "WebDAV"

    fun endpoint(): HttpUrl {
        val url = address.trim().toHttpUrlOrNull()
        if (url == null || !url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.query != null || url.fragment != null
        ) throw SourceException("请填入已有的 HTTPS WebDAV 目录地址，不要在地址中包含账号、密码或附加参数")
        if (user.isBlank() || password.isBlank() || ':' in user) throw SourceException("请填写 WebDAV 用户名和授权密码")
        return url.newBuilder().addPathSegment("JMapp-sync.jmb").build()
    }
}

internal data class RemoteBackup(val data: ByteArray, val etag: String?, val modified: String?)

// Check this before merging the remote data locally. A weak tag or a wildcard
// cannot protect a PUT against concurrent updates from another device.
internal fun RemoteBackup?.writeCondition(): Pair<String, String> {
    if (this == null) return "If-None-Match" to "*"
    if (etag != null && etag.matches(Regex("\"[!#-~]*\""))) return "If-Match" to etag
    if (modified != null && runCatching {
            ZonedDateTime.parse(modified, DateTimeFormatter.RFC_1123_DATE_TIME)
        }.isSuccess
    ) return "If-Unmodified-Since" to modified
    throw SourceException("服务器未提供有效的文件版本或修改时间，为避免覆盖其他设备的更新，本次未上传")
}

// Never forward credentials through redirects. All remote objects are authenticated archives.
internal class BackupDav(private val config: DavConfig) {
    private val endpoint = config.endpoint()
    private fun request() = Request.Builder().url(endpoint)
        .header("Authorization", Credentials.basic(config.user, config.password, Charsets.UTF_8))
        .header("Cache-Control", "no-cache")

    private suspend fun <T> requestResult(request: Request, read: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWith(Result.failure(e))
                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching { response.use(read) })
                }
            })
        }

    suspend fun get(): RemoteBackup? = requestResult(request().get().build()) {
        if (it.code == 404) return@requestResult null
        if (it.code != 200) throw SourceException("WebDAV 下载失败（HTTP ${it.code}）")
        val content = it.body?.byteStream()?.readBackup() ?: throw SourceException("WebDAV 返回了空文件")
        RemoteBackup(content, it.header("ETag"), it.header("Last-Modified"))
    }

    suspend fun put(bytes: ByteArray, previous: RemoteBackup?) {
        val request = request().put(bytes.toRequestBody("application/octet-stream".toMediaType()))
        val (header, value) = previous.writeCondition()
        request.header(header, value)
        requestResult(request.build()) {
            if (it.code == 412) throw SourceException("另一台设备已更新备份，请重新同步")
            if (it.code !in listOf(200, 201, 204)) throw SourceException("WebDAV 上传失败（HTTP ${it.code}），请确认目录已创建且可写")
        }
    }

    companion object {
        private val client by lazy {
            OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
                .connectTimeout(15, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS).build()
        }
    }
}
