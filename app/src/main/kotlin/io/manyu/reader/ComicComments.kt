package io.manyu.reader

import io.github.jukomu.jmcomic.api.exception.ResponseException
import io.github.jukomu.jmcomic.api.model.JmComment
import io.github.jukomu.jmcomic.api.model.JmCommentList
import io.github.jukomu.jmcomic.api.model.JmNotification
import io.github.jukomu.jmcomic.core.constant.JmConstants
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup

internal data class ComicComment(
    val id: String,
    val author: String,
    val content: String,
    val date: String,
    val spoiler: Boolean = false,
    val replies: List<ComicComment> = emptyList(),
    val userId: String = "",
    val votes: Int = 0,
    val albumId: String? = null,
    val albumTitle: String = "",
)

internal data class CommentsPage(
    val comments: List<ComicComment>,
    val total: Int,
    val nextPage: Int?,
)

internal fun ComicComment.flattenReplies(): List<ComicComment> = buildList<ComicComment> {
    fun addReplies(parent: ComicComment) {
        parent.replies.forEach {
            add(it)
            addReplies(it)
        }
    }
    addReplies(this@flattenReplies)
}.distinctBy { it.id }

internal fun String.isCommentId(): Boolean =
    length in 1..32 && all { it in '0'..'9' } && any { it != '0' }

private fun JmComment.asComment(): ComicComment? {
    val id = commentId().orEmpty().trim().takeIf { it.isCommentId() } ?: return null
    return ComicComment(
        id = id,
        author = nickname().orEmpty().trim().ifEmpty { username().orEmpty().trim().ifEmpty { "匿名用户" } },
        // The SDK decodes entities and removes HTML in content(). Never load remote inline media.
        content = content().orEmpty().trim().ifEmpty {
            if (contentHtml().orEmpty().contains("<img", ignoreCase = true)) "[图片]" else "（无文字内容）"
        },
        date = postDate().orEmpty().trim(),
        spoiler = spoiler(),
        replies = replys().orEmpty().mapNotNull { it.asComment() }.distinctBy { it.id },
        userId = userId().orEmpty().trim().takeIf { it.isCommentId() }.orEmpty(),
        votes = maxOf(likes(), voteUp(), 0),
        albumId = aid().orEmpty().trim().takeIf { it.isCommentId() },
        albumTitle = name().orEmpty().trim(),
    )
}

internal data class CommentNotice(val id: String, val title: String, val text: String, val time: String, val read: Boolean)

internal fun JmNotification.asNotice(): CommentNotice {
    fun plain(value: String?) = Jsoup.parseBodyFragment(value.orEmpty()).text()
    val raw = content().orEmpty().trim()
    val text = if (raw.startsWith("[") || raw.startsWith("{")) runCatching {
        val rows = if (raw.startsWith("[")) JSONArray(raw) else JSONArray().put(JSONObject(raw))
        (0 until rows.length()).mapNotNull { index ->
            when (val value = rows.opt(index)) {
                is String -> plain(value)
                is JSONObject -> listOf("title", "name", "content", "message").firstNotNullOfOrNull {
                    (value.opt(it) as? String)?.takeIf(String::isNotBlank)?.let(::plain)
                }
                else -> null
            }
        }.joinToString("\n")
    }.getOrNull() else null
    return CommentNotice(id().orEmpty(), plain(title()), text ?: plain(raw), time().orEmpty(), read())
}

internal fun JmCommentList.asCommentsPage(page: Int): CommentsPage {
    val comments = list().orEmpty().mapNotNull { it.asComment() }.distinctBy { it.id }
    val total = total().coerceAtLeast(comments.size)
    // The forum's total and page size count top-level comments only.
    val more = comments.isNotEmpty() && page.toLong() * JmConstants.PAGE_SIZE_FORUM < total
    return CommentsPage(comments, total, if (more) page + 1 else null)
}

internal fun submitComment(content: String, replyTo: String?, send: (String) -> Unit) {
    val text = content.trim()
    if (text.isEmpty()) throw SourceException("请输入评论内容")
    if (replyTo != null && !replyTo.isCommentId()) throw SourceException("回复对象无效，请刷新评论")
    try {
        // v1.1.13 checks status == ok and returns a synthetic comment with no ID.
        send(text)
    } catch (error: Exception) {
        if (error is CancellationException || error.requiresLogin()) throw error
        val rejection = "Failed to submit comment:"
        if (error is ResponseException && error.message.orEmpty().startsWith(rejection)) {
            val reason = error.message.orEmpty().removePrefix(rejection).trim().take(120)
            throw SourceException(reason.ifEmpty { "图源拒绝了这条评论" }, error)
        }
        throw SourceException("暂时无法确认发送结果，请先刷新评论，避免重复发送", error)
    }
}

// Install before the SDK's retry interceptor. OkHttp respects isOneShot(), but the SDK
// can still retry after a timeout or 5xx, so also guard the actual body write.
internal fun Request.withSingleCommentWrite(): Request {
    if (method != "POST" || url.encodedPath != "/${JmConstants.API_COMMENT}") return this
    val payload = body ?: return this
    val once = object : RequestBody() {
        private val attempted = AtomicBoolean()
        override fun contentType() = payload.contentType()
        override fun contentLength() = payload.contentLength()
        override fun isOneShot() = true
        override fun writeTo(sink: BufferedSink) {
            if (!attempted.compareAndSet(false, true)) throw IOException("Comment was already sent")
            payload.writeTo(sink)
        }
    }
    return newBuilder().post(once).build()
}
