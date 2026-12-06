
package io.jmapp.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.format.DateTimeFormatter

@Composable
internal fun ProfileScreen(
    state: AccountState,
    latest: ReadingProgress?,
    onSignIn: (String, String, Boolean) -> Unit,
    onSignOut: () -> Unit,
    onClearExpiredSession: () -> Unit,
    onCheckIn: () -> Unit,
    onRefreshDaily: () -> Unit,
    onFavorites: () -> Unit,
    onFollowUpdates: () -> Unit,
    onHistory: () -> Unit,
    onReadingBackup: () -> Unit,
    onDownloads: () -> Unit,
    onCache: () -> Unit,
    onAbout: () -> Unit,
    onContinue: (ReadingProgress) -> Unit,
    modifier: Modifier = Modifier,
) {
    CenteredContent(modifier) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(18.dp, 20.dp, 18.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val account = state.account
            item {
                if (account == null) {
                    LoginForm(state.busy, state.message, state.loginExpired, onSignIn)
                } else {
                    ProfileCard(account, state.busy, state.message, onSignOut)
                }
            }
            item { ProfileCheckIn(state, onCheckIn, onRefreshDaily, onClearExpiredSession) }
            item { ProfileLink(Symbol.Book, "收藏", onFavorites) }
            item { ProfileLink(Symbol.Calendar, "追更总览", onFollowUpdates) }
            item { ProfileLink(Symbol.History, "续读记录", onHistory) }
            item { ProfileLink(Symbol.Book, "阅读备份", onReadingBackup) }
            item { ProfileLink(Symbol.Book, "离线下载", onDownloads) }
            item { ProfileLink(Symbol.Grid, "阅读缓存", onCache) }
            item { ProfileLink(Symbol.Info, "关于 JMapp", onAbout) }
            if (latest != null) {
                item { ResumeCard(latest) { onContinue(latest) } }
            }
        }
    }
}

@Composable
internal fun ReadingBackupDialog(
    busy: Boolean,
    onExport: () -> Unit,
    onImport: () -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("阅读备份") },
        text = {
            Text(if (busy) "正在处理阅读备份" else "备份续读页码、已读章节和阅读设置。导入时会合并阅读记录并恢复备份中的设置。")
        },
        dismissButton = { TextButton(onClick = onImport, enabled = !busy) { Text("导入备份") } },
        confirmButton = { TextButton(onClick = onExport, enabled = !busy) { Text("导出备份") } },
    )
}

@Composable
internal fun ReaderCacheDialog(
    info: ReaderCacheInfo,
    onLimit: (Int) -> Unit,
    onClear: () -> Unit,
    onClose: () -> Unit,
) {
    val used = when {
        info.bytes == 0L -> "0 MB"
        info.bytes < MIB -> "不足 1 MB"
        else -> "${info.bytes / MIB} MB"
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("阅读缓存") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("已占用 $used")
                Text("缓存上限", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    readerCacheLimits.forEach { limit ->
                        FilterChip(
                            selected = info.limitMib == limit,
                            onClick = { onLimit(limit) },
                            label = { Text("$limit MB") },
                        )
                    }
                }
                if (info.message != null) Text(info.message, style = MaterialTheme.typography.bodySmall)
            }
        },
        dismissButton = {
            TextButton(onClick = onClear, enabled = info.bytes > 0) { Text("清理缓存") }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}

@Composable
private fun LoginForm(busy: Boolean, message: String?, loginExpired: Boolean, onSignIn: (String, String, Boolean) -> Unit) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var keepSignedIn by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val canSubmit = !busy && username.isNotBlank() && password.isNotEmpty()
    val submit: () -> Unit = {
        if (canSubmit) {
            onSignIn(username, password, keepSignedIn)
            password = ""
            focus.clearFocus()
            keyboard?.hide()
        }
    }
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("登录 JM 账号", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = username,
                onValueChange = { username = it },
                label = { Text("账号") },
                singleLine = true,
                enabled = !busy,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("密码") },
                singleLine = true,
                enabled = !busy,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth().toggleable(
                    value = keepSignedIn,
                    enabled = !busy,
                    role = Role.Checkbox,
                    onValueChange = { keepSignedIn = it },
                ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Checkbox(checked = keepSignedIn, onCheckedChange = null, enabled = !busy)
                Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                    Text("保持登录", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        "在本机加密保存账号和密码，会话过期后自动登录。退出登录时清除。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (message != null) Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            Button(onClick = submit, enabled = canSubmit, modifier = Modifier.fillMaxWidth()) {
                Text(when {
                    busy -> "请稍候"
                    loginExpired -> "重新登录"
                    else -> "登录"
                })
            }
        }
    }
}

@Composable
private fun ProfileCard(account: Account, busy: Boolean, message: String?, onSignOut: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium) {
                    Box(Modifier.size(46.dp), contentAlignment = Alignment.Center) { Glyph(Symbol.Profile) }
                }
                Column(Modifier.weight(1f)) {
                    Text(account.displayName, style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    listOfNotNull(account.username.takeIf { it != account.displayName }, account.level.takeIf(String::isNotBlank))
                        .joinToString(" · ").takeIf(String::isNotBlank)?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                }
            }
            Text(
                if (account.keepSignedIn) "保持登录已启用" else "保持登录未启用",
                style = MaterialTheme.typography.bodySmall,
            )
            if (message != null) Text(message, style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onSignOut, enabled = !busy, modifier = Modifier.align(Alignment.End)) {
                Text("退出登录")
            }
        }
    }
}

@Composable
private fun ProfileLink(icon: Symbol, title: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(icon, color = MaterialTheme.colorScheme.primary)
            Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Glyph(Symbol.Forward, Modifier.size(19.dp))
        }
    }
}

@Composable
private fun ProfileCheckIn(
    state: AccountState,
    onCheckIn: () -> Unit,
    onRefresh: () -> Unit,
    onClearExpiredSession: () -> Unit,
) {
    val daily = state.daily
    val status = (daily as? DailyCheckInState.Ready)?.status
    val failure = daily as? DailyCheckInState.Failed
    val signedToday = status?.signedToday == true
    val canCheckIn = status != null && status.eventId > 0 && !signedToday
    val detail = when {
        state.account == null -> "登录后可签到"
        failure != null -> failure.message
        status == null -> "正在更新签到状态"
        status.eventId <= 0 && !signedToday -> "当前没有签到活动"
        else -> "本期已签到 ${status.signedDays} 天"
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Glyph(Symbol.Calendar, color = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    if (signedToday) "今天已签到" else "每日签到",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                state.lastConfirmedCheckIn?.let { time ->
                    Text(
                        "最近确认 ${checkInTime.format(Instant.ofEpochMilli(time))}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            when {
                canCheckIn -> Button(onClick = onCheckIn, enabled = !state.busy) { Text("签到") }
                failure != null -> {
                    val action = if (failure.action == CheckInAction.SignIn) onClearExpiredSession else onRefresh
                    TextButton(onClick = action, enabled = !state.busy) { Text(failure.action.label) }
                }
                status != null -> {
                    TextButton(onClick = onRefresh, enabled = !state.busy) { Text("刷新状态") }
                }
            }
        }
    }
}

private val checkInTime = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm").withZone(dailyCheckInZone)
