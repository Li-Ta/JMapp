package io.manyu.reader

import android.content.Context
import android.net.Uri
import androidx.datastore.preferences.core.Preferences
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

internal enum class SearchMode { Keyword, Tag, Author }

internal data class SearchTerm(
    val text: String,
    val mode: SearchMode = SearchMode.Keyword,
    val tags: List<String> = if (mode == SearchMode.Tag) parseTagTokens(text) else emptyList(),
    val excludedTags: List<String> = emptyList(),
    val tagMatchMode: TagMatchMode = TagMatchMode.AllRequired,
    val sortOrder: ComicSortOrder = ComicSortOrder.Latest,
    val timeRange: ComicTimeRange = ComicTimeRange.All,
) {
    val normalizedTags: List<String>
        get() = if (mode == SearchMode.Tag) {
            mergeTagLists(emptyList(), tags.ifEmpty { parseTagTokens(text) })
        } else {
            emptyList()
        }

    val normalizedExcludedTags: List<String>
        get() = if (mode == SearchMode.Tag) mergeTagLists(emptyList(), excludedTags) else emptyList()

    fun displayLabel(): String = when (mode) {
        SearchMode.Keyword -> text
        SearchMode.Author -> "作者 · $text"
        SearchMode.Tag -> {
            val list = normalizedTags
            val excluded = normalizedExcludedTags
            val body = list.joinToString(" + ").ifBlank { text }
            val excludeSuffix = if (excluded.isNotEmpty()) " -${excluded.joinToString(" -")}" else ""
            when {
                tagMatchMode == TagMatchMode.ExactOnly -> "仅含 · $body$excludeSuffix"
                list.size > 1 -> "组合 · $body$excludeSuffix"
                else -> "标签 · $body$excludeSuffix"
            }
        }
    }

    fun historyKey(): String = when (mode) {
        SearchMode.Keyword -> "Keyword:${text.trim().lowercase(java.util.Locale.ROOT)}"
        SearchMode.Author -> "Author:${text.trim().lowercase(java.util.Locale.ROOT)}"
        SearchMode.Tag -> {
            val inc = normalizedTags.map(::canonicalTagKey).sorted().joinToString("|")
            val exc = normalizedExcludedTags.map(::canonicalTagKey).sorted().joinToString("|")
            "Tag:${tagMatchMode.name}:$inc:-$exc"
        }
    }

    companion object {
        fun forTags(
            tags: List<String>,
            matchMode: TagMatchMode = TagMatchMode.AllRequired,
            excludedTags: List<String> = emptyList(),
            sortOrder: ComicSortOrder = ComicSortOrder.Latest,
            timeRange: ComicTimeRange = ComicTimeRange.All,
        ): SearchTerm {
            val cleaned = mergeTagLists(emptyList(), tags)
            val cleanedExcluded = mergeTagLists(emptyList(), excludedTags)
            return SearchTerm(
                text = cleaned.joinToString(" + "),
                mode = SearchMode.Tag,
                tags = cleaned,
                excludedTags = cleanedExcluded,
                tagMatchMode = matchMode,
                sortOrder = sortOrder,
                timeRange = timeRange,
            )
        }

        fun forAuthor(
            author: String,
            sortOrder: ComicSortOrder = ComicSortOrder.Latest,
            timeRange: ComicTimeRange = ComicTimeRange.All,
        ): SearchTerm = SearchTerm(
            text = author.trim(),
            mode = SearchMode.Author,
            sortOrder = sortOrder,
            timeRange = timeRange,
        )
    }
}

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
    private val blockedTagsKey = stringPreferencesKey("blocked_tags")
    private val tagPresetsKey = stringPreferencesKey("tag_presets")
    private val preferredDomainKey = stringPreferencesKey("preferred_domain")
    private val data = store.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    val recentSearches = data.map { decodeSearches(it[recentKey]) }
    val blockedTags = data.map { decodeStringList(it[blockedTagsKey]) }
    val tagPresets = data.map { decodeTagPresets(it[tagPresetsKey]) }
    val preferredDomain = data.map { it[preferredDomainKey]?.takeIf(String::isNotBlank) }

    // A malformed preference is not an instruction to clear the remote copy.
    private fun Preferences.libraryBackup() = LibraryBackup.decode(
        JSONObject().put("searches", JSONArray(this[recentKey] ?: "[]"))
            .put("blocked", JSONArray(this[blockedTagsKey] ?: "[]"))
            .put("presets", JSONArray(this[tagPresetsKey] ?: "[]")),
    )

    suspend fun backupData(): LibraryBackup = store.data.first().libraryBackup()

    suspend fun restoreData(backup: LibraryBackup, replace: Boolean) {
        store.edit { prefs ->
            val current = if (replace) LibraryBackup() else prefs.libraryBackup()
            val merged = current.merge(backup)
            prefs[recentKey] = JSONArray(merged.searches.map(::encodeSearchTerm)).toString()
            prefs[blockedTagsKey] = encodeStringList(merged.blocked)
            prefs[tagPresetsKey] = encodeTagPresets(merged.presets)
        }
    }
    val cacheLimit = data.map { it[cacheLimitKey]?.takeIf(readerCacheLimits::contains) ?: DEFAULT_READER_CACHE_MIB }
    val downloadWifiOnly = data.map { it[downloadWifiOnlyKey] ?: false }
    val offlineOrder = data.map { values ->
        OfflineLibraryOrder.entries.firstOrNull { it.name == values[offlineOrderKey] } ?: OfflineLibraryOrder.Title
    }

    suspend fun recordSearch(term: SearchTerm) {
        store.edit { preferences ->
            val targetKey = term.historyKey()
            val recent = decodeSearches(preferences[recentKey]).filterNot {
                it.historyKey() == targetKey
            }
            val encoded = JSONArray()
            (listOf(term) + recent).take(15).forEach {
                encoded.put(encodeSearchTerm(it))
            }
            preferences[recentKey] = encoded.toString()
        }
    }

    suspend fun clearSearches() {
        store.edit { it.remove(recentKey) }
    }

    suspend fun addBlockedTags(tags: List<String>) {
        val cleaned = mergeTagLists(emptyList(), tags)
        if (cleaned.isEmpty()) return
        store.edit { prefs ->
            val merged = mergeTagLists(decodeStringList(prefs[blockedTagsKey]), cleaned)
            prefs[blockedTagsKey] = encodeStringList(merged)
        }
    }

    suspend fun removeBlockedTag(tag: String) {
        val key = canonicalTagKey(tag)
        store.edit { prefs ->
            val remaining = decodeStringList(prefs[blockedTagsKey]).filterNot { canonicalTagKey(it) == key }
            prefs[blockedTagsKey] = encodeStringList(remaining)
        }
    }

    suspend fun clearBlockedTags() {
        store.edit { it.remove(blockedTagsKey) }
    }

    suspend fun saveTagPreset(preset: SavedTagPreset) {
        val cleanedInc = mergeTagLists(emptyList(), preset.includeTags)
        if (cleanedInc.isEmpty()) return
        val cleanedExc = mergeTagLists(emptyList(), preset.excludeTags)
        val normalized = preset.copy(
            name = preset.name.trim().ifBlank { cleanedInc.joinToString(" + ") },
            includeTags = cleanedInc,
            excludeTags = cleanedExc,
        )
        store.edit { prefs ->
            val current = decodeTagPresets(prefs[tagPresetsKey]).filterNot { it.id == normalized.id }
            prefs[tagPresetsKey] = encodeTagPresets((listOf(normalized) + current).take(20))
        }
    }

    suspend fun deleteTagPreset(id: String) {
        store.edit { prefs ->
            val remaining = decodeTagPresets(prefs[tagPresetsKey]).filterNot { it.id == id }
            prefs[tagPresetsKey] = encodeTagPresets(remaining)
        }
    }

    suspend fun setPreferredDomain(host: String?) {
        store.edit { prefs ->
            val cleaned = host?.trim()?.takeIf(String::isNotEmpty)
            if (cleaned == null) prefs.remove(preferredDomainKey) else prefs[preferredDomainKey] = cleaned
        }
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

    private fun decodeSearches(raw: String?): List<SearchTerm> = decodeSearchTerms(raw)
}

internal fun encodeSearchTerm(term: SearchTerm): JSONObject {
    val obj = JSONObject()
        .put("text", term.text)
        .put("mode", term.mode.name)
    if (term.mode == SearchMode.Tag) {
        val tagArray = JSONArray()
        term.normalizedTags.forEach { tagArray.put(it) }
        obj.put("tags", tagArray)
        if (term.normalizedExcludedTags.isNotEmpty()) {
            val excArray = JSONArray()
            term.normalizedExcludedTags.forEach { excArray.put(it) }
            obj.put("excludedTags", excArray)
        }
        obj.put("tagMatchMode", term.tagMatchMode.name)
    }
    return obj
}

internal fun decodeSearchTerms(raw: String?): List<SearchTerm> {
    val entries = raw?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
    return (0 until minOf(entries.length(), 15)).mapNotNull { index ->
        val entry = entries.optJSONObject(index) ?: return@mapNotNull null
        val mode = SearchMode.entries.firstOrNull { it.name == entry.optString("mode") } ?: SearchMode.Keyword
        when (mode) {
            SearchMode.Tag -> {
                val tagJson = entry.optJSONArray("tags")
                val parsedTags = if (tagJson != null) {
                    (0 until tagJson.length()).mapNotNull { i -> tagJson.optString(i).takeIf(String::isNotBlank) }
                } else {
                    parseTagTokens(entry.optString("text"))
                }
                val cleaned = mergeTagLists(emptyList(), parsedTags)
                if (cleaned.isEmpty()) return@mapNotNull null
                val excJson = entry.optJSONArray("excludedTags")
                val excluded = if (excJson != null) {
                    (0 until excJson.length()).mapNotNull { i -> excJson.optString(i).takeIf(String::isNotBlank) }
                } else emptyList()
                val matchMode = TagMatchMode.entries.firstOrNull { it.name == entry.optString("tagMatchMode") }
                    ?: TagMatchMode.AllRequired
                SearchTerm.forTags(cleaned, matchMode, excluded)
            }
            SearchMode.Author -> {
                val text = entry.optString("text").takeIf(String::isNotBlank) ?: return@mapNotNull null
                SearchTerm.forAuthor(text)
            }
            SearchMode.Keyword -> {
                val text = entry.optString("text").takeIf(String::isNotBlank) ?: return@mapNotNull null
                SearchTerm(text, SearchMode.Keyword)
            }
        }
    }
}

private fun encodeStringList(items: List<String>): String = JSONArray().apply {
    items.forEach(::put)
}.toString()

private fun decodeStringList(raw: String?): List<String> {
    val arr = raw?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
    return mergeTagLists(emptyList(), (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) })
}

internal fun encodeTagPresets(presets: List<SavedTagPreset>): String = JSONArray().apply {
    presets.forEach { preset ->
        put(
            JSONObject()
                .put("id", preset.id)
                .put("name", preset.name)
                .put("includeTags", JSONArray(preset.includeTags))
                .put("excludeTags", JSONArray(preset.excludeTags))
                .put("matchMode", preset.matchMode.name),
        )
    }
}.toString()

internal fun decodeTagPresets(raw: String?): List<SavedTagPreset> {
    val arr = raw?.let { runCatching { JSONArray(it) }.getOrNull() } ?: return emptyList()
    return (0 until minOf(arr.length(), 20)).mapNotNull { i ->
        val obj = arr.optJSONObject(i) ?: return@mapNotNull null
        val id = obj.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
        val incJson = obj.optJSONArray("includeTags") ?: return@mapNotNull null
        val inc = mergeTagLists(emptyList(), (0 until incJson.length()).mapNotNull { incJson.optString(it).takeIf(String::isNotBlank) })
        if (inc.isEmpty()) return@mapNotNull null
        val excJson = obj.optJSONArray("excludeTags")
        val exc = if (excJson != null) {
            mergeTagLists(emptyList(), (0 until excJson.length()).mapNotNull { excJson.optString(it).takeIf(String::isNotBlank) })
        } else emptyList()
        val matchMode = TagMatchMode.entries.firstOrNull { it.name == obj.optString("matchMode") }
            ?: TagMatchMode.AllRequired
        val name = obj.optString("name").trim().ifBlank { inc.joinToString(" + ") }
        SavedTagPreset(id, name, inc, exc, matchMode)
    }
}
