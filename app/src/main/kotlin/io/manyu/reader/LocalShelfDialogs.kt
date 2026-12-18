package io.manyu.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.edit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.random.Random

@Composable
internal fun ShelfMenu(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), content = content) },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
internal fun ShelfOption(title: String, enabled: Boolean, action: () -> Unit) {
    TextButton(onClick = action, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text(title, Modifier.fillMaxWidth())
    }
}

@Composable
internal fun ShelfConfirm(title: String, note: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(note) },
        confirmButton = { TextButton(onClick = confirm) { Text("确认") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
internal fun LocalFolderNameDialog(existing: LocalFolder?, folders: List<LocalFolder>, dismiss: () -> Unit, save: (String) -> Unit) {
    var text by remember { mutableStateOf(existing?.name.orEmpty()) }
    val name = text.trim()
    val taken = folders.any { it.name == name && it.id != existing?.id }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(if (existing == null) "新建收藏夹" else "重命名收藏夹") },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it.take(48) }, singleLine = true,
                label = { Text("收藏夹名称") }, isError = taken, supportingText = { if (taken) Text("名称已存在") })
        },
        confirmButton = {
            TextButton(onClick = { save(name) }, enabled = name.isNotEmpty() && name != existing?.name && !taken) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
internal fun FolderPasswordDialog(
    folder: LocalFolder,
    setting: Boolean,
    shelf: LocalShelf,
    dismiss: () -> Unit,
    onSuccess: (FolderAccess) -> Unit,
) {
    val passwordInput = rememberSecretInput()
    val password = passwordInput.text.toString()
    val confirmInput = rememberSecretInput()
    val confirm = confirmInput.text.toString()
    var busy by remember { mutableStateOf(false) }
    var failed by remember(password) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = dismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(if (setting) "设置独立密码" else "解锁「${folder.name}」") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (setting) Text("密码至少 6 位。忘记后无法恢复，导入备份时也需要原密码。锁定后暂停追更，目录名称仍可见。已有下载文件和云端收藏不会被加密。")
                SecretField(passwordInput, "密码", enabled = !busy, maxLength = 80)
                if (setting) {
                    SecretField(confirmInput, "确认密码", enabled = !busy, maxLength = 80)
                    if (confirm.isNotEmpty() && password != confirm) Text("两次密码不一致", color = MaterialTheme.colorScheme.error)
                }
                if (failed) Text("密码错误或收藏夹数据受损", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && password.length >= 6 && (!setting || password.isNotBlank() && password == confirm), onClick = {
                busy = true
                scope.launch {
                    try {
                        val key = withContext(Dispatchers.Default) {
                            folder.deriveAccess(password).also { if (!setting) shelf.open(it) }
                        }
                        onSuccess(key)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        busy = false
                    }
                }
            }) { Text(if (busy) "处理中" else if (setting) "加锁" else "解锁") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

@Composable
internal fun ShelfFilterDialog(filter: LocalBookFilter, dismiss: () -> Unit, apply: (LocalBookFilter) -> Unit) {
    var draft by remember { mutableStateOf(filter) }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("筛选与排序") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("排序")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    LocalBookOrder.entries.forEach { order ->
                        FilterChip(selected = draft.order == order, label = { Text(order.label) },
                            onClick = { draft = draft.copy(order = order, randomSeed = Random.nextInt()) })
                    }
                }
                if (draft.order == LocalBookOrder.Updated) {
                    Text("按图源更新时间排序，缺失时使用本机发现新章的时间。", style = MaterialTheme.typography.bodySmall)
                }
                Text("阅读状态")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    LocalReadState.entries.forEach { state ->
                        FilterChip(selected = draft.read == state, label = { Text(state.label) },
                            onClick = { draft = draft.copy(read = state) })
                    }
                }
                Text("附加条件")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    FilterChip(selected = draft.onlyUpdates, label = { Text("有更新") },
                        onClick = { draft = draft.copy(onlyUpdates = !draft.onlyUpdates) })
                    FilterChip(selected = draft.onlyDownloaded, label = { Text("已下载") },
                        onClick = { draft = draft.copy(onlyDownloaded = !draft.onlyDownloaded) })
                    FilterChip(selected = draft.onlyFollowed, label = { Text("追更中") },
                        onClick = { draft = draft.copy(onlyFollowed = !draft.onlyFollowed) })
                }
                Text("首次检查记录现有章节，之后发现的新章会在这里标出。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { apply(draft) }) { Text("应用") } },
        dismissButton = { TextButton(onClick = { apply(LocalBookFilter()) }) { Text("重置") } },
    )
}

@Composable
internal fun FollowDownloadOptions() {
    val context = LocalContext.current
    val prefs = remember(context) { context.extras }
    var auto by remember { mutableStateOf(prefs.getBoolean("download.auto", false)) }
    var wifi by remember { mutableStateOf(prefs.getBoolean("download.autoWifi", true)) }
    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("追更时自动下载新章", Modifier.weight(1f))
        Switch(checked = auto, onCheckedChange = { enabled ->
            auto = enabled
            prefs.edit { putBoolean("download.auto", enabled) }
        })
    }
    if (auto) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("自动下载仅限 Wi-Fi", Modifier.weight(1f))
            Switch(checked = wifi, onCheckedChange = { enabled ->
                wifi = enabled
                prefs.edit { putBoolean("download.autoWifi", enabled) }
            })
        }
        Text("适用于所有已追更作品，首次检查不下载旧章。仍遵循下载页的全局网络限制。", style = MaterialTheme.typography.bodySmall)
    }
}
