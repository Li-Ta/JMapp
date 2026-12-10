package io.jmapp.reader

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

internal fun canUseSystemDeviceLock(context: Context): Boolean {
    val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
    return km.isDeviceSecure
}

internal fun requestSystemUnlock(
    context: Context,
    onSuccess: () -> Unit,
    onFallbackMessage: (String) -> Unit,
) {
    if (!canUseSystemDeviceLock(context)) {
        onFallbackMessage("设备未开启系统锁屏，请使用 4 位应用密码解锁")
        return
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val prompt = BiometricPrompt.Builder(context)
            .setTitle("验证身份以进入 JMapp")
            .setSubtitle("支持指纹、面容或系统锁屏密码")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
            .build()
        prompt.authenticate(
            CancellationSignal(),
            ContextCompat.getMainExecutor(context),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    val message = errString?.toString().orEmpty()
                    if (message.isNotBlank()) onFallbackMessage(message)
                }
            },
        )
        return
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        @Suppress("DEPRECATION")
        val prompt = BiometricPrompt.Builder(context)
            .setTitle("验证身份以进入 JMapp")
            .setDeviceCredentialAllowed(true)
            .build()
        prompt.authenticate(
            CancellationSignal(),
            ContextCompat.getMainExecutor(context),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    val message = errString?.toString().orEmpty()
                    if (message.isNotBlank()) onFallbackMessage(message)
                }
            },
        )
        return
    }
    onFallbackMessage("当前系统版本请使用 4 位应用密码解锁")
}

@Composable
internal fun PrivacySettingsDialog(
    appearance: Appearance,
    onScreenSecure: (Boolean) -> Unit,
    onSetLock: (Boolean, String?) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val hasSystemLock = remember(context) { canUseSystemDeviceLock(context) }
    var pinInput by rememberSaveable { mutableStateOf("") }
    var hint by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("隐私与安全") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = appearance.privacyScreenSecure,
                            role = Role.Switch,
                            onValueChange = onScreenSecure,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("防截屏与多任务隐藏", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "禁止截屏并隐藏系统多任务界面的封面缩略图",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = appearance.privacyScreenSecure, onCheckedChange = null)
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = appearance.privacyLockEnabled,
                            role = Role.Switch,
                            onValueChange = { enabled ->
                                if (!enabled) {
                                    onSetLock(false, null)
                                    hint = null
                                } else if (hasSystemLock || !appearance.privacyPinHash.isNullOrBlank()) {
                                    onSetLock(true, null)
                                    hint = null
                                } else if (pinInput.length == 4) {
                                    onSetLock(true, pinInput)
                                    pinInput = ""
                                    hint = "已设置 4 位密码并开启应用锁"
                                } else {
                                    hint = "请先在下方输入 4 位数字密码再开启应用锁"
                                }
                            },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("启动应用隐私锁", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (hasSystemLock) "支持系统指纹/锁屏及 4 位备用密码解锁" else "使用 4 位数字密码保护应用入口",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(checked = appearance.privacyLockEnabled, onCheckedChange = null)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = { pinInput = it.filter { ch -> ch in '0'..'9' }.take(4) },
                        label = { Text(if (appearance.privacyPinHash.isNullOrBlank()) "设置 4 位密码" else "修改 4 位密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = {
                            if (pinInput.length == 4) {
                                onSetLock(true, pinInput)
                                pinInput = ""
                                hint = "已保存 4 位密码并启用应用锁"
                            } else {
                                hint = "请输入完整的 4 位数字"
                            }
                        },
                        enabled = pinInput.length == 4,
                    ) { Text("保存") }
                }
                hint?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("完成") } },
    )
}

@Composable
internal fun PrivacyLockOverlay(
    pinHash: String?,
    onUnlocked: () -> Unit,
) {
    val context = LocalContext.current
    val hasSystemLock = remember(context) { canUseSystemDeviceLock(context) }
    var pin by rememberSaveable { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }

    val trySystem = {
        requestSystemUnlock(
            context = context,
            onSuccess = onUnlocked,
            onFallbackMessage = { message = it },
        )
    }

    LaunchedEffect(hasSystemLock) {
        if (hasSystemLock && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            trySystem()
        }
    }

    val verifyPin = {
        if (verifyPrivacyPin(pin, pinHash)) {
            pin = ""
            message = null
            onUnlocked()
        } else {
            message = "密码不正确，请重试"
            pin = ""
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        GlassSurface(
            material = LiquidMaterial.Frosted,
            classicColor = MaterialTheme.colorScheme.surface,
            cornerRadius = 24.dp,
            modifier = Modifier.padding(24.dp).widthIn(max = 360.dp).fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                JmappLogo(52.dp)
                Text("JMapp 已锁定", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "请验证身份后继续浏览",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!pinHash.isNullOrBlank()) {
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { next ->
                            pin = next.filter { it in '0'..'9' }.take(4)
                            if (pin.length == 4) verifyPin()
                        },
                        label = { Text("输入 4 位密码") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { verifyPin() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(
                        onClick = verifyPin,
                        enabled = pin.length == 4,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("密码解锁") }
                }
                if (hasSystemLock) {
                    FilledTonalButton(
                        onClick = trySystem,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("使用系统生物识别 / 锁屏解锁") }
                }
                message?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
internal fun NetworkRoutesDialog(
    state: DomainDiagnosticsState,
    onReprobe: () -> Unit,
    onSelect: (String?) -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("网络线路诊断") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (state.preferredHost == null) "当前策略：自动优选线路" else "当前指定：${state.preferredHost}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton(onClick = onReprobe, enabled = !state.loading) {
                        Text(if (state.loading) "测速中..." else "重新测速")
                    }
                    if (state.preferredHost != null) {
                        TextButton(onClick = { onSelect(null) }, enabled = !state.loading) {
                            Text("恢复自动")
                        }
                    }
                }
                when {
                    state.loading && state.nodes.isEmpty() -> LoadingPanel("正在检测可用线路")
                    state.error != null -> StatusPanel(state.error, "重试", onReprobe)
                    state.nodes.isEmpty() -> Text(
                        "暂未读取到线路列表，请点击「重新测速」刷新",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    else -> LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(state.nodes, key = DomainNode::host) { node ->
                            Surface(
                                onClick = { onSelect(node.host) },
                                color = if (node.active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = if (node.active) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                shape = MaterialTheme.shapes.medium,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            node.host,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = if (node.active) FontWeight.Bold else FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            if (node.active) "当前线路" else "点击切换此线路",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    val badge = when {
                                        node.latencyMs != null -> "${node.latencyMs} ms"
                                        node.reachable -> "可用"
                                        else -> "异常"
                                    }
                                    Text(
                                        badge,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (node.reachable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}
