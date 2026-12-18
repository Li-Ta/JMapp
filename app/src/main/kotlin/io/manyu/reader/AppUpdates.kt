package io.manyu.reader

import android.content.Context
import android.os.SystemClock
import androidx.core.content.edit
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONException
import org.json.JSONObject

private const val GITHUB_REPOSITORY_ID = 1484192403L
private const val GITHUB_LATEST_RELEASE_PAGE = "https://github.com/Li-Ta/Manyu/releases/latest"
private const val DISMISSED_TAG = "dismissed_tag"
private const val API_RETRY_AT = "github_api_retry_at"
private val ReleaseAssetHosts = setOf("github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com")

internal data class AppRelease(val tag: String, val apk: AppReleaseApk, val notes: String) {
    val version: String get() = tag.removePrefix("v")
}

internal data class AppReleaseApk(val url: String, val bytes: Long, val sha256: String?)

internal sealed interface AppUpdateStatus {
    data object Waiting : AppUpdateStatus
    data object Checking : AppUpdateStatus
    data object UpToDate : AppUpdateStatus
    data class Available(val release: AppRelease) : AppUpdateStatus
    data class Unavailable(val message: String) : AppUpdateStatus
}

internal data class AppUpdateState(
    val status: AppUpdateStatus = AppUpdateStatus.Waiting,
    val prompt: AppRelease? = null,
)

internal class AppUpdates(context: Context, private val scope: CoroutineScope) {
    private val preferences = context.getSharedPreferences("app-updates", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder()
        .callTimeout(12, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build()
    private val _state = MutableStateFlow(AppUpdateState())
    val state = _state.asStateFlow()
    private var nextAutomaticCheck = 0L
    private var cachedResponse: CachedRelease? = null

    fun check(manual: Boolean = false) {
        if (_state.value.status == AppUpdateStatus.Checking) return
        if (!manual && SystemClock.elapsedRealtime() < nextAutomaticCheck) return
        _state.value = AppUpdateState(AppUpdateStatus.Checking)
        scope.launch {
            val status = try {
                loadLatest()
            } catch (_: IOException) {
                AppUpdateStatus.Unavailable("无法连接 GitHub 发布页，请检查网络后重试")
            }
            val delayMinutes = if (status is AppUpdateStatus.Unavailable) 5L else 15L
            nextAutomaticCheck = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(delayMinutes)
            val prompt = (status as? AppUpdateStatus.Available)?.release?.takeIf {
                !manual && preferences.getString(DISMISSED_TAG, null) != it.tag
            }
            _state.value = AppUpdateState(status, prompt)
        }
    }

    fun dismissPrompt() {
        val current = _state.value
        val release = current.prompt ?: return
        preferences.edit { putString(DISMISSED_TAG, release.tag) }
        _state.value = current.copy(prompt = null)
    }

    private suspend fun loadLatest(): AppUpdateStatus = withContext(Dispatchers.IO) {
        if (System.currentTimeMillis() >= preferences.getLong(API_RETRY_AT, 0)) {
            val apiStatus = try {
                loadApiRelease()
            } catch (_: IOException) {
                null
            } catch (_: JSONException) {
                null
            }
            if (apiStatus != null) return@withContext apiStatus
        }
        loadPublicRelease()
    }

    // https://docs.github.com/en/rest/releases/releases#get-the-latest-release
    // https://docs.github.com/en/rest/using-the-rest-api/best-practices-for-using-the-rest-api#use-conditional-requests-if-appropriate
    private fun loadApiRelease(): AppUpdateStatus? {
        val cached = cachedResponse
        val request = Request.Builder()
            // The repository ID stays stable across account and repository renames.
            .url("https://api.github.com/repositories/$GITHUB_REPOSITORY_ID/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2026-03-10")
            .header("User-Agent", "Manyu/${BuildConfig.VERSION_NAME}")
            .apply { cached?.let { header("If-None-Match", it.etag) } }
            .build()
        return http.newCall(request).execute().use { response ->
            when (response.code) {
                200 -> {
                    val release = JSONObject(response.body?.string() ?: throw IOException("Empty release response"))
                    val status = readLatestAppRelease(release, BuildConfig.VERSION_NAME)
                    cachedResponse = response.header("ETag")?.let { CachedRelease(it, status) }
                    status
                }
                304 -> cached?.status
                404 -> {
                    cachedResponse = null
                    AppUpdateStatus.Unavailable("GitHub 暂无正式发布")
                }
                429, 403 -> {
                    deferApiRequests(response)
                    null
                }
                else -> null
            }
        }
    }

    // https://docs.github.com/en/rest/using-the-rest-api/rate-limits-for-the-rest-api#exceeding-the-rate-limit
    private fun deferApiRequests(response: Response) {
        val now = System.currentTimeMillis()
        val retryAfter = response.header("Retry-After")?.toLongOrNull() ?: 60L
        val delay = TimeUnit.SECONDS.toMillis(retryAfter.coerceAtLeast(60L)).coerceAtMost(Long.MAX_VALUE - now)
        val resetAt = if (response.header("X-RateLimit-Remaining") == "0") {
            response.header("X-RateLimit-Reset")?.toLongOrNull()?.let(TimeUnit.SECONDS::toMillis)
        } else null
        preferences.edit { putLong(API_RETRY_AT, maxOf(now + delay, resetAt ?: 0L)) }
    }

    // https://docs.github.com/en/repositories/releasing-projects-on-github/linking-to-releases
    private fun loadPublicRelease(): AppUpdateStatus {
        val pageRequest = Request.Builder().url(GITHUB_LATEST_RELEASE_PAGE).head().build()
        val page = http.newCall(pageRequest).execute().use { response ->
            if (response.code == 404) return AppUpdateStatus.Unavailable("GitHub 暂无正式发布")
            if (!response.isSuccessful) return AppUpdateStatus.Unavailable("GitHub 发布页暂时无法访问，请稍后重试")
            response.request.url
        }
        val segments = page.pathSegments
        if (!page.isHttpsFrom("github.com") || segments.size != 5 || segments[2] != "releases" || segments[3] != "tag") {
            return AppUpdateStatus.Unavailable("无法从 GitHub 发布页读取版本，请稍后重试")
        }
        val tag = segments.last()
        val version = tag.removePrefix("v")
        val latest = ReleaseVersion.parse(version)
        val installed = ReleaseVersion.parse(BuildConfig.VERSION_NAME)
        if (latest == null || installed == null) return AppUpdateStatus.Unavailable("GitHub 暂无可识别的正式版本")
        if (latest <= installed) return AppUpdateStatus.UpToDate

        val apk = page.newBuilder().setPathSegment(3, "download").addPathSegment(releaseApkName(version)).build()
        // Request the complete length without fetching the installer during an update check.
        // https://www.rfc-editor.org/rfc/rfc9110.html#name-content-range
        val assetRequest = Request.Builder().url(apk).header("Range", "bytes=0-0").header("Accept-Encoding", "identity").build()
        return http.newCall(assetRequest).execute().use { response ->
            if (response.code == 404) return AppUpdateStatus.Unavailable("GitHub 上的 $tag 暂未提供安装包")
            val assetUrl = response.request.url
            if (assetUrl.host !in ReleaseAssetHosts || !assetUrl.isHttpsFrom(assetUrl.host) ||
                response.header("Content-Type").orEmpty().startsWith("text/html", ignoreCase = true)
            ) {
                return AppUpdateStatus.Unavailable("无法从 GitHub 确认新版安装包")
            }
            val size = when (response.code) {
                206 -> response.header("Content-Range")?.takeIf { it.startsWith("bytes 0-0/") }?.substringAfter('/')?.toLongOrNull()
                200 -> response.header("Content-Length")?.toLongOrNull()
                else -> null
            }?.takeIf { it > 0 } ?: return AppUpdateStatus.Unavailable("暂时无法读取新版安装包，请稍后重试")
            AppUpdateStatus.Available(AppRelease(tag, AppReleaseApk(apk.toString(), size, sha256 = null), notes = ""))
        }
    }

    private data class CachedRelease(val etag: String, val status: AppUpdateStatus)
}

internal fun releaseApkName(version: String) = "Manyu-$version.apk"

internal fun readLatestAppRelease(json: JSONObject, installedVersion: String): AppUpdateStatus {
    val tag = json.optString("tag_name")
    val version = tag.removePrefix("v")
    val latest = ReleaseVersion.parse(version)
    val installed = ReleaseVersion.parse(installedVersion)
    if (latest == null || installed == null || json.optBoolean("draft") || json.optBoolean("prerelease")) {
        return AppUpdateStatus.Unavailable("GitHub 暂无可识别的正式版本")
    }
    if (latest <= installed) return AppUpdateStatus.UpToDate
    val assets = json.optJSONArray("assets")
    val apks = (0 until (assets?.length() ?: 0)).mapNotNull { index ->
        val asset = assets?.optJSONObject(index) ?: return@mapNotNull null
        val name = asset.optString("name")
        val bytes = asset.optLong("size")
        if (!name.endsWith(".apk", ignoreCase = true) || asset.optString("state") != "uploaded" || bytes <= 0) {
            return@mapNotNull null
        }
        val url = asset.optString("browser_download_url").asGitHubApkLink() ?: return@mapNotNull null
        val sha256 = asset.optString("digest").removePrefix("sha256:").takeIf { Sha256.matches(it) }
        name to AppReleaseApk(url, bytes, sha256)
    }.toMap()
    val apk = apks[releaseApkName(version)] ?: apks.values.singleOrNull()
        ?: return AppUpdateStatus.Unavailable(
            if (apks.isEmpty()) "GitHub 上的 $tag 暂未提供可安装的 APK" else "GitHub 上的 $tag 没有标明通用安装包",
        )
    val notes = (json.opt("body") as? String).orEmpty().trim().take(6000)
    return AppUpdateStatus.Available(AppRelease(tag, apk, notes))
}

private val Sha256 = Regex("[0-9a-fA-F]{64}")

private fun String.asGitHubApkLink(): String? = toHttpUrlOrNull()?.takeIf {
    it.isHttpsFrom("github.com") &&
        it.pathSegments.size == 6 && it.pathSegments[2] == "releases" && it.pathSegments[3] == "download" &&
        it.pathSegments.last().endsWith(".apk", ignoreCase = true)
}?.toString()

private fun HttpUrl.isHttpsFrom(expectedHost: String): Boolean =
    isHttps && host == expectedHost && port == 443 && username.isEmpty() && password.isEmpty()

internal data class ReleaseVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<ReleaseVersion> {
    override fun compareTo(other: ReleaseVersion): Int =
        compareValuesBy(this, other, ReleaseVersion::major, ReleaseVersion::minor, ReleaseVersion::patch)

    companion object {
        fun parse(version: String): ReleaseVersion? {
            val parts = version.split('.')
            if (parts.size != 3) return null
            val numbers = parts.map { part ->
                part.toIntOrNull()?.takeIf { it >= 0 && it.toString() == part } ?: return null
            }
            return ReleaseVersion(numbers[0], numbers[1], numbers[2])
        }
    }
}
