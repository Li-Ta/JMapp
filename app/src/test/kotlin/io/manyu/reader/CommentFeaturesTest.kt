package io.manyu.reader

import io.github.jukomu.jmcomic.core.parser.ApiParser
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CommentFeaturesTest {
    private val one = ComicComment("9", "甲", "Hi", "", userId = "11", votes = 7)
    private val two = one.copy(id = "10", userId = "12", content = "世界", votes = 1)

    @Test
    fun filtersAlsoApplyToNestedRepliesAndSortIdsNumerically() {
        val items = listOf(one, two.copy(replies = listOf(one)))
        val options = CommentFilters()
        assertEquals(listOf("10", "9"), options.visible(items).map { it.id })
        assertEquals("9", options.copy(order = CommentOrder.Popular).visible(items).first().id)
        assertEquals("9", options.copy(order = CommentOrder.Oldest).visible(items).first().id)
        assertEquals(listOf(two), options.copy(keywords = listOf("hi")).visible(items))
        assertEquals(listOf(two), options.copy(blocked = mapOf("11" to "甲")).visible(items))
        assertEquals(listOf(one), options.copy(hidden = setOf("10")).visible(items))
        assertEquals(listOf(one, two), one.copy(replies = listOf(one.copy(replies = listOf(two)))).flattenReplies()
            .map { it.copy(replies = emptyList()) })
    }

    @Test
    fun localLikesAreReversibleAndNoticesArePlainText() {
        val options = CommentFilters()
        assertEquals(setOf("8"), options.toggleLike("8").liked)
        assertEquals(options, options.toggleLike("8").toggleLike("8"))
        val notice = ApiParser.parseNotificationPage(
            """[{"id":"1","title":"<b>回覆</b>","content":"甲 &amp; 乙","read":0}]""",
        ).list().single().asNotice()
        assertEquals("回覆", notice.title)
        assertEquals("甲 & 乙", notice.text)
        assertEquals("作品甲", ApiParser.parseNotificationPage(
            """[{"id":"2","content":[{"name":"作品甲"}]}]""",
        ).list().single().asNotice().text)
    }

    @Test
    fun replyDraftIsPrivateToOneAccountAndAlbumAndClearedAfterSuccess() = runBlocking {
        val drafts = object : CommentDrafts {
            val data = mutableMapOf<Pair<String, String>, String>()
            override fun read(account: String, album: String) = data[account to album]?.let(CommentDraft::decode)
            override fun save(account: String, album: String, draft: CommentDraft) {
                if (draft.text.isBlank()) data.remove(account to album)
                else data[account to album] = draft.encode()
            }
        }
        fun instance(album: String) = CommentThread(album, this, { _, _ -> CommentsPage(listOf(one), 1, null) }, drafts) {
            _, _, target, _ -> assertEquals("9", target)
        }
        val old = instance("1")
        old.open("17")
        old.reply(one)
        old.edit("未发")
        val fresh = instance("1")
        fresh.open("18")
        assertEquals("", fresh.state.value.draft)
        fresh.open("17")
        yield()
        assertEquals("未发", fresh.state.value.draft)
        assertEquals("甲", fresh.state.value.replyTo?.author)
        assertNull(drafts.read("17", "2"))
        fresh.send("17")
        yield()
        assertNull(drafts.read("17", "1"))
    }

    @Test
    fun metadataNeverGuessesCompletionAndAcceptsEpochAndLocalDates() {
        assertNull(completionFromTags(emptyList()))
        assertNull(completionFromTags(listOf("连载", "完结")))
        assertEquals(true, completionFromTags(listOf("已完結")))
        assertEquals(false, completionFromTags(listOf("連載中")))
        assertEquals(1_700_000_000_000L, jmTimeMillis("1700000000"))
        assertEquals(1_700_000_000_000L, jmTimeMillis("1700000000000"))
        assertEquals(0L, jmTimeMillis("1970-01-01 08:00:00"))
        assertNull(jmTimeMillis("unknown"))
    }
}
