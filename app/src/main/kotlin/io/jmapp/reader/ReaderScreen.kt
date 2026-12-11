
package io.jmapp.reader

import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch

private val ReaderBackground = Color(0xFF121715)
private val PageBackground = Color(0xFF1A221E)
private val ReaderInk = Color(0xFFE5EFE6)
private val PageRetryDelays = longArrayOf(900L, 2_200L)

@Composable
internal fun ReaderScreen(
    destination: Screen.Reader,
    state: LoadState<List<MangaPage>>,
    width: ReaderWidth,
    mode: ReaderMode,
    warmFilter: Float,
    dimFilter: Float,
    autoScrollSpeed: AutoScrollSpeed,
    onCycleAutoScrollSpeed: () -> Unit,
    canPrefetchChapter: Boolean,
    saveMessage: String?,
    onRetry: () -> Unit,
    onPosition: (ChapterReading) -> Unit,
    onChapter: (Chapter) -> Unit,
    onPrefetchNext: suspend (Chapter, Int) -> Unit,
    onDownloadNext: (Chapter, DownloadTask?) -> Unit,
    downloadState: DownloadsState?,
    immersive: Boolean,
    onToggleImmersive: () -> Unit,
    screenMoves: Flow<Int>,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize()) {
        when (state) {
            LoadState.Loading -> CenteredContent(Modifier.fillMaxSize()) { LoadingPanel("正在打开章节") }
            is LoadState.Failed -> CenteredContent(Modifier.fillMaxSize()) {
                StatusPanel("JM${destination.comic.summary.id} · ${destination.chapter.title}\n${state.message}", "重试", onRetry)
            }
            is LoadState.Ready -> BoxWithConstraints(
                modifier = Modifier.fillMaxSize().background(ReaderBackground),
                contentAlignment = Alignment.TopCenter,
            ) {
                val pageWidth = minOf(maxWidth * width.fraction, width.maxDp.dp)
                val widthPixels = with(LocalDensity.current) { pageWidth.roundToPx() }.coerceAtLeast(1)
                var latestPosition by remember { mutableStateOf(destination.start) }
                val start = remember(width, mode) { latestPosition }
                key(width, mode) {
                    ChapterPages(
                        destination = destination,
                        pages = state.data,
                        mode = mode,
                        autoScrollSpeed = autoScrollSpeed,
                        onCycleAutoScrollSpeed = onCycleAutoScrollSpeed,
                        widthPixels = widthPixels,
                        start = start,
                        downloadState = downloadState,
                        saveMessage = saveMessage,
                        onPosition = { reading ->
                            latestPosition = reading.position
                            onPosition(reading)
                        },
                        onChapter = onChapter,
                        canPrefetchChapter = canPrefetchChapter,
                        onPrefetchNext = onPrefetchNext,
                        onDownloadNext = onDownloadNext,
                        immersive = immersive,
                        onToggleImmersive = onToggleImmersive,
                        screenMoves = screenMoves,
                        modifier = Modifier.width(pageWidth).fillMaxHeight(),
                    )
                }
            }
        }
        // 夜间暗化与暖色护眼遮罩：纯视觉叠层，不拦截任何阅读手势
        if (warmFilter > 0.005f) {
            Box(Modifier.fillMaxSize().background(Color(0xFFFFB74D).copy(alpha = warmFilter.coerceIn(0f, 0.45f))))
        }
        if (dimFilter > 0.005f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimFilter.coerceIn(0f, 0.6f))))
        }
    }
}

@Composable
private fun ChapterPages(
    destination: Screen.Reader,
    pages: List<MangaPage>,
    mode: ReaderMode,
    autoScrollSpeed: AutoScrollSpeed,
    onCycleAutoScrollSpeed: () -> Unit,
    widthPixels: Int,
    start: ReadingPosition,
    downloadState: DownloadsState?,
    saveMessage: String?,
    onPosition: (ChapterReading) -> Unit,
    onChapter: (Chapter) -> Unit,
    canPrefetchChapter: Boolean,
    onPrefetchNext: suspend (Chapter, Int) -> Unit,
    onDownloadNext: (Chapter, DownloadTask?) -> Unit,
    immersive: Boolean,
    onToggleImmersive: () -> Unit,
    screenMoves: Flow<Int>,
    modifier: Modifier,
) {
    val comic = destination.comic
    val chapterIndex = comic.chapters.indexOfFirst { it.id == destination.chapter.id }
    val previous = comic.chapters.getOrNull(chapterIndex - 1)
    val next = comic.chapters.getOrNull(chapterIndex + 1)
    val startIndex = start.pageIndex.coerceIn(0, pages.lastIndex)
    val initialOffset = if (startIndex == start.pageIndex) {
        (start.offsetFraction * widthPixels / start.aspectRatio).roundToInt()
    } else {
        0
    }
    // https://developer.android.com/develop/ui/compose/lists#reacting-to-scroll-position
    val scroll = if (mode == ReaderMode.Vertical) rememberLazyListState(startIndex, initialOffset) else null
    // https://developer.android.com/develop/ui/compose/layouts/pager
    val pager = if (mode.isHorizontal) rememberPagerState(startIndex) { pages.size } else null
    fun activePage(): Int = (scroll?.firstVisibleItemIndex ?: pager?.currentPage ?: startIndex).coerceIn(pages.indices)
    fun isMoving(): Boolean = scroll?.isScrollInProgress ?: (pager?.isScrollInProgress == true)
    val currentPage by remember(scroll, pager, pages.size) {
        derivedStateOf { activePage() + 1 }
    }
    val saveLatest by rememberUpdatedState(onPosition)
    val toggleImmersive by rememberUpdatedState(onToggleImmersive)
    val allowNext by rememberUpdatedState(canPrefetchChapter)
    val prefetchNext by rememberUpdatedState(onPrefetchNext)
    val pageWidth by rememberUpdatedState(widthPixels)
    val density = LocalDensity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var lastImageHeight by remember(pages) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var showPageJump by rememberSaveable { mutableStateOf(false) }
    var autoScrolling by remember(mode, pages) { mutableStateOf(false) }
    var scrubbingPage by remember(pages) { mutableStateOf<Int?>(null) }
    var weakNetwork by remember(pages) { mutableStateOf(false) }
    val loaded = remember(pages, widthPixels) { mutableStateMapOf<Int, Boolean>() }
    fun chapterReading(): ChapterReading? {
        if (scroll != null) return scroll.chapterReading(pages.lastIndex, pageWidth, lastImageHeight)
        val index = activePage()
        val position = if (index == start.pageIndex) start else ReadingPosition(pageIndex = index)
        val finished = index == pages.lastIndex && loaded[index] == true && pager?.settledPage == index
        return ChapterReading(position, finished)
    }
    val saveCurrent: () -> Unit = {
        chapterReading()?.let(saveLatest)
    }

    LaunchedEffect(scroll, autoScrolling, autoScrollSpeed) {
        if (scroll == null || !autoScrolling) return@LaunchedEffect
        val pxPerStep = with(density) { (autoScrollSpeed.dpPerSecond / 60f).dp.toPx() }
        while (autoScrolling) {
            if (!scroll.canScrollForward) {
                autoScrolling = false
                break
            }
            scroll.dispatchRawDelta(pxPerStep)
            delay(16L)
        }
    }

    LaunchedEffect(scroll, pager, screenMoves) {
        screenMoves.collectLatest { direction ->
            autoScrolling = false
            if (scroll != null) {
                scroll.animateScrollBy((scroll.layoutInfo.viewportEndOffset - scroll.layoutInfo.viewportStartOffset) * direction.toFloat())
            } else if (pager != null) {
                pager.animateScrollToPage((pager.currentPage + direction).coerceIn(pages.indices))
            }
        }
    }

    if (showPageJump) {
        PageJumpDialog(pages.size, onClose = { showPageJump = false }) { page ->
            showPageJump = false
            autoScrolling = false
            // https://developer.android.com/develop/ui/compose/lists#controlling-scroll-position
            scope.launch {
                if (scroll != null) scroll.scrollToItem(page - 1)
                else pager?.scrollToPage(page - 1)
            }
        }
    }

    LaunchedEffect(lifecycle, scroll, pager, pages, widthPixels, next) {
        val attemptedPages = mutableStateSetOf<Int>()
        var nextAttempted by mutableStateOf(false)
        // https://developer.android.com/develop/ui/compose/side-effects#snapshotFlow
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow {
                val visible = scroll?.layoutInfo?.visibleItemsInfo
                val lastVisible = visible?.lastOrNull { it.index in pages.indices }?.index ?: activePage()
                val readAhead = when {
                    weakNetwork -> 1
                    allowNext -> 4
                    else -> 2
                }
                val end = minOf(lastVisible + readAhead, pages.lastIndex)
                // Keeping the same candidate lets its request finish while it is still ahead of the viewport.
                val index = (lastVisible + 1..end).firstOrNull { it !in attemptedPages && pages[it].preload != null }
                val chapter = next?.takeIf {
                    index == null && allowNext && !weakNetwork && !nextAttempted &&
                        lastVisible >= pages.lastIndex - 1 && !isMoving() && loaded[lastVisible] == true &&
                        (visible == null || visible.all { item -> item.index !in pages.indices || loaded[item.index] == true })
                }
                index to chapter
            }.collectLatest { (index, chapter) ->
                if (index == null && chapter == null) return@collectLatest
                try {
                    if (index != null) pages[index].preload?.invoke(widthPixels)
                    else if (chapter != null) prefetchNext(chapter, widthPixels)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (error.isPageTimeout()) weakNetwork = true
                }
                if (index != null) attemptedPages.add(index) else nextAttempted = true
            }
        }
    }

    LaunchedEffect(scroll, pager, pages.size) {
        snapshotFlow {
            if (isMoving()) null else chapterReading()
        }.filterNotNull().collect { saveLatest(it) }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        autoScrolling = false
        saveCurrent()
    }
    DisposableEffect(scroll, pager, pages.size) {
        onDispose { saveCurrent() }
    }

    val pageContent: @Composable (Int, Boolean) -> Unit = { index, visible ->
        ReaderImage(
            page = pages[index],
            index = index,
            widthPixels = widthPixels,
            visible = visible,
            onLoaded = { ready -> if (ready) loaded[index] = true else loaded.remove(index) },
            onTimeout = { weakNetwork = true },
            placeholderRatio = if (index == startIndex) start.aspectRatio else 0.7f,
            onImageHeight = if (scroll != null && index == pages.lastIndex) {
                { height -> lastImageHeight = height }
            } else null,
            fitViewport = pager != null,
        )
    }
    val navigation: @Composable () -> Unit = {
        ReaderChapterNavigation(comic.summary.id, previous, next, downloadState, saveCurrent, onChapter, onDownloadNext)
    }

    Column(modifier) {
        if (!immersive) Row(
            Modifier.fillMaxWidth().padding(horizontal = 7.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { showPageJump = true }) {
                val shown = scrubbingPage ?: currentPage
                val modeBadge = if (mode == ReaderMode.HorizontalRtl) " · 日漫右向左" else ""
                Text("第 $shown / ${pages.size} 页$modeBadge", color = ReaderInk)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (scroll != null) {
                    TextButton(onClick = { autoScrolling = !autoScrolling }) {
                        Text(if (autoScrolling) "暂停滚屏" else "自动滚屏", color = Color(0xFF9BDCBA))
                    }
                    if (autoScrolling) {
                        TextButton(onClick = onCycleAutoScrollSpeed) {
                            Text(autoScrollSpeed.title, color = ReaderInk)
                        }
                    }
                }
                (saveMessage ?: "弱网模式".takeIf { weakNetwork })?.let {
                    Text(it, color = Color(0xFFFFC8A2), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (!immersive) LinearProgressIndicator(
            progress = { (scrubbingPage ?: currentPage).toFloat() / pages.size.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth(),
            color = Color(0xFF9BDCBA),
            trackColor = Color(0xFF284036),
        )
        val pageModifier = Modifier.fillMaxWidth().weight(1f).pointerInput(mode, pager, pages.size) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (autoScrolling) autoScrolling = false
                val up = waitForUpOrCancellation()
                if (up != null) {
                    val xRatio = down.position.x / size.width.coerceAtLeast(1)
                    val yRatio = down.position.y / size.height.coerceAtLeast(1)
                    if (xRatio in 0.22f..0.78f && yRatio in 0.22f..0.78f) {
                        toggleImmersive()
                    } else if (pager != null && yRatio in 0.12f..0.88f) {
                        val delta = when {
                            xRatio < 0.22f -> if (mode == ReaderMode.HorizontalRtl) 1 else -1
                            xRatio > 0.78f -> if (mode == ReaderMode.HorizontalRtl) -1 else 1
                            else -> 0
                        }
                        if (delta != 0) {
                            val target = (pager.currentPage + delta).coerceIn(pages.indices)
                            scope.launch { pager.animateScrollToPage(target) }
                        }
                    }
                }
            }
        }
        if (scroll != null) {
            BoxWithConstraints(pageModifier) {
                // Leave room to align a short final page at the top after a seek or layout change.
                val endRatio = if (startIndex == pages.lastIndex) start.aspectRatio else 0.7f
                val endPageHeight = lastImageHeight.takeIf { it > 0 } ?: (widthPixels / endRatio).roundToInt()
                val endPageDp = with(LocalDensity.current) { endPageHeight.toDp() }
                val footerHeight = (maxHeight - endPageDp - 3.dp).coerceAtLeast(0.dp)
                LazyColumn(state = scroll, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    itemsIndexed(pages, key = { index, _ -> index }, contentType = { _, _ -> "page" }) { index, _ ->
                        val visible by remember(scroll, index) {
                            derivedStateOf { scroll.layoutInfo.visibleItemsInfo.any { it.index == index } }
                        }
                        pageContent(index, visible)
                    }
                    item(key = "chapter-navigation", contentType = "navigation") {
                        Box(Modifier.heightIn(min = footerHeight)) { navigation() }
                    }
                }
            }
        } else if (pager != null) {
            HorizontalPager(
                state = pager,
                reverseLayout = mode == ReaderMode.HorizontalRtl,
                modifier = pageModifier,
                key = { it },
            ) { index ->
                val visible by remember(pager, index) {
                    derivedStateOf { pager.layoutInfo.visiblePagesInfo.any { it.index == index } }
                }
                pageContent(index, visible)
            }
            if (!immersive || currentPage == pages.size) navigation()
        }
        if (!immersive && pages.size > 1) {
            ReaderQuickSeekBar(
                currentPage = scrubbingPage ?: currentPage,
                totalPages = pages.size,
                onScrub = { scrubbingPage = it },
                onCommit = { target ->
                    scrubbingPage = null
                    autoScrolling = false
                    scope.launch {
                        if (scroll != null) scroll.scrollToItem((target - 1).coerceIn(pages.indices))
                        else pager?.scrollToPage((target - 1).coerceIn(pages.indices))
                    }
                },
            )
        }
    }
}

@Composable
private fun ReaderQuickSeekBar(
    currentPage: Int,
    totalPages: Int,
    onScrub: (Int) -> Unit,
    onCommit: (Int) -> Unit,
) {
    val isLiquid = LocalUiStyle.current.isLiquid
    val barModifier = if (isLiquid) {
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .liquidGlass(LiquidMaterial.Clear, 18.dp, MaterialTheme.colorScheme, dark = true)
    } else Modifier.fillMaxWidth()
    Surface(
        color = if (isLiquid) Color.Transparent else ReaderBackground,
        contentColor = ReaderInk,
        modifier = barModifier,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("$currentPage", style = MaterialTheme.typography.labelMedium, color = ReaderInk)
            Slider(
                value = currentPage.coerceIn(1, totalPages).toFloat(),
                onValueChange = { onScrub(it.roundToInt().coerceIn(1, totalPages)) },
                onValueChangeFinished = { onCommit(currentPage) },
                valueRange = 1f..totalPages.toFloat(),
                modifier = Modifier.weight(1f),
            )
            Text("$totalPages", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9FB0A5))
        }
    }
}

@Composable
private fun ReaderChapterNavigation(
    comicId: String,
    previous: Chapter?,
    next: Chapter?,
    downloadState: DownloadsState?,
    saveCurrent: () -> Unit,
    onChapter: (Chapter) -> Unit,
    onDownloadNext: (Chapter, DownloadTask?) -> Unit,
) {
    val isLiquid = LocalUiStyle.current.isLiquid
    val barModifier = if (isLiquid) {
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .liquidGlass(LiquidMaterial.Clear, 22.dp, MaterialTheme.colorScheme, dark = true)
    } else Modifier.fillMaxWidth()
    Surface(
        color = if (isLiquid) Color.Transparent else ReaderBackground,
        contentColor = ReaderInk,
        modifier = barModifier,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val previousKey = previous?.let { OfflineKey(comicId, it.id) }
            val nextKey = next?.let { OfflineKey(comicId, it.id) }
            val previousReady = previousKey != null &&
                (downloadState == null || downloadState.saved.any { it.key == previousKey })
            val nextReady = nextKey != null &&
                (downloadState == null || downloadState.saved.any { it.key == nextKey })
            val task = downloadState?.tasks?.firstOrNull { it.key == nextKey }
            val nextAction = when {
                nextReady || next == null -> "下一章"
                task?.failureType == DownloadFailureType.Location -> "重新授权下载位置"
                task?.error != null -> "重试下载下一章"
                task?.paused == true -> "继续下载下一章"
                task?.waitingForSpace == true -> "检查空间并继续"
                task != null -> downloadState.waitReason(task)?.label
                    ?: if (downloadState.active == task.key) "正在下载下一章" else "已加入下载队列"
                else -> "下载下一章"
            }
            val canDownloadNext = next != null && downloadState != null &&
                !downloadState.loading && !downloadState.cancelling && task?.runnable != true
            TextButton(onClick = {
                saveCurrent()
                previous?.let(onChapter)
            }, enabled = previousReady) {
                Text("上一章", color = if (previousReady) ReaderInk else Color(0xFF8C9A91))
            }
            TextButton(onClick = {
                next?.let { chapter ->
                    if (nextReady) {
                        saveCurrent()
                        onChapter(chapter)
                    } else {
                        onDownloadNext(chapter, task)
                    }
                }
            }, enabled = nextReady || canDownloadNext) {
                Text(nextAction, color = if (nextReady || canDownloadNext) ReaderInk else Color(0xFF8C9A91))
            }
        }
    }
}

@Composable
private fun PageJumpDialog(total: Int, onClose: () -> Unit, onJump: (Int) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val page = text.toIntOrNull()?.takeIf { it in 1..total }
    val submit: () -> Unit = { if (page != null) onJump(page) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("跳到指定页") },
        text = {
            OutlinedTextField(
                value = text,
                onValueChange = { text = it.filter { digit -> digit in '0'..'9' }.take(9) },
                label = { Text("页码") },
                supportingText = { Text("请输入 1 到 $total") },
                isError = text.isNotEmpty() && page == null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { submit() }),
            )
        },
        confirmButton = { TextButton(onClick = submit, enabled = page != null) { Text("跳转") } },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
    )
}

@Composable
internal fun ChapterPicker(
    chapters: List<Chapter>,
    progress: Map<String, ChapterReading>,
    current: Chapter,
    onSelect: (Chapter) -> Unit,
    onClose: () -> Unit,
) {
    val currentIndex = chapters.indexOf(current).coerceAtLeast(0)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("章节目录") },
        text = {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                state = rememberLazyListState(currentIndex),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(chapters, key = Chapter::id) { chapter ->
                    ChapterRow(chapter, progress[chapter.id], current = chapter == current) {
                        onSelect(chapter)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("关闭") } },
    )
}

// https://developer.android.com/reference/kotlin/androidx/compose/foundation/lazy/LazyListLayoutInfo#viewportEndOffset()
private fun LazyListState.chapterReading(lastIndex: Int, widthPixels: Int, lastImageHeight: Int): ChapterReading? {
    val layout = layoutInfo
    val index = firstVisibleItemIndex.coerceAtMost(lastIndex)
    val itemSize = layout.visibleItemsInfo.firstOrNull { it.index == index }?.size ?: return null
    if (itemSize <= 0) return null
    val position = ReadingPosition(
        pageIndex = index,
        offsetFraction = (firstVisibleItemScrollOffset.toFloat() / itemSize).coerceIn(0f, 0.999f),
        aspectRatio = (widthPixels.toFloat() / itemSize).coerceIn(0.04f, 12f),
    )
    val lastPage = layout.visibleItemsInfo.firstOrNull { it.index == lastIndex }
    val finished = lastImageHeight > 0 && lastPage != null && lastPage.size == lastImageHeight &&
        lastPage.offset + lastPage.size <= layout.viewportEndOffset
    return ChapterReading(position, finished)
}

@Composable
private fun ReaderImage(
    page: MangaPage,
    index: Int,
    widthPixels: Int,
    placeholderRatio: Float,
    visible: Boolean,
    onLoaded: (Boolean) -> Unit,
    onTimeout: () -> Unit,
    onImageHeight: ((Int) -> Unit)?,
    fitViewport: Boolean,
) {
    var aspectRatio by rememberSaveable { mutableFloatStateOf(placeholderRatio) }
    var bitmap by remember(page, widthPixels) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(page) { mutableStateOf(false) }
    var attempts by remember(page) { mutableIntStateOf(0) }
    var retrying by remember(page) { mutableStateOf(false) }
    val reportLoaded by rememberUpdatedState(onLoaded)
    val reportTimeout by rememberUpdatedState(onTimeout)

    DisposableEffect(page, widthPixels) { onDispose { reportLoaded(false) } }
    LaunchedEffect(page, widthPixels, attempts, visible) {
        if (!visible || bitmap != null) return@LaunchedEffect
        failed = false
        retrying = false
        for (attempt in 0..PageRetryDelays.size) {
            try {
                val image = page.load(widthPixels)
                aspectRatio = (image.width.toFloat() / image.height).coerceIn(0.04f, 12f)
                bitmap = image
                reportLoaded(true)
                return@LaunchedEffect
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val timeout = error.isPageTimeout()
                if (timeout) reportTimeout()
                if (timeout && attempt < PageRetryDelays.size) {
                    retrying = true
                    delay(PageRetryDelays[attempt])
                } else {
                    val causes = generateSequence<Throwable>(error) { it.cause }.take(4).toList()
                    val type = causes.joinToString(" / ") { it.javaClass.simpleName }
                    val status = causes.firstNotNullOfOrNull { Regex("code: ([0-9]{3})").find(it.message.orEmpty())?.groupValues?.get(1) }
                    Log.w("JMapp", "Chapter image load failed ($type)" + (status?.let { " HTTP $it" } ?: ""))
                    failed = true
                    return@LaunchedEffect
                }
            }
        }
    }

    val viewport = if (fitViewport) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(aspectRatio)
    Box(
        viewport.background(PageBackground),
        contentAlignment = Alignment.Center,
    ) {
        val image = bitmap
        when {
            image != null -> {
                val measure = if (onImageHeight == null) {
                    Modifier
                } else {
                    val reportHeight by rememberUpdatedState(onImageHeight)
                    DisposableEffect(page) { onDispose { reportHeight(0) } }
                    Modifier.onSizeChanged { reportHeight(it.height) }
                }
                ZoomablePage(image, index, Modifier.fillMaxSize().then(measure))
            }
            failed -> TextButton(onClick = { attempts++ }) {
                Text("第 ${index + 1} 页加载失败 · 重试", color = ReaderInk)
            }
            retrying -> Text("第 ${index + 1} 页正在重试", color = ReaderInk,
                style = MaterialTheme.typography.bodySmall)
            else -> CircularProgressIndicator(Modifier.size(23.dp), color = Color(0xFF9BDCBA), strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun ZoomablePage(image: Bitmap, index: Int, modifier: Modifier) {
    var zoom by remember(image) { mutableFloatStateOf(1f) }
    var pan by remember(image) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    // https://developer.android.com/develop/ui/compose/touch-input/pointer-input/multi-touch
    val transform = rememberTransformableState { scale, movement, _ ->
        val next = (zoom * scale).coerceIn(1f, 3f)
        val moved = pan * (next / zoom) + movement
        val boundX = viewport.width * (next - 1f) / 2f
        val boundY = viewport.height * (next - 1f) / 2f
        pan = Offset(moved.x.coerceIn(-boundX, boundX), moved.y.coerceIn(-boundY, boundY))
        zoom = next
    }
    val zoomed by remember(image) { derivedStateOf { zoom > 1f } }
    Box(modifier.clipToBounds().onSizeChanged { viewport = it }.transformable(transform, canPan = { zoomed })) {
        Image(
            bitmap = remember(image) { image.asImageBitmap() },
            contentDescription = "第 ${index + 1} 页图片",
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                translationX = pan.x
                translationY = pan.y
            },
            contentScale = ContentScale.Fit,
        )
        if (zoomed) {
            Surface(
                onClick = {
                    zoom = 1f
                    pan = Offset.Zero
                },
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                shape = MaterialTheme.shapes.small,
                color = ReaderBackground,
                contentColor = ReaderInk,
            ) {
                Text("复位", Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
            }
        }
    }
}
