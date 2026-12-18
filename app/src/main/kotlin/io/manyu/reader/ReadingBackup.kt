package io.manyu.reader

import android.content.ContentResolver
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

internal data class ReadingBackupData(val history: ReadingHistorySnapshot, val appearance: ReadingAppearanceSnapshot)

internal fun ReadingBackupData.withoutPrivate(hidden: Set<String>) = copy(
    history = history.withoutPrivate(hidden),
    appearance = appearance.copy(books = appearance.books.filterKeys { it !in hidden }),
)

private const val BACKUP_FORMAT = "jmapp-reading"
private const val BACKUP_VERSION = 1
private const val MAX_BACKUP_BYTES = 8 * 1024 * 1024

internal class ReadingBackup(
    private val resolver: ContentResolver,
    private val history: ReadingHistory,
    private val appearance: AppearanceStore,
    private val favorites: LocalFavorites,
) {
    suspend fun export(uri: Uri): Int = withContext(Dispatchers.IO) {
        val snapshot = backupLock.withLock {
            ReadingBackupData(history.snapshot(), appearance.snapshot()).withoutPrivate(favorites.privateIds.first())
        }
        val bytes = encodeReadingBackup(snapshot).toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_BACKUP_BYTES) throw SourceException("阅读备份超过 8 MB")
        val stream = resolver.openOutputStream(uri, "wt") ?: throw IOException("Could not open the backup file for writing")
        stream.use { it.write(bytes) }
        snapshot.history.books.size
    }

    suspend fun restore(uri: Uri): Int = withContext(Dispatchers.IO) {
        val stream = resolver.openInputStream(uri) ?: throw IOException("Could not open the backup file")
        val contents = stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                if (output.size() + count > MAX_BACKUP_BYTES) throw SourceException("阅读备份超过 8 MB")
                output.write(buffer, 0, count)
            }
            output.toByteArray().decodeToString(throwOnInvalidSequence = true)
        }
        val snapshot = try {
            decodeReadingBackup(contents)
        } catch (error: JSONException) {
            throw SourceException("无法识别这份阅读备份，请选择本应用导出的阅读备份文件", error)
        } catch (error: IllegalArgumentException) {
            throw SourceException("阅读备份的格式或版本不受支持", error)
        }
        // Validate both stores before writing. Merging again after an interrupted restore is safe.
        backupLock.withLock {
            val filtered = snapshot.withoutPrivate(favorites.privateIds.first())
            history.merge(filtered.history)
            try {
                appearance.restore(filtered.appearance)
            } catch (error: IOException) {
                throw SourceException("阅读记录已合并，阅读偏好暂时无法恢复，可以重新导入", error)
            }
            filtered.history.books.size
        }
    }
}

internal fun encodeReadingBackup(data: ReadingBackupData): String {
    val settings = data.appearance.defaults
    val preferences = JSONObject()
        .put("catalog", settings.catalog.name)
        .put("defaultWidth", settings.defaultReaderWidth.name)
        .put("volumeKeyScroll", settings.volumeKeyScroll)
        .put("keepReaderAwake", settings.keepReaderAwake)
        .put("books", JSONObject().apply {
            data.appearance.books.forEach { (id, book) ->
                put(id, JSONObject().put("mode", book.mode.name).put("width", book.width?.name.orEmpty()))
            }
        })
    return JSONObject().put("format", BACKUP_FORMAT).put("version", BACKUP_VERSION)
        .put("history", data.history.toJson()).put("appearance", preferences).toString()
}

internal fun decodeReadingBackup(raw: String): ReadingBackupData {
    val root = JSONObject(raw)
    require(root.optString("format") == BACKUP_FORMAT && root.optInt("version") == BACKUP_VERSION)
    val history = decodeReadingHistorySnapshot(root.getJSONObject("history"))
    val preferences = root.getJSONObject("appearance")
    val width = enumValueOf<ReaderWidth>(preferences.getString("defaultWidth"))
    require(width == ReaderWidth.Full || width == ReaderWidth.Narrow)
    val defaults = Appearance(
        catalog = enumValueOf<CatalogLayout>(preferences.getString("catalog")),
        defaultReaderWidth = width,
        volumeKeyScroll = preferences.getBoolean("volumeKeyScroll"),
        keepReaderAwake = preferences.getBoolean("keepReaderAwake"),
    )
    val rawBooks = preferences.getJSONObject("books")
    val books = buildMap {
        for (id in rawBooks.keys()) {
            require(id.isNotBlank())
            val book = rawBooks.getJSONObject(id)
            put(id, ReaderPreferences(
                width = book.getString("width").takeIf(String::isNotEmpty)?.let { enumValueOf<ReaderWidth>(it) },
                mode = enumValueOf<ReaderMode>(book.getString("mode")),
            ))
        }
    }
    return ReadingBackupData(history, ReadingAppearanceSnapshot(defaults, books))
}
