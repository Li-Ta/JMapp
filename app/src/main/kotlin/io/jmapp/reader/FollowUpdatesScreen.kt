package io.jmapp.reader

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun FollowUpdatesScreen(
    followed: List<FollowedComic>,
    checking: Boolean,
    saved: Set<OfflineKey>,
    queued: Set<OfflineKey>,
    adding: Set<OfflineKey>,
    onRead: (String, String) -> Unit,
    onDownload: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val recent = remember(followed) {
        followed.filter { it.updates.isNotEmpty() }.sortedByDescending { it.updates.maxOf(FollowedChapterUpdate::discoveredAt) }
    }
    CenteredContent(modifier) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(18.dp, 20.dp, 18.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            when {
                followed.isEmpty() -> item { StatusPanel("在收藏中选中漫画，开启「追更提醒」") }
                checking && recent.isEmpty() -> item { LoadingPanel("正在检查追更") }
                recent.isEmpty() -> item { StatusPanel("已关注 ${followed.size} 部漫画，暂无新章节") }
                else -> {
                    for (book in recent) {
                        item(key = "title-${book.id}") {
                            Text(book.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                        }
                        items(book.updates, key = { "update-${book.id}-${it.chapter.id}" }) { update ->
                            val key = OfflineKey(book.id, update.chapter.id)
                            val download = when (key) {
                                in saved -> "已下载"
                                in queued -> "已入队"
                                in adding -> "加入中"
                                else -> null
                            }
                            Surface(color = MaterialTheme.colorScheme.surface, shape = MaterialTheme.shapes.medium) {
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(update.chapter.title, style = MaterialTheme.typography.bodyLarge)
                                        Text(
                                            DateUtils.getRelativeTimeSpanString(update.discoveredAt).toString(),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    TextButton(onClick = { onRead(book.id, update.chapter.id) }) { Text("阅读") }
                                    TextButton(onClick = { onDownload(book.id, update.chapter.id) }, enabled = download == null) {
                                        Text(download ?: "下载")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
