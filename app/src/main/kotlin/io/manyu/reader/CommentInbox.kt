package io.manyu.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CommentInbox(model: AccountViewModel, onAlbum: (String) -> Unit, modifier: Modifier = Modifier) {
    val state by model.state.collectAsStateWithLifecycle()
    val account = state.account
    CenteredContent(modifier) {
        if (account == null) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp)) {
                LoginForm(state.busy, state.message, state.loginExpired, model::signIn)
            }
        } else key(account.id) {
            InboxContent(model, account.id, onAlbum)
        }
    }
}

@Composable
private fun InboxContent(model: AccountViewModel, id: String, onAlbum: (String) -> Unit) {
    var mine by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var notices by remember { mutableStateOf(emptyList<CommentNotice>()) }
    val scope = rememberCoroutineScope()
    val filters by model.commentSettings.state.collectAsStateWithLifecycle()
    var manage by remember { mutableStateOf(false) }
    val own = remember(model, id) {
        CommentThread("", scope, { _, page -> model.ownComments(id, page) }) { _, _, _, _ -> error("Read only") }
    }
    val comments by own.state.collectAsStateWithLifecycle()
    val visible = remember(comments.comments, filters) { filters.visible(comments.comments) }
    val unread = notices.count { !it.read }
    LaunchedEffect(id, refresh) {
        model.commentSettings.reload()
        loading = true
        error = null
        try {
            notices = model.commentNotices(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.sourceMessage()
        } finally { loading = false }
    }
    LaunchedEffect(mine) { if (mine) own.open(id) }
    if (manage) CommentFilterDialog(model.commentSettings, filters) { manage = false }
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(!mine, { mine = false }, { Text(if (unread > 0) "通知 · $unread" else "通知") })
            FilterChip(mine, { mine = true }, { Text("我的评论") })
            TextButton(onClick = { if (mine) own.refresh() else refresh++ },
                enabled = if (mine) !comments.loading else !loading) { Text("刷新") }
            if (mine) TextButton(onClick = { manage = true }) { Text("过滤") }
        }
        if (!mine) {
            Text("回复提醒和其他站内通知", modifier = Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.labelLarge)
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (loading) item { LoadingPanel("正在获取通知") }
                error?.let { reason -> item { StatusPanel(reason, "重试") { refresh++ } } }
                if (!loading && error == null && notices.isEmpty()) item { StatusPanel("还没有通知") }
                items(notices) { notice ->
                    GlassSurface(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(notice.title.ifBlank { "站内通知" }, style = MaterialTheme.typography.titleSmall,
                                color = if (notice.read) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary)
                            if (notice.text.isNotBlank()) Text(notice.text, style = MaterialTheme.typography.bodyMedium)
                            Text(notice.time, style = MaterialTheme.typography.labelSmall)
                            if (!notice.read && notice.id.isNotBlank()) TextButton(enabled = !loading, onClick = {
                                loading = true
                                scope.launch {
                                    try {
                                        model.markCommentNotice(id, notice.id)
                                        refresh++
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        error = e.sourceMessage()
                                    } finally { loading = false }
                                }
                            }) { Text("标为已读") }
                        }
                    }
                }
            }
        } else {
            LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(visible, key = ComicComment::id) { comment ->
                    Column {
                        comment.albumId?.let { album ->
                            TextButton(onClick = { onAlbum(album) }) { Text(comment.albumTitle.ifBlank { "查看作品 JM$album" }) }
                        }
                        CommentCard(comment, model, id)
                    }
                }
                item {
                    when {
                        comments.loading -> LoadingPanel("正在获取我的评论")
                        comments.loadError != null -> StatusPanel(comments.loadError.orEmpty(), "重试", own::retry)
                        comments.nextPage != null -> TextButton(onClick = own::more) { Text("加载更多评论") }
                        visible.isEmpty() -> StatusPanel(if (comments.comments.isEmpty()) "暂无评论" else "评论已被过滤")
                    }
                }
            }
        }
    }
}
