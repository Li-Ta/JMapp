package io.jmapp.reader

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

@Composable
internal fun AboutScreen(
    status: AppUpdateStatus,
    onCheck: () -> Unit,
    onOpenLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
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
                    val message = when (status) {
                        AppUpdateStatus.Waiting -> "打开 JMapp 时会自动检查 GitHub 上的正式版本"
                        AppUpdateStatus.Checking -> "正在检查 GitHub 上的版本"
                        AppUpdateStatus.UpToDate -> "已是最新版本"
                        is AppUpdateStatus.Available -> "发现新版本 ${status.release.version}"
                        is AppUpdateStatus.Unavailable -> status.message
                    }
                    Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (status is AppUpdateStatus.Available) {
                            Button(onClick = { onOpenLink(status.release.downloadUrl) }) { Text("下载新版") }
                            TextButton(onClick = { onOpenLink(status.release.pageUrl) }) { Text("版本说明") }
                            TextButton(onClick = onCheck) { Text("检查更新") }
                        } else {
                            Button(onClick = onCheck, enabled = status != AppUpdateStatus.Checking) { Text("检查更新") }
                        }
                    }
                }
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.large,
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("开源项目", style = MaterialTheme.typography.titleMedium)
                    Text("以 MIT 许可证发布", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { onOpenLink(JMAPP_PROJECT_URL) }) { Text("项目源码") }
                        TextButton(onClick = { onOpenLink("$JMAPP_PROJECT_URL/releases") }) { Text("历史版本") }
                        TextButton(onClick = { onOpenLink("$JMAPP_PROJECT_URL/issues") }) { Text("反馈问题") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AppUpdateDialog(release: AppRelease, onDownload: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("发现新版本 ${release.version}") },
        text = { Text("当前版本 ${BuildConfig.VERSION_NAME}。可从 GitHub 下载新版 APK 并覆盖安装。") },
        confirmButton = { TextButton(onClick = onDownload) { Text("下载新版") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("稍后") } },
    )
}
