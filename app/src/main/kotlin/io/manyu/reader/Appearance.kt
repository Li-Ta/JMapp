
package io.manyu.reader

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import java.security.MessageDigest
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

internal enum class CatalogLayout(val title: String) {
    Compact("紧凑"), List("列表"), Large("大图"),
}

internal enum class ReaderWidth(val title: String, val fraction: Float, val maxDp: Int) {
    Narrow("窄版", 0.82f, 540),
    Medium("适中", 0.88f, 600),
    Wide("较宽", 0.94f, 660),
    Full("全宽", 1f, 720),
}

internal enum class ThemeMode(val title: String) {
    System("跟随"),
    Light("浅色"),
    Dark("深色");

    fun isDark(systemDark: Boolean): Boolean = when (this) {
        System -> systemDark
        Light -> false
        Dark -> true
    }

    companion object {
        fun fromName(name: String?): ThemeMode = entries.firstOrNull { it.name == name } ?: System
    }
}

internal enum class ReaderMode(val title: String) {
    Vertical("竖向滚动"),
    Horizontal("横向左向右"),
    HorizontalRtl("日漫右向左");

    val isHorizontal: Boolean get() = this == Horizontal || this == HorizontalRtl
}

internal enum class AutoScrollSpeed(val title: String, val dpPerSecond: Float) {
    Slow("慢速", 44f),
    Medium("中速", 84f),
    Fast("快速", 136f);

    companion object {
        fun fromName(name: String?): AutoScrollSpeed = entries.firstOrNull { it.name == name } ?: Medium
    }
}

internal data class ReaderPreferences(
    val width: ReaderWidth? = null,
    val mode: ReaderMode = ReaderMode.Vertical,
)

internal data class Appearance(
    val catalog: CatalogLayout = CatalogLayout.Compact,
    val defaultReaderWidth: ReaderWidth = ReaderWidth.Full,
    val volumeKeyScroll: Boolean = true,
    val keepReaderAwake: Boolean = false,
    val uiStyle: UiStyle = UiStyle.Default,
    val lastLiquidStyle: UiStyle = UiStyle.Default,
    val themeMode: ThemeMode = ThemeMode.System,
    val readerBrightness: Float? = null,
    val readerWarmFilter: Float = 0f,
    val readerDimFilter: Float = 0f,
    val autoScrollSpeed: AutoScrollSpeed = AutoScrollSpeed.Medium,
    val privacyScreenSecure: Boolean = false,
    val privacyLockEnabled: Boolean = false,
    val privacyPinHash: String? = null,
)

internal fun hashPrivacyPin(pin: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest("jmapp-pin:$pin".toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}

internal fun verifyPrivacyPin(pin: String, savedHash: String?): Boolean =
    !savedHash.isNullOrBlank() && hashPrivacyPin(pin) == savedHash

internal data class ReadingAppearanceSnapshot(val defaults: Appearance, val books: Map<String, ReaderPreferences>)

private val Context.appearancePreferences by preferencesDataStore(name = "appearance")
private val catalogLayoutKey = stringPreferencesKey("catalog_layout")
private val narrowReaderKey = booleanPreferencesKey("narrow_reader")
private val volumeKeyScrollKey = booleanPreferencesKey("reader_volume_key_scroll")
private val keepReaderAwakeKey = booleanPreferencesKey("reader_keep_awake")
private val uiStyleKey = stringPreferencesKey("ui_style")
private val lastLiquidStyleKey = stringPreferencesKey("last_liquid_style")
private val themeModeKey = stringPreferencesKey("theme_mode")
private val readerBrightnessKey = floatPreferencesKey("reader_brightness")
private val readerWarmFilterKey = floatPreferencesKey("reader_warm_filter")
private val readerDimFilterKey = floatPreferencesKey("reader_dim_filter")
private val autoScrollSpeedKey = stringPreferencesKey("reader_auto_scroll_speed")
private val privacyScreenSecureKey = booleanPreferencesKey("privacy_screen_secure")
private val privacyLockEnabledKey = booleanPreferencesKey("privacy_lock_enabled")
private val privacyPinHashKey = stringPreferencesKey("privacy_pin_hash")
private const val READER_WIDTH_PREFIX = "reader_width_"
private const val READER_MODE_PREFIX = "reader_mode_"

internal class AppearanceStore(context: Context) {
    private val preferences = context.applicationContext.appearancePreferences
    private val data = preferences.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    // A failed read cannot establish whether the app lock is enabled.
    val startup = preferences.data.map<Preferences, LoadState<Appearance>> {
        LoadState.Ready(readAppearance(it))
    }.catch { error ->
        if (error !is IOException) throw error
        emit(LoadState.Failed("无法读取隐私设置，请检查存储空间后重试"))
    }
    val states = data.map(::readAppearance)

    suspend fun snapshot(): ReadingAppearanceSnapshot {
        val values = preferences.data.first()
        val ids = values.asMap().keys.mapNotNull { key ->
            when {
                key.name.startsWith(READER_WIDTH_PREFIX) -> key.name.removePrefix(READER_WIDTH_PREFIX)
                key.name.startsWith(READER_MODE_PREFIX) -> key.name.removePrefix(READER_MODE_PREFIX)
                else -> null
            }?.takeIf(String::isNotBlank)
        }.toSet()
        return ReadingAppearanceSnapshot(readAppearance(values), ids.associateWith { readReaderPreferences(values, it) })
    }

    suspend fun restore(snapshot: ReadingAppearanceSnapshot, complete: Boolean = false, replace: Boolean = false) {
        preferences.edit { values ->
            val defaults = snapshot.defaults
            if (complete) {
                if (replace) {
                    values.asMap().keys.map { it.name }
                        .filter { it.startsWith(READER_WIDTH_PREFIX) || it.startsWith(READER_MODE_PREFIX) }
                        .forEach { values.remove(stringPreferencesKey(it)) }
                }
                values[uiStyleKey] = defaults.uiStyle.name
                values[lastLiquidStyleKey] = defaults.lastLiquidStyle.name
                values[themeModeKey] = defaults.themeMode.name
                if (defaults.readerBrightness == null) values.remove(readerBrightnessKey)
                else values[readerBrightnessKey] = defaults.readerBrightness.coerceIn(0.05f, 1f)
                values[readerWarmFilterKey] = defaults.readerWarmFilter.coerceIn(0f, 0.45f)
                values[readerDimFilterKey] = defaults.readerDimFilter.coerceIn(0f, 0.6f)
                values[autoScrollSpeedKey] = defaults.autoScrollSpeed.name
            }
            values[catalogLayoutKey] = defaults.catalog.name
            values[narrowReaderKey] = defaults.defaultReaderWidth == ReaderWidth.Narrow
            values[volumeKeyScrollKey] = defaults.volumeKeyScroll
            values[keepReaderAwakeKey] = defaults.keepReaderAwake
            for ((id, book) in snapshot.books) {
                val width = readerWidthKey(id)
                if (book.width == null) values.remove(width) else values[width] = book.width.name
                values[readerModeKey(id)] = book.mode.name
            }
        }
    }

    suspend fun selectCatalog(layout: CatalogLayout) {
        preferences.edit { it[catalogLayoutKey] = layout.name }
    }

    suspend fun selectUiStyle(style: UiStyle) {
        preferences.edit {
            it[uiStyleKey] = style.name
            if (style.isLiquid) it[lastLiquidStyleKey] = style.name
        }
    }

    suspend fun setLiquidMode(enabled: Boolean) {
        preferences.edit {
            if (enabled) {
                val restored = UiStyle.liquidFromName(it[lastLiquidStyleKey])
                it[uiStyleKey] = restored.name
                it[lastLiquidStyleKey] = restored.name
            } else {
                val current = UiStyle.fromName(it[uiStyleKey])
                if (current.isLiquid) it[lastLiquidStyleKey] = current.name
                it[uiStyleKey] = UiStyle.Classic.name
            }
        }
    }

    fun readerPreferences(comicId: String) = data.map { readReaderPreferences(it, comicId) }

    suspend fun setReaderWidth(comicId: String, width: ReaderWidth?) {
        val key = readerWidthKey(comicId)
        preferences.edit {
            if (width == null) it.remove(key) else it[key] = width.name
        }
    }

    suspend fun setReaderMode(comicId: String, mode: ReaderMode) {
        preferences.edit { it[readerModeKey(comicId)] = mode.name }
    }

    suspend fun setVolumeKeyScroll(enabled: Boolean) {
        preferences.edit { it[volumeKeyScrollKey] = enabled }
    }

    suspend fun setKeepReaderAwake(enabled: Boolean) {
        preferences.edit { it[keepReaderAwakeKey] = enabled }
    }

    suspend fun selectThemeMode(mode: ThemeMode) {
        preferences.edit { it[themeModeKey] = mode.name }
    }

    suspend fun setReaderBrightness(brightness: Float?) {
        preferences.edit {
            if (brightness == null) it.remove(readerBrightnessKey)
            else it[readerBrightnessKey] = brightness.coerceIn(0.05f, 1f)
        }
    }

    suspend fun setReaderWarmFilter(level: Float) {
        preferences.edit { it[readerWarmFilterKey] = level.coerceIn(0f, 0.45f) }
    }

    suspend fun setReaderDimFilter(level: Float) {
        preferences.edit { it[readerDimFilterKey] = level.coerceIn(0f, 0.6f) }
    }

    suspend fun setAutoScrollSpeed(speed: AutoScrollSpeed) {
        preferences.edit { it[autoScrollSpeedKey] = speed.name }
    }

    suspend fun setPrivacyScreenSecure(enabled: Boolean) {
        preferences.edit { it[privacyScreenSecureKey] = enabled }
    }

    suspend fun setPrivacyLock(enabled: Boolean, pin: String? = null) {
        preferences.edit {
            it[privacyLockEnabledKey] = enabled
            if (pin != null) {
                if (pin.isEmpty()) it.remove(privacyPinHashKey)
                else it[privacyPinHashKey] = hashPrivacyPin(pin)
            }
        }
    }

    private fun readAppearance(values: Preferences) = Appearance(
        catalog = CatalogLayout.entries.firstOrNull { it.name == values[catalogLayoutKey] } ?: CatalogLayout.Compact,
        defaultReaderWidth = if (values[narrowReaderKey] == true) ReaderWidth.Narrow else ReaderWidth.Full,
        volumeKeyScroll = values[volumeKeyScrollKey] ?: true,
        keepReaderAwake = values[keepReaderAwakeKey] ?: false,
        uiStyle = UiStyle.fromName(values[uiStyleKey]),
        lastLiquidStyle = UiStyle.liquidFromName(values[lastLiquidStyleKey] ?: values[uiStyleKey]),
        themeMode = ThemeMode.fromName(values[themeModeKey]),
        readerBrightness = values[readerBrightnessKey]?.coerceIn(0.05f, 1f),
        readerWarmFilter = (values[readerWarmFilterKey] ?: 0f).coerceIn(0f, 0.45f),
        readerDimFilter = (values[readerDimFilterKey] ?: 0f).coerceIn(0f, 0.6f),
        autoScrollSpeed = AutoScrollSpeed.fromName(values[autoScrollSpeedKey]),
        privacyScreenSecure = values[privacyScreenSecureKey] ?: false,
        privacyLockEnabled = values[privacyLockEnabledKey] ?: false,
        privacyPinHash = values[privacyPinHashKey]?.takeIf(String::isNotBlank),
    )

    private fun readReaderPreferences(values: Preferences, comicId: String) = ReaderPreferences(
        width = ReaderWidth.entries.firstOrNull { it.name == values[readerWidthKey(comicId)] },
        mode = ReaderMode.entries.firstOrNull { it.name == values[readerModeKey(comicId)] } ?: ReaderMode.Vertical,
    )

    private fun readerWidthKey(comicId: String) = stringPreferencesKey("$READER_WIDTH_PREFIX$comicId")
    private fun readerModeKey(comicId: String) = stringPreferencesKey("$READER_MODE_PREFIX$comicId")
}

@Composable
internal fun ReaderControlsDialog(
    appearance: Appearance,
    preferences: ReaderPreferences,
    onWidth: (ReaderWidth?) -> Unit,
    onMode: (ReaderMode) -> Unit,
    onVolume: (Boolean) -> Unit,
    onKeepAwake: (Boolean) -> Unit,
    onBrightness: (Float?) -> Unit,
    onWarmFilter: (Float) -> Unit,
    onDimFilter: (Float) -> Unit,
    onAutoScrollSpeed: (AutoScrollSpeed) -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("阅读设置") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("当前漫画的阅读模式", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (mode in ReaderMode.entries) {
                        FilterChip(selected = preferences.mode == mode, onClick = { onMode(mode) }, label = { Text(mode.title) })
                    }
                }
                Text("当前漫画的页宽", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = preferences.width == null,
                        onClick = { onWidth(null) },
                        label = { Text("默认 · ${appearance.defaultReaderWidth.title}") },
                    )
                    for (width in ReaderWidth.entries) {
                        FilterChip(
                            selected = preferences.width == width,
                            onClick = { onWidth(width) },
                            label = { Text(width.title) },
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        "独立亮度 · " + (appearance.readerBrightness?.let { "${(it * 100).roundToInt()}%" } ?: "跟随系统"),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    if (appearance.readerBrightness != null) {
                        TextButton(onClick = { onBrightness(null) }) { Text("跟随系统") }
                    }
                }
                Slider(
                    value = appearance.readerBrightness ?: 0.5f,
                    onValueChange = { onBrightness(it) },
                    valueRange = 0.05f..1f,
                )
                Text(
                    "夜间暗化遮罩 · ${(appearance.readerDimFilter / 0.6f * 100).roundToInt()}%",
                    style = MaterialTheme.typography.titleSmall,
                )
                Slider(
                    value = appearance.readerDimFilter,
                    onValueChange = onDimFilter,
                    valueRange = 0f..0.6f,
                )
                Text(
                    "暖色护眼滤镜 · ${(appearance.readerWarmFilter / 0.45f * 100).roundToInt()}%",
                    style = MaterialTheme.typography.titleSmall,
                )
                Slider(
                    value = appearance.readerWarmFilter,
                    onValueChange = onWarmFilter,
                    valueRange = 0f..0.45f,
                )
                if (preferences.mode == ReaderMode.Vertical) {
                    Text("自动滚屏速度", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (speed in AutoScrollSpeed.entries) {
                            FilterChip(
                                selected = appearance.autoScrollSpeed == speed,
                                onClick = { onAutoScrollSpeed(speed) },
                                label = { Text(speed.title) },
                            )
                        }
                    }
                }
                ReaderSwitch("音量键翻屏", appearance.volumeKeyScroll, onVolume)
                ReaderSwitch("阅读时屏幕常亮", appearance.keepReaderAwake, onKeepAwake)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}

@Composable
private fun ReaderSwitch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked, onCheckedChange = null)
    }
}

@Composable
internal fun LayoutPicker(layout: CatalogLayout, onSelect: (CatalogLayout) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text("${layout.title}排版", maxLines = 1) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            CatalogLayout.entries.forEach { entry ->
                DropdownMenuItem(text = { Text(entry.title) }, onClick = {
                    expanded = false
                    onSelect(entry)
                })
            }
        }
    }
}
