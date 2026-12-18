package io.manyu.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal suspend fun resolveBatchDownloads(
    items: List<ComicSummary>,
    detail: suspend (String) -> ComicDetail,
    onProgress: (Int) -> Unit,
): List<ChapterDownloadRequest> = items.distinctBy(ComicSummary::id).mapIndexedNotNull { index, item ->
    currentCoroutineContext().ensureActive()
    val comic = try {
        detail(item.id)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
    onProgress(index + 1)
    if (comic == null || comic.needsPurchase || comic.chapters.isEmpty()) null
    else ChapterDownloadRequest(comic, comic.chapters.mapTo(mutableSetOf(), Chapter::id))
}

// The queue checks again when inserting, since a download can finish while the dialog is open.
internal fun List<ChapterDownloadRequest>.pendingChapters(occupied: Set<OfflineKey>) = mapNotNull { request ->
    val id = request.comic.summary.id
    val missing = request.chapterIds.filterNotTo(mutableSetOf()) { OfflineKey(id, it) in occupied }
    if (missing.isEmpty()) null else request.copy(chapterIds = missing)
}
