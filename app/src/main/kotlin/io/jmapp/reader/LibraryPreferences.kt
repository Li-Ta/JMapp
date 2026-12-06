package io.jmapp.reader

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

internal enum class SearchMode { Keyword, Tag }

internal data class SearchTerm(val text: String, val mode: SearchMode = SearchMode.Keyword)

internal data class FavoriteView(val folderId: Int = 0, val order: FavoriteOrder = FavoriteOrder.Saved)
internal data class DownloadLocationPreferences(val selected: Uri?, val known: Set<Uri>)

internal val readerCacheLimits = listOf(64, 128, 256, 512)
internal const val DEFAULT_READER_CACHE_MIB = 256
internal const val MIB = 1024L * 1024L

// https://developer.android.com/topic/libraries/architecture/datastore
private val Context.libraryData by preferencesDataStore(name = "library")

internal class LibraryPreferences(context: Context) {
    private val store = context.applicationContext.libraryData
    private val recentKey = stringPreferencesKey("recent_searches")
    private val recommendationsKey = stringPreferencesKey("home_recommendations")
    private val cacheLimitKey = intPreferencesKey("reader_cache_mib")
    private val downloadLocationKey = stringPreferencesKey("download_location")
    private val downloadFoldersKey = stringSetPreferencesKey("download_folders")
    private val downloadWifiOnlyKey = booleanPreferencesKey("downloads_wifi_only")
    private val offlineOrderKey = stringPreferencesKey("downloads_library_order")
    private val data = store.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    val recentSearches = data.map { decodeSearches(it[recentKey]) }
    val cacheLimit = data.map { it[cacheLimitKey]?.takeIf(readerCacheLimits::contains) ?: DEFAULT_READER_CACHE_MIB }
    val downloadWifiOnly = data.map { it[downloadWifiOnlyKey] ?: false }
    val offlineOrder = data.map { values ->
        OfflineLibraryOrder.entries.firstOrNull { it.name == values[offlineOrderKey] } ?: OfflineLibraryOrder.Title
    }

    suspend fun recordSearch(term: SearchTerm) {
        store.edit { preferences ->
            val recent = decodeSearches(preferences[recentKey]).filterNot {
                it.mode == term.mode && it.text.equals(term.text, ignoreCase = true)
            }
            val encoded = JSONArray()
            (listOf(term) + recent).take(15).forEach {
                encoded.put(JSONObject().put("text", it.text).put("mode", it.mode.name))
            }
            preferences[recentKey] = encoded.toString()
        }
    }

    suspend fun clearSearches() {
        store.edit { it.remove(recentKey) }
    }

    suspend fun savedRecommendations(): List<ComicSummary> {
        val raw = data.first()[recommendationsKey] ?: return emptyList()
        val items = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until minOf(items.length(), 48)).mapNotNull { index ->
            val item = items.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
            ComicSummary(id, item.optString("title").ifBlank { "JM$id" }, item.optString("author"),
                item.optString("cover").ifBlank { null })
        }.distinctBy(ComicSummary::id)
    }

    suspend fun saveRecommendations(comics: List<ComicSummary>) {
        val items = JSONArray()
        for (comic in comics.take(48)) {
            items.put(JSONObject().put("id", comic.id).put("title", comic.title)
                .put("author", comic.author).put("cover", comic.cover.orEmpty()))
        }
        store.edit { it[recommendationsKey] = items.toString() }
    }

    suspend fun favoriteView(accountId: String): FavoriteView {
        val values = data.first()
        return FavoriteView(
            folderId = values[folderKey(accountId)]?.coerceAtLeast(0) ?: 0,
            order = FavoriteOrder.entries.firstOrNull { it.name == values[orderKey(accountId)] } ?: FavoriteOrder.Saved,
        )
    }

    suspend fun saveFavoriteView(accountId: String, view: FavoriteView) {
        store.edit {
            it[folderKey(accountId)] = view.folderId
            it[orderKey(accountId)] = view.order.name
        }
    }

    suspend fun lastConfirmedCheckIn(accountId: String): Long? = data.first()[checkInKey(accountId)]

    suspend fun saveConfirmedCheckIn(accountId: String, confirmedAt: Long) {
        store.edit { it[checkInKey(accountId)] = confirmedAt }
    }

    suspend fun setCacheLimit(mib: Int) {
        require(mib in readerCacheLimits)
        store.edit { it[cacheLimitKey] = mib }
    }

    suspend fun downloadLocations(): DownloadLocationPreferences {
        val values = data.first()
        val selected = values[downloadLocationKey]?.let(Uri::parse)
        val known = values[downloadFoldersKey].orEmpty().map(Uri::parse).toSet()
        return DownloadLocationPreferences(selected, known + listOfNotNull(selected))
    }

    suspend fun selectDownloadLocation(tree: Uri?) {
        store.edit {
            if (tree == null) {
                it.remove(downloadLocationKey)
            } else {
                val address = tree.toString()
                it[downloadLocationKey] = address
                it[downloadFoldersKey] = it[downloadFoldersKey].orEmpty() + address
            }
        }
    }

    suspend fun setDownloadWifiOnly(enabled: Boolean) {
        store.edit { it[downloadWifiOnlyKey] = enabled }
    }

    suspend fun setOfflineOrder(order: OfflineLibraryOrder) {
        store.edit { it[offlineOrderKey] = order.name }
    }

    suspend fun favoriteBaseline(comicId: String, newestChapterId: String): String {
        val key = stringPreferencesKey("favorite_baseline_$comicId")
        return data.first()[key] ?: store.edit {
            if (it[key] == null) it[key] = newestChapterId
        }[key] ?: newestChapterId
    }

    private fun folderKey(accountId: String) = intPreferencesKey("favorite_folder_$accountId")
    private fun orderKey(accountId: String) = stringPreferencesKey("favorite_order_$accountId")
    private fun checkInKey(accountId: String) = longPreferencesKey("check_in_confirmed_$accountId")

    private fun decodeSearches(raw: String?): List<SearchTerm> {
        val entries = raw?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
        return (0 until minOf(entries.length(), 15)).mapNotNull { index ->
            val entry = entries.optJSONObject(index) ?: return@mapNotNull null
            val text = entry.optString("text").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val mode = SearchMode.entries.firstOrNull { it.name == entry.optString("mode") } ?: SearchMode.Keyword
            SearchTerm(text, mode)
        }
    }
}
