package io.jmapp.reader

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

@Composable
internal fun AboutScreen(
    status: AppUpdateStatus,
    download: AppUpdateDownloadState,
    onCheck: () -> Unit,
    onDownload: (AppRelease) -> Unit,
    onInstall: (String) -> Unit,
    onDiscard: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var notes by remember { mutableStateOf<AppRelease?>(null) }
    CenteredContent(modifier) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                shape = MaterialTheme.shapes.large,
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Image(painterResource(R.drawable.jmapp_mark), contentDescription = null, modifier = Modifier.size(48.dp))
                        Column {
                            Text("JMapp", style = MaterialTheme.typography.titleLarge)
                            Text("当前版本 ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    Text("第三方 Android 漫画阅读器，支持续读、离线下载和收藏追更。", style = MaterialTheme.typography.bodyMedium)
                }
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.large,
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("应用更新", style = MaterialTheme.typography.titleMedium)
                    when (download) {
                        is AppUpdateDownloadState.Downloading -> {
                            UpdateMessage("正在下载 ${download.version} · ${download.percent}%")
                            LinearProgressIndicator(progress = { download.percent / 100f }, modifier = Modifier.fillMaxWidth())
                            TextButton(onClick = onDiscard) { Text("取消下载") }
                        }
                        is AppUpdateDownloadState.Verifying -> {
                            UpdateMessage("正在校验 ${download.version} 安装包")
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                        is AppUpdateDownloadState.Ready -> {
                            UpdateMessage("新版 ${download.version} 已下载")
                            download.message?.let { UpdateMessage(it, error = true) }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = { onInstall(download.version) }) { Text("安装新版") }
                                TextButton(onClick = onDiscard) { Text("清除安装包") }
                            }
                        }
                        is AppUpdateDownloadState.Failed, AppUpdateDownloadState.Idle -> {
                            if (download is AppUpdateDownloadState.Failed) UpdateMessage(download.message, error = true)
                            ReleaseActions(status, onCheck, onDownload, onNotes = { notes = it })
                        }
                    }
                }
            }
        }
    }
    notes?.let { release ->
        AlertDialog(
            onDismissRequest = { notes = null },
            title = { Text("${release.version} 版本说明") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    Text(release.notes.lineSequence().joinToString("\n") { it.trimStart('#').trimStart() }, style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = { TextButton(onClick = { notes = null }) { Text("关闭") } },
        )
    }
}

@Composable
private fun ReleaseActions(
    status: AppUpdateStatus,
    onCheck: () -> Unit,
    onDownload: (AppRelease) -> Unit,
    onNotes: (AppRelease) -> Unit,
) {
    UpdateMessage(when (status) {
        AppUpdateStatus.Waiting -> "打开 JMapp 时会自动检查正式版本"
        AppUpdateStatus.Checking -> "正在检查更新"
        AppUpdateStatus.UpToDate -> "已是最新版本"
        is AppUpdateStatus.Available -> "发现新版本 ${status.release.version}"
        is AppUpdateStatus.Unavailable -> status.message
    })
    if (status is AppUpdateStatus.Available) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { onDownload(status.release) }) { Text("下载新版") }
            if (status.release.notes.isNotBlank()) {
                TextButton(onClick = { onNotes(status.release) }) { Text("版本说明") }
            }
            TextButton(onClick = onCheck) { Text("检查更新") }
        }
    } else {
        Button(onClick = onCheck, enabled = status != AppUpdateStatus.Checking) { Text("检查更新") }
    }
}

@Composable
private fun UpdateMessage(message: String, error: Boolean = false) {
    Text(message, style = MaterialTheme.typography.bodyMedium,
        color = if (error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun AppUpdateDialog(release: AppRelease, onDownload: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("发现新版本 ${release.version}") },
        text = { Text("当前版本 ${BuildConfig.VERSION_NAME}。下载完成后会打开 Android 安装界面。") },
        confirmButton = { TextButton(onClick = onDownload) { Text("下载新版") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("稍后") } },
    )
}

@Composable
internal fun AppUpdateInstallPermissionDialog(onSettings: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("允许安装新版") },
        text = { Text("安装包已下载。请在系统设置中允许 JMapp 安装应用，返回后会打开安装界面。") },
        confirmButton = { TextButton(onClick = onSettings) { Text("前往授权") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("稍后") } },
    )
}
