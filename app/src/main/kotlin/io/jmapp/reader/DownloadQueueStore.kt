package io.jmapp.reader

import android.net.Uri
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class DownloadPage(val key: String, val fetch: suspend () -> ByteArray)

internal data class StoredDownloadPage(
    val key: String,
    val name: String,
    val bytes: Long,
    val checksum: String,
)

internal data class DownloadCheckpointState(val total: Int, val pages: List<StoredDownloadPage>)

// The queue and acknowledged page boundaries survive process death.
// https://developer.android.com/reference/android/util/AtomicFile
internal class DownloadQueueStore(private val directory: File) {
    private val queueFile = AtomicFile(File(directory, "queue.json"))

    suspend fun load(): List<DownloadTask> = withContext(Dispatchers.IO) {
        val data = queueFile.readJson() ?: return@withContext emptyList()
        val catalogs = data.getJSONObject("comics")
        val tasks = data.getJSONArray("tasks")
        val comics = catalogs.keys().asSequence().associateWith { id ->
            decodeOfflineComic(catalogs.getJSONObject(id))
        }
        val restored = (0 until tasks.length()).mapNotNull { index ->
            val item = tasks.getJSONObject(index)
            val original = comics[item.getString("comicId")] ?: return@mapNotNull null
            val id = item.getString("chapterId")
            val chapter = original.chapters.firstOrNull { it.id == id } ?: Chapter(id, item.getString("title"))
            val comic = if (chapter in original.chapters) original else original.copy(chapters = original.chapters + chapter)
            if (id.isBlank() || comic.needsPurchase) return@mapNotNull null
            val location = DownloadLocation(item.getString("path"), item.optString("tree").takeIf(String::isNotBlank)?.let(Uri::parse))
            val oldError = item.optString("error").ifBlank { null }
            val oldNoSpace = oldError?.contains("空间不足") == true && !item.has("requiredFreeBytes")
            val error = oldError.takeUnless { oldNoSpace }
            val failureType = error?.let {
                DownloadFailureType.entries.firstOrNull { type -> type.name == item.optString("failureType") } ?: when {
                    location.tree != null && ("授权" in it || "存放位置无法访问" in it) -> DownloadFailureType.Location
                    "图源" in it || "网络" in it || "超时" in it -> DownloadFailureType.Network
                    else -> DownloadFailureType.Other
                }
            }
            val repairData = item.optJSONObject("repair")
            val repair = repairData?.let { spec ->
                val count = spec.getInt("count")
                val pages = spec.getJSONArray("pages").let { pageIds ->
                    List(pageIds.length(), pageIds::getInt).distinct().sorted()
                }
                val folder = spec.getString("folder")
                if (folder.isBlank() || count <= 0 || pages.isEmpty() || pages.any { it !in 0 until count }) return@mapNotNull null
                OfflineRepairTarget(folder, count, pages)
            }
            val task = DownloadTask(
                comic, chapter, location,
                error = error,
                failureType = failureType,
                requiredFreeBytes = item.optLong("requiredFreeBytes").coerceAtLeast(if (oldNoSpace) 1 else 0),
                paused = item.optBoolean("paused"),
                allowMobile = item.optBoolean("allowMobile"),
                repair = repair,
            )
            if (repair != null) task.copy(pageCount = repair.pages.size)
            else checkpoint(task).read().let { state ->
                task.copy(
                    pagesDone = state.pages.size,
                    pageCount = state.total,
                    bytesDone = state.pages.sumOf { it.bytes.coerceAtLeast(0L) },
                )
            }
        }.distinctBy(DownloadTask::key)
        val holds = restored.filter { it.waitingForSpace }.groupBy { it.location.tree }
            .mapValues { (_, blocked) -> blocked.maxOf(DownloadTask::requiredFreeBytes) }
        restored.map { task -> holds[task.location.tree]?.let { task.copy(requiredFreeBytes = it) } ?: task }
    }

    suspend fun save(tasks: List<DownloadTask>) = withContext(Dispatchers.IO) {
        val catalogs = JSONObject()
        tasks.associateBy { it.key.comicId }.forEach { (id, task) -> catalogs.put(id, task.comic.encodeOfflineComic()) }
        val list = JSONArray()
        for (task in tasks) {
            list.put(JSONObject().apply {
                put("comicId", task.key.comicId)
                put("chapterId", task.key.chapterId)
                put("title", task.chapter.title)
                put("path", task.location.path)
                put("tree", task.location.tree?.toString().orEmpty())
                put("paused", task.paused)
                put("allowMobile", task.allowMobile)
                put("error", task.error.orEmpty())
                task.failureType?.let { put("failureType", it.name) }
                if (task.waitingForSpace) put("requiredFreeBytes", task.requiredFreeBytes)
                task.repair?.let { put("repair", JSONObject().put("folder", it.folderId)
                    .put("count", it.chapterPages).put("pages", JSONArray(it.pages))) }
            })
        }
        queueFile.writeJson(JSONObject().put("comics", catalogs).put("tasks", list))
    }

    fun checkpoint(task: DownloadTask): DownloadCheckpoint {
        val id = digest(listOf(task.key.comicId, task.key.chapterId, task.location.tree?.toString().orEmpty()).joinToString("\n"))
        return DownloadCheckpoint(AtomicFile(File(directory, "pages/$id.json")))
    }
}

internal class DownloadCheckpoint(private val file: AtomicFile) {
    fun read(): DownloadCheckpointState {
        val empty = DownloadCheckpointState(0, emptyList())
        return runCatching {
            val json = file.readJson() ?: return empty
            val pages = json.getJSONArray("pages")
            val total = json.getInt("total")
            if (total < pages.length()) return empty
            DownloadCheckpointState(total, List(pages.length()) { index ->
                val item = pages.getJSONObject(index)
                StoredDownloadPage(item.getString("key"), item.getString("name"), item.getLong("bytes"), item.getString("checksum"))
            })
        }.getOrDefault(empty)
    }

    fun save(total: Int, pages: List<StoredDownloadPage>) {
        val items = JSONArray()
        pages.forEach { page ->
            items.put(JSONObject().put("key", page.key).put("name", page.name)
                .put("bytes", page.bytes).put("checksum", page.checksum))
        }
        file.writeJson(JSONObject().put("total", total).put("pages", items))
    }

    suspend fun clear() = withContext(Dispatchers.IO) { file.delete() }
}

internal suspend fun writeDownloadPages(
    pages: List<DownloadPage>,
    checkpoint: DownloadCheckpoint?,
    isIntact: (Int, StoredDownloadPage) -> Boolean,
    clearUnverified: (Set<String>) -> Unit,
    writePage: (Int, String, ByteArray) -> String,
    onProgress: suspend (Int, Int, Long) -> Unit,
): List<StoredDownloadPage> {
    val written = mutableListOf<StoredDownloadPage>()
    for ((index, saved) in checkpoint?.read()?.pages.orEmpty().take(pages.size).withIndex()) {
        currentCoroutineContext().ensureActive()
        if (saved.key != pages[index].key || !isIntact(index, saved)) break
        written.add(saved)
    }
    if (checkpoint != null) {
        checkpoint.save(pages.size, written)
        clearUnverified(written.map(StoredDownloadPage::name).toSet())
    }
    var bytesDone = written.sumOf(StoredDownloadPage::bytes)
    onProgress(written.size, pages.size, bytesDone)
    for (index in written.size until pages.size) {
        currentCoroutineContext().ensureActive()
        val data = pages[index].fetch()
        currentCoroutineContext().ensureActive()
        val mime = offlineImageMimeType(data, index + 1)
        val name = writePage(index, mime, data)
        written.add(StoredDownloadPage(pages[index].key, name, data.size.toLong(), if (checkpoint == null) "" else digest(data)))
        checkpoint?.save(pages.size, written)
        bytesDone += data.size
        onProgress(index + 1, pages.size, bytesDone)
    }
    return written
}

internal fun AtomicFile.readJson(): JSONObject? = try {
    JSONObject(readFully().toString(Charsets.UTF_8))
} catch (_: FileNotFoundException) {
    null
}

internal fun AtomicFile.writeJson(json: JSONObject) {
    val parent = baseFile.parentFile
    if (parent != null && !parent.isDirectory && !parent.mkdirs()) throw IOException("无法创建下载记录目录")
    val stream = startWrite()
    try {
        stream.write(json.toString().toByteArray(Charsets.UTF_8))
        finishWrite(stream)
    } catch (error: Exception) {
        failWrite(stream)
        throw error
    }
}
