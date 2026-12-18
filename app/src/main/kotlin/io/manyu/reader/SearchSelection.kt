package io.manyu.reader

internal data class SearchSelection(
    val ids: Set<String> = emptySet(),
    val loadingAll: Boolean = false,
) {
    fun toggle(id: String) = copy(ids = if (id in ids) ids - id else ids + id)

    fun selectedFrom(visible: List<ComicSummary>) = visible.filter { it.id in ids }
}

internal fun SearchState.selectAllDownloads(): SearchState {
    val allPages = mode == SearchMode.Author && nextPage != null
    return copy(selection = SearchSelection(entries.mapTo(mutableSetOf(), ComicSummary::id), allPages))
}

internal fun SearchState.withResults(page: Int, result: SearchPage): SearchState {
    val updated = copy(
        entries = (entries + result.entries).distinctBy(ComicSummary::id),
        nextPage = result.nextPage ?: (page + 1).takeIf { result.hasNext },
        recallPlan = result.recallPlan ?: recallPlan,
        scannedPages = scannedPages + result.scannedPages,
        detailProgress = null,
        scanProgress = null,
        loading = false,
    )
    return if (selection?.loadingAll == true) updated.selectAllDownloads() else updated
}
