
package io.jmapp.reader

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Switch
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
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

internal data class Appearance(
    val catalog: CatalogLayout = CatalogLayout.Compact,
    val narrowReader: Boolean = false,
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

    val states = preferences.data
        .catch { error -> if (error is IOException) emit(emptyPreferences()) else throw error }
        .map { values ->
            Appearance(
                catalog = CatalogLayout.entries.firstOrNull { it.name == values[catalogLayoutKey] } ?: CatalogLayout.Compact,
                narrowReader = values[narrowReaderKey] ?: false,
                volumeKeyScroll = values[volumeKeyScrollKey] ?: true,
                keepReaderAwake = values[keepReaderAwakeKey] ?: false,
            )
        }

    suspend fun selectCatalog(layout: CatalogLayout) {
        preferences.edit { it[catalogLayoutKey] = layout.name }
    }

    suspend fun toggleReaderWidth() {
        preferences.edit { it[narrowReaderKey] = !(it[narrowReaderKey] ?: false) }
    }

    suspend fun setVolumeKeyScroll(enabled: Boolean) {
        preferences.edit { it[volumeKeyScrollKey] = enabled }
    }

    suspend fun setKeepReaderAwake(enabled: Boolean) {
        preferences.edit { it[keepReaderAwakeKey] = enabled }
    }
}

@Composable
internal fun ReaderControlsDialog(
    appearance: Appearance,
    onVolume: (Boolean) -> Unit,
    onKeepAwake: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("阅读设置") },
        text = {
            Column {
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
