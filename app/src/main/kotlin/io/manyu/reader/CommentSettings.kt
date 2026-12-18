package io.manyu.reader

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

internal enum class CommentOrder(val title: String) { Newest("最新"), Oldest("最早"), Popular("热门") }

internal data class CommentFilters(
    val order: CommentOrder = CommentOrder.Newest,
    val keywords: List<String> = emptyList(),
    val blocked: Map<String, String> = emptyMap(),
    val hidden: Set<String> = emptySet(),
    val liked: Set<String> = emptySet(),
) {
    fun toggleLike(id: String) = copy(liked = if (id in liked) liked - id else liked + id)

    fun visible(comments: List<ComicComment>): List<ComicComment> {
        fun filter(item: ComicComment): ComicComment? {
            if (item.id in hidden || item.userId in blocked ||
                keywords.any { item.content.contains(it, ignoreCase = true) }) return null
            return item.copy(replies = item.replies.mapNotNull(::filter))
        }
        val items = comments.mapNotNull(::filter)
        val chronological = compareBy<ComicComment>({ it.id.length }, { it.id })
        return when (order) {
            CommentOrder.Oldest -> items.sortedWith(chronological)
            CommentOrder.Newest -> items.sortedWith(chronological.reversed())
            CommentOrder.Popular -> items.sortedWith(compareByDescending<ComicComment> { it.votes }
                .thenByDescending { it.replies.size }.then(chronological.reversed()))
        }
    }
}

internal data class CommentDraft(val text: String, val reply: ComicComment?) {
    fun encode(): String = JSONObject().put("text", text).apply {
        reply?.let { put("cid", it.id).put("author", it.author) }
    }.toString()

    companion object {
        fun decode(value: String): CommentDraft? = runCatching {
            val data = JSONObject(value)
            val reply = data.optString("cid").takeIf { it.isCommentId() }?.let {
                ComicComment(it, data.optString("author"), "", "")
            }
            CommentDraft(data.getString("text"), reply)
        }.getOrNull()
    }
}

internal interface CommentDrafts {
    fun read(account: String, album: String): CommentDraft?
    fun save(account: String, album: String, draft: CommentDraft)
}

internal class CommentSettings(context: Context) : CommentDrafts {
    private val prefs = context.extras
    // Separate app-private store. Drafts are never included in the settings backup.
    private val drafts = context.getSharedPreferences("private_comment_drafts", Context.MODE_PRIVATE)
    private val privateMode get() = prefs.getBoolean("privacy.read", false)
    val state = MutableStateFlow(load())

    override fun read(account: String, album: String): CommentDraft? =
        if (privateMode) null else drafts.getString("$account/$album", null)?.let(CommentDraft::decode)

    override fun save(account: String, album: String, draft: CommentDraft) {
        if (privateMode) return
        val key = "$account/$album"
        drafts.edit {
            if (draft.text.isBlank()) remove(key) else putString(key, draft.encode())
        }
    }

    private fun load(): CommentFilters {
        val users = runCatching { JSONObject(prefs.getString("comment.users", "{}").orEmpty()) }.getOrNull()
        return CommentFilters(
            order = CommentOrder.entries.firstOrNull { it.name == prefs.getString("comment.order", null) }
                ?: CommentOrder.Newest,
            keywords = prefs.getString("comment.keywords", "").orEmpty().lines().filter { it.isNotBlank() },
            blocked = users?.keys()?.asSequence()?.associateWith { users.optString(it) }.orEmpty(),
            hidden = prefs.getString("comment.hidden", "").orEmpty().split(',').filter { it.isCommentId() }.toSet(),
            liked = if (privateMode) emptySet() else drafts.getStringSet("local-likes", emptySet()).orEmpty().toSet(),
        )
    }

    fun reload() { state.value = load() }

    fun update(change: (CommentFilters) -> CommentFilters) {
        val old = state.value
        val result = change(old)
        if (!privateMode && result.liked != old.liked) drafts.edit { putStringSet("local-likes", result.liked) }
        // Tapping a local like must not overwrite filters imported on another screen.
        prefs.edit {
            if (result.order != old.order) putString("comment.order", result.order.name)
            if (result.blocked != old.blocked) putString("comment.users", JSONObject(result.blocked).toString())
            if (result.keywords != old.keywords) putString("comment.keywords", result.keywords.joinToString("\n"))
            if (result.hidden != old.hidden) putString("comment.hidden", result.hidden.joinToString(","))
        }
        state.value = result
    }
}
