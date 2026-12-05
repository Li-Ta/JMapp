package io.jmapp.reader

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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject

private const val GITHUB_REPOSITORY_ID = 1484192403L
internal const val JMAPP_PROJECT_URL = "https://github.com/Li-Ta/JMapp"
private const val DISMISSED_TAG = "dismissed_tag"

internal data class AppRelease(val tag: String, val pageUrl: String, val downloadUrl: String) {
    val version: String get() = tag.removePrefix("v")
}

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
                AppUpdateStatus.Unavailable("无法连接 GitHub，请检查网络后重试")
            } catch (_: JSONException) {
                AppUpdateStatus.Unavailable("无法读取 GitHub 的版本信息，请稍后重试")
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

    // https://docs.github.com/en/rest/releases/releases#get-the-latest-release
    // https://docs.github.com/en/rest/using-the-rest-api/best-practices-for-using-the-rest-api#use-conditional-requests-if-appropriate
    private suspend fun loadLatest(): AppUpdateStatus = withContext(Dispatchers.IO) {
        val cached = cachedResponse
        val request = Request.Builder()
            // The repository ID keeps update detection working after a username change.
            .url("https://api.github.com/repositories/$GITHUB_REPOSITORY_ID/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2026-03-10")
            .header("User-Agent", "JMapp/${BuildConfig.VERSION_NAME}")
            .apply { cached?.let { header("If-None-Match", it.etag) } }
            .build()
        http.newCall(request).execute().use { response ->
            when (response.code) {
                200 -> {
                    val release = JSONObject(response.body?.string() ?: throw IOException("Empty release response"))
                    val status = readLatestAppRelease(release, BuildConfig.VERSION_NAME)
                    cachedResponse = response.header("ETag")?.let { CachedRelease(it, status) }
                    status
                }
                304 -> cached?.status ?: AppUpdateStatus.Unavailable("暂时无法检查更新，请重试")
                404 -> {
                    cachedResponse = null
                    AppUpdateStatus.Unavailable("GitHub 暂无正式发布")
                }
                429, 403 -> AppUpdateStatus.Unavailable("GitHub 暂时拒绝检查更新，请稍后重试")
                else -> AppUpdateStatus.Unavailable("GitHub 暂时无法检查更新，请稍后重试")
            }
        }
    }

    private data class CachedRelease(val etag: String, val status: AppUpdateStatus)
}

internal fun readLatestAppRelease(json: JSONObject, installedVersion: String): AppUpdateStatus {
    val tag = json.optString("tag_name")
    val version = tag.removePrefix("v")
    val latest = ReleaseVersion.parse(version)
    val installed = ReleaseVersion.parse(installedVersion)
    if (latest == null || installed == null || json.optBoolean("draft") || json.optBoolean("prerelease")) {
        return AppUpdateStatus.Unavailable("GitHub 暂无可识别的正式版本")
    }
    if (latest <= installed) return AppUpdateStatus.UpToDate
    val pageUrl = json.optString("html_url").asGitHubLink()
        ?: return AppUpdateStatus.Unavailable("GitHub 未提供有效的发布页链接")
    val assets = json.optJSONArray("assets")
    val apks = (0 until (assets?.length() ?: 0)).mapNotNull { index ->
        val asset = assets?.optJSONObject(index) ?: return@mapNotNull null
        val name = asset.optString("name")
        if (!name.endsWith(".apk", ignoreCase = true) || asset.optString("state") != "uploaded" || asset.optLong("size") <= 0) {
            return@mapNotNull null
        }
        asset.optString("browser_download_url").asGitHubLink()?.let { name to it }
    }.toMap()
    if (apks.isEmpty()) {
        return AppUpdateStatus.Unavailable("GitHub 上的 $tag 暂未提供可安装的 APK")
    }
    val download = apks["JMapp-$version.apk"] ?: apks.values.singleOrNull() ?: pageUrl
    return AppUpdateStatus.Available(AppRelease(tag, pageUrl, download))
}

private fun String.asGitHubLink(): String? = toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.host == "github.com" && it.port == 443 && it.username.isEmpty() && it.password.isEmpty()
}?.toString()

private data class ReleaseVersion(val major: Int, val minor: Int, val patch: Int) : Comparable<ReleaseVersion> {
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
