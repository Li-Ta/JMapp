
package io.manyu.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.format.DateTimeFormatter

@Composable
internal fun ProfileScreen(
    state: AccountState,
    latest: ReadingProgress?,
    uiStyle: UiStyle,
    themeMode: ThemeMode,
    blockedTagsCount: Int,
    privacyLockEnabled: Boolean,
    privacyScreenSecure: Boolean,
    onToggleLiquidUi: (Boolean) -> Unit,
    onSelectUiStyle: (UiStyle) -> Unit,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onSignIn: (String, String, Boolean) -> Unit,
    onSignOut: () -> Unit,
    onClearExpiredSession: () -> Unit,
    onCheckIn: () -> Unit,
    onRefreshDaily: () -> Unit,
    onFavorites: () -> Unit,
    onFollowUpdates: () -> Unit,
    onHistory: () -> Unit,
    onBlockedTags: () -> Unit,
    onReadingBackup: () -> Unit,
    onDownloads: () -> Unit,
    onCache: () -> Unit,
    onPrivacy: () -> Unit,
    onNetworkRoutes: () -> Unit,
    onAbout: () -> Unit,
    onTool: (ToolPage) -> Unit,
    onContinue: (ReadingProgress) -> Unit,
    modifier: Modifier = Modifier,
) {
    val bottomSpace = if (LocalUiStyle.current.isLiquid) 104.dp else 24.dp
    CenteredContent(modifier) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(18.dp, 18.dp, 18.dp, bottomSpace),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val account = state.account
            item(key = "profile-account") {
                if (account == null) {
                    LoginForm(state.busy, state.message, state.loginExpired, onSignIn)
                } else {
                    ProfileAccountCard(
                        account = account,
                        state = state,
                        onSignOut = onSignOut,
                        onCheckIn = onCheckIn,
                        onRefreshDaily = onRefreshDaily,
                        onClearExpiredSession = onClearExpiredSession,
                    )
                }
            }
            if (latest != null) {
                item(key = "profile-resume") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProfileSectionTitle("继续阅读")
                        ResumeCard(latest) { onContinue(latest) }
                    }
                }
            }
            item(key = "profile-library-group") {
                ProfileGroup(
                    title = "我的书库",
                    entries = listOf(
                        ProfileGroupEntry(Symbol.Book, "收藏", if (account == null) "无需登录即可收藏到本机" else "本机收藏与云端收藏", onFavorites),
                        ProfileGroupEntry(Symbol.Calendar, "追更总览", "关注漫画的更新提醒", onFollowUpdates),
                        ProfileGroupEntry(Symbol.History, "阅读历史", "续读、查找和管理历史记录", onHistory),
                        ProfileGroupEntry(Symbol.Calendar, "阅读统计", "周报、月报与阅读偏好") { onTool(ToolPage.Stats) },
                        ProfileGroupEntry(Symbol.Search, "作者与搜索订阅", "查看新作和已保存的搜索") { onTool(ToolPage.Subscriptions) },
                        ProfileGroupEntry(Symbol.Profile, "我的评论与回复",
                            if (state.unreadNotices > 0) "${state.unreadNotices} 条未读通知" else "查看评论记录和回复提醒") { onTool(ToolPage.Inbox) },
                        ProfileGroupEntry(Symbol.Folder, "离线下载", "已保存到本地的章节", onDownloads),
                        ProfileGroupEntry(
                            Symbol.Clear,
                            "全局屏蔽标签",
                            if (blockedTagsCount > 0) "已屏蔽 $blockedTagsCount 个标签" else "自动过滤不想看的题材标签",
                            onBlockedTags,
                        ),
                    ),
                )
            }
            item(key = "profile-appearance-group") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfileSectionTitle("外观与界面")
                    UiModeAppearanceCard(
                        current = uiStyle,
                        themeMode = themeMode,
                        onToggleLiquid = onToggleLiquidUi,
                        onSelectStyle = onSelectUiStyle,
                        onSelectThemeMode = onSelectThemeMode,
                    )
                }
            }
            item(key = "profile-data-group") {
                val privacySummary = when {
                    privacyLockEnabled && privacyScreenSecure -> "应用锁与防截屏已开启"
                    privacyLockEnabled -> "应用隐私锁已开启"
                    privacyScreenSecure -> "防截屏与多任务隐藏已开启"
                    else -> "应用锁、防截屏与多任务保护"
                }
                ProfileGroup(
                    title = "数据与关于",
                    entries = listOf(
                        ProfileGroupEntry(Symbol.Grid, "首页与显示", "导航、频道、封面、字号与性能") { onTool(ToolPage.Customize) },
                        ProfileGroupEntry(Symbol.Book, "数据备份与同步", "本机收藏、阅读记录、定期备份与 WebDAV") { onTool(ToolPage.Backup) },
                        ProfileGroupEntry(Symbol.History, "阅读备份", "兼容旧版的进度与阅读偏好文件", onReadingBackup),
                        ProfileGroupEntry(Symbol.Profile, "隐私偏好", "无痕模式、隐藏封面与后台锁定时间") { onTool(ToolPage.Privacy) },
                        ProfileGroupEntry(Symbol.Info, "诊断与缓存", "分类清理与导出诊断信息") { onTool(ToolPage.Diagnose) },
                        ProfileGroupEntry(Symbol.Grid, "阅读缓存", "查看缓存占用与清理上限", onCache),
                        ProfileGroupEntry(Symbol.Profile, "隐私与安全", privacySummary, onPrivacy),
                        ProfileGroupEntry(Symbol.Search, "网络线路", "节点测速诊断与一键切换", onNetworkRoutes),
                        ProfileGroupEntry(Symbol.Info, "关于${stringResource(R.string.app_name)}", "版本信息与检查更新", onAbout),
                    ),
                )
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
internal fun LoginForm(busy: Boolean, message: String?, loginExpired: Boolean, onSignIn: (String, String, Boolean) -> Unit) {
    var username by remember { mutableStateOf("") }
    val passwordInput = rememberSecretInput()
    var keepSignedIn by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val canSubmit = !busy && username.isNotBlank() && passwordInput.text.isNotEmpty()
    val submit: () -> Unit = {
        if (canSubmit && passwordInput.text.isNotEmpty()) {
            onSignIn(username, passwordInput.text.toString(), keepSignedIn)
            passwordInput.clearSecret()
            focus.clearFocus()
            keyboard?.hide()
        }
    }
    GlassSurface(
        classicColor = MaterialTheme.colorScheme.surface,
        cornerRadius = 22.dp,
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
            SecretField(passwordInput, "密码", Modifier.fillMaxWidth(), enabled = !busy, onDone = submit)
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
            Text(
                "登录后可发表评论、管理云端收藏和每日签到",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private data class ProfileGroupEntry(
    val icon: Symbol,
    val title: String,
    val subtitle: String,
    val onClick: () -> Unit,
)

@Composable
private fun ProfileSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )
}

@Composable
private fun ProfileGroup(
    title: String,
    entries: List<ProfileGroupEntry>,
) {
    val isLiquid = LocalUiStyle.current.isLiquid
    val dark = LocalDarkTheme.current
    val dividerColor = if (isLiquid) {
        if (dark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.58f)
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ProfileSectionTitle(title)
        GlassSurface(
            classicColor = MaterialTheme.colorScheme.surface,
            cornerRadius = 20.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.fillMaxWidth()) {
                entries.forEachIndexed { index, entry ->
                    ProfileGroupRow(entry, isLiquid)
                    if (index < entries.lastIndex) {
                        HorizontalDivider(
                            color = dividerColor,
                            thickness = 0.75.dp,
                            modifier = Modifier.padding(start = 52.dp, end = 16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfileGroupRow(entry: ProfileGroupEntry, isLiquid: Boolean) {
    val clickModifier = if (isLiquid) {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            role = Role.Button,
            onClick = entry.onClick,
        )
    } else {
        Modifier.clickable(role = Role.Button, onClick = entry.onClick)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(clickModifier)
            .padding(horizontal = 16.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(entry.icon, modifier = Modifier.size(22.dp), color = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                entry.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Glyph(Symbol.Forward, Modifier.size(18.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ProfileAccountCard(
    account: Account,
    state: AccountState,
    onSignOut: () -> Unit,
    onCheckIn: () -> Unit,
    onRefreshDaily: () -> Unit,
    onClearExpiredSession: () -> Unit,
) {
    val isLiquid = LocalUiStyle.current.isLiquid
    val dark = LocalDarkTheme.current
    val daily = state.daily
    val status = (daily as? DailyCheckInState.Ready)?.status
    val failure = daily as? DailyCheckInState.Failed
    val signedToday = status?.signedToday == true
    val canCheckIn = status != null && status.eventId > 0 && !signedToday
    val detail = when {
        failure != null -> failure.message
        status == null -> "正在更新签到状态"
        status.eventId <= 0 && !signedToday -> "当前没有签到活动"
        else -> "本期已签到 ${status.signedDays} 天"
    }
    val dividerColor = if (isLiquid) {
        if (dark) Color.White.copy(alpha = 0.14f) else Color.White.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.14f)
    }

    GlassSurface(
        material = LiquidMaterial.Tinted,
        classicColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        cornerRadius = 22.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium) {
                    Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Glyph(Symbol.Profile) }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        account.displayName,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val meta = listOfNotNull(
                        account.username.takeIf { it != account.displayName },
                        account.level.takeIf(String::isNotBlank),
                        if (account.keepSignedIn) "保持登录" else "会话登录",
                    ).joinToString(" · ")
                    if (meta.isNotBlank()) {
                        Text(meta, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                TextButton(onClick = onSignOut, enabled = !state.busy) {
                    Text("退出")
                }
            }
            if (state.message != null) {
                Text(state.message, style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider(color = dividerColor, thickness = 0.75.dp)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Glyph(Symbol.Calendar, modifier = Modifier.size(20.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        if (signedToday) "今天已签到" else "每日签到",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val extra = state.lastConfirmedCheckIn?.let { time ->
                        " · ${checkInTime.format(Instant.ofEpochMilli(time))}"
                    }.orEmpty()
                    Text(
                        "$detail$extra",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                when {
                    canCheckIn -> Button(onClick = onCheckIn, enabled = !state.busy) { Text("签到") }
                    failure != null -> {
                        val action = if (failure.action == CheckInAction.SignIn) onClearExpiredSession else onRefreshDaily
                        TextButton(onClick = action, enabled = !state.busy) { Text(failure.action.label) }
                    }
                    status != null -> {
                        TextButton(onClick = onRefreshDaily, enabled = !state.busy) { Text("刷新") }
                    }
                }
            }
        }
    }
}

private val checkInTime = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm").withZone(dailyCheckInZone)
