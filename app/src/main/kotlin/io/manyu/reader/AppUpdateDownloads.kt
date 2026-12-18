package io.manyu.reader

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.util.AtomicFile
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

private const val APK_TYPE = "application/vnd.android.package-archive"

internal sealed interface AppUpdateDownloadState {
    data object Idle : AppUpdateDownloadState
    data class Downloading(val version: String, val percent: Int = 0) : AppUpdateDownloadState
    data class Verifying(val version: String) : AppUpdateDownloadState
    data class Ready(val version: String, val file: File, val installRequested: Boolean, val message: String? = null) :
        AppUpdateDownloadState
    data class Failed(val message: String) : AppUpdateDownloadState
}

internal class AppUpdateDownloads(private val context: Context, private val scope: CoroutineScope) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.MINUTES)
        .followSslRedirects(false)
        .build()
    private val apks = File(context.filesDir, "app-update-apks")
    private val staged = File(apks, "update.partial.apk")
    private val apk = File(apks, "Manyu-update.apk")
    private val store = AtomicFile(File(context.noBackupFilesDir, "app-update-download.json"))
    private val operations = Mutex()
    private val _state = MutableStateFlow<AppUpdateDownloadState>(AppUpdateDownloadState.Idle)
    val state = _state.asStateFlow()
    private var transfer: Job? = null
    private var call: Call? = null

    init {
        scope.launch {
            operations.withLock {
                _state.value = withContext(Dispatchers.IO) { restore() }
            }
        }
    }

    fun enqueue(release: AppRelease) {
        if (transfer?.isActive == true) return
        transfer = scope.launch {
            operations.withLock {
                if (_state.value is AppUpdateDownloadState.Ready) return@withLock
                val request = Request.Builder().url(release.apk.url).build()
                val requestCall = http.newCall(request)
                call = requestCall
                _state.value = AppUpdateDownloadState.Downloading(release.version)
                try {
                    _state.value = withContext(Dispatchers.IO) { prepareApk(release, requestCall) }
                } catch (error: CancellationException) {
                    _state.value = AppUpdateDownloadState.Idle
                    throw error
                } catch (error: Exception) {
                    Log.w("Manyu", "Could not prepare the app update", error)
                    _state.value = AppUpdateDownloadState.Failed(
                        when {
                            error is UpdateApkException -> error.message
                            error.isDownloadStorageFull() -> "存储空间不足，无法下载新版"
                            else -> "新版下载失败，请检查网络和存储空间后重试"
                        },
                    )
                } finally {
                    call = null
                    withContext(NonCancellable + Dispatchers.IO) {
                        staged.delete()
                        if (_state.value !is AppUpdateDownloadState.Ready) clearSaved()
                    }
                }
            }
        }
    }

    fun discard() {
        if (transfer?.isActive == true && _state.value is AppUpdateDownloadState.Downloading) {
            transfer?.cancel()
            call?.cancel()
            return
        }
        scope.launch {
            operations.withLock {
                withContext(Dispatchers.IO) { clearSaved() }
                _state.value = AppUpdateDownloadState.Idle
            }
        }
    }

    fun requestInstall(version: String, requested: Boolean, message: String? = null) {
        val ready = _state.value as? AppUpdateDownloadState.Ready ?: return
        if (ready.version != version) return
        _state.value = ready.copy(installRequested = requested, message = message)
        if (ready.installRequested == requested) return
        scope.launch {
            operations.withLock {
                val current = _state.value as? AppUpdateDownloadState.Ready ?: return@withLock
                if (current.version != version) return@withLock
                try {
                    withContext(Dispatchers.IO) { save(current) }
                } catch (error: IOException) {
                    Log.w("Manyu", "Could not save the app update install state", error)
                }
            }
        }
    }

    private suspend fun prepareApk(release: AppRelease, request: Call): AppUpdateDownloadState.Ready {
        if (!apks.isDirectory && !apks.mkdirs()) throw IOException("Could not create the app update directory")
        val required = release.apk.bytes
        request.execute().use { response ->
            val body = response.body ?: throw IOException("Missing APK response")
            if (!response.isSuccessful) throw UpdateApkException("无法下载新版安装包，请稍后重试")
            val available = DownloadStorage(context).privateBytes(required, allocate = true)
            if (available != null && available < required) throw DownloadSpaceException(required)
            currentCoroutineContext().ensureActive()
            val buffer = ByteArray(64 * 1024)
            var copied = 0L
            var percent = 0
            body.byteStream().use { input ->
                staged.outputStream().use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        copied += count
                        if (copied > required) throw UpdateApkException("安装包大小与发布记录不符")
                        output.write(buffer, 0, count)
                        val nextPercent = (copied.toDouble() / required * 100).toInt()
                        if (nextPercent != percent) {
                            percent = nextPercent
                            _state.value = AppUpdateDownloadState.Downloading(release.version, percent)
                        }
                    }
                    if (copied != required) throw UpdateApkException("安装包下载不完整，请重试")
                    output.fd.sync()
                }
            }
        }
        currentCoroutineContext().ensureActive()
        _state.value = AppUpdateDownloadState.Verifying(release.version)
        val expected = release.apk.sha256
        if (expected != null && !staged.inputStream().use(::digest).equals(expected, ignoreCase = true)) {
            throw UpdateApkException("安装包校验未通过，请重新下载")
        }
        verifyAppUpdateApk(context, staged, release.version)
        if (!staged.renameTo(apk)) throw IOException("Could not save the verified APK")
        return AppUpdateDownloadState.Ready(release.version, apk, installRequested = true).also(::save)
    }

    private fun restore(): AppUpdateDownloadState {
        staged.delete()
        val json = runCatching { store.readJson() }.getOrNull()
        val version = json?.optString("version").orEmpty()
        val latest = ReleaseVersion.parse(version)
        val installed = ReleaseVersion.parse(BuildConfig.VERSION_NAME)
        if (json != null && latest != null && installed != null && latest > installed &&
            apk.isFile && apk.length() == json.optLong("bytes")
        ) {
            return AppUpdateDownloadState.Ready(version, apk, installRequested = json.optBoolean("install", true))
        }
        clearSaved()
        return AppUpdateDownloadState.Idle
    }

    private fun save(ready: AppUpdateDownloadState.Ready) = store.writeJson(JSONObject()
        .put("version", ready.version).put("bytes", ready.file.length()).put("install", ready.installRequested))

    private fun clearSaved() {
        apk.delete()
        store.delete()
    }
}

private class UpdateApkException(override val message: String) : IOException(message)

// https://developer.android.com/reference/android/content/pm/PackageManager#getPackageArchiveInfo(java.lang.String,int)
@Suppress("DEPRECATION")
private fun verifyAppUpdateApk(context: Context, file: File, version: String) {
    val manager = context.packageManager
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    val archive = manager.getPackageArchiveInfo(file.absolutePath, flags)
        ?: throw UpdateApkException("无法识别新版安装包")
    if (archive.packageName != context.packageName || archive.versionName != version ||
        PackageInfoCompat.getLongVersionCode(archive) <= BuildConfig.VERSION_CODE.toLong()
    ) {
        throw UpdateApkException("安装包的应用或版本与当前更新不匹配")
    }
    val installed = manager.getPackageInfo(context.packageName, flags)
    val signers = currentSigners(archive)
    if (signers.isEmpty() || signers != currentSigners(installed)) {
        throw UpdateApkException("新版安装包的签名与当前应用不一致")
    }
}

@Suppress("DEPRECATION")
private fun currentSigners(info: PackageInfo): Set<Signature> =
    if (Build.VERSION.SDK_INT >= 28) {
        val signing = info.signingInfo
        if (signing?.hasMultipleSigners() == true) signing.apkContentsSigners.orEmpty().toSet()
        else setOfNotNull(signing?.signingCertificateHistory?.lastOrNull())
    } else info.signatures.orEmpty().toSet()

// https://developer.android.com/training/secure-file-sharing/share-file#GrantPermissions
@Suppress("DEPRECATION")
internal fun updateInstallerIntent(context: Context, file: File): Intent {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.update-apk", file)
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK_TYPE)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    val installer = context.packageManager.queryIntentActivities(
        intent, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_SYSTEM_ONLY,
    ).firstOrNull()?.activityInfo ?: throw ActivityNotFoundException("No system APK installer")
    return intent.setComponent(ComponentName(installer.packageName, installer.name))
}
