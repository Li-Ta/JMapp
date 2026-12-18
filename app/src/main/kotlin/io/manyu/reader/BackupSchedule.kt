package io.manyu.reader

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import androidx.core.content.edit
import io.jmapp.reader.BackupJob
import java.io.File
import java.io.IOException
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

private const val JOB_ID = 199
private const val KEY_ALIAS = "jmapp.automatic.backup.key"
internal val backupLock = Mutex()

internal fun nextSnapshotTime(now: Long, latest: Long?): Long =
    maxOf(now, (latest ?: 0L) + 1).also { require(it in 1_000_000_000_000L..9_999_999_999_999L) }

// Only the explicitly enabled schedule keeps secrets, outside the exported preference allowlist.
private fun backupDeviceKey(create: Boolean): SecretKey {
    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
    check(create)
    val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        .setKeySize(256).build()
    return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
        init(spec)
        generateKey()
    }
}

private fun sealSchedule(password: String, remote: DavConfig?): String {
    val config = JSONObject().put("key", password)
    if (remote != null) {
        remote.endpoint()
        config.put("url", remote.address).put("user", remote.user).put("auth", remote.password)
    }
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.ENCRYPT_MODE, backupDeviceKey(true))
    return Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(config.toString().toByteArray()))
}

private fun openSchedule(encoded: String): Pair<String, DavConfig?> {
    val bytes = Base64.getDecoder().decode(encoded)
    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
    cipher.init(Cipher.DECRYPT_MODE, backupDeviceKey(false), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
    val config = JSONObject(cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString())
    return config.getString("key") to if (!config.has("url")) null else
        DavConfig(config.getString("url"), config.getString("user"), config.getString("auth"))
}

internal enum class DavAction { Upload, Download, Sync }

internal fun backupError(error: Exception): String = when (error) {
    is SourceException -> error.message ?: "备份失败"
    is IOException -> "网络或文件读写失败，请检查 WebDAV 目录、文件授权及存储空间"
    is IllegalArgumentException, is org.json.JSONException -> "备份格式不受支持，或缺少必要数据"
    is java.security.GeneralSecurityException -> "无法使用本机密钥，请重新设置自动备份"
    else -> "本次操作未能完成，请重试"
}

internal class BackupCoordinator(private val app: ManyuApplication, journal: ReaderJournal) {
    private val prefs = app.getSharedPreferences("scheduled-backup", 0)
    private val folder = File(app.noBackupFilesDir, "snapshots")
    private val data = DataBackup(app, journal)
    private val scheduler = app.getSystemService(JobScheduler::class.java)
    val period get() = prefs.getInt("days", 0)
    val retention get() = prefs.getInt("count", 5).coerceIn(3, 10)
    val syncEnabled get() = prefs.getBoolean("sync", false)
    val status get() = prefs.getString("status", "").orEmpty()
    val lastRun get() = prefs.getLong("lastRun", 0L)

    fun files(): List<File> = folder.listFiles().orEmpty()
        .filter { it.isFile && it.name.matches(Regex("[0-9]{13}\\.jmb")) }.sortedByDescending { it.name }

    private fun save(bytes: ByteArray) {
        check(folder.isDirectory || folder.mkdirs())
        val timestamp = nextSnapshotTime(System.currentTimeMillis(), files().firstOrNull()?.nameWithoutExtension?.toLong())
        val target = AtomicFile(File(folder, "$timestamp.jmb"))
        val stream = target.startWrite()
        try {
            stream.write(bytes)
            target.finishWrite(stream)
            if (!target.openRead().use { it.readBackup().contentEquals(bytes) }) {
                throw IOException("Could not verify the written backup")
            }
        } catch (e: Exception) {
            target.failWrite(stream)
            target.delete()
            throw e
        }
    }

    suspend fun configure(days: Int, count: Int, password: String, remote: DavConfig?): String {
        require(days in listOf(0, 1, 3, 7) && count in 3..10)
        if (days == 0) {
            scheduler.cancel(JOB_ID)
            prefs.edit().clear().putInt("count", retention).commitBackupSettings()
            return "已关闭定期备份并清除保存的凭据"
        }
        if (password.isBlank() || password.length !in 8..256) throw SourceException("请填写 8 至 256 位备份密码")
        val sealed = sealSchedule(password, remote)
        val bytes = data.snapshot(password)
        save(bytes)
        val job = JobInfo.Builder(JOB_ID, ComponentName(app, BackupJob::class.java))
            .setPeriodic(TimeUnit.DAYS.toMillis(days.toLong())).setPersisted(true).build()
        if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) throw SourceException("系统未能安排自动备份")
        prefs.edit().putString("sealed", sealed).putBoolean("sync", remote != null).putInt("days", days)
            .putInt("count", count).remove("status").remove("lastRun").commitBackupSettings()
        files().drop(count).forEach { it.delete() }
        return "已创建本机备份，以后约每 ${days} 天自动备份一次"
    }

    suspend fun restore(bytes: ByteArray, password: String, replace: Boolean): String {
        val result = data.restore(bytes, password, replace) {
            if (replace) save(data.snapshot(password))
        }
        if (replace) files().drop(retention).forEach { it.delete() }
        return result
    }

    suspend fun export(password: String) = data.snapshot(password)

    suspend fun dav(config: DavConfig, action: DavAction, password: String, replace: Boolean): String {
        val server = BackupDav(config)
        currentCoroutineContext().ensureActive()
        val previous = server.get()
        currentCoroutineContext().ensureActive()
        if (action == DavAction.Download) {
            if (previous == null) throw SourceException("目录中还没有同步备份文件")
            return restore(previous.data, password, replace)
        }
        previous.writeCondition()
        if (previous != null) {
            if (action == DavAction.Sync) data.restore(previous.data, password, replace = false)
            else decodeFullBackup(JSONObject(decryptBackup(previous.data, password)))
        }
        val bytes = data.snapshot(password)
        currentCoroutineContext().ensureActive()
        server.put(bytes, previous)
        return if (action == DavAction.Sync) "已合并并同步到 WebDAV" else "已上传加密备份"
    }

    suspend fun <T> serialized(action: suspend BackupCoordinator.() -> T) = backupLock.withLock { action() }

    suspend fun scheduled(): Boolean = serialized {
        val secret = prefs.getString("sealed", null) ?: return@serialized false
        var saved = false
        var retry = false
        val result = try {
            val (password, remote) = openSchedule(secret)
            save(data.snapshot(password))
            files().drop(retention).forEach { it.delete() }
            saved = true
            if (remote == null) "已定期备份到本机" else dav(remote, DavAction.Sync, password, replace = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            retry = !saved && e is IOException
            (if (saved) "本机已备份，同步失败。 " else "") + backupError(e)
        }
        prefs.edit {
            putString("status", result)
            putLong("lastRun", System.currentTimeMillis())
        }
        retry
    }
}

internal abstract class BackupJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var current: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        current = scope.launch {
            val app = application as ManyuApplication
            val retry = ReaderJournal(app).use { BackupCoordinator(app, it).scheduled() }
            ensureActive()
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        current?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
