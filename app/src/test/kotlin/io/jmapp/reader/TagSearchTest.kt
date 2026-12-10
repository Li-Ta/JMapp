package io.jmapp.reader

import io.github.jukomu.jmcomic.api.enums.SearchMainTag
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TagSearchTest {
    @Test
    fun parseTagTokensSplitsCleansAndDeduplicates() {
        val parsed = parseTagTokens(" +无修正，纯爱 / 無修正 #3D  纯爱、全彩 ")
        assertEquals(listOf("无修正", "纯爱", "3D", "全彩"), parsed)
    }

    @Test
    fun allRequiredRejectsSingleTagAndAllowsExtraTags() {
        val required = listOf("纯爱", "全彩")

        assertTrue(matchesComicTags(listOf("純愛", "全彩"), required, TagMatchMode.AllRequired))
        assertTrue(matchesComicTags(listOf("純愛", "全彩", "漢化"), required, TagMatchMode.AllRequired))

        // 只有单独一个标签的绝对不能通过
        assertFalse(matchesComicTags(listOf("純愛"), required, TagMatchMode.AllRequired))
        assertFalse(matchesComicTags(listOf("全彩"), required, TagMatchMode.AllRequired))
        assertFalse(matchesComicTags(listOf("純愛", "漢化"), required, TagMatchMode.AllRequired))
        assertFalse(matchesComicTags(emptyList(), required, TagMatchMode.AllRequired))
    }

    @Test
    fun exactOnlyRequiresExactTagSetMatch() {
        val required = listOf("纯爱", "全彩")

        assertTrue(matchesComicTags(listOf("全彩", "純愛"), required, TagMatchMode.ExactOnly))
        assertTrue(matchesComicTags(listOf("純愛", "全彩", "纯爱"), required, TagMatchMode.ExactOnly))

        // 多出其他标签或少任意一个标签都不行
        assertFalse(matchesComicTags(listOf("純愛", "全彩", "漢化"), required, TagMatchMode.ExactOnly))
        assertFalse(matchesComicTags(listOf("純愛"), required, TagMatchMode.ExactOnly))
        assertFalse(matchesComicTags(listOf("全彩"), required, TagMatchMode.ExactOnly))
    }

    @Test
    fun scanMatchingTagPagesFiltersStrictlyAndAutoScansAcrossPages() = runBlocking {
        val tagsByComic = mapOf(
            "1" to listOf("純愛"),
            "2" to listOf("全彩"),
            "3" to listOf("純愛", "全彩", "漢化"),
            "4" to listOf("純愛", "全彩"),
            "5" to listOf("純愛", "校園"),
        )
        val pages = mapOf(
            1 to RawTagSearchPage(
                candidates = listOf(candidate("1"), candidate("2")),
                hasNext = true,
            ),
            2 to RawTagSearchPage(
                candidates = listOf(candidate("3"), candidate("4"), candidate("5")),
                hasNext = true,
            ),
            3 to RawTagSearchPage(
                candidates = emptyList(),
                hasNext = false,
            ),
        )

        val allRequired = scanMatchingTagPages(
            requiredTags = listOf("纯爱", "全彩"),
            matchMode = TagMatchMode.AllRequired,
            startPage = 1,
            maxPagesToScan = 2,
            targetMatches = 10,
            fetchPage = { _, page -> pages.getValue(page) },
            fetchAlbumTags = { id -> tagsByComic[id] },
        )
        assertEquals(listOf("3", "4"), allRequired.entries.map(ComicSummary::id))
        assertEquals(listOf("純愛", "全彩", "漢化"), allRequired.entries.first().tags)
        assertTrue(allRequired.hasNext)
        assertEquals(3, allRequired.nextPage)
        assertEquals(2, allRequired.scannedPages)

        val exactOnly = scanMatchingTagPages(
            requiredTags = listOf("纯爱", "全彩"),
            matchMode = TagMatchMode.ExactOnly,
            startPage = 1,
            maxPagesToScan = 2,
            targetMatches = 10,
            fetchPage = { _, page -> pages.getValue(page) },
            fetchAlbumTags = { id -> tagsByComic[id] },
        )
        assertEquals(listOf("4"), exactOnly.entries.map(ComicSummary::id))
        assertEquals(listOf("純愛", "全彩"), exactOnly.entries.single().tags)
    }

    @Test
    fun scanMatchingTagPagesFallsBackWhenCombinedTagQueryReturnsEmpty() = runBlocking {
        val attemptedPlans = mutableListOf<TagRecallPlan>()
        val result = scanMatchingTagPages(
            requiredTags = listOf("無修正", "長篇"),
            matchMode = TagMatchMode.AllRequired,
            startPage = 1,
            fetchPage = { plan, _ ->
                attemptedPlans += plan
                if (plan.mainTag == SearchMainTag.TAG && plan.queryText.startsWith("+")) {
                    RawTagSearchPage(emptyList(), hasNext = false)
                } else {
                    RawTagSearchPage(
                        candidates = listOf(candidate("10"), candidate("11"), candidate("12")),
                        hasNext = false,
                    )
                }
            },
            fetchAlbumTags = { id ->
                when (id) {
                    "10" -> listOf("無修正")
                    "11" -> listOf("長篇")
                    "12" -> listOf("無修正", "長篇", "全彩")
                    else -> emptyList()
                }
            },
        )

        assertEquals(2, attemptedPlans.size)
        assertEquals(SearchMainTag.TAG, attemptedPlans[0].mainTag)
        assertEquals(SearchMainTag.SITE_SEARCH, attemptedPlans[1].mainTag)
        assertEquals(listOf("12"), result.entries.map(ComicSummary::id))
        assertEquals(SearchMainTag.SITE_SEARCH, result.recallPlan?.mainTag)
    }

    @Test
    fun searchTermEncodingRoundTripsAndKeepsLegacyTagHistoryCompatible() {
        val combined = SearchTerm.forTags(listOf("纯爱", "全彩"), TagMatchMode.ExactOnly)
        val reversed = SearchTerm.forTags(listOf("全彩", "純愛"), TagMatchMode.ExactOnly)
        val inclusive = SearchTerm.forTags(listOf("纯爱", "全彩"), TagMatchMode.AllRequired)

        assertEquals(combined.historyKey(), reversed.historyKey())
        assertNotEquals(combined.historyKey(), inclusive.historyKey())
        assertEquals("仅含 · 纯爱 + 全彩", combined.displayLabel())
        assertEquals("组合 · 纯爱 + 全彩", inclusive.displayLabel())

        val raw = JSONArray()
            .put(encodeSearchTerm(combined))
            .put(org.json.JSONObject().put("text", "無修正").put("mode", "Tag"))
            .put(org.json.JSONObject().put("text", "JM12345").put("mode", "Keyword"))
            .toString()

        val decoded = decodeSearchTerms(raw)
        assertEquals(3, decoded.size)
        assertEquals(SearchMode.Tag, decoded[0].mode)
        assertEquals(listOf("纯爱", "全彩"), decoded[0].normalizedTags)
        assertEquals(TagMatchMode.ExactOnly, decoded[0].tagMatchMode)

        assertEquals(SearchMode.Tag, decoded[1].mode)
        assertEquals(listOf("無修正"), decoded[1].normalizedTags)
        assertEquals(TagMatchMode.AllRequired, decoded[1].tagMatchMode)

        assertEquals(SearchMode.Keyword, decoded[2].mode)
        assertEquals("JM12345", decoded[2].text)
    }

    @Test
    fun excludedTagsFilterOutUnwantedComicsAndReportProgress() = runBlocking {
        val progressEvents = mutableListOf<TagScanProgress>()
        val result = scanMatchingTagPages(
            requiredTags = listOf("纯爱", "全彩"),
            excludedTags = listOf("猎奇"),
            matchMode = TagMatchMode.AllRequired,
            startPage = 1,
            onProgress = { progressEvents += it },
            fetchPage = { _, _ ->
                RawTagSearchPage(
                    candidates = listOf(candidate("101"), candidate("102"), candidate("103")),
                    hasNext = false,
                )
            },
            fetchAlbumTags = { id ->
                when (id) {
                    "101" -> listOf("純愛", "全彩", "獵奇")
                    "102" -> listOf("純愛", "全彩", "漢化")
                    "103" -> listOf("純愛")
                    else -> emptyList()
                }
            },
        )
        assertEquals(listOf("102"), result.entries.map(ComicSummary::id))
        assertTrue(progressEvents.isNotEmpty())
        assertEquals(1, progressEvents.last().matchedCount)
    }

    @Test
    fun tagPresetsAndAuthorSearchHistoryRoundTrip() {
        val presets = listOf(
            SavedTagPreset("p1", "甜宠组合", listOf("纯爱", "全彩"), listOf("猎奇"), TagMatchMode.AllRequired),
            SavedTagPreset("p2", "严格双标签", listOf("純愛", "短篇"), emptyList(), TagMatchMode.ExactOnly),
        )
        val decodedPresets = decodeTagPresets(encodeTagPresets(presets))
        assertEquals(presets, decodedPresets)

        val author = SearchTerm.forAuthor("某画师")
        val withExclude = SearchTerm.forTags(listOf("纯爱", "全彩"), TagMatchMode.AllRequired, excludedTags = listOf("猎奇"))
        val raw = JSONArray()
            .put(encodeSearchTerm(author))
            .put(encodeSearchTerm(withExclude))
            .toString()
        val decoded = decodeSearchTerms(raw)
        assertEquals(2, decoded.size)
        assertEquals(SearchMode.Author, decoded[0].mode)
        assertEquals("作者 · 某画师", decoded[0].displayLabel())
        assertEquals(listOf("猎奇"), decoded[1].normalizedExcludedTags)
        assertEquals("组合 · 纯爱 + 全彩 -猎奇", decoded[1].displayLabel())
    }

    @Test
    fun prioritizeMatchedTagsMovesRequiredTagsFirst() {
        val ordered = prioritizeMatchedTags(
            comicTags = listOf("漢化", "全彩", "單行本", "純愛"),
            requiredTags = listOf("纯爱", "全彩"),
        )
        assertEquals(listOf("全彩", "純愛", "漢化", "單行本"), ordered)
    }

    private fun candidate(id: String) = RawTagCandidate(
        summary = ComicSummary(id = id, title = "漫画 $id", author = "作者", cover = null),
    )
}
