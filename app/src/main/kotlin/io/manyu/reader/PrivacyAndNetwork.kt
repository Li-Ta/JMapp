package io.manyu.reader

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

internal fun canUseSystemDeviceLock(context: Context): Boolean {
    val km = context.getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager ?: return false
    return km.isDeviceSecure
}

internal enum class DeviceUnlockMode { Unavailable, Credential, Biometric }

internal fun deviceUnlockMode(sdk: Int, secure: Boolean, biometricFailed: Boolean = false): DeviceUnlockMode = when {
    !secure -> DeviceUnlockMode.Unavailable
    sdk < Build.VERSION_CODES.Q || biometricFailed -> DeviceUnlockMode.Credential
    else -> DeviceUnlockMode.Biometric
}

@RequiresApi(Build.VERSION_CODES.Q)
private fun requestBiometricUnlock(
    context: Context,
    signal: CancellationSignal,
    onSuccess: () -> Unit,
    onError: (String, Boolean) -> Unit,
) {
    val builder = BiometricPrompt.Builder(context).setTitle("验证身份以进入${context.getString(R.string.app_name)}")
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        builder
            .setSubtitle("支持指纹、面容或系统锁屏密码")
            .setAllowedAuthenticators(
                BiometricManager.Authenticators.BIOMETRIC_WEAK or
                    BiometricManager.Authenticators.DEVICE_CREDENTIAL,
            )
    } else {
        @Suppress("DEPRECATION")
        builder.setDeviceCredentialAllowed(true)
    }
    builder.build().authenticate(
        signal,
        ContextCompat.getMainExecutor(context),
        object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                if (!signal.isCanceled) onSuccess()
            }

            override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                if (signal.isCanceled) return
                val cancelled = errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED ||
                    errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                onError(errString?.toString().orEmpty().ifBlank { "系统验证未完成，请重试" }, !cancelled)
            }
        },
    )
}

@Composable
internal fun PrivacySettingsDialog(
    appearance: Appearance,
    onScreenSecure: (Boolean) -> Unit,
    onSetLock: (Boolean, String?) -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    var hasSystemLock by remember(context) { mutableStateOf(canUseSystemDeviceLock(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { hasSystemLock = canUseSystemDeviceLock(context) }
    val pinInput = rememberSecretInput()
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
                                } else if (pinInput.text.length == 4) {
                                    onSetLock(true, pinInput.text.toString())
                                    pinInput.clearSecret()
                                    hint = "已设置 4 位密码并开启应用锁"
                                } else if (canUseSystemDeviceLock(context) || !appearance.privacyPinHash.isNullOrBlank()) {
                                    onSetLock(true, null)
                                    hint = null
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
                            if (hasSystemLock) "支持系统锁屏及 4 位备用密码解锁" else "使用 4 位数字密码保护应用入口",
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
                    SecretField(
                        state = pinInput,
                        label = if (appearance.privacyPinHash.isNullOrBlank()) "设置 4 位密码" else "修改 4 位密码",
                        modifier = Modifier.weight(1f),
                        pin = true,
                    )
                    FilledTonalButton(
                        onClick = {
                            if (pinInput.text.length == 4) {
                                onSetLock(true, pinInput.text.toString())
                                pinInput.clearSecret()
                                hint = "已保存 4 位密码并启用应用锁"
                            } else {
                                hint = "请输入完整的 4 位数字"
                            }
                        },
                        enabled = pinInput.text.length == 4,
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
    var hasSystemLock by remember(context) { mutableStateOf(canUseSystemDeviceLock(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { hasSystemLock = canUseSystemDeviceLock(context) }
    val pin = rememberSecretInput()
    val appName = stringResource(R.string.app_name)
    var message by remember { mutableStateOf<String?>(null) }
    var prompted by rememberSaveable { mutableStateOf(false) }
    var biometricFailed by remember { mutableStateOf(false) }
    var activePrompt by remember { mutableStateOf<CancellationSignal?>(null) }
    DisposableEffect(context) {
        onDispose { activePrompt?.cancel() }
    }
    val credential = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK && canUseSystemDeviceLock(context)) {
            onUnlocked()
        } else {
            message = "未完成系统锁屏验证，请重试"
        }
    }
    fun confirmCredential() {
        // Android 8–9 cannot combine a biometric prompt with the device credential.
        // Existing installations can have a lock enabled with no app PIN at all.
        try {
            val keyguard = context.getSystemService(KeyguardManager::class.java)
            @Suppress("DEPRECATION")
            val intent = keyguard?.createConfirmDeviceCredentialIntent("验证身份以进入$appName", "请验证系统锁屏")
            if (intent != null) credential.launch(intent) else message = "请先在系统设置中启用安全锁屏"
        } catch (_: RuntimeException) {
            message = "无法打开系统锁屏验证，请检查设备安全设置后重试"
        }
    }

    fun trySystem() {
        if (activePrompt != null) return
        prompted = true
        message = null
        hasSystemLock = canUseSystemDeviceLock(context)
        val mode = deviceUnlockMode(Build.VERSION.SDK_INT, hasSystemLock, biometricFailed)
        if (mode == DeviceUnlockMode.Unavailable) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && mode == DeviceUnlockMode.Biometric) {
            val signal = CancellationSignal()
            activePrompt = signal
            try {
                requestBiometricUnlock(context, signal, onSuccess = {
                    activePrompt = null
                    onUnlocked()
                }, onError = { error, useCredential ->
                    activePrompt = null
                    biometricFailed = useCredential
                    message = error
                })
            } catch (_: RuntimeException) {
                activePrompt = null
                signal.cancel()
                biometricFailed = true
                confirmCredential()
            }
        } else {
            confirmCredential()
        }
    }
    val mode = deviceUnlockMode(Build.VERSION.SDK_INT, hasSystemLock, biometricFailed)
    LaunchedEffect(hasSystemLock) {
        if (hasSystemLock && !prompted) {
            trySystem()
        }
    }

    val verifyPin = {
        val valid = verifyPrivacyPin(pin.text.toString(), pinHash)
        pin.clearSecret()
        if (valid) {
            message = null
            onUnlocked()
        } else {
            message = "密码不正确，请重试"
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
                ManyuLogo(52.dp)
                Text("${appName}已锁定", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(
                    "请验证身份后继续浏览",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!pinHash.isNullOrBlank()) {
                    LaunchedEffect(pin.text.length) {
                        if (pin.text.length == 4) verifyPin()
                    }
                    SecretField(pin, "输入 4 位密码", Modifier.fillMaxWidth(), pin = true, onDone = verifyPin)
                    Button(
                        onClick = verifyPin,
                        enabled = pin.text.length == 4,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("密码解锁") }
                }
                if (mode != DeviceUnlockMode.Unavailable) {
                    FilledTonalButton(
                        onClick = ::trySystem,
                        enabled = activePrompt == null,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(if (mode == DeviceUnlockMode.Credential) "使用系统锁屏解锁" else "使用系统生物识别 / 锁屏解锁")
                    }
                } else if (pinHash.isNullOrBlank()) {
                    Text("请在系统设置中启用锁屏密码、图案或 PIN，再返回应用验证身份。")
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
                    when {
                        state.preferredHost == null -> "自动优选线路，测速结果仅供参考"
                        state.nodes.isNotEmpty() && state.nodes.none { it.host == state.preferredHost } ->
                            "原指定线路已不在列表中，请恢复自动或重新选择"
                        else -> "已指定 ${state.preferredHost}，如遇超时可恢复自动"
                    },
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
                                enabled = !state.loading,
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
                                        else -> "测速失败"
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
