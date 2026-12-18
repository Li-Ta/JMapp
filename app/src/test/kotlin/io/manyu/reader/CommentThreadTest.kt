package io.manyu.reader

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommentThreadTest {
    private val first = ComicComment("123", "测试", "第一条", "")
    private val second = first.copy(id = "124", content = "第二条")
    private val page = CommentsPage(listOf(first), 2, 2)

    @Test
    fun guestsCanReadAndRetryTheSamePageWithoutDuplicates() = runBlocking {
        val requests = mutableListOf<Int>()
        val thread = CommentThread("42", this, { _, index ->
            requests.add(index)
            when (requests.size) {
                1 -> page
                2 -> throw SourceException("网络错误")
                else -> CommentsPage(listOf(first, second), 2, null)
            }
        }) { _, _, _, _ -> error("游客不能发布") }
        thread.open(null)
        yield()
        thread.more()
        yield()
        assertEquals(listOf(first), thread.state.value.comments)
        assertEquals("网络错误", thread.state.value.loadError)
        thread.retry()
        yield()
        assertEquals(listOf(1, 2, 2), requests)
        assertEquals(listOf(first, second), thread.state.value.comments)
        assertNull(thread.state.value.nextPage)
        assertNull(thread.state.value.loadError)
    }

    @Test
    fun doubleTapSendsOneReplyAndSuccessSurvivesRefreshError() = runBlocking {
        val result = CompletableDeferred<Unit>()
        val sent = mutableListOf<List<String?>>()
        val thread = CommentThread("42", this, { _, _ ->
            if (sent.isNotEmpty()) throw SourceException("刷新失败")
            page
        }) { album, text, target, account ->
            sent.add(listOf(album, text, target, account))
            result.await()
        }
        thread.open("7")
        yield()
        thread.reply(first)
        thread.edit("  好的  ")
        thread.send("7")
        thread.send("7")
        yield()
        assertTrue(thread.state.value.sending)
        assertEquals(listOf(listOf("42", "好的", "123", "7")), sent)
        result.complete(Unit)
        yield()
        yield()
        val state = thread.state.value
        assertFalse(state.sending)
        assertNull(state.replyTo)
        assertEquals("", state.draft)
        assertNotNull(state.sent)
        assertEquals("刷新失败", state.loadError)
        assertNull(state.sendError)
    }

    @Test
    fun emptyFilteredPageDoesNotHideFollowingOwnComments() = runBlocking {
        val thread = CommentThread("", this, { _, index ->
            if (index == 1) CommentsPage(emptyList(), 15, 2) else CommentsPage(listOf(second), 15, null)
        }) { _, _, _, _ -> error("只读") }
        thread.open("7")
        yield()
        assertEquals(2, thread.state.value.nextPage)
        thread.more()
        yield()
        assertEquals(listOf(second), thread.state.value.comments)
        assertNull(thread.state.value.nextPage)
    }

    @Test
    fun signedOutThreadCannotPostAndOldFailureDoesNotUnlockNewAccount() = runBlocking {
        val old = CompletableDeferred<Unit>()
        val next = CompletableDeferred<Unit>()
        val attempts = mutableListOf<String>()
        val thread = CommentThread("42", this, { _, _ -> page }) { _, _, _, account ->
            attempts += account
            if (account == "7") {
                old.await()
                throw SourceException("旧账号失败")
            }
            next.await()
        }
        thread.open("7")
        yield()
        thread.edit("旧草稿")
        thread.open(null)
        assertEquals("", thread.state.value.draft)
        thread.edit("访客")
        thread.send("7")
        yield()
        assertTrue(attempts.isEmpty())
        thread.open("7")
        thread.send("7")
        yield()
        thread.open("8")
        thread.edit("新草稿")
        thread.send("8")
        yield()
        old.complete(Unit)
        yield()
        assertEquals("新草稿", thread.state.value.draft)
        assertNull(thread.state.value.sendError)
        assertTrue(thread.state.value.sending)
        next.complete(Unit)
        yield()
        assertEquals(listOf("7", "8"), attempts)
    }

    @Test
    fun sendingFromAnotherScreenDoesNotEraseANewerReply() = runBlocking {
        var persisted: CommentDraft? = null
        val store = object : CommentDrafts {
            override fun read(account: String, album: String): CommentDraft? = persisted
            override fun save(account: String, album: String, draft: CommentDraft) { persisted = draft }
        }
        val result = CompletableDeferred<Unit>()
        val thread = CommentThread("42", this, { _, _ -> page }, store) { _, _, _, _ -> result.await() }
        thread.open("7")
        yield()
        thread.edit("内容")
        thread.send("7")
        yield()
        persisted = CommentDraft("内容", second)
        result.complete(Unit)
        yield()
        assertEquals(second, persisted.reply)
    }

    @Test
    fun failedCommentKeepsDraftForSameAccountOnly() = runBlocking {
        var attempts = 0
        val thread = CommentThread("42", this, { _, _ -> page }) { _, _, target, _ ->
            assertNull(target)
            attempts++
            throw SessionExpired()
        }
        thread.open("7")
        yield()
        thread.edit("   ")
        thread.send("7")
        thread.edit("草稿")
        thread.send("8")
        thread.send("7")
        yield()
        assertEquals(1, attempts)
        assertNotNull(thread.state.value.sendError)
        thread.open(null)
        thread.open("7")
        assertEquals("草稿", thread.state.value.draft)
        thread.open("8")
        assertEquals("", thread.state.value.draft)
    }
}
