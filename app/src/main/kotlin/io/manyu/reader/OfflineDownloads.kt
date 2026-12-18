package io.manyu.reader

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.provider.DocumentsContract
import android.util.AtomicFile
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.ceil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class OfflineKey(val comicId: String, val chapterId: String)

internal data class DownloadLocation(val path: String, val tree: Uri? = null, val available: Boolean = true) {
    val canVerifyOffline get() = tree == null || tree.isLocalDownloadTree()
}

internal sealed interface OfflineChapterFolder {
    val tree: Uri?
    val bookPath: String

    data class Private(val directory: File) : OfflineChapterFolder {
        override val tree: Uri? = null
        override val bookPath: String get() = directory.parentFile?.absolutePath ?: directory.absolutePath
    }

    data class Shared(
        override val tree: Uri,
        override val bookPath: String,
        val directory: Uri,
        val pages: List<Uri?>,
        val pageNames: List<String> = emptyList(),
        val manifest: Uri? = null,
    ) : OfflineChapterFolder
}

internal data class OfflineChapter(
    val comic: ComicDetail,
    val chapter: Chapter,
    val pageCount: Int,
    val bytes: Long,
    val folder: OfflineChapterFolder,
    val savedAt: Long,
    val storageBytes: Long = bytes,
    val pageKeys: List<String> = emptyList(),
    val checksums: List<String> = emptyList(),
    val quality: DownloadQuality = DownloadQuality.Original,
) {
    val key get() = OfflineKey(comic.summary.id, chapter.id)
}

internal class OfflineComic(comic: ComicDetail, entries: List<OfflineChapter>) {
    // Restored tasks and old library entries can each contain only their own
    // chapter. Resolve a single numbering for both the reader and the archive.
    private val catalog = entries.maxByOrNull { it.comic.chapters.size }?.comic?.chapters
        ?.takeIf { it.size > comic.chapters.size } ?: comic.chapters
    val comic = comic.copy(chapters = (catalog + entries.map { it.chapter }).distinctBy(Chapter::id))
    private val chapterNumbers = this.comic.chapters.mapIndexed { index, chapter -> chapter.id to index + 1 }.toMap()
    val chapters = entries.distinctBy { it.chapter.id }.sortedBy(::chapterNumber)

    fun chapterNumber(entry: OfflineChapter): Int =
        chapterNumbers.getValue(entry.chapter.id)

    fun unreadCount(reading: ComicReading): Int = chapters.count { reading.chapters[it.chapter.id]?.finished != true }

    fun resumeChapter(reading: ComicReading): OfflineChapter? {
        if (reading.bookmark()?.mark?.rereading == true) {
            chapters.firstOrNull { it.chapter.id == reading.lastChapterId }?.let { return it }
        }
        val unread = chapters.filter { reading.chapters[it.chapter.id]?.finished != true }
        val last = reading.lastChapterId ?: return unread.firstOrNull()
        unread.firstOrNull { it.chapter.id == last }?.let { return it }
        val lastNumber = chapterNumbers[last] ?: chapters.firstOrNull { it.chapter.id == last }?.let(::chapterNumber)
        return unread.firstOrNull { lastNumber == null || chapterNumber(it) > lastNumber } ?: unread.firstOrNull()
    }
}

internal enum class OfflineLibraryOrder(val title: String) {
    Title("书名"), Downloaded("最近下载"), Read("最近阅读"),
}

internal data class OfflineLibraryFilter(val query: String = "", val unreadOnly: Boolean = false) {
    fun apply(books: List<OfflineComic>, reading: Map<String, ComicReading>): List<OfflineComic> {
        val text = query.trim()
        if (text.isEmpty() && !unreadOnly) return books
        val id = if (text.startsWith("JM", ignoreCase = true)) text.drop(2).trim() else text
        return books.filter { book ->
            val comic = book.comic.summary
            (comic.title.contains(text, ignoreCase = true) || comic.author.contains(text, ignoreCase = true) ||
                id.isNotEmpty() && comic.id.contains(id)) &&
                (!unreadOnly || book.unreadCount(reading[comic.id] ?: ComicReading(comic.id)) > 0)
        }
    }
}

internal fun List<OfflineChapter>.groupByComic(): List<OfflineComic> =
    // Prefer the latest metadata while merging chapters from older catalogs.
    groupBy { it.key.comicId }.values
        .map { entries -> OfflineComic(entries.first().comic, entries) }
        .sortedWith(compareBy<OfflineComic> { it.comic.summary.title.lowercase() }.thenBy { it.comic.summary.id })

internal data class DownloadTask(
    val comic: ComicDetail,
    val chapter: Chapter,
    val location: DownloadLocation,
    val pagesDone: Int = 0,
    val pageCount: Int = 0,
    val error: String? = null,
    val failureType: DownloadFailureType? = null,
    val requiredFreeBytes: Long = 0,
    val paused: Boolean = false,
    val allowMobile: Boolean = false,
    val repair: OfflineRepairTarget? = null,
    val bytesDone: Long = 0L,
    val wifiOnly: Boolean = false,
    val retries: Int = 0,
    val quality: DownloadQuality = DownloadQuality.Original,
) {
    val key get() = OfflineKey(comic.summary.id, chapter.id)
    val waitingForSpace get() = requiredFreeBytes > 0
    val runnable get() = !paused && error == null && !waitingForSpace
    val estimatedRemainingBytes: Long? get() =
        if (pagesDone > 0 && bytesDone > 0 && pageCount > pagesDone) {
            ceil(bytesDone.toDouble() / pagesDone * (pageCount - pagesDone)).toLong()
        } else null
}

internal data class ChapterDownloadRequest(
    val comic: ComicDetail,
    val chapterIds: Set<String>,
    val wifiOnly: Boolean = false,
    val quality: DownloadQuality = DownloadQuality.Original,
)

internal enum class DownloadOutcome { Completed, Failed, StorageBlocked }

internal enum class DownloadTransfer { Copy, Move }

internal data class DownloadTransferProgress(val type: DownloadTransfer, val processed: Int, val total: Int)
internal data class DownloadSpeed(val bytesPerSecond: Long, val remainingSeconds: Long? = null)

private class DownloadMeter {
    private val received = AtomicLong()
    private var previousBytes = 0L
    private val recentRates = ArrayDeque<Long>()
    // https://developer.android.com/reference/android/os/SystemClock#elapsedRealtime()
    private var sampledAt = SystemClock.elapsedRealtime()

    fun receive(bytes: Long) {
        received.addAndGet(bytes)
    }

    fun sample(task: DownloadTask?): DownloadSpeed? {
        val current = received.get()
        val now = SystemClock.elapsedRealtime()
        val rate = (current - previousBytes) * 1_000L / (now - sampledAt).coerceAtLeast(1L)
        sampledAt = now
        previousBytes = current
        if (rate == 0L) recentRates.clear() else {
            recentRates.addLast(rate)
            if (recentRates.size > 4) recentRates.removeFirst()
        }
        if (task == null || task.pageCount == 0 || task.pagesDone >= task.pageCount) return null
        val speed = recentRates.average().takeUnless(Double::isNaN)?.toLong() ?: 0L
        val seconds = task.estimatedRemainingBytes?.takeIf {
            task.quality == DownloadQuality.Original && speed > 0 && recentRates.size >= 2
        }?.let {
            ceil(it.toDouble() / speed).toLong().coerceAtLeast(1L)
        }
        return DownloadSpeed(speed, seconds)
    }
}

internal data class DownloadCleanup(val copies: List<OfflineChapter>) {
    val chapters: Int get() = copies.distinctBy(OfflineChapter::key).size
    val bytes: Long get() = copies.sumOf(OfflineChapter::storageBytes)
}

internal data class DownloadsState(
    val location: DownloadLocation,
    val remainingBytes: Long? = null,
    val saved: List<OfflineChapter> = emptyList(),
    val copies: List<OfflineChapter> = emptyList(),
    val tasks: List<DownloadTask> = emptyList(),
    val queueRevision: Long = 0,
    val active: OfflineKey? = null,
    val speed: DownloadSpeed? = null,
    val wifiOnly: Boolean = false,
    val connection: DownloadConnection = DownloadConnection.Unavailable,
    val loading: Boolean = true,
    val libraryVerified: Boolean = false,
    val scanning: Boolean = false,
    val inspecting: OfflineInspection? = null,
    val exporting: CbzExport? = null,
    val cancelling: Boolean = false,
    val changingLocation: Boolean = false,
    val cleaning: Boolean = false,
    val transfer: DownloadTransferProgress? = null,
    val copyable: Int = 0,
    val movable: Int = 0,
    val missingLocations: Int = 0,
    val message: String? = null,
    val queueLoadFailed: Boolean = false,
) {
    val editingFiles: Boolean get() = !libraryVerified || cleaning || transfer != null || changingLocation || exporting != null
    val hasRunnable: Boolean get() = libraryVerified && !cancelling && tasks.any(DownloadTask::runnable)

    fun requiresWifi(task: DownloadTask) = (wifiOnly || task.wifiOnly) && !task.allowMobile
    fun waitReason(task: DownloadTask) = connection.waitReason(requiresWifi(task))
    fun canDownload(task: DownloadTask) = task.runnable && waitReason(task) == null
}

// Completed downloads use persistent app storage, separate from the image cache.
// https://developer.android.com/training/data-storage/app-specific#internal-access
internal class OfflineDownloads(
    context: Context,
    private val source: JmComicSource,
    private val scope: CoroutineScope,
    private val network: DownloadNetwork,
) {
    private val root = File(context.filesDir, "offline-chapters")
    private val resolver = context.contentResolver
    private val privateLocation = DownloadLocation(root.absolutePath)
    private val storage = DownloadStorage(context)
    private val disk = OfflineChapterFiles(root, storage)
    private val shared = SharedOfflineChapters(context.contentResolver)
    private val preferences = LibraryPreferences(context)
    private val extras = context.extras
    private val queue = DownloadQueueStore(File(context.filesDir, "download-queue"))
    private val index = OfflineLibraryIndex(File(context.filesDir, "offline-library.json"), root)
    private val indexChanges = Channel<OfflineLibrarySnapshot>(Channel.CONFLATED)
    private val power = context.getSystemService(PowerManager::class.java)
    private val files = Mutex()
    private val queueLock = Mutex()
    private val runner = Mutex()
    private val _state = MutableStateFlow(DownloadsState(location = privateLocation, connection = network.connection.value))
    val state = _state.asStateFlow()
    @Volatile private var entries = emptyList<OfflineChapter>()
    private var activeWork: Job? = null
    private var refreshJob: Job? = null
    private var inspectionJob: Job? = null

    init {
        scope.launch {
            for (snapshot in indexChanges) {
                try {
                    index.save(snapshot)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // A failed cache write can be recovered by rebuilding from the chapter manifests.
                }
            }
        }
        scope.launch {
            network.connection.collect { connection ->
                _state.update { it.copy(connection = connection) }
                stopBlockedTransfer()
            }
        }
        refreshJob = scope.launch {
            _state.update { it.copy(scanning = true) }
            try {
                loadQueue()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.update { it.copy(queueLoadFailed = true, message = "暂时无法读取原下载队列") }
            } finally {
                try {
                    val locations = preferences.downloadLocations()
                    val snapshot = try {
                        index.load(locations.known, locations.selected, privateLocation)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    if (snapshot != null) {
                        entries = snapshot.chapters
                        publish(snapshot.location, verified = false)
                    }
                    files.withLock { reload(organizeLegacy = true) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    _state.update { it.copy(loading = false, message = "暂时无法读取离线下载") }
                } finally {
                    _state.update { it.copy(scanning = false) }
                }
            }
        }
    }

    private suspend fun loadQueue() {
        val wifiOnly = preferences.downloadWifiOnly.first()
        _state.update { it.copy(wifiOnly = wifiOnly) }
        val tasks = queue.load()
        _state.update { it.copy(tasks = tasks, queueLoadFailed = false) }
    }

    fun refresh(organizeLegacy: Boolean = false) {
        val current = _state.value
        if (refreshJob?.isActive == true || current.cleaning || current.transfer != null || current.changingLocation) return
        refreshJob = scope.launch {
            _state.update { it.copy(scanning = true) }
            try {
                files.withLock { reload(organizeLegacy) }
                if (_state.value.queueLoadFailed) {
                    queueLock.withLock {
                        if (_state.value.queueLoadFailed) loadQueue()
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                reportWorkerIssue(if (_state.value.queueLoadFailed) "暂时无法读取原下载队列" else "暂时无法扫描下载目录")
            } finally {
                _state.update { it.copy(scanning = false) }
            }
        }
    }

    fun selectLocation(tree: Uri?) {
        if (_state.value.editingFiles) return
        _state.update { it.copy(changingLocation = true, message = null) }
        scope.launch {
            try {
                state.first { !it.loading }
                if (tree != null) shared.authorize(tree)
                files.withLock {
                    preferences.selectDownloadLocation(tree)
                    reload()
                }
                _state.update { it.copy(message = "已更新新下载的存放位置") }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val detail = (error as? SourceException)?.message ?: "无法使用这个文件夹，请重新选择"
                _state.update { it.copy(message = detail) }
            } finally {
                _state.update { it.copy(changingLocation = false) }
            }
        }
    }

    fun reauthorizeLocation(expected: Uri, selected: Uri) {
        if (expected != selected) {
            reportWorkerIssue("请选择任务原来使用的文件夹，才能从已下载的页继续")
            return
        }
        if (_state.value.editingFiles) return
        _state.update { it.copy(changingLocation = true, message = null) }
        scope.launch {
            try {
                shared.authorize(expected)
                files.withLock { reload() }
                editQueue { tasks ->
                    tasks.map { task ->
                        if (task.location.tree == expected && task.failureType == DownloadFailureType.Location) {
                            task.copy(error = null, failureType = null)
                        } else task
                    }
                }
                reportWorkerIssue("已重新授权，可以继续下载")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                reportWorkerIssue("暂时无法重新授权，请确认原文件夹可以写入")
            } finally {
                _state.update { it.copy(changingLocation = false) }
            }
        }
    }

    suspend fun enqueue(requests: List<ChapterDownloadRequest>): Int = addTasks(requests, paused = false)

    suspend fun restoreTasks(requests: List<ChapterDownloadRequest>): Int = addTasks(requests, paused = true)

    private suspend fun addTasks(requests: List<ChapterDownloadRequest>, paused: Boolean): Int {
        awaitVerifiedLibrary()
        var added = 0
        editQueue { tasks ->
            val snapshot = _state.value
            if (snapshot.cancelling) return@editQueue tasks
            if (!snapshot.location.available) {
                throw SourceException("新下载的存放位置无法访问，请在离线下载中重新选择")
            }
            val occupied = snapshot.saved.mapTo(mutableSetOf(), OfflineChapter::key)
            tasks.mapTo(occupied, DownloadTask::key)
            val required = tasks.filter { it.location.tree == snapshot.location.tree }
                .maxOfOrNull(DownloadTask::requiredFreeBytes) ?: 0
            // Restores preserve interleaved task order with one selection per
            // request. Index each shared catalog once rather than once per task.
            val catalogs = java.util.IdentityHashMap<ComicDetail, Map<String, Chapter>>()
            val additional = requests.filterNot { it.comic.needsPurchase }.flatMap { request ->
                val selected = if (paused && request.chapterIds.size == 1) {
                    val byId = catalogs.getOrPut(request.comic) { request.comic.chapters.associateBy(Chapter::id) }
                    listOfNotNull(byId[request.chapterIds.single()])
                } else request.comic.chapters.filter { it.id in request.chapterIds }
                selected
                    .filter { occupied.add(OfflineKey(request.comic.summary.id, it.id)) }
                    .map { DownloadTask(request.comic, it, snapshot.location, requiredFreeBytes = required,
                        paused = paused, wifiOnly = request.wifiOnly, quality = request.quality) }
            }
            added = additional.size
            tasks + additional
        }
        return added
    }

    private suspend fun awaitVerifiedLibrary() {
        val current = state.first { !it.loading && !it.cancelling && (it.libraryVerified || !it.scanning) }
        if (!current.libraryVerified) throw SourceException("请在离线下载中重新扫描目录")
    }

    fun exportCbz(comicId: String, target: Uri) {
        val state = _state.value
        if (state.editingFiles) return reportWorkerIssue("离线文件正在更新，请稍后重试导出")
        val book = state.saved.filter { it.key.comicId == comicId }.groupByComic().singleOrNull()
            ?: return reportWorkerIssue("没有可导出的已下载章节")
        val progress = CbzExport(comicId, 0, book.chapters.sumOf { it.pageCount })
        _state.update { it.copy(exporting = progress, message = null) }
        scope.launch {
            try {
                files.withLock {
                    withContext(Dispatchers.IO) {
                        shared.checkExportDestination(target, entries)
                        book.writeCbz({ resolver.openOutputStream(target, "wt") ?: throw DownloadAccessException() }, ::readPage) { done ->
                            _state.update { current -> current.copy(exporting = progress.copy(done = done)) }
                        }
                    }
                }
                reportWorkerIssue("已导出 CBZ，共 ${book.chapters.size} 章、${progress.total} 页")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val reason = when {
                    e.isDownloadStorageFull() -> "目标位置空间不足"
                    e is SourceException -> e.sourceMessage()
                    else -> "请检查下载完整性和保存位置"
                }
                reportWorkerIssue("CBZ 导出未完成，$reason。请勿使用未完成的文件")
            } finally {
                _state.update { it.copy(exporting = null) }
            }
        }
    }

    fun inspectComic(comicId: String) {
        val snapshot = _state.value
        if (inspectionJob?.isActive == true || snapshot.editingFiles) return
        val candidates = snapshot.saved.filter { it.key.comicId == comicId }
        if (candidates.isEmpty()) return
        val started = OfflineInspection(comicId, total = candidates.size)
        _state.update { it.copy(inspecting = started) }
        inspectionJob = scope.launch {
            var result = started
            for ((index, saved) in candidates.withIndex()) {
                ensureActive()
                try {
                    val issue = files.withLock {
                        withContext(Dispatchers.IO) {
                            val chapter = reopen(saved) ?: throw DownloadAccessException()
                            val failures = mutableListOf<Int>()
                            for (page in 0 until chapter.pageCount) {
                                ensureActive()
                                if (!pageIsReadable(chapter, page)) failures.add(page)
                            }
                            failures.takeIf { it.isNotEmpty() }?.let { OfflineRepairIssue(chapter, it) }
                        }
                    }
                    if (issue != null) result = result.copy(issues = result.issues + issue)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    result = result.copy(inaccessible = result.inaccessible + saved.chapter.title)
                }
                result = result.copy(scanned = index + 1, checking = index < candidates.lastIndex)
                _state.update { it.copy(inspecting = result) }
            }
        }
    }

    suspend fun enqueueRepairs(issues: List<OfflineRepairIssue>): Int {
        awaitVerifiedLibrary()
        var added = 0
        editQueue { tasks ->
            if (_state.value.cancelling) return@editQueue tasks
            val occupied = tasks.mapTo(mutableSetOf(), DownloadTask::key)
            val repairs = issues.mapNotNull { issue ->
                val chapter = issue.chapter
                val pages = issue.damaged.filter { it in 0 until chapter.pageCount }.distinct().sorted()
                if (pages.isEmpty() || chapter.comic.needsPurchase || !occupied.add(chapter.key)) return@mapNotNull null
                val tree = chapter.folder.tree
                val required = tasks.filter { it.location.tree == tree }.maxOfOrNull(DownloadTask::requiredFreeBytes) ?: 0
                DownloadTask(
                    chapter.comic, chapter.chapter, DownloadLocation(chapter.folder.bookPath, tree),
                    pageCount = pages.size, requiredFreeBytes = required,
                    repair = OfflineRepairTarget(chapter.folder.identity().second, chapter.pageCount, pages),
                    quality = chapter.quality,
                )
            }
            added = repairs.sumOf { it.pageCount }
            tasks + repairs
        }
        return added
    }

    fun setWifiOnly(enabled: Boolean) = changeQueue {
        preferences.setDownloadWifiOnly(enabled)
        _state.update { it.copy(wifiOnly = enabled) }
        stopBlockedTransfer()
    }

    fun allowMobile(keys: Set<OfflineKey>) = changeQueue {
        if (!_state.value.cancelling) {
            editQueue { tasks -> tasks.map { if (it.key in keys && it.runnable) it.copy(allowMobile = true) else it } }
        }
    }

    fun prioritize(task: DownloadTask) = prioritizeMatching { it.key == task.key }

    fun prioritizeComic(comicId: String) = prioritizeMatching { it.key.comicId == comicId }

    fun reorder(keys: List<OfflineKey>) = changeQueue {
        if (_state.value.cancelling) return@changeQueue
        val changed = editQueue { tasks -> tasks.inDownloadOrder(keys) }
        val state = _state.value
        if (changed && state.tasks.firstOrNull(state::canDownload)?.key != state.active) activeWork?.cancel()
    }

    private fun prioritizeMatching(matches: (DownloadTask) -> Boolean) = changeQueue {
        if (_state.value.cancelling) return@changeQueue
        val reordered = editQueue { tasks ->
            val (priority, others) = tasks.partition { it.runnable && matches(it) }
            priority + others
        }
        val current = _state.value
        val next = current.tasks.firstOrNull(current::canDownload)
        // The interrupted chapter keeps its queue entry and saved pages.
        if (reordered && next != null && matches(next) && current.active != next.key) activeWork?.cancel()
    }

    private fun stopBlockedTransfer() {
        val current = _state.value
        val task = current.tasks.firstOrNull { it.key == current.active } ?: return
        if (current.waitReason(task) != null) activeWork?.cancel()
    }

    fun resume(task: DownloadTask) {
        if (task.waitingForSpace && !task.paused && task.error == null) recheckSpace(task.location)
        else resumeMatching { it.key == task.key && (it.paused || it.error != null) }
    }

    fun resumeAll() = resumeMatching { it.paused && it.error == null }

    fun resumeComic(comicId: String) = resumeMatching { it.key.comicId == comicId && it.paused && it.error == null }

    fun retryNetworkFailures() = resumeMatching { it.failureType == DownloadFailureType.Network }

    private fun resumeMatching(matches: (DownloadTask) -> Boolean) = changeQueue {
        if (!_state.value.cancelling) {
            editQueue { tasks ->
                tasks.map { if (matches(it)) it.copy(paused = false, error = null, failureType = null, retries = 0) else it }
            }
        }
    }

    fun pause(task: DownloadTask) = pauseMatching { it.key == task.key }

    fun pauseAll() = pauseMatching { true }

    fun pauseComic(comicId: String) = pauseMatching { it.key.comicId == comicId }

    private fun pauseMatching(matches: (DownloadTask) -> Boolean) = changeQueue {
        if (!_state.value.cancelling) {
            editQueue { tasks ->
                tasks.map { if (!it.paused && it.error == null && matches(it)) it.copy(paused = true) else it }
            }
            val active = _state.value
            if (active.tasks.any { it.key == active.active && it.paused && matches(it) }) activeWork?.cancel()
        }
    }

    fun recheckSpace(location: DownloadLocation? = null) = changeQueue {
        val explicit = location != null
        val targets = _state.value.tasks.filter { it.waitingForSpace && (location == null || it.location.tree == location.tree) }
            .distinctBy { it.location.tree }
        val available = withContext(Dispatchers.IO) {
            targets.associate { it.location.tree to storage.availableBytes(it.location, it.requiredFreeBytes) }
        }
        val released = editQueue { tasks ->
            tasks.map { task ->
                val tree = task.location.tree
                if (!task.waitingForSpace || tree !in available) return@map task
                val free = available[tree]
                if ((free == null && explicit) || (free != null && free >= task.requiredFreeBytes)) {
                    task.copy(requiredFreeBytes = 0)
                } else task
            }
        }
        refreshRemainingSpace()
        if (targets.isNotEmpty()) {
            if (released) reportWorkerIssue("已恢复空间暂停的下载任务")
            else if (explicit) reportWorkerIssue("存放位置的空间仍不足")
        }
    }

    fun discard(task: DownloadTask) = discardMatching { it.key == task.key && !it.runnable }

    fun cancelPending() = discardMatching { it.error == null }

    private fun discardMatching(matches: (DownloadTask) -> Boolean) {
        if (_state.value.cancelling) return
        _state.update { it.copy(cancelling = true) }
        changeQueue {
            try {
                var targets = emptyList<DownloadTask>()
                editQueue { tasks ->
                    targets = tasks.filter(matches)
                    tasks.map { if (it in targets) it.copy(paused = true) else it }
                }
                if (targets.any { it.key == _state.value.active }) {
                    activeWork?.let {
                        it.cancel()
                        it.join()
                    }
                }
                val removed = files.withLock {
                    val done = mutableSetOf<OfflineKey>()
                    for (task in targets) {
                        try {
                            discardStage(task)
                            done.add(task.key)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            // Keep the task and its checkpoint visible so cleanup can be retried.
                        }
                    }
                    reload()
                    done
                }
                editQueue { it.filterNot { task -> task.key in removed } }
                if (targets.isNotEmpty()) _state.update {
                    it.copy(message = if (removed.size == targets.size) "已清理未完成的下载"
                    else "部分下载暂未清理，请检查存放位置后重试")
                }
            } finally {
                _state.update { it.copy(cancelling = false) }
            }
        }
    }

    private suspend fun discardStage(task: DownloadTask) {
        if (task.repair != null) return
        if (task.location.tree == null) disk.discardStage(task.key) else shared.discardStage(task)
        queue.checkpoint(task).clear()
    }

    private fun changeQueue(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.update { it.copy(message = "无法更新下载队列，请检查手机存储空间后重试") }
            }
        }
    }

    private suspend fun editQueue(
        keepSpaceHoldIfDiskFull: Boolean = false,
        change: (List<DownloadTask>) -> List<DownloadTask>,
    ): Boolean = queueLock.withLock {
        // A transient storage failure must not turn an unreadable queue into an
        // empty one that the next automatic download silently overwrites.
        if (_state.value.queueLoadFailed) {
            try {
                loadQueue()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                throw SourceException("暂时无法读取原下载队列，请先重新扫描", error)
            }
        }
        val previous = _state.value.tasks
        val next = change(previous)
        if (next == previous) return@withLock false
        withContext(NonCancellable) {
            var persisted = false
            try {
                queue.save(next)
                persisted = true
            } catch (error: Exception) {
                if (!keepSpaceHoldIfDiskFull || !error.isDownloadStorageFull()) throw error
                // Keep the queue stopped even if Android cannot persist settings until space is freed.
            }
            _state.update { state ->
                val progress = state.tasks.associateBy(DownloadTask::key)
                val tasks = next.map { task ->
                    val latest = progress[task.key]
                    if (latest == null) task else task.copy(pagesDone = latest.pagesDone, pageCount = latest.pageCount,
                        bytesDone = latest.bytesDone, retries = if (latest.runnable) latest.retries else task.retries)
                }
                state.copy(tasks = tasks, queueRevision = state.queueRevision + 1,
                    queueLoadFailed = state.queueLoadFailed && !persisted)
            }
        }
        true
    }

    fun remove(chapter: OfflineChapter) {
        if (_state.value.editingFiles) return
        scope.launch {
            files.withLock {
                try {
                    when (val folder = chapter.folder) {
                        is OfflineChapterFolder.Private -> withContext(Dispatchers.IO) {
                            disk.removeVerified(chapter, allowMissingPages = true)
                        }
                        is OfflineChapterFolder.Shared -> shared.remove(folder, chapter.key)
                    }
                    reload()
                    val otherCopy = _state.value.saved.any { it.key == chapter.key }
                    _state.update { it.copy(message = if (otherCopy) "已清理这一份，其他位置仍有此章" else null) }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    _state.update { it.copy(message = "暂时无法清理这个章节") }
                }
            }
        }
    }

    fun clean(plan: DownloadCleanup) {
        if (plan.copies.isEmpty() || _state.value.editingFiles) return
        _state.update { it.copy(cleaning = true, message = null) }
        scope.launch {
            try {
                files.withLock {
                    reload()
                    val available = entries.associateBy { it.folder.identity() }
                    var removed = 0
                    for (copy in plan.copies) {
                        val entry = available[copy.folder.identity()] ?: continue
                        if (entry != copy) continue
                        try {
                            removeManagedChapter(entry)
                            removed++
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            // Continue with the other confirmed downloads.
                        }
                    }
                    reload()
                    val skipped = plan.copies.size - removed
                    _state.update {
                        it.copy(message = if (skipped == 0) "已清理 $removed 份下载"
                            else "已清理 $removed 份下载，$skipped 份未清理")
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.update { it.copy(message = "暂时无法完成清理") }
            } finally {
                _state.update { it.copy(cleaning = false) }
            }
        }
    }

    fun transferExisting(type: DownloadTransfer) {
        val current = _state.value
        val total = if (type == DownloadTransfer.Move) current.movable else current.copyable
        if (!current.location.available || total == 0 || current.editingFiles) return
        if (type == DownloadTransfer.Move && !current.location.canVerifyOffline) return
        _state.update { it.copy(transfer = DownloadTransferProgress(type, 0, total), message = null) }
        scope.launch {
            try {
                files.withLock {
                    reload()
                    val target = _state.value.location
                    if (target.available && target.tree == current.location.tree) transferTo(target, type)
                    else _state.update { it.copy(message = "当前存放位置无法访问，请重新选择") }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                _state.update { it.copy(message = "未能完成转移，可重新打开离线下载后检查") }
            } finally {
                _state.update { it.copy(transfer = null) }
            }
        }
    }

    suspend fun savedComic(id: String): ComicDetail? {
        val saved = state.first { !it.loading }.saved.filter { it.key.comicId == id }
        return saved.firstOrNull()?.let { OfflineComic(it.comic, saved).comic }
    }

    suspend fun pages(key: OfflineKey): List<MangaPage>? {
        val chapter = state.first { !it.loading }.saved.firstOrNull { it.key == key } ?: return null
        return List(chapter.pageCount) { index ->
            MangaPage { width ->
                withContext(Dispatchers.IO) {
                    val current = state.value.saved.firstOrNull { it.key == key && it.pageCount == chapter.pageCount }
                    val preferred = current ?: chapter
                    val copies = entries.asSequence().filter { it.key == key && it.pageCount == chapter.pageCount }
                    var lastFailure: Exception? = null
                    for (candidate in (sequenceOf(preferred) + copies).distinctBy { it.folder.identity() }) {
                        try {
                            return@withContext decodePage(readPage(candidate, index), width)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            lastFailure = error
                        }
                    }
                    throw lastFailure ?: SourceException("无法读取离线图片")
                }
            }
        }
    }

    private suspend fun readPage(chapter: OfflineChapter, index: Int): ByteArray = when (val folder = chapter.folder) {
        is OfflineChapterFolder.Private -> disk.readPage(folder, index)
        is OfflineChapterFolder.Shared -> shared.readPage(folder, index)
    }

    private suspend fun pageIsReadable(chapter: OfflineChapter, page: Int): Boolean = try {
        val data = readPage(chapter, page)
        chapter.verifyChecksum(page, data)
        verifyOfflineImage(data)
        true
    } catch (error: CancellationException) {
        throw error
    } catch (error: DownloadAccessException) {
        throw error
    } catch (error: SecurityException) {
        throw error
    } catch (_: Exception) {
        false
    }

    private suspend fun reload(organizeLegacy: Boolean = false) {
        val locations = preferences.downloadLocations()
        val deviceChapters = disk.scan(organizeLegacy)
        val other = locations.known.associateWith { shared.scan(it, cleanPartial = organizeLegacy) }
        val destination = other[locations.selected]?.location ?: privateLocation
        entries = deviceChapters + other.values.flatMap(SharedOfflineLibrary::chapters)
        publish(destination, other.values.count { !it.location.available })
        refreshRemainingSpace()
    }

    private suspend fun refreshRemainingSpace() {
        val location = _state.value.location
        val bytes = if (location.available) withContext(Dispatchers.IO) { storage.availableBytes(location) } else null
        _state.update { if (it.location == location) it.copy(remainingBytes = bytes) else it }
    }

    private fun publish(
        location: DownloadLocation,
        missingLocations: Int = _state.value.missingLocations,
        verified: Boolean = true,
    ) {
        val atDestination = destinationChapters(location)
        val saved = entries.sortedWith(compareByDescending<OfflineChapter> { it.folder.tree == location.tree }
            .thenByDescending(OfflineChapter::savedAt))
            .distinctBy(OfflineChapter::key)
            .sortedByDescending(OfflineChapter::savedAt)
        _state.update {
            it.copy(
                saved = saved, copies = entries.distinctBy { entry -> entry.folder.identity() },
                location = location, loading = false, libraryVerified = verified, missingLocations = missingLocations,
                remainingBytes = it.remainingBytes.takeIf { _ -> it.location == location },
                copyable = saved.count { chapter -> chapter.key !in atDestination },
                movable = otherChapters(location, atDestination).size,
            )
        }
        if (verified) indexChanges.trySend(OfflineLibrarySnapshot(location, entries))
    }

    private fun add(entry: OfflineChapter) {
        entries = listOf(entry) + entries.filterNot { it.folder.identity() == entry.folder.identity() }
        publish(_state.value.location)
    }

    private fun destinationChapters(location: DownloadLocation): Map<OfflineKey, OfflineChapter> =
        entries.filter { it.folder.tree == location.tree }.sortedByDescending(OfflineChapter::savedAt)
            .distinctBy(OfflineChapter::key).associateBy(OfflineChapter::key)

    private fun otherChapters(location: DownloadLocation, destination: Map<OfflineKey, OfflineChapter>) =
        entries.filter { entry ->
            entry.folder.tree != location.tree && entry.folder.identity() != destination[entry.key]?.folder?.identity()
        }.distinctBy { it.folder.identity() }.groupBy(OfflineChapter::key)

    private suspend fun transferTo(location: DownloadLocation, type: DownloadTransfer) {
        val destination = destinationChapters(location)
        val originals = otherChapters(location, destination)
        val chapters = _state.value.saved.groupByComic().flatMap { folder ->
            val candidates = if (type == DownloadTransfer.Move) folder.chapters.filter { it.key in originals }
                else folder.chapters.filterNot { it.key in destination }
            candidates.map { it to folder.chapterNumber(it) }
        }
        var completed = 0
        var firstFailure: String? = null
        for ((index, item) in chapters.withIndex()) {
            val (chapter, number) = item
            try {
                val sources = originals[chapter.key].orEmpty()
                if (type == DownloadTransfer.Move && sources.any { !supportsSource(it.folder, location) }) {
                    throw SourceException("原位置不支持安全清理")
                }
                val target = destination[chapter.key] ?: copyChapter(chapter, number, location)
                if (type == DownloadTransfer.Move) moveChapter(target, sources)
                else add(target)
                completed++
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val detail = (error as? SourceException)?.message ?: "无法完成验证或清理"
                if (firstFailure == null) firstFailure = "「${chapter.chapter.title}」$detail"
            }
            _state.update { it.copy(transfer = DownloadTransferProgress(type, index + 1, chapters.size)) }
        }
        if (type == DownloadTransfer.Move) reload()
        val failed = chapters.size - completed
        val summary = when {
            chapters.isEmpty() -> "当前没有需要转移的章节"
            type == DownloadTransfer.Copy && failed == 0 -> "已复制 $completed 章"
            type == DownloadTransfer.Copy -> "已复制 $completed 章，$failed 章未完成"
            failed == 0 -> "已搬移 $completed 章，已验证阅读并清理原文件"
            else -> "已搬移 $completed 章，$failed 章仍有原文件保留"
        }
        _state.update { it.copy(message = listOfNotNull(summary, firstFailure).joinToString("。")) }
    }

    private suspend fun copyChapter(chapter: OfflineChapter, number: Int, location: DownloadLocation): OfflineChapter {
        val pages = List(chapter.pageCount) { page -> DownloadPage(chapter.pageKeys.getOrNull(page) ?: page.toString()) {
            readPage(chapter, page).also { chapter.verifyChecksum(page, it) }
        } }
        val task = DownloadTask(chapter.comic, chapter.chapter, location, quality = chapter.quality)
        return write(task, pages, number, chapter.savedAt) { _, _, _ -> }
    }

    private suspend fun moveChapter(destination: OfflineChapter, originals: List<OfflineChapter>) {
        val (target, sources) = withContext(Dispatchers.IO) { verifyMove(destination, originals) }
        // Publish the verified chapter to the reader before removing any of its originals.
        add(target)
        for (source in sources) {
            val stillPresent = withContext(Dispatchers.IO) { reopen(target)?.folder == target.folder }
            if (!stillPresent) throw SourceException("目标文件夹已发生变化")
            removeManagedChapter(source)
            entries = entries.filterNot { it.folder.identity() == source.folder.identity() }
            publish(_state.value.location)
        }
    }

    private suspend fun removeManagedChapter(chapter: OfflineChapter) = withContext(Dispatchers.IO) {
        when (val folder = chapter.folder) {
            is OfflineChapterFolder.Private -> disk.removeVerified(chapter)
            is OfflineChapterFolder.Shared -> shared.removeVerified(folder)
        }
    }

    private suspend fun verifyMove(
        destination: OfflineChapter,
        originals: List<OfflineChapter>,
    ): Pair<OfflineChapter, List<OfflineChapter>> {
        val target = reopen(destination) ?: throw SourceException("目标位置的章节不完整")
        val fingerprint = MessageDigest.getInstance("SHA-256")
        val pages = List(target.pageCount) { index ->
            currentCoroutineContext().ensureActive()
            val bytes = readPage(target, index)
            try {
                decodePage(bytes, 384).recycle()
            } catch (_: IOException) {
                throw SourceException("目标位置的第 ${index + 1} 页无法阅读")
            }
            fingerprint.digest(bytes)
        }
        val sources = originals.map { original ->
            val source = reopen(original) ?: throw SourceException("原章节的文件已发生变化")
            if (!independentFolders(source.folder, target.folder)) {
                throw SourceException("无法确认原位置与目标位置相互独立")
            }
            if (source.pageCount != pages.size) throw SourceException("目标位置与原文件的页数不同")
            for ((index, expected) in pages.withIndex()) {
                currentCoroutineContext().ensureActive()
                if (!fingerprint.digest(readPage(source, index)).contentEquals(expected)) {
                    throw SourceException("目标位置的第 ${index + 1} 页与原文件不同")
                }
            }
            source
        }
        return target to sources
    }

    private fun reopen(entry: OfflineChapter): OfflineChapter? = when (val folder = entry.folder) {
        is OfflineChapterFolder.Private -> disk.reopen(folder)
        is OfflineChapterFolder.Shared -> shared.reopen(folder)
    }?.takeIf { it.key == entry.key }

    private fun independentFolders(source: OfflineChapterFolder, target: OfflineChapterFolder): Boolean {
        val from = (source as? OfflineChapterFolder.Shared)?.let { shared.localFileIdentity(it) ?: return false }
        val to = (target as? OfflineChapterFolder.Shared)?.let { shared.localFileIdentity(it) ?: return false }
        if (from != null && to != null) return source.tree.authority == target.tree.authority && from != to
        return source.identity() != target.identity()
    }

    private fun supportsSource(source: OfflineChapterFolder, destination: DownloadLocation): Boolean {
        val tree = source.tree ?: return true
        return tree.isLocalDownloadTree() && (destination.tree == null || destination.tree.authority == tree.authority)
    }

    private suspend fun write(
        task: DownloadTask,
        pages: List<DownloadPage>,
        number: Int,
        savedAt: Long,
        checkpoint: DownloadCheckpoint? = null,
        progress: suspend (Int, Int, Long) -> Unit,
    ): OfflineChapter {
        val concurrency = if (checkpoint == null) 1 else extras.getInt("download.concurrency", 2).coerceIn(1, 4)
        return if (task.location.tree == null) disk.write(task, pages, savedAt, checkpoint, concurrency, progress)
        else shared.write(task, pages, number, savedAt, checkpoint, concurrency, { storage.availableBytes(task.location) }, progress)
    }

    fun reportWorkerIssue(message: String) {
        _state.update { it.copy(message = message) }
    }

    suspend fun runQueue(onOutcome: (DownloadOutcome) -> Unit) = runner.withLock {
        while (true) {
            val current = state.first {
                it.libraryVerified && !it.cancelling && (!it.hasRunnable || it.tasks.any(it::canDownload))
            }
            val task = current.tasks.firstOrNull(current::canDownload) ?: break
            _state.update { it.copy(active = task.key, speed = null) }
            try {
                var queueError = false
                var outcome: DownloadOutcome? = null
                coroutineScope {
                    val child = launch(start = CoroutineStart.LAZY) {
                        try {
                            download(task)
                            outcome = DownloadOutcome.Completed
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: DownloadConnectionChanged) {
                            _state.update { it.copy(connection = network.connection.value) }
                        } catch (error: Exception) {
                            try {
                                if (error.isDownloadStorageFull()) {
                                    val bytes = (error as? DownloadSpaceException)?.requiredBytes ?: 1
                                    editQueue(keepSpaceHoldIfDiskFull = true) { tasks ->
                                        val target = tasks.filter { it.location.tree == task.location.tree }
                                        val required = maxOf(bytes, target.maxOfOrNull(DownloadTask::requiredFreeBytes) ?: 0)
                                        tasks.map {
                                            if (it.location.tree == task.location.tree) it.copy(requiredFreeBytes = required) else it
                                        }
                                    }
                                    refreshRemainingSpace()
                                    outcome = DownloadOutcome.StorageBlocked
                                } else {
                                    val type = error.downloadFailureType(task.location)
                                    val message = if (type == DownloadFailureType.Location) "存放位置无法访问，请重新授权"
                                        else error.sourceMessage()
                                    val failed = editQueue { tasks ->
                                        tasks.map {
                                            if (it.key == task.key && it.runnable) it.copy(error = message, failureType = type) else it
                                        }
                                    }
                                    if (failed) outcome = DownloadOutcome.Failed
                                }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                queueError = true
                                reportWorkerIssue("暂时无法保存下载记录，请检查手机存储空间")
                            }
                        }
                    }
                    activeWork = child
                    child.start()
                    child.join()
                }
                outcome?.let(onOutcome)
                if (queueError) break
            } finally {
                activeWork = null
                _state.update { it.copy(active = null, speed = null) }
            }
        }
    }

    private suspend fun download(task: DownloadTask) = coroutineScope {
        val meter = DownloadMeter()
        val sampling = launch {
            while (true) {
                delay(1_000)
                val current = _state.value
                val speed = meter.sample(current.tasks.firstOrNull { it.key == task.key && current.canDownload(it) })
                _state.update { if (it.active == task.key) it.copy(speed = speed) else it }
            }
        }
        try {
            downloadChapter(task, meter::receive)
            discardStage(task)
            editQueue { it.filterNot { candidate -> candidate.key == task.key } }
            refreshRemainingSpace()
        } finally {
            sampling.cancel()
        }
    }

    private suspend fun downloadChapter(task: DownloadTask, onBytesRead: (Long) -> Unit) = files.withLock {
        if (task.repair == null && entries.any { it.key == task.key && it.folder.tree == task.location.tree }) return@withLock
        task.location.tree?.let { shared.requireWritable(it) }
        if (withContext(Dispatchers.IO) { storage.availableBytes(task.location, 1) } == 0L) throw DownloadSpaceException(1)
        // Keep the CPU awake only while this foreground download is transferring a chapter.
        // https://developer.android.com/develop/background-work/background-tasks/awake/wakelock/best-practices
        val wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "${BuildConfig.APPLICATION_ID}:offlineDownload")
        wakeLock.acquire(TimeUnit.MINUTES.toMillis(10))
        try {
            val wifiOnly = {
                val current = _state.value
                current.requiresWifi(current.tasks.firstOrNull { it.key == task.key } ?: task)
            }
            val retry = {
                _state.update { state -> state.copy(tasks = state.tasks.map {
                    if (it.key == task.key) it.copy(retries = it.retries + 1) else it
                }) }
            }
            val pages = network.get(wifiOnly, retry) { source.downloadPages(task.chapter.id, onBytesRead) }.map { page ->
                page.copy(fetch = { network.get(wifiOnly, retry, page.fetch).forDownloadQuality(task.quality) })
            }
            if (task.quality == DownloadQuality.Original) {
                val count = task.repair?.pages?.size ?: pages.size
                val estimate = estimateDownloadBytes(count - task.pagesDone, task.pagesDone, task.bytesDone)
                val available = withContext(Dispatchers.IO) { storage.availableBytes(task.location, estimate) }
                if (available != null && available < estimate) throw DownloadSpaceException(estimate)
            }
            val saved = if (task.repair != null) repair(task, task.repair, pages) else {
                val number = task.comic.chapters.indexOf(task.chapter) + 1
                write(task, pages, number, System.currentTimeMillis(), queue.checkpoint(task)) { done, total, bytes ->
                    markDownloadProgress(task.key, done, total, bytes)
                }
            }
            add(saved)
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private fun markDownloadProgress(key: OfflineKey, done: Int, total: Int, bytes: Long) {
        _state.update { state ->
            state.copy(tasks = state.tasks.map {
                if (it.key == key) it.copy(pagesDone = done, pageCount = total, bytesDone = bytes) else it
            })
        }
    }

    private suspend fun repair(task: DownloadTask, target: OfflineRepairTarget, sourcePages: List<DownloadPage>): OfflineChapter =
        withContext(Dispatchers.IO) {
            val old = entries.firstOrNull {
                it.key == task.key && it.folder.tree == task.location.tree && it.folder.identity().second == target.folderId
            }
            val chapter = old?.let(::reopen) ?: throw SourceException("章节的位置已变化，请重新扫描并检查下载")
            if (chapter.quality != task.quality ||
                chapter.pageCount != target.chapterPages || sourcePages.size != chapter.pageCount ||
                (chapter.pageKeys.isNotEmpty() && chapter.pageKeys != sourcePages.map(DownloadPage::key))
            ) {
                throw SourceException("图源的章节页序已变化，暂时无法安全补页")
            }
            val count = target.pages.size
            var bytesDone = 0L
            markDownloadProgress(task.key, 0, count, bytesDone)
            for ((index, page) in target.pages.withIndex()) {
                ensureActive()
                if (!pageIsReadable(chapter, page)) {
                    val bytes = sourcePages[page].fetch()
                    ensureActive()
                    chapter.verifyChecksum(page, bytes)
                    verifyOfflineImage(bytes)
                    val live = reopen(chapter) ?: throw SourceException("章节的位置已变化，请重新扫描并检查下载")
                    if (live.pageCount != chapter.pageCount || live.pageKeys != chapter.pageKeys) {
                        throw SourceException("章节的图片清单已变化，请重新检查下载")
                    }
                    if (!pageIsReadable(live, page)) {
                        val required = bytes.size.toLong()
                        when (val folder = live.folder) {
                            is OfflineChapterFolder.Private -> storage.writePrivate(required) {
                                disk.repairPage(folder, page, bytes)
                            }
                            is OfflineChapterFolder.Shared -> writeWithDownloadSpace(required, storage.availableBytes(task.location)) {
                                shared.repairPage(folder, page, bytes)
                            }
                        }
                        val repaired = reopen(live) ?: throw SourceException("暂时无法检查补过的图片")
                        if (!pageIsReadable(repaired, page)) throw SourceException("第 ${page + 1} 页补下载后仍无法读取")
                        bytesDone += bytes.size
                    }
                }
                markDownloadProgress(task.key, index + 1, count, bytesDone)
            }
            reopen(chapter) ?: throw SourceException("暂时无法检查补页结果")
        }
}

// A document ID is stable within its provider, even through different tree grants.
// https://developer.android.com/reference/android/provider/DocumentsContract.Document#COLUMN_DOCUMENT_ID
private fun OfflineChapterFolder.identity(): Pair<String?, String> = when (this) {
    is OfflineChapterFolder.Private -> null to directory.absolutePath
    is OfflineChapterFolder.Shared -> directory.authority to DocumentsContract.getDocumentId(directory)
}

private class OfflineChapterFiles(private val root: File, private val storage: DownloadStorage) {
    private val chapterFolderName = Regex("[0-9a-f]{64}")
    private val numericComicId = Regex("[0-9]{1,32}")
    private val comicFolderName = Regex("(?:JM[0-9]{1,32}|comic-[0-9a-f]{64})")

    suspend fun scan(organizeLegacy: Boolean = false): List<OfflineChapter> = withContext(Dispatchers.IO) {
        val organized = root.listFiles().orEmpty()
            .filter { it.isDirectory && comicFolderName.matches(it.name) }
            .flatMap { comicFolder ->
                readChapters(comicFolder, cleanPartial = organizeLegacy)
                    .filter { comicDirectory(it.key.comicId) == comicFolder }
            }
        val legacy = readChapters(root, cleanPartial = organizeLegacy)
        val recovered = if (organizeLegacy) legacy.map(::organize) else legacy
        (organized + recovered).distinctBy(OfflineChapter::folder).sortedByDescending(OfflineChapter::savedAt)
    }

    fun readPage(folder: OfflineChapterFolder.Private, index: Int): ByteArray = page(folder.directory, index).readBytes()

    fun repairPage(folder: OfflineChapterFolder.Private, index: Int, bytes: ByteArray) {
        val atomic = AtomicFile(page(folder.directory, index))
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (error: Exception) {
            atomic.failWrite(stream)
            throw error
        }
    }

    fun reopen(folder: OfflineChapterFolder.Private): OfflineChapter? = read(folder.directory)

    fun removeVerified(chapter: OfflineChapter, allowMissingPages: Boolean = false) {
        val directory = (chapter.folder as OfflineChapterFolder.Private).directory
        val contents = directory.listFiles() ?: throw SourceException("无法确认原文件夹的内容")
        val pages = (0 until chapter.pageCount).map { page(directory, it).name }.toSet()
        val expected = pages + "chapter.json"
        if (directory !in chapterDirectories(chapter.key) ||
            !directory.canonicalFile.toPath().startsWith(root.canonicalFile.toPath()) ||
            contents.any { !it.isFile || it.name !in expected } ||
            (!allowMissingPages && contents.size != expected.size) ||
            read(directory)?.key != chapter.key
        ) {
            throw SourceException("原文件夹内容有变化，已保留原件")
        }
        if (!directory.deleteRecursively()) throw SourceException("原文件暂未清理完")
        directory.parentFile?.takeIf { it != root }?.delete()
    }

    suspend fun write(
        task: DownloadTask,
        pages: List<DownloadPage>,
        savedAt: Long,
        checkpoint: DownloadCheckpoint?,
        concurrency: Int,
        onProgress: suspend (Int, Int, Long) -> Unit,
    ): OfflineChapter = withContext(Dispatchers.IO) {
        if (pages.isEmpty()) throw SourceException("这一章没有可下载的图片")
        find(task.key)?.let { return@withContext it }
        val comicFolder = comicDirectory(task.key.comicId)
        val name = chapterToken(task.key)
        val target = File(comicFolder, name)
        val stage = if (checkpoint != null) downloadStage(task.key) else File(comicFolder, "$name.partial")
        if (checkpoint == null && stage.exists() && !stage.deleteRecursively()) {
            throw SourceException("暂时无法清理上次未完成的下载")
        }
        if (!stage.isDirectory && !stage.mkdirs()) throw SourceException("暂时无法创建下载目录")
        try {
            val written = writeDownloadPages(
                pages, checkpoint, concurrency,
                isIntact = { index, saved ->
                    val file = page(stage, index)
                    file.name == saved.name && file.isFile && file.length() == saved.bytes &&
                        file.inputStream().use(::digest) == saved.checksum
                },
                clearUnverified = { kept ->
                    for (file in stage.listFiles().orEmpty().filter { it.name !in kept }) {
                        if (!file.isFile || !file.delete()) throw SourceException("暂时无法清理不完整的下载页")
                    }
                },
                writePage = { index, _, data ->
                    storage.writePrivate(data.size.toLong()) {
                        page(stage, index).also { file ->
                            file.outputStream().use { output ->
                                output.write(data)
                                if (checkpoint != null) output.fd.sync()
                            }
                        }.name
                    }
                },
                onProgress = onProgress,
            )
            val bytes = written.sumOf(StoredDownloadPage::bytes)
            val entry = OfflineChapter(
                task.comic, task.chapter, pages.size, bytes, OfflineChapterFolder.Private(target), savedAt,
                pageKeys = pages.map(DownloadPage::key), checksums = written.map(StoredDownloadPage::checksum),
                quality = task.quality,
            )
            val manifest = entry.encode().toString().toByteArray()
            storage.writePrivate(manifest.size.toLong()) {
                File(stage, "chapter.json").writeBytes(manifest)
            }
            ensureActive()
            if (target.exists() && !target.deleteRecursively()) throw SourceException("暂时无法替换不完整的下载")
            if (!stage.renameTo(target)) throw SourceException("暂时无法保存已下载的章节")
            entry.copy(storageBytes = bytes + File(target, "chapter.json").length())
        } finally {
            if (checkpoint == null) stage.deleteRecursively()
        }
    }

    suspend fun discardStage(key: OfflineKey) = withContext(Dispatchers.IO) {
        val stage = downloadStage(key)
        if (stage.exists() && !stage.deleteRecursively()) throw SourceException("未完成的文件暂未清理完")
    }

    private fun readChapters(parent: File, cleanPartial: Boolean): List<OfflineChapter> =
        parent.listFiles().orEmpty().filter(File::isDirectory).mapNotNull { folder ->
            if (cleanPartial && folder.name.endsWith(".partial") &&
                chapterFolderName.matches(folder.name.removeSuffix(".partial"))
            ) {
                folder.deleteRecursively()
            }
            if (chapterFolderName.matches(folder.name)) {
                read(folder)?.takeIf { chapterToken(it.key) == folder.name }
            } else null
        }

    private fun organize(entry: OfflineChapter): OfflineChapter {
        val folder = (entry.folder as OfflineChapterFolder.Private).directory
        val parent = comicDirectory(entry.key.comicId)
        val target = File(parent, folder.name)
        // Rename on the same volume. Keep the old copy readable if the move cannot finish.
        return if (!target.exists() && (parent.isDirectory || parent.mkdirs()) && folder.renameTo(target)) {
            entry.copy(folder = OfflineChapterFolder.Private(target))
        } else entry
    }

    private fun find(key: OfflineKey): OfflineChapter? =
        chapterDirectories(key).firstNotNullOfOrNull { folder -> read(folder)?.takeIf { it.key == key } }

    private fun read(folder: File): OfflineChapter? = runCatching {
        val manifest = File(folder, "chapter.json")
        if (!manifest.isFile) return null
        decodeOfflineChapter(JSONObject(manifest.readText()), folder.lastModified()) {
            OfflineChapterFolder.Private(folder)
        }?.let { entry ->
            val size = folder.listFiles()?.filter { file ->
                val pageIndex = file.name.takeIf { it.endsWith(".page") }?.removeSuffix(".page")?.toIntOrNull()
                file.isFile && (file.name == manifest.name || pageIndex != null && pageIndex in 0 until entry.pageCount)
            }?.sumOf(File::length)
            entry.copy(storageBytes = size ?: entry.bytes)
        }
    }.getOrNull()

    private fun page(folder: File, index: Int) = File(folder, "$index.page")

    private fun downloadStage(key: OfflineKey) =
        File(comicDirectory(key.comicId), "${chapterToken(key)}.download")

    private fun chapterDirectories(key: OfflineKey): List<File> {
        val name = chapterToken(key)
        return listOf(File(comicDirectory(key.comicId), name), File(root, name))
    }

    private fun comicDirectory(id: String): File =
        File(root, if (numericComicId.matches(id)) "JM$id" else "comic-${digest(id)}")

    private fun chapterToken(key: OfflineKey): String = digest(key.comicId + "\n" + key.chapterId)
}

internal fun digest(value: String): String = digest(value.toByteArray(Charsets.UTF_8))

internal fun digest(value: ByteArray): String = MessageDigest.getInstance("SHA-256")
    .digest(value).hex()

internal fun digest(stream: InputStream): String {
    val hash = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        val count = stream.read(buffer)
        if (count == -1) return hash.digest().hex()
        hash.update(buffer, 0, count)
    }
}

private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

internal fun offlineImageMimeType(bytes: ByteArray, pageNumber: Int): String {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw SourceException("第 $pageNumber 页图片无法读取")
    return bounds.outMimeType ?: "application/octet-stream"
}

internal fun decodeOfflineChapter(
    json: JSONObject,
    lastModified: Long,
    folder: (Int) -> OfflineChapterFolder?,
): OfflineChapter? {
    val count = json.getInt("pages")
    if (count <= 0) return null
    val storage = folder(count) ?: return null
    val comic = decodeOfflineComic(json)
    val chapter = comic.chapters.firstOrNull { it.id == json.getString("chapterId") } ?: return null
    val keys = json.optJSONArray("pageKeys")?.let { array ->
        List(array.length()) { array.getString(it) }.takeIf { it.size == count && it.all { key -> key.length == 64 } }
    }.orEmpty()
    val checksums = json.optJSONArray("checksums")?.let { values ->
        List(values.length()) { values.optString(it) }.takeIf { it.size == count && it.all { hash -> hash.length == 64 } }
    }.orEmpty()
    return OfflineChapter(comic, chapter, count, json.optLong("bytes"), storage, json.optLong("savedAt", lastModified),
        pageKeys = keys, checksums = checksums, quality = DownloadQuality.fromStored(json.optString("quality")))
}

internal fun decodeOfflineComic(json: JSONObject): ComicDetail {
    val chapters = json.getJSONArray("chapters").let { items ->
        List(items.length()) { index ->
            val item = items.getJSONObject(index)
            Chapter(item.getString("id"), item.getString("title"))
        }
    }
    val summary = ComicSummary(
        id = json.getString("id"),
        title = json.getString("title"),
        author = json.optString("author"),
        cover = json.optString("cover").ifBlank { null },
    )
    return ComicDetail(summary, json.optString("description"), emptyList(), chapters, json.optBoolean("needsPurchase"))
}

internal fun OfflineChapter.encode() = comic.encodeOfflineComic().apply {
    put("chapterId", chapter.id)
    put("pages", pageCount)
    put("bytes", bytes)
    put("savedAt", savedAt)
    if (quality != DownloadQuality.Original) put("quality", quality.name)
    if (pageKeys.size == pageCount && pageKeys.all { it.length == 64 }) put("pageKeys", JSONArray(pageKeys))
    if (checksums.size == pageCount) put("checksums", JSONArray(checksums))
}

internal fun ComicDetail.encodeOfflineComic() = JSONObject().apply {
    put("id", summary.id)
    put("title", summary.title)
    put("author", summary.author)
    put("cover", summary.cover.orEmpty())
    put("description", description)
    put("needsPurchase", needsPurchase)
    put("chapters", JSONArray().apply {
        chapters.forEach { put(JSONObject().put("id", it.id).put("title", it.title)) }
    })
}
