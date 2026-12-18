package io.manyu.reader

import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DiscoveryEngineTest {
    private val today = LocalDate.of(2026, 12, 13)
    private val time = today.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val first = ComicSummary("1", "Trip", "A · B", null, listOf("Travel"))
    private val other = ComicSummary("2", "City", "C", null)
    private val book = ComicDetail(first, "", first.tags, listOf(Chapter("1", "One"), Chapter("2", "Two")), false,
        pageCount = 50, publishedAt = time, completed = true)

    @Test fun filterRoundTripAndInclusiveEndpoints() {
        val rules = SearchRules(50, 50, 2, 2, 1, today.toString(), today.toString(), "Travel", true, true)
        assertEquals(rules, SearchRules.parse(rules.json().toString()))
        assertTrue(rules.matches(book))
        assertFalse(rules.matches(book.copy(pageCount = 51)))
        assertFalse(rules.matches(book.copy(chapters = book.chapters.take(1))))
        assertFalse(rules.matches(book.copy(publishedAt = time - 1)))
        assertFalse(rules.matches(book.copy(completed = false)))
    }

    @Test fun unknownMetadataNeverImpliesSerializationOrCompletion() {
        val unknown = book.copy(completed = null, pageCount = null, publishedAt = null)
        assertTrue(SearchRules().matches(unknown))
        assertFalse(SearchRules(status = 1).matches(unknown))
        assertFalse(SearchRules(status = 2).matches(unknown))
        assertFalse(SearchRules(minPages = 1).matches(unknown))
        assertFalse(SearchRules(until = "2027-01-01").matches(unknown))
        assertTrue(SearchRules(status = 2).matches(book.copy(completed = false)))
    }

    @Test fun invalidFilterCannotOverrideDefaults() {
        assertFalse(SearchRules(from = "2025-02-29").valid)
        assertFalse(SearchRules(from = "2026-01-01", until = "2025-01-01").valid)
        assertFalse(SearchRules(minChapters = 3, maxChapters = 2).valid)
        assertEquals(SearchRules(), SearchRules.parse("""{"min":-1,"max":20}"""))
        assertEquals(SearchRules(), SearchRules.parse("malformed"))
    }

    @Test fun hideReadChecksEveryCurrentChapter() {
        val mark = ChapterReading(ReadingPosition(4), true)
        val read = ComicReading("1", chapters = mapOf("1" to mark, "3" to mark))
        assertFalse(read.readAll(book))
        assertTrue(read.copy(chapters = read.chapters + ("2" to mark)).readAll(book))
        assertFalse(read.readAll(book.copy(chapters = emptyList())))
    }

    @Test fun aliasesPreserveTagRestrictionsAndDates() {
        val aliases = TagAliases("Travel=Trip＝Route\nCity=Town")
        val before = SearchTerm.forTags(listOf("Route", "trip"), TagMatchMode.ExactOnly, listOf("town"),
            ComicSortOrder.MostViewed, ComicTimeRange.Week)
        val after = aliases.term(before)
        assertEquals(listOf("Travel"), after.normalizedTags)
        assertEquals(listOf("City"), after.normalizedExcludedTags)
        assertEquals(before.tagMatchMode, after.tagMatchMode)
        assertEquals(before.timeRange, after.timeRange)
        assertEquals(before.sortOrder, after.sortOrder)
        assertEquals(SearchTerm("Town"), aliases.term(SearchTerm("Town")))
    }

    @Test fun subscriptionDistinguishesTimeAndRulesWhileTrackingLatest() {
        val term = SearchTerm.forAuthor("ABC", timeRange = ComicTimeRange.Month)
        val subscription = Subscription("a", term, SearchRules(hideSaved = true), emptySet())
        assertTrue(subscription.matches(term.copy(text = "abc", sortOrder = ComicSortOrder.MostLiked), subscription.filter))
        assertFalse(subscription.matches(term.copy(timeRange = ComicTimeRange.All), subscription.filter))
        assertFalse(subscription.matches(term, SearchRules()))
    }

    @Test fun overlappingSubscriptionsShareOneAlertAndKeepSeparateBadges() {
        val author = JSONObject()
        val keyword = JSONObject()
        val added = mutableSetOf<String>()
        recordSubscriptionPage(author, listOf("1"), added)
        recordSubscriptionPage(keyword, emptyList(), added)
        assertTrue(added.isEmpty())
        recordSubscriptionPage(author, listOf("2", "1"), added)
        recordSubscriptionPage(keyword, listOf("2", "2", "3"), added)
        assertEquals(setOf("2", "3"), added)
        assertEquals("2", author.getString("fresh"))
        assertEquals("2\n3", keyword.getString("fresh"))
        added.clear()
        author.remove("fresh")
        recordSubscriptionPage(author, listOf("2"), added)
        recordSubscriptionPage(keyword, listOf("2", "3"), added)
        assertTrue(added.isEmpty())
        assertEquals("", author.getString("fresh"))
        assertEquals("2\n3", keyword.getString("fresh"))
    }

    @Test fun subscriptionRefreshReplacesPagesAndUsesTheTagScanCursor() {
        val original = SearchPage(listOf(first), true, nextPage = 5)
        val refreshed = original.withSubscriptionPage(1, SearchPage(listOf(other), false))
        assertEquals(listOf(other), refreshed.entries)
        assertNull(refreshed.nextPage)
        val appended = original.withSubscriptionPage(5, SearchPage(listOf(first, other), true, nextPage = 9))
        assertEquals(listOf(first, other), appended.entries)
        assertEquals(9, appended.nextPage)
        assertEquals(10, appended.withSubscriptionPage(9, SearchPage(emptyList(), true)).nextPage)
    }

    @Test fun catalogBlocksOnlySelectedAuthorsTagsAndBooks() {
        assertFalse(CatalogShelf(blockedAuthors = setOf("b")).accepts(first))
        assertFalse(CatalogShelf(blockedWords = setOf("ri")).accepts(first))
        assertFalse(CatalogShelf(blockedTags = setOf("travel")).accepts(first))
        assertFalse(CatalogShelf(hidden = setOf("1")).accepts(first))
        assertFalse(CatalogShelf(ignored = setOf("1")).accepts(first))
        assertTrue(CatalogShelf(blockedAuthors = setOf("BC")).accepts(other))
    }

    @Test fun recommendationsRespectPrivacyAndReset() {
        val shelf = CatalogShelf(local = listOf(first))
        val list = listOf(other, first.copy(id = "3", author = "B"))
        assertEquals("3", personalized(list, shelf, Options(emptyMap<String, Any>())).first().id)
        assertEquals(list, personalized(list, shelf, Options(mapOf("privacy.read" to true))))
        assertEquals(list, personalized(list, shelf, Options(mapOf("ui.guess" to false))))
        assertEquals(list, personalized(list, shelf, Options(mapOf("discover.since" to 1, "discover.reset" to "1"))))
    }

    @Test fun streakSpansYesterdayAndResetsAfterGap() {
        assertEquals("今天", dayLabel(today, today))
        assertEquals("昨天", dayLabel(today.minusDays(1), today))
        assertEquals("最近七天", dayLabel(today.minusDays(6), today))
        assertEquals("更早", dayLabel(today.minusDays(7), today))
        val days = setOf(today.minusDays(1), today.minusDays(2), today.minusDays(4))
        assertEquals(2, readingStreak(days, today))
        assertEquals(3, readingStreak(days + today, today))
        assertEquals(0, readingStreak(days, today.plusDays(1)))
    }

    @Test fun visitsRestoreExactlyAndRejectBadRows() {
        val visit = Visit(time, "1", "A", "Travel", "One", 29, 50, 22)
        assertEquals(visit, visitFrom(JSONArray(visit.json().toString())))
        assertEquals(today, visit.day)
        assertTrue(runCatching { visitFrom(visit.copy(seconds = -1).json()) }.isFailure)
        assertTrue(runCatching { visitFrom(visit.copy(page = 0).json()) }.isFailure)
    }

    @Test fun tabSettingsDeduplicateAndPreserveWayBackToSettings() {
        val custom = Options(mapOf("ui.tabs" to "Home,Home,History,Profile", "ui.feeds" to "unknown"))
        assertEquals(listOf(MainTab.Home, MainTab.History, MainTab.Profile), custom.tabs)
        assertEquals(listOf(HomeFeed.Recommend), custom.feeds)
        assertTrue(MainTab.Profile in Options(mapOf("ui.tabs" to "Home,History")).tabs)
    }
}
