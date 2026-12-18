package io.manyu.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal data class ThreadState(
    val comments: List<ComicComment> = emptyList(),
    val total: Int? = null,
    val nextPage: Int? = null,
    val loading: Boolean = false,
    val loadError: String? = null,
    val failedPage: Int? = null,
    val authorId: String? = null,
    val draft: String = "",
    val replyTo: ComicComment? = null,
    val sending: Boolean = false,
    val sendError: String? = null,
    val sent: String? = null,
)

// Each album has its own state. A late response cannot change another album's list or draft.
internal class CommentThread(
    val albumId: String,
    private val scope: CoroutineScope,
    private val fetch: suspend (String, Int) -> CommentsPage,
    private val drafts: CommentDrafts? = null,
    private val post: suspend (String, String, String?, String) -> Unit,
) {
    private val current = MutableStateFlow(ThreadState())
    val state = current.asStateFlow()
    private var detachedDraft: Pair<String, CommentDraft>? = null
    private val submitting = mutableSetOf<String>()

    fun disconnect() {
        val item = state.value
        if (drafts == null && item.authorId != null) {
            detachedDraft = item.authorId to CommentDraft(item.draft, item.replyTo)
        }
        current.update {
            it.copy(authorId = null, draft = "", replyTo = null, sending = false, sendError = null, sent = null)
        }
    }

    fun open(accountId: String?) {
        if (accountId == null) {
            disconnect()
        } else if (accountId != state.value.authorId || drafts != null && !state.value.sending) {
            val saved = drafts?.read(accountId, albumId) ?: detachedDraft?.takeIf { it.first == accountId }?.second
            detachedDraft = null
            current.update {
                it.copy(authorId = accountId, draft = saved?.text.orEmpty(), replyTo = saved?.reply,
                    sending = accountId in submitting, sendError = null, sent = null)
            }
        }
        val thread = state.value
        if (thread.total == null && (thread.loadError == null || accountId != null)) refresh()
    }

    fun refresh() = load(1)
    fun more() { state.value.nextPage?.let(::load) }
    fun retry() { state.value.failedPage?.let(::load) }

    private fun load(page: Int) {
        if (state.value.loading || state.value.sending) return
        current.update { it.copy(loading = true, loadError = null, failedPage = null) }
        scope.launch {
            try {
                val result = fetch(albumId, page)
                current.update {
                    val previous = if (page == 1) emptyList() else it.comments
                    val comments = (previous + result.comments).distinctBy(ComicComment::id)
                    it.copy(
                        comments = comments,
                        total = result.total,
                        // The personal feed filters other authors' posts. A page can
                        // be empty after filtering even when another page exists.
                        nextPage = result.nextPage?.takeIf { next ->
                            next > page && (result.comments.isEmpty() || comments.size > previous.size)
                        },
                        loading = false,
                    )
                }
            } catch (e: CancellationException) {
                current.update { it.copy(loading = false) }
                throw e
            } catch (e: Exception) {
                current.update { it.copy(loading = false, loadError = e.sourceMessage(), failedPage = page) }
            }
        }
    }

    fun edit(text: String) {
        if (state.value.sending || state.value.authorId == null) return
        current.update { it.copy(draft = text, sendError = null, sent = null) }
        saveDraft()
    }

    fun reply(comment: ComicComment?) {
        if (state.value.sending || state.value.authorId == null) return
        current.update { it.copy(replyTo = comment, sendError = null, sent = null) }
        saveDraft()
    }

    private fun saveDraft() {
        val item = state.value
        item.authorId?.let { drafts?.save(it, albumId, CommentDraft(item.draft, item.replyTo)) }
    }

    fun send(accountId: String) {
        val thread = state.value
        if (thread.sending || thread.loading || thread.draft.isBlank() || thread.authorId != accountId ||
            !submitting.add(accountId)) return
        current.update { it.copy(sending = true, sendError = null, sent = null) }
        scope.launch {
            try {
                post(albumId, thread.draft.trim(), thread.replyTo?.id, accountId)
                // A second screen may have saved a newer draft while the request was in flight.
                val persisted = drafts?.read(accountId, albumId)
                if (persisted != null && persisted.text == thread.draft && persisted.reply?.id == thread.replyTo?.id) {
                    drafts.save(accountId, albumId, CommentDraft("", null))
                }
                if (detachedDraft?.first == accountId) detachedDraft = null
                if (accountId != state.value.authorId) return@launch
                val message = if (thread.replyTo == null) "评论已发表" else "回复已发送"
                current.update {
                    if (it.draft == thread.draft && it.replyTo?.id == thread.replyTo?.id) {
                        it.copy(sending = false, draft = "", replyTo = null, sent = message)
                    } else it.copy(sending = false, sent = message)
                }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                current.update { if (it.authorId == accountId) it.copy(sendError = e.sourceMessage()) else it }
            } finally {
                submitting.remove(accountId)
                current.update { if (it.authorId == accountId) it.copy(sending = false) else it }
            }
        }
    }
}
