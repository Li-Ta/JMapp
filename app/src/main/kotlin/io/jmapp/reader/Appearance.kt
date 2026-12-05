
package io.jmapp.reader

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.catch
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

internal enum class ReaderMode(val title: String) {
    Vertical("竖向滚动"), Horizontal("横向单页"),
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
)

private val Context.appearancePreferences by preferencesDataStore(name = "appearance")
private val catalogLayoutKey = stringPreferencesKey("catalog_layout")
private val narrowReaderKey = booleanPreferencesKey("narrow_reader")
private val volumeKeyScrollKey = booleanPreferencesKey("reader_volume_key_scroll")
private val keepReaderAwakeKey = booleanPreferencesKey("reader_keep_awake")

internal class AppearanceStore(context: Context) {
    private val preferences = context.applicationContext.appearancePreferences
    private val data = preferences.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    val states = data
        .map { values ->
            Appearance(
                catalog = CatalogLayout.entries.firstOrNull { it.name == values[catalogLayoutKey] } ?: CatalogLayout.Compact,
                defaultReaderWidth = if (values[narrowReaderKey] == true) ReaderWidth.Narrow else ReaderWidth.Full,
                volumeKeyScroll = values[volumeKeyScrollKey] ?: true,
                keepReaderAwake = values[keepReaderAwakeKey] ?: false,
            )
        }

    suspend fun selectCatalog(layout: CatalogLayout) {
        preferences.edit { it[catalogLayoutKey] = layout.name }
    }

    fun readerPreferences(comicId: String) = data.map { values ->
        ReaderPreferences(
            width = ReaderWidth.entries.firstOrNull { it.name == values[readerWidthKey(comicId)] },
            mode = ReaderMode.entries.firstOrNull { it.name == values[readerModeKey(comicId)] } ?: ReaderMode.Vertical,
        )
    }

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

    private fun readerWidthKey(comicId: String) = stringPreferencesKey("reader_width_$comicId")
    private fun readerModeKey(comicId: String) = stringPreferencesKey("reader_mode_$comicId")
}

@Composable
internal fun ReaderControlsDialog(
    appearance: Appearance,
    preferences: ReaderPreferences,
    onWidth: (ReaderWidth?) -> Unit,
    onMode: (ReaderMode) -> Unit,
    onVolume: (Boolean) -> Unit,
    onKeepAwake: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("阅读设置") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
