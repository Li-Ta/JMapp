package io.manyu.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun CommentsScreen(
    albumId: String,
    model: AccountViewModel,
    login: Boolean,
    onLogin: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onAlbum: ((String) -> Unit)? = null,
) {
    val thread = remember(model, albumId) { model.commentsFor(albumId) }
    val state by thread.state.collectAsStateWithLifecycle()
    val account by model.state.collectAsStateWithLifecycle()
    val user = account.account
    val options = model.commentSettings
    val filters by options.state.collectAsStateWithLifecycle()
    val visible = remember(filters, state.comments) { filters.visible(state.comments) }
    var filtering by rememberSaveable { mutableStateOf(false) }
    var inbox by rememberSaveable { mutableStateOf(false) }
    val scroll = rememberLazyListState()
    val input = remember { FocusRequester() }
    LaunchedEffect(thread, user?.id) {
        options.reload()
        thread.open(user?.id)
        if (user != null) onLogin(false)
    }
    LaunchedEffect(state.sent) {
        if (state.sent != null) scroll.scrollToItem(0)
    }
    CenteredContent(modifier) {
        if (inbox && onAlbum != null && user != null) {
            Column {
                TextButton(onClick = { inbox = false }) { Text("返回作品评论") }
                CommentInbox(model, onAlbum, Modifier.weight(1f))
            }
            return@CenteredContent
        }
        if (login && user == null) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                LoginForm(account.busy, account.message, account.loginExpired, model::signIn)
            }
            return@CenteredContent
        }
        Column(Modifier.fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    state.total?.let { "评论 · $it" } ?: "评论",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                if (user != null && onAlbum != null) TextButton(onClick = { inbox = true }) { Text("我的") }
                TextButton(onClick = { filtering = true }) { Text("过滤") }
                TextButton(onClick = {
                    scroll.requestScrollToItem(0)
                    thread.refresh()
                }, enabled = !state.loading && !state.sending) {
                    Text(if (state.loading && state.comments.isNotEmpty()) "加载中" else "刷新")
                }
            }
            if (filtering) CommentFilterDialog(options, filters) { filtering = false }
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                CommentOrder.entries.forEach { order ->
                    FilterChip(filters.order == order, {
                        options.update { it.copy(order = order) }
                        scroll.requestScrollToItem(0)
                    }, { Text(order.title) })
                }
                if (state.nextPage != null) Text("按已加载排序", style = MaterialTheme.typography.labelSmall)
            }
            LazyColumn(
                modifier = Modifier.weight(1f),
                state = scroll,
                contentPadding = PaddingValues(16.dp, 4.dp, 16.dp, 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (state.failedPage == 1) {
                    item { StatusPanel(state.loadError.orEmpty(), "重试", thread::retry) }
                }
                items(visible, key = ComicComment::id) { comment ->
                    CommentCard(comment, model, user?.id,
                        canReply = !account.busy && !state.sending && state.authorId == user?.id) {
                        thread.reply(it)
                        input.requestFocus()
                    }
                }
                item {
                    when {
                        state.loading -> LoadingPanel("正在加载评论")
                        state.failedPage != null && state.failedPage != 1 ->
                            StatusPanel(state.loadError.orEmpty(), "重试", thread::retry)
                        state.loadError != null -> Unit
                        state.comments.isEmpty() -> StatusPanel("还没有评论")
                        state.nextPage != null -> TextButton(
                            onClick = thread::more, enabled = !state.sending, modifier = Modifier.fillMaxWidth(),
                        ) { Text("加载更多评论") }
                        visible.isEmpty() -> StatusPanel("评论已被过滤", "管理过滤") { filtering = true }
                        else -> StatusPanel("已显示全部评论")
                    }
                }
            }
            HorizontalDivider()
            if (user == null) {
                FilledTonalButton(
                    onClick = { onLogin(true) },
                    enabled = !account.busy,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                ) { Text(if (account.loginExpired) "登录已过期，重新登录后继续" else "登录后发表评论") }
            } else if (state.authorId == user.id) {
                CommentEditor(thread, state, user, account.busy, input)
            }
        }
    }
}

@Composable
private fun CommentEditor(
    thread: CommentThread,
    state: ThreadState,
    user: Account,
    busy: Boolean,
    input: FocusRequester,
) {
    val focus = LocalFocusManager.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        state.replyTo?.let { target ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "回复 ${target.author}", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = { thread.reply(null) }, enabled = !state.sending) { Text("取消回复") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = state.draft,
                onValueChange = thread::edit,
                enabled = !state.sending,
                placeholder = { Text(if (state.replyTo == null) "写下你的评论…" else "写下你的回复…") },
                maxLines = 4,
                modifier = Modifier.weight(1f).focusRequester(input),
            )
            Button(
                onClick = {
                    focus.clearFocus()
                    thread.send(user.id)
                },
                enabled = !busy && !state.sending && !state.loading && state.draft.isNotBlank(),
            ) { Text(if (state.sending) "发送中" else "发送") }
        }
        Text(
            state.sendError ?: state.sent ?: "以 ${user.displayName} 的身份公开发表",
            color = when {
                state.sendError != null -> MaterialTheme.colorScheme.error
                state.sent != null -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
internal fun CommentCard(
    comment: ComicComment,
    model: AccountViewModel,
    accountId: String?,
    canReply: Boolean = false,
    onReply: (ComicComment) -> Unit = {},
) {
    var expanded by rememberSaveable(comment.id) { mutableStateOf(false) }
    val replies = remember(comment.replies) { comment.flattenReplies() }
    GlassSurface(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CommentBody(comment, model, accountId, canReply, onReply)
            if (replies.isNotEmpty()) {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "收起回复" else "查看 ${replies.size} 条回复")
                }
            }
            if (expanded) {
                replies.forEach { reply -> key(reply.id) {
                    HorizontalDivider()
                    Column(Modifier.padding(start = 12.dp)) {
                        CommentBody(reply, model, accountId, canReply, onReply)
                    }
                } }
            }
        }
    }
}

@Composable
private fun CommentBody(
    comment: ComicComment,
    model: AccountViewModel,
    accountId: String?,
    canReply: Boolean,
    onReply: (ComicComment) -> Unit,
) {
    var revealed by rememberSaveable(comment.id) { mutableStateOf(false) }
    val context = LocalContext.current
    var confirm by remember { mutableStateOf(false) }
    val own = accountId == comment.userId
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            comment.author, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Text(comment.date, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
    }
    if (comment.spoiler && !revealed) {
        TextButton(onClick = { revealed = true }) { Text("含剧透，点击查看") }
    } else {
        Text(comment.content, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.fillMaxWidth().combinedClickable(onClick = {}, onLongClickLabel = "复制评论", onLongClick = {
                context.getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("评论", comment.content))
                if (android.os.Build.VERSION.SDK_INT < 33) {
                    android.widget.Toast.makeText(context, "评论已复制", android.widget.Toast.LENGTH_SHORT).show()
                }
            }))
    }
    val filters by model.commentSettings.state.collectAsStateWithLifecycle()
    val liked = comment.id in filters.liked
    Row(verticalAlignment = Alignment.CenterVertically) {
        // v1.1.13 JmClient explicitly marks voteComment as disabled on the server.
        TextButton(onClick = { model.commentSettings.update { it.toggleLike(comment.id) } }) {
            Text(if (liked) "♥ 已赞（本机）" else "♡ 本机赞")
        }
        if (comment.votes > 0) Text("站内 ${comment.votes}", style = MaterialTheme.typography.labelSmall)
        if (accountId != null && canReply) TextButton(onClick = { onReply(comment) }) { Text("回复") }
        if (comment.userId.isNotEmpty()) TextButton(onClick = { confirm = true }) {
            Text(if (own) "本机隐藏" else "屏蔽")
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text(if (own) "在本机隐藏这条评论？" else "屏蔽 ${comment.author}？") },
            text = { Text(if (own) "图源未提供删除接口。隐藏后其他人仍能看到原评论，可在过滤中恢复。"
                else "此用户发表的评论和回复将从本机评论区隐藏，可在过滤中解除。") },
            confirmButton = { TextButton(onClick = {
                model.commentSettings.update {
                    if (own) it.copy(hidden = it.hidden + comment.id)
                    else it.copy(blocked = it.blocked + (comment.userId to comment.author))
                }
                confirm = false
            }) { Text("确定") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } },
        )
    }
}

@Composable
internal fun CommentFilterDialog(options: CommentSettings, state: CommentFilters, close: () -> Unit) {
    var keywords by remember { mutableStateOf(state.keywords.joinToString("\n")) }
    AlertDialog(
        onDismissRequest = close, title = { Text("评论过滤") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(keywords, { keywords = it }, label = { Text("屏蔽词，每行一个") }, maxLines = 5)
                state.blocked.forEach { (id, name) ->
                    TextButton(onClick = { options.update { it.copy(blocked = it.blocked - id) } }) { Text("解除屏蔽 · $name") }
                }
                if (state.hidden.isNotEmpty()) TextButton(onClick = { options.update { it.copy(hidden = emptySet()) } }) {
                    Text("恢复本机隐藏的 ${state.hidden.size} 条评论")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                options.update { it.copy(keywords = keywords.lines().map(String::trim).filter(String::isNotEmpty).distinct()) }
                close()
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = close) { Text("关闭") } },
    )
}
