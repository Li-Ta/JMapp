
package io.manyu.reader

import android.graphics.Bitmap
import android.app.ActivityManager
import android.os.SystemClock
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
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
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private val ReaderBackground = Color(0xFF121715)
private val PageBackground = Color(0xFF1A221E)
private val ReaderInk = Color(0xFFE5EFE6)
private val PageRetryDelays = longArrayOf(900L, 2_200L)

// The destination survives activity recreation, but its start is the page at chapter entry.
internal fun Screen.Reader.resumePosition(reading: ComicReading): ReadingPosition =
    reading.takeIf { it.comicId == comic.summary.id }?.chapters?.get(chapter.id)?.position ?: start

@Composable
internal fun ReaderScreen(
    destination: Screen.Reader,
    initialPosition: ReadingPosition,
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
    session: ReaderSession,
    incognito: Boolean,
    isLocalFavorite: Boolean,
    onToggleLocalFavorite: () -> Unit,
    onComments: () -> Unit,
    onOpenChapterPicker: () -> Unit,
    onOpenReaderSettings: () -> Unit,
    onChapterAt: (Chapter, ReadingPosition) -> Unit,
    onLoadAdjacent: suspend (Chapter) -> List<MangaPage>,
    onCloseReader: () -> Unit,
    onPrefetchNext: suspend (Chapter, Int) -> Unit,
    onDownloadNext: (Chapter, DownloadTask?) -> Unit,
    downloadState: DownloadsState?,
    immersive: Boolean,
    onToggleImmersive: () -> Unit,
    screenMoves: Flow<Int>,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val store = remember(destination.comic.summary.id) { ReaderToolStore(context, destination.comic.summary.id) }
    val order = remember(destination.comic.chapters) {
        destination.comic.chapters.mapIndexed { i, chapter -> chapter.id to i }.toMap()
    }
    var options by remember(store) { mutableStateOf(store.options()) }
    var trace by remember(store, incognito) { mutableStateOf(if (incognito) ReaderTrace() else store.history()) }
    val connection by (context.applicationContext as ManyuApplication).downloadNetwork.connection.collectAsStateWithLifecycle()
    var lastConnection by remember { mutableStateOf(connection) }
    var recovery by remember { mutableIntStateOf(0) }
    LaunchedEffect(connection) {
        if (lastConnection != connection && connection != DownloadConnection.Unavailable && !destination.offlineOnly) {
            recovery++
            if (state is LoadState.Failed) onRetry()
        }
        lastConnection = connection
    }
    ReaderSessionEffects(session, options.lockRotation, onCloseReader)
    val actions = ReaderActions(onOpenChapterPicker, onOpenReaderSettings, onToggleLocalFavorite, onComments,
        onToggleImmersive, onChapter, onChapterAt, onLoadAdjacent)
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
                val twoPages = mode.isHorizontal && options.twoPages && (maxWidth > maxHeight || maxWidth >= 600.dp)
                val pageWidth = minOf(maxWidth * width.fraction, width.maxDp.dp * if (twoPages) 2 else 1)
                val widthPixels = with(LocalDensity.current) { pageWidth.roundToPx() }.coerceAtLeast(1)
                var latestPosition by remember { mutableStateOf(initialPosition) }
                val start = remember(widthPixels, mode, twoPages) { latestPosition }
                key(widthPixels, mode, twoPages) {
                    ChapterPages(
                        destination = destination,
                        pages = state.data,
                        mode = mode,
                        autoScrollSpeed = autoScrollSpeed,
                        onCycleAutoScrollSpeed = onCycleAutoScrollSpeed,
                        widthPixels = if (twoPages) widthPixels / 2 else widthPixels,
                        twoPages = twoPages,
                        session = session,
                        options = options,
                        onOptions = { options = it; store.update(it) },
                        trace = trace,
                        actions = actions,
                        recovery = recovery,
                        incognito = incognito,
                        favorite = isLocalFavorite,
                        start = start,
                        downloadState = downloadState,
                        saveMessage = saveMessage,
                        onPosition = { reading ->
                            latestPosition = reading.position
                            if (incognito) {
                                destination.temporaryPosition = reading.position
                            } else {
                                val place = ReaderPlace(destination.chapter.id, reading.position)
                                val updated = trace.advance(place, order)
                                if (updated != trace) {
                                    trace = updated
                                    store.save(updated)
                                }
                                onPosition(reading)
                            }
                        },
                        onChapter = onChapter,
                        canPrefetchChapter = canPrefetchChapter,
                        onPrefetchNext = onPrefetchNext,
                        onDownloadNext = onDownloadNext,
                        immersive = immersive,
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
    twoPages: Boolean,
    session: ReaderSession,
    options: ReaderOptions,
    onOptions: (ReaderOptions) -> Unit,
    trace: ReaderTrace,
    actions: ReaderActions,
    recovery: Int,
    incognito: Boolean,
    favorite: Boolean,
    start: ReadingPosition,
    downloadState: DownloadsState?,
    saveMessage: String?,
    onPosition: (ChapterReading) -> Unit,
    onChapter: (Chapter) -> Unit,
    canPrefetchChapter: Boolean,
    onPrefetchNext: suspend (Chapter, Int) -> Unit,
    onDownloadNext: (Chapter, DownloadTask?) -> Unit,
    immersive: Boolean,
    screenMoves: Flow<Int>,
    modifier: Modifier,
) {
    val comic = destination.comic
    val chapterIndex = remember(comic.chapters, destination.chapter.id) {
        comic.chapters.indexOfFirst { it.id == destination.chapter.id }
    }
    val previous = comic.chapters.getOrNull(chapterIndex - 1)
    val next = comic.chapters.getOrNull(chapterIndex + 1)
    val initial = start.onPage(pages.lastIndex)
    val initialOffset = initial.offsetPixels(widthPixels)
    var anchor by remember { mutableStateOf(initial) }
    var pendingJump by remember { mutableStateOf<ReadingPosition?>(null) }
    val pageRatios = remember(pages) { mutableStateMapOf(initial.pageIndex to initial.aspectRatio) }
    // Restore the fractional offset at this width. Saved list pixels may belong to another orientation.
    val scroll = if (mode == ReaderMode.Vertical) remember { LazyListState(initial.pageIndex, initialOffset) } else null
    // https://developer.android.com/develop/ui/compose/layouts/pager
    val perSpread = if (twoPages) 2 else 1
    // The persisted position is a page, not a spread. A saved pager index would be
    // wrong after rotating from single to double pages or leaving private reading.
    val pager = if (mode.isHorizontal) remember {
        PagerState(currentPage = initial.pageIndex / perSpread) { (pages.size + perSpread - 1) / perSpread }
    } else null
    fun spreadPosition() = anchor.inSpread(pager?.currentPage ?: 0, perSpread, pages.lastIndex)
    fun activePage(): Int {
        if (scroll != null) return scroll.firstVisibleItemIndex.coerceIn(pages.indices)
        return spreadPosition().pageIndex
    }
    fun isMoving(): Boolean = scroll?.isScrollInProgress ?: (pager?.isScrollInProgress == true)
    val currentPage by remember(scroll, pager, pages.size) { derivedStateOf { activePage() + 1 } }
    val saveLatest by rememberUpdatedState(onPosition)
    val callbacks by rememberUpdatedState(actions)
    val allowNext by rememberUpdatedState(canPrefetchChapter)
    val prefetchNext by rememberUpdatedState(onPrefetchNext)
    val pageWidth by rememberUpdatedState(widthPixels)
    val density = LocalDensity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val context = LocalContext.current
    val lowRam = LocalOptions.current.flag("ui.lite") ||
        remember { context.getSystemService(ActivityManager::class.java)?.isLowRamDevice == true }
    var lastImageHeight by remember(pages) { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    var showPageJump by rememberSaveable { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var scrubbingPage by remember(pages) { mutableStateOf<Int?>(null) }
    var weakNetwork by remember(pages, recovery) { mutableStateOf(false) }
    var manualRetry by remember { mutableIntStateOf(0) }
    val loaded = remember(pages, widthPixels) { mutableStateMapOf<Int, Boolean>() }
    val viewed = remember(pages) { mutableStateSetOf<Int>() }
    val canLink = scroll != null && options.continuous && next != null &&
        (!destination.offlineOnly || downloadState?.saved?.any {
            it.key == OfflineKey(comic.summary.id, next.id)
        } == true)
    var adjacent by remember(next, canLink) { mutableStateOf<List<MangaPage>>(emptyList()) }
    var adjacentFailed by remember(next, canLink) { mutableStateOf(false) }
    var promoted by remember { mutableStateOf(false) }
    fun chapterReading(): ChapterReading? {
        if (promoted || pendingJump != null || activePage() !in viewed) return null
        if (scroll != null) {
            if (scroll.firstVisibleItemIndex > pages.lastIndex) return null
            if (loaded[scroll.firstVisibleItemIndex] != true) return null
            return scroll.chapterReading(pages.lastIndex, pageWidth, lastImageHeight)
        }
        val index = activePage()
        val finished = pager?.settledPage == pages.lastIndex / perSpread &&
            index / perSpread == pages.lastIndex / perSpread &&
            pageSpread(index / perSpread, pages.size, perSpread, false).all { it in viewed }
        return ChapterReading(spreadPosition(), finished)
    }
    fun saveCurrent() {
        chapterReading()?.let(saveLatest)
    }
    fun moveTo(place: ReaderPlace) {
        val chapter = comic.chapters.firstOrNull { it.id == place.chapterId } ?: return
        session.autoScrolling = false
        saveCurrent()
        if (chapter.id != destination.chapter.id) {
            callbacks.chapterAt(chapter, place.position)
            return
        }
        val target = place.position.onPage(pages.lastIndex)
        anchor = target
        pendingJump = target
        if (target.offsetFraction > 0f) pageRatios[target.pageIndex] = target.aspectRatio
        // Explicit seeks still count if the user immediately exits while the image
        // is loading. Never infer chapter completion from an unloaded destination.
        saveLatest(ChapterReading(target))
        scope.launch {
            try {
                if (scroll != null) {
                    scroll.scrollToItem(target.pageIndex, target.offsetPixels(pageWidth))
                } else if (pager != null) {
                    pager.scrollToPage(target.pageIndex / perSpread)
                }
            } finally {
                if (pendingJump === target) {
                    pendingJump = null
                }
            }
        }
    }
    fun seek(page: Int) {
        moveTo(ReaderPlace(destination.chapter.id, ReadingPosition(page - 1)))
    }
    fun openMenu() {
        session.autoScrolling = false
        saveCurrent()
        showMenu = true
    }
    suspend fun turn(direction: Int) {
        if (direction < 0 && options.forwardOnly) return
        session.autoScrolling = false
        if (scroll != null) {
            val height = scroll.layoutInfo.viewportEndOffset - scroll.layoutInfo.viewportStartOffset
            scroll.animateScrollBy(height * direction.toFloat())
        } else if (pager != null) {
            pager.animateScrollToPage((pager.currentPage + direction).coerceIn(0, pager.pageCount - 1))
        }
    }

    LaunchedEffect(scroll, session.autoScrolling, options.speed, autoScrollSpeed, canLink) {
        if (scroll == null) {
            session.autoScrolling = false
            return@LaunchedEffect
        }
        val speed = if (options.speed == 0) autoScrollSpeed.dpPerSecond else options.speed.toFloat()
        val pxPerStep = with(density) { (speed / 60f).dp.toPx() }
        while (session.autoScrolling) {
            if (!scroll.canScrollForward) {
                if (scroll.layoutInfo.visibleItemsInfo.isEmpty() || canLink && adjacent.isEmpty() && !adjacentFailed) {
                    delay(80L)
                    continue
                }
                session.autoScrolling = false
                break
            }
            scroll.dispatchRawDelta(pxPerStep)
            delay(16L)
        }
    }
    LaunchedEffect(scroll, pager, screenMoves, options.forwardOnly) {
        screenMoves.collectLatest { direction -> turn(direction) }
    }
    if (showMenu) ReaderMenu(
        destination, session, options, onOptions, trace, ::moveTo, mode, autoScrollSpeed, incognito,
        favorite, actions, immersive, downloadState, onRetryImages = { manualRetry++ }, onDismiss = { showMenu = false },
    )
    if (showPageJump) {
        PageJumpDialog(pages.size, onClose = { showPageJump = false }) { page ->
            showPageJump = false
            seek(page)
        }
    }

    // Keep a short tail of the next chapter in the same lazy list. Hand off only once the
    // first visible page is in that chapter, preserving its measured offset and cached manifest.
    LaunchedEffect(scroll, canLink, next, recovery, manualRetry, canPrefetchChapter) {
        if (!canLink || adjacent.isNotEmpty()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow {
                val last = scroll.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
                last >= pages.lastIndex - if (allowNext && !weakNetwork && !lowRam) 1 else 0
            }.first { it }
            if (adjacent.isNotEmpty()) return@repeatOnLifecycle
            adjacentFailed = false
            try {
                adjacent = callbacks.adjacent(next)
                adjacentFailed = adjacent.isEmpty()
                if (allowNext && !lowRam && !weakNetwork) adjacent.firstOrNull()?.preload?.invoke(pageWidth)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                adjacentFailed = adjacent.isEmpty()
            }
        }
    }
    LaunchedEffect(scroll, adjacent, next) {
        if (scroll == null || next == null || adjacent.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            if (scroll.firstVisibleItemIndex < pages.size || isMoving()) null
            else scroll.followingPosition(pages.size, adjacent.lastIndex, pageWidth)
        }.filterNotNull().first().let { target ->
            promoted = true
            if (pages.lastIndex in viewed) saveLatest(ChapterReading(ReadingPosition(pages.lastIndex), finished = true))
            callbacks.chapterAt(next, target)
        }
    }

    var fastReading by remember { mutableStateOf(false) }
    LaunchedEffect(scroll, pager) {
        var lastChange = 0L
        snapshotFlow { activePage() }.collectLatest {
            val now = SystemClock.elapsedRealtime()
            fastReading = lastChange > 0L && now - lastChange < 1_200L
            lastChange = now
            if (fastReading) {
                delay(2_500L)
                fastReading = false
            }
        }
    }
    LaunchedEffect(lifecycle, scroll, pager, pages, widthPixels, next, canLink, recovery, lowRam) {
        val attemptedPages = mutableStateSetOf<Int>()
        var nextAttempted by mutableStateOf(false)
        // https://developer.android.com/develop/ui/compose/side-effects#snapshotFlow
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            snapshotFlow {
                val visible = scroll?.layoutInfo?.visibleItemsInfo
                val lastVisible = visible?.lastOrNull { it.index in pages.indices }?.index
                    ?: pager?.let { ((it.currentPage + 1) * perSpread - 1).coerceAtMost(pages.lastIndex) }
                    ?: activePage()
                val room = Runtime.getRuntime().run {
                    (maxMemory() - totalMemory() + freeMemory()) / (1024L * 1024L)
                }
                val readAhead = readerPrefetchCount(allowNext, weakNetwork, fastReading, room, lowRam)
                val end = minOf(lastVisible + readAhead, pages.lastIndex)
                // Keeping the same candidate lets its request finish while it is still ahead of the viewport.
                val index = (lastVisible + 1..end).firstOrNull { it !in attemptedPages && pages[it].preload != null }
                val chapter = next?.takeIf {
                    index == null && !canLink && readAhead >= 2 && allowNext && !weakNetwork && !nextAttempted &&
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
        var lastSaved = 0L
        var savedIndex = -1
        var finished = false
        snapshotFlow {
            if (isMoving()) null else chapterReading()
        }.filterNotNull().collect {
            val now = SystemClock.elapsedRealtime()
            // Raw auto-scroll deltas arrive every frame. Avoid serializing an entire book on each tick.
            if (!session.autoScrolling || it.finished != finished || it.position.pageIndex != savedIndex || now - lastSaved >= 1_500L) {
                lastSaved = now
                savedIndex = it.position.pageIndex
                finished = it.finished
                saveLatest(it)
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        session.autoScrolling = false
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
            onLoaded = { ratio ->
                if (ratio != null) {
                    pageRatios[index] = ratio
                    loaded[index] = true
                    viewed.add(index)
                } else loaded.remove(index)
            },
            onTimeout = { weakNetwork = true },
            placeholderRatio = pageRatios[index] ?: 0.7f,
            onImageHeight = if (scroll != null && index == pages.lastIndex) {
                { height -> lastImageHeight = height }
            } else null,
            fitViewport = pager != null,
            recovery = recovery + manualRetry,
            crop = options.crop,
            lockZoom = options.lockZoom,
        )
    }
    val navigation: @Composable () -> Unit = {
        ReaderChapterNavigation(comic.summary.id, previous, next, downloadState, ::saveCurrent, onChapter, onDownloadNext)
    }

    Column(modifier) {
        if (!immersive) Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { session.autoScrolling = false; showPageJump = true }) {
                val shown = scrubbingPage ?: currentPage
                val first = (shown - 1) / perSpread * perSpread + 1
                val text = if (twoPages && first < pages.size && scrubbingPage == null) "$first–${first + 1}" else "$shown"
                Text("$text / ${pages.size} 页", color = ReaderInk)
            }
            if (scroll != null) {
                TextButton(onClick = { session.autoScrolling = !session.autoScrolling }) {
                    Text(if (session.autoScrolling) "暂停" else "滚屏", color = Color(0xFF9BDCBA))
                }
                if (session.autoScrolling) {
                    TextButton(onClick = {
                        if (options.speed > 0) onOptions(options.copy(speed = 0)) else onCycleAutoScrollSpeed()
                    }) {
                        Text(if (options.speed > 0) "${options.speed} dp/s" else autoScrollSpeed.title, color = ReaderInk)
                    }
                }
            }
            TextButton(onClick = ::openMenu) { Text(if (incognito) "无痕菜单" else "菜单", color = ReaderInk) }
        }
        if (!immersive) LinearProgressIndicator(
            progress = { (scrubbingPage ?: currentPage).toFloat() / pages.size.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth(),
            color = Color(0xFF9BDCBA),
            trackColor = Color(0xFF284036),
        )
        val directionGuard = remember(mode) { ReaderDirectionGuard(mode) }
        val pageModifier = Modifier.fillMaxSize()
            .then(if (options.forwardOnly) Modifier.nestedScroll(directionGuard) else Modifier)
            .pointerInput(mode, pager, pages.size, options) {
                var lastTap = 0L
                var lastPoint = Offset.Zero
                var lastArea: TapArea? = null
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    session.autoScrolling = false
                    val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                    if (up.id != down.id || (up.position - down.position).getDistance() > viewConfiguration.touchSlop ||
                        up.uptimeMillis - down.uptimeMillis > viewConfiguration.longPressTimeoutMillis
                    ) return@awaitEachGesture
                    val area = readerTapArea(
                        down.position.x / size.width.coerceAtLeast(1),
                        down.position.y / size.height.coerceAtLeast(1),
                    )
                    val command = options.command(area, mode)
                    if (options.doubleTap && (command == TapCommand.Next || command == TapCommand.Previous)) {
                        val confirmed = area == lastArea &&
                            down.uptimeMillis - lastTap in viewConfiguration.doubleTapMinTimeMillis..viewConfiguration.doubleTapTimeoutMillis &&
                            (down.position - lastPoint).getDistance() <= 4 * viewConfiguration.touchSlop
                        lastTap = up.uptimeMillis
                        lastPoint = down.position
                        lastArea = if (confirmed) null else area
                        if (!confirmed) return@awaitEachGesture
                    }
                    when (command) {
                        TapCommand.Menu -> openMenu()
                        TapCommand.Immersive -> callbacks.immersive()
                        TapCommand.Chapters -> callbacks.chapterPicker()
                        TapCommand.Comments -> callbacks.comments()
                        TapCommand.Previous -> scope.launch { turn(-1) }
                        TapCommand.Next -> scope.launch { turn(1) }
                        else -> Unit
                    }
                }
            }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (scroll != null) {
                BoxWithConstraints(pageModifier) {
                    val endRatio = pageRatios[pages.lastIndex] ?: 0.7f
                    val endPageHeight = lastImageHeight.takeIf { it > 0 } ?: (widthPixels / endRatio).roundToInt()
                    val endPageDp = with(LocalDensity.current) { endPageHeight.toDp() }
                    val viewport = maxHeight
                    val footerHeight = (viewport - endPageDp - 3.dp).coerceAtLeast(0.dp)
                    LazyColumn(state = scroll, modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        itemsIndexed(pages, key = { index, _ -> index }, contentType = { _, _ -> "page" }) { index, _ ->
                            val visible by remember(scroll, index) {
                                derivedStateOf { scroll.layoutInfo.visibleItemsInfo.any { it.index == index } }
                            }
                            pageContent(index, visible)
                        }
                        if (adjacent.isNotEmpty()) {
                            itemsIndexed(adjacent, key = { index, _ -> "following-$index" }, contentType = { _, _ -> "page" }) { index, page ->
                                val visible by remember(scroll, index) {
                                    derivedStateOf { scroll.layoutInfo.visibleItemsInfo.any { it.index == pages.size + index } }
                                }
                                ReaderImage(
                                    page, index, widthPixels, 0.7f, visible, onLoaded = {}, onTimeout = { weakNetwork = true },
                                    onImageHeight = null, fitViewport = false, recovery = recovery + manualRetry,
                                    crop = options.crop, lockZoom = options.lockZoom,
                                )
                            }
                            // A one-page following chapter must also be able to reach the top.
                            item(key = "following-end") { Spacer(Modifier.height(viewport)) }
                        } else {
                            item(key = "chapter-navigation", contentType = "navigation") {
                                Column(Modifier.heightIn(min = footerHeight)) {
                                    if (adjacentFailed) TextButton(onClick = { manualRetry++ }) {
                                        Text("衔接失败 · 重试下一章", color = ReaderInk)
                                    }
                                    navigation()
                                }
                            }
                        }
                    }
                }
            } else if (pager != null) {
                HorizontalPager(
                    state = pager,
                    reverseLayout = mode == ReaderMode.HorizontalRtl,
                    modifier = pageModifier,
                    key = { it },
                ) { spread ->
                    val visible by remember(pager, spread) {
                        derivedStateOf { pager.layoutInfo.visiblePagesInfo.any { it.index == spread } }
                    }
                    val indices = pageSpread(spread, pages.size, perSpread, mode == ReaderMode.HorizontalRtl)
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.Center) {
                        for (index in indices) key(index) {
                            val half = if (indices.size > 1) Modifier.weight(1f) else Modifier.fillMaxWidth(1f / perSpread)
                            Box(half.fillMaxHeight()) { pageContent(index, visible) }
                        }
                    }
                }
            }
            if (options.floatingComments && !immersive && scrubbingPage == null) {
                Surface(
                    onClick = { session.autoScrolling = false; actions.comments() },
                    shape = MaterialTheme.shapes.extraLarge, color = Color(0xB5223430),
                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp),
                ) {
                    Text("评论", color = ReaderInk, modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                }
            }
            if (immersive && TapArea.entries.none { options.command(it, mode) == TapCommand.Menu }) {
                TextButton(onClick = ::openMenu, modifier = Modifier.align(Alignment.TopEnd)) { Text("菜单", color = ReaderInk) }
            }
            if (!immersive) (saveMessage ?: "弱网模式".takeIf { weakNetwork })?.let {
                Text(it, color = Color(0xFFFFC8A2), style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.align(Alignment.TopStart).background(ReaderBackground).padding(6.dp))
            }
            scrubbingPage?.let { page ->
                ReaderPreview(pages[page - 1], page, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp))
            }
        }
        if (pager != null && (!immersive || pager.currentPage == pager.pageCount - 1)) navigation()
        if (!immersive && pages.size > 1) {
            ReaderQuickSeekBar(
                currentPage = scrubbingPage ?: currentPage,
                totalPages = pages.size,
                onScrub = { session.autoScrolling = false; scrubbingPage = it },
                onCommit = commit@{
                    val target = scrubbingPage ?: return@commit
                    scrubbingPage = null
                    seek(target)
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
    onCommit: () -> Unit,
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
                onValueChangeFinished = onCommit,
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
private fun LazyListState.followingPosition(count: Int, lastIndex: Int, width: Int): ReadingPosition {
    val page = (firstVisibleItemIndex - count).coerceIn(0, lastIndex)
    val size = layoutInfo.visibleItemsInfo.firstOrNull { it.index == count + page }?.size ?: 0
    if (size <= 0) return ReadingPosition(page)
    return ReadingPosition(
        page,
        (firstVisibleItemScrollOffset.toFloat() / size).coerceIn(0f, 0.999f),
        (width.toFloat() / size).coerceIn(0.04f, 12f),
    )
}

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
    onLoaded: (Float?) -> Unit,
    onTimeout: () -> Unit,
    onImageHeight: ((Int) -> Unit)?,
    fitViewport: Boolean,
    recovery: Int,
    crop: Boolean,
    lockZoom: Boolean,
) {
    var bitmap by remember(page, widthPixels) { mutableStateOf<Bitmap?>(null) }
    var bounds by remember(page, widthPixels, crop) { mutableStateOf<PageBounds?>(null) }
    var cropReady by remember(page, widthPixels, crop) { mutableStateOf(!crop) }
    var failed by remember(page) { mutableStateOf(false) }
    var attempts by remember(page) { mutableIntStateOf(0) }
    var retrying by remember(page) { mutableStateOf(false) }
    val reportLoaded by rememberUpdatedState(onLoaded)
    val reportTimeout by rememberUpdatedState(onTimeout)

    LaunchedEffect(page, widthPixels, attempts, visible, recovery) {
        if (!visible || bitmap != null) {
            return@LaunchedEffect
        }
        failed = false
        retrying = false
        for (attempt in 0..PageRetryDelays.size) {
            try {
                bitmap = page.load(widthPixels)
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
                    Log.w("Manyu", "Chapter image load failed ($type)" + (status?.let { " HTTP $it" } ?: ""))
                    failed = true
                    return@LaunchedEffect
                }
            }
        }
    }

    LaunchedEffect(bitmap, crop) {
        val image = bitmap ?: return@LaunchedEffect
        if (crop) {
            bounds = try {
                image.readerBounds()
            } catch (_: IllegalStateException) {
                null
            }
            cropReady = true
        }
    }
    val image = bitmap.takeIf { cropReady }
    val ratio = (bounds?.let { it.width.toFloat() / it.height }
        ?: image?.let { it.width.toFloat() / it.height } ?: placeholderRatio).coerceIn(0.04f, 12f)
    val viewport = if (fitViewport) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(ratio)
    Box(
        viewport.background(PageBackground),
        contentAlignment = Alignment.Center,
    ) {
        when {
            image != null -> {
                val reportHeight by rememberUpdatedState(onImageHeight)
                DisposableEffect(page) {
                    onDispose {
                        reportLoaded(null)
                        reportHeight?.invoke(0)
                    }
                }
                // Wait for the displayed size, including any crop. A loaded bitmap can
                // otherwise mark the bottom as read while the placeholder is still short.
                val measure = Modifier.onSizeChanged {
                    reportLoaded(ratio)
                    reportHeight?.invoke(it.height)
                }
                ZoomablePage(image, index, bounds, lockZoom, Modifier.fillMaxSize().then(measure))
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
private fun ZoomablePage(image: Bitmap, index: Int, bounds: PageBounds?, lockZoom: Boolean, modifier: Modifier) {
    var zoom by remember(image, lockZoom) { mutableFloatStateOf(1f) }
    var pan by remember(image, lockZoom) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val ratio = (bounds?.width ?: image.width).toFloat() / (bounds?.height ?: image.height)
    fun constrained(translation: Offset, scale: Float): Offset {
        val limitX = panLimit(viewport.width, viewport.height, ratio, scale)
        val limitY = panLimit(viewport.height, viewport.width, 1f / ratio, scale)
        return Offset(translation.x.coerceIn(-limitX, limitX), translation.y.coerceIn(-limitY, limitY))
    }
    // https://developer.android.com/develop/ui/compose/touch-input/pointer-input/multi-touch
    val transform = rememberTransformableState { _, scale, movement, _ ->
        val next = (zoom * scale).coerceIn(1f, 3f)
        val moved = pan * (next / zoom) + movement
        pan = constrained(moved, next)
        zoom = next
    }
    val zoomed by remember(image, lockZoom) { derivedStateOf { zoom > 1f } }
    Box(modifier.clipToBounds().onSizeChanged { viewport = it }.transformable(transform, canPan = { zoomed }, enabled = !lockZoom)) {
        Image(
            painter = remember(image, bounds) {
                if (bounds == null) BitmapPainter(image.asImageBitmap())
                else BitmapPainter(image.asImageBitmap(), IntOffset(bounds.x, bounds.y), IntSize(bounds.width, bounds.height))
            },
            contentDescription = "第 ${index + 1} 页图片",
            modifier = Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom
                scaleY = zoom
                val translation = constrained(pan, zoom)
                translationX = translation.x
                translationY = translation.y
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
