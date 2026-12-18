package io.manyu.reader

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewModelScope
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// The user knows whether a custom HTTPS address points to a LAN (including split DNS).
// Never prompt for nearby devices just because someone opened the backup screen.
@androidx.annotation.RequiresApi(37)
@Composable
private fun LocalDavAccess(enabled: Boolean) {
    val activity = LocalActivity.current ?: return
    val permission = Manifest.permission.ACCESS_LOCAL_NETWORK
    fun granted() = ContextCompat.checkSelfPermission(activity, permission) == PackageManager.PERMISSION_GRANTED
    var allowed by remember { mutableStateOf(granted()) }
    var showRationale by remember { mutableStateOf(false) }
    var needsSettings by remember { mutableStateOf(false) }
    var settingsUnavailable by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { accepted ->
        allowed = accepted
        needsSettings = !accepted && !activity.shouldShowRequestPermissionRationale(permission)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        allowed = granted()
        if (allowed) needsSettings = false
    }
    if (allowed) {
        Note("已允许访问局域网，可连接本地 WebDAV 服务器。")
        return
    }
    Note("仅连接家中 NAS 等局域网服务器时需要授权。公网 WebDAV 和本机备份不需要此权限。")
    TextButton(enabled = enabled, onClick = {
        when {
            granted() -> allowed = true
            needsSettings -> {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${activity.packageName}".toUri())
                try {
                    activity.startActivity(intent)
                } catch (_: android.content.ActivityNotFoundException) {
                    settingsUnavailable = true
                } catch (_: SecurityException) {
                    settingsUnavailable = true
                }
            }
            activity.shouldShowRequestPermissionRationale(permission) -> showRationale = true
            else -> request.launch(permission)
        }
    }) { Text(if (needsSettings) "在系统设置中允许访问局域网" else "允许访问局域网") }
    if (settingsUnavailable) Note("请在系统设置中打开${stringResource(R.string.app_name)}的应用权限，允许访问局域网。")
    if (showRationale) AlertDialog(
        onDismissRequest = { showRationale = false },
        title = { Text("允许连接局域网服务器？") },
        text = { Text("手动和定期同步到局域网内的 WebDAV 目录需要此权限。取消后仍可导出本机备份。") },
        dismissButton = { TextButton({ showRationale = false }) { Text("取消") } },
        confirmButton = { TextButton({
            showRationale = false
            request.launch(permission)
        }) { Text("继续") } },
    )
}

private val snapshotTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault())
private fun timestamp(time: Long) = snapshotTime.format(Instant.ofEpochMilli(time))

@Composable
internal fun DataBackupScreen(model: ReaderViewModel, modifier: Modifier) {
    val app = LocalContext.current.applicationContext as ManyuApplication
    val appName = stringResource(R.string.app_name)
    val manager = remember(model) { BackupCoordinator(app, model.journal) }
    val passwordInput = rememberSecretInput()
    val password = passwordInput.text.toString()
    var address by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    val authInput = rememberSecretInput()
    val auth = authInput.text.toString()
    var replace by remember { mutableStateOf(false) }
    var days by remember { mutableIntStateOf(manager.period) }
    var count by remember { mutableIntStateOf(manager.retention) }
    var sync by remember { mutableStateOf(manager.syncEnabled) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var snapshots by remember { mutableStateOf(emptyList<File>()) }
    var copy by rememberSaveable { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    val valid = password.isNotBlank() && password.length in 8..256 && !busy
    val davReady = valid && address.isNotBlank() && user.isNotBlank() && auth.isNotBlank()
    val remote = DavConfig(address, user, auth)
    val mode = if (replace) "覆盖" else "合并"
    val warning = if (replace) "将先自动保存当前数据，再覆盖阅读记录、普通收藏、订阅、统计和偏好。加锁目录、现有下载文件与队列会保留。"
        else "将合并阅读进度、收藏、订阅和统计，并应用备份中的偏好。原有下载队列会保留。"
    LaunchedEffect(manager) { snapshots = withContext(Dispatchers.IO) { manager.files() } }

    fun work(action: suspend BackupCoordinator.() -> String) {
        if (busy) return
        busy = true
        message = "正在处理，请稍候…"
        model.viewModelScope.launch {
            try {
                message = withContext(Dispatchers.IO) { manager.serialized(action) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = backupError(e)
            } finally {
                busy = false
            }
            model.notifyUser(message)
            snapshots = withContext(Dispatchers.IO) { manager.files() }
        }
    }
    fun confirm(note: String, action: () -> Unit) { pending = note to action }
    fun importBackup(input: () -> ByteArray) {
        confirm(warning) { work { restore(input(), password, replace) } }
    }
    val output = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val existing = copy
        copy = null
        if (uri != null) work {
            val bytes = if (existing == null) export(password) else {
                val file = files().firstOrNull { it.name == existing } ?: throw SourceException("指定的快照已不存在")
                file.inputStream().use { it.readBackup() }
            }
            app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw SourceException("无法写入备份文件")
            "已导出加密备份"
        }
    }
    val input = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importBackup {
            app.contentResolver.openInputStream(uri)?.use { it.readBackup() } ?: throw SourceException("无法读取备份文件")
        }
    }
    ToolsColumn(modifier) {
        ToolsGroup("完整备份") {
            Note("包括阅读进度与已读章节、本机收藏、作者与搜索订阅、追更、搜索记录、屏蔽项、标签预设、阅读设置、界面主题、统计和下载队列。")
            Note("不含登录信息、锁屏密码、私密作品的阅读记录或漫画文件。加锁收藏夹保留独立密码。恢复的下载任务会暂停，需手动继续。")
            Note("自动清理记录、追更自动下载和仅 Wi-Fi 自动下载沿用本机设置。")
            SecretField(passwordInput, "备份密码 · 至少 8 位", Modifier.fillMaxWidth(), enabled = !busy, maxLength = 256)
            Note("完整备份使用 AES-GCM 加密，请妥善保管密码。忘记密码无法恢复。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!replace, { replace = false }, { Text("合并导入") }, enabled = !busy)
                FilterChip(replace, { replace = true }, { Text("覆盖导入") }, enabled = !busy)
            }
            Note(warning)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = {
                    copy = null
                    output.launch("$appName-${System.currentTimeMillis()}.jmb")
                }, enabled = valid) { Text("导出文件") }
                FilledTonalButton(onClick = { input.launch(arrayOf("*/*")) }, enabled = valid) { Text("导入并$mode") }
            }
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodyMedium)
        }
        ToolsGroup("WebDAV 多设备同步") {
            Note("在各设备填写相同的 HTTPS 目录与备份密码。同步会先合并云端数据再上传，不会同步删除操作。")
            if (Build.VERSION.SDK_INT >= 37) LocalDavAccess(enabled = !busy)
            OutlinedTextField(address, { address = it.trim() }, Modifier.fillMaxWidth(), enabled = !busy,
                label = { Text("已有目录的 HTTPS 地址") }, singleLine = true)
            OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), enabled = !busy,
                label = { Text("WebDAV 用户名") }, singleLine = true)
            SecretField(authInput, "WebDAV 授权密码", Modifier.fillMaxWidth(), enabled = !busy, maxLength = 256)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(enabled = davReady, onClick = {
                    confirm("合并此设备与 WebDAV 备份，再将合并结果上传。首次同步将创建远端文件。") {
                        work { dav(remote, DavAction.Sync, password, false) }
                    }
                }) { Text("双向合并") }
                TextButton(enabled = davReady, onClick = {
                    confirm("使用当前设备的完整备份替换 WebDAV 上同名文件。") {
                        work { dav(remote, DavAction.Upload, password, false) }
                    }
                }) { Text("仅上传") }
                TextButton(enabled = davReady, onClick = {
                    confirm(warning) { work { dav(remote, DavAction.Download, password, replace) } }
                }) { Text("下载并$mode") }
            }
        }
        ToolsGroup("定期备份") {
            Note("按系统调度写入应用私有目录，卸载后会丢失。换机前请另行导出或开启 WebDAV 同步。")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 1, 3, 7).forEach { value ->
                    FilterChip(days == value, { days = value }, { Text(if (value == 0) "关闭" else "每 ${value} 天") },
                        enabled = !busy)
                }
            }
            if (days != 0) {
                Text("保留最近 ${count} 份")
                Slider(count.toFloat(), { count = it.toInt() }, valueRange = 3f..10f, steps = 6, enabled = !busy)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("定期备份后双向同步", Modifier.weight(1f))
                    Switch(checked = sync, onCheckedChange = { sync = it }, enabled = !busy)
                }
                Note("开启时使用 Android Keystore 加密保存所需密码和同步凭据。更改设置时请重新填写上方信息。关闭后清除这些凭据。")
            }
            FilledTonalButton(enabled = !busy && (days == 0 || if (sync) davReady else valid), onClick = {
                val note = when {
                    days == 0 -> "停止定期任务并清除凭据，保留已有本机快照。"
                    sync -> "创建加密快照，之后按计划定期备份并双向同步到选定目录。"
                    else -> "创建加密快照，之后按计划定期备份到本机。"
                }
                confirm(note) { work { configure(days, count, password, remote.takeIf { sync }) } }
            }) { Text("保存定期设置") }
            if (manager.lastRun > 0) Note("${timestamp(manager.lastRun)} · ${manager.status}")
        }
        if (snapshots.isNotEmpty()) ToolsGroup("本机加密快照") {
            Note("恢复时需在页面顶部输入该快照创建时的密码。")
            for (entry in snapshots) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(timestamp(entry.nameWithoutExtension.toLong()), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { copy = entry.name; output.launch("$appName-${entry.name}") }, enabled = !busy) { Text("导出") }
                    TextButton(onClick = { importBackup { entry.inputStream().use { it.readBackup() } } }, enabled = valid) { Text("恢复") }
                }
            }
        }
    }
    pending?.let { (note, accept) ->
        ShelfConfirm("确认操作？", note, dismiss = { pending = null }) {
            pending = null
            accept()
        }
    }
}
