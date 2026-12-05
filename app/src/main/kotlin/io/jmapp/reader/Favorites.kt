
package io.jmapp.reader

import io.github.jukomu.jmcomic.api.model.JmFavoritePage
import io.github.jukomu.jmcomic.core.client.impl.JmApiClient
import io.github.jukomu.jmcomic.core.constant.JmConstants
import okhttp3.Request

// The service applies these orders across the whole folder before pagination.
// https://github.com/hect0x7/JMComic-Crawler-Python/blob/master/src/jmcomic/jm_config.py
internal enum class FavoriteOrder(val title: String, val parameter: String) {
    Saved("收藏时间", "mr"),
    Updated("更新时间", "mp"),
}

internal data class FavoriteFolder(val id: Int, val title: String)

internal data class FavoriteOptions(val saved: Boolean, val folders: List<FavoriteFolder>)

internal data class FavoriteEditor(
    val comic: ComicSummary,
    val options: FavoriteOptions? = null,
    val error: String? = null,
    val saving: Boolean = false,
)

internal data class FavoritesPage(
    val folders: List<FavoriteFolder>,
    val comics: List<ComicSummary>,
    val nextPage: Int?,
)

internal data class FavoritesState(
    val folderId: Int = 0,
    val order: FavoriteOrder = FavoriteOrder.Saved,
    val folders: List<FavoriteFolder> = listOf(FavoriteFolder(0, "全部收藏")),
    val comics: List<ComicSummary> = emptyList(),
    val nextPage: Int? = null,
    val updateRevision: Int = 0,
    val attempted: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val selecting: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
    val batchMessage: String? = null,
) {
    val readyForUpdateCheck: Boolean get() = attempted && !loading && error == null && !selecting
}

internal fun Request.withFavoriteOrder(accountHost: String?, order: FavoriteOrder?): Request {
    if (order == null || url.host != accountHost || method != "GET" ||
        url.encodedPath != "/${JmConstants.API_FAVORITE}"
    ) return this
    return newBuilder().url(url.newBuilder().setQueryParameter("o", order.parameter).build()).build()
}

internal fun JmFavoritePage.asFavorites(api: JmApiClient, page: Int): FavoritesPage {
    val folders = folderList().orEmpty().mapNotNull { (id, title) ->
        val number = id.toIntOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
        FavoriteFolder(number, title.orEmpty().ifBlank { "目录 $number" })
    }.sortedBy(FavoriteFolder::id)
    return FavoritesPage(
        folders = listOf(FavoriteFolder(0, "全部收藏")) + folders,
        comics = content().orEmpty().map { it.summary(api) }.filter { it.id.isNotBlank() },
        nextPage = (page + 1).takeIf { page < totalPages() },
    )
}
