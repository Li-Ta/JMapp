package io.manyu.reader

import io.github.jukomu.jmcomic.api.exception.ResponseException
import io.github.jukomu.jmcomic.core.parser.ApiParser
import java.io.IOException
import java.net.SocketTimeoutException
import okhttp3.FormBody
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicCommentsTest {
    @Test
    fun sdkResponsePreservesSpoilersRepliesAndPlainText() {
        val result = ApiParser.parseCommentList(
            """
            {"total":1,"list":[
              {"CID":"23","nickname":"昵称","username":"account","addtime":"2026-12-13","spoiler":"2",
               "content":"<b>甲</b> &amp; 乙","replys":[
                 {"CID":"24","username":"读者","content":"<img src='emoji.png'>"},
                 {"CID":"24","content":"重复回复"}
               ]},
              {"CID":"23","content":"重复评论"},
              {"CID":"0","content":"无效编号"}
            ]}
            """.trimIndent(),
        ).asCommentsPage(1)
        val thread = result.comments.single()
        assertEquals("23", thread.id)
        assertEquals("昵称", thread.author)
        assertEquals("甲 & 乙", thread.content)
        assertEquals("2026-12-13", thread.date)
        assertTrue(thread.spoiler)
        assertEquals("读者", thread.replies.single().author)
        assertEquals("[图片]", thread.replies.single().content)
        assertNull(result.nextPage)
    }

    @Test
    fun pagingCountsRootCommentsAndStopsOnEmptyOrPartialLastPage() {
        val rows = (1..10).joinToString(",") { """{"CID":$it,"replys":[{"CID":${it + 10}}]}""" }
        val first = ApiParser.parseCommentList("""{"total":11,"list":[$rows]}""").asCommentsPage(1)
        assertEquals(11, first.total)
        assertEquals(2, first.nextPage)
        assertNull(ApiParser.parseCommentList("""{"total":11,"list":[{"CID":21}]}""").asCommentsPage(2).nextPage)
        assertNull(ApiParser.parseCommentList("""{"total":25,"list":[]}""").asCommentsPage(2).nextPage)
    }

    @Test
    fun validatesBeforeSendingAndTrustsConfirmedStatusWithoutAnId() {
        assertThrows(SourceException::class.java) { submitComment("  \n", null) { error("empty post") } }
        assertThrows(SourceException::class.java) { submitComment("hi", "0") { error("invalid reply") } }
        var sent = ""
        submitComment("  comment  ", null) {
            sent = it
            ApiParser.parseCommentSubmitResult("""{"status":"ok"}""", "1", it, "reader")
        }
        assertEquals("comment", sent)
    }

    @Test
    fun distinguishesRejectionExpiredLoginAndUnconfirmedSubmission() {
        val rejected = assertThrows(SourceException::class.java) {
            submitComment("hi", "2") {
                ApiParser.parseCommentSubmitResult("""{"status":"error","msg":"请稍后再发"}""", "1", it, "reader")
            }
        }
        assertEquals("请稍后再发", rejected.sourceMessage())
        val expired = ResponseException("""{"code":401}""")
        assertSame(expired, assertThrows(ResponseException::class.java) { submitComment("hi", null) { throw expired } })
        val uncertain = assertThrows(SourceException::class.java) {
            submitComment("hi", null) { throw SocketTimeoutException() }
        }
        assertTrue(uncertain.sourceMessage().contains("先刷新"))
    }

    @Test
    fun retryCannotWriteTheSameCommentTwiceAndOtherAccountRequestsAreUnaffected() {
        val form = FormBody.Builder().add("comment", "test").build()
        val request = Request.Builder().url("https://jm-test.invalid/comment").post(form).build()
        val body = checkNotNull(request.withSingleCommentWrite().body)
        assertTrue(body.isOneShot())
        val sink = Buffer()
        body.writeTo(sink)
        assertThrows(IOException::class.java) { body.writeTo(sink) }
        assertEquals("comment=test", sink.readUtf8())
        val other = request.newBuilder().url("https://jm-test.invalid/favorite").build()
        assertSame(other, other.withSingleCommentWrite())
    }
}
