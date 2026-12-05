package io.jmapp.reader

import android.net.Uri
import android.provider.DocumentsContract
import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class OfflineLibrarySnapshot(
    val location: DownloadLocation,
    val chapters: List<OfflineChapter>,
)

internal class OfflineLibraryIndex(file: File, private val root: File) {
    private val index = AtomicFile(file)

    suspend fun load(known: Set<Uri>, selected: Uri?, privateLocation: DownloadLocation): OfflineLibrarySnapshot? =
        withContext(Dispatchers.IO) {
            val saved = index.readJson() ?: return@withContext null
            val books = saved.getJSONObject("books")
            val comics = books.keys().asSequence().associateWith { decodeOfflineComic(books.getJSONObject(it)) }
            val rows = saved.getJSONArray("copies")
            val chapters = (0 until rows.length()).mapNotNull { row ->
                val item = rows.getJSONObject(row)
                val comic = comics[item.getString("comicId")] ?: return@mapNotNull null
                val chapter = comic.chapters.firstOrNull { it.id == item.getString("chapterId") } ?: return@mapNotNull null
                val pageCount = item.getInt("pages")
                if (pageCount <= 0) return@mapNotNull null
                val tree = item.optString("tree").takeIf(String::isNotBlank)?.let(Uri::parse)
                val directory = item.getString("directory")
                val folder = if (tree == null) {
                    val restored = File(root, directory).absoluteFile.normalize()
                    if (!restored.toPath().startsWith(root.absoluteFile.normalize().toPath()) || restored == root) return@mapNotNull null
                    OfflineChapterFolder.Private(restored)
                } else {
                    if (tree !in known) return@mapNotNull null
                    OfflineChapterFolder.Shared(tree, item.getString("bookPath"),
                        DocumentsContract.buildDocumentUriUsingTree(tree, directory), emptyList())
                }
                OfflineChapter(comic, chapter, pageCount, item.getLong("bytes"), folder,
                    item.getLong("savedAt"), item.getLong("storageBytes"))
            }
            val lastTree = saved.optString("selected").takeIf(String::isNotBlank)?.let(Uri::parse)
            val location = when {
                selected == null -> privateLocation
                selected == lastTree -> DownloadLocation(saved.getString("path"), selected, saved.optBoolean("available"))
                else -> DownloadLocation("已授权的文件夹", selected, available = false)
            }
            OfflineLibrarySnapshot(location, chapters)
        }

    suspend fun save(snapshot: OfflineLibrarySnapshot) = withContext(Dispatchers.IO) {
        val books = JSONObject()
        snapshot.chapters.associateBy { it.key.comicId }.forEach { (id, chapter) ->
            books.put(id, chapter.comic.encodeOfflineComic())
        }
        val copies = JSONArray()
        for (chapter in snapshot.chapters) {
            val folder = chapter.folder
            copies.put(JSONObject().apply {
                put("comicId", chapter.key.comicId)
                put("chapterId", chapter.key.chapterId)
                put("pages", chapter.pageCount)
                put("bytes", chapter.bytes)
                put("savedAt", chapter.savedAt)
                put("storageBytes", chapter.storageBytes)
                put("directory", when (folder) {
                    is OfflineChapterFolder.Private -> folder.directory.relativeTo(root).path
                    is OfflineChapterFolder.Shared -> DocumentsContract.getDocumentId(folder.directory)
                })
                if (folder is OfflineChapterFolder.Shared) {
                    put("tree", folder.tree.toString())
                    put("bookPath", folder.bookPath)
                }
            })
        }
        index.writeJson(JSONObject().put("books", books).put("copies", copies)
            .put("selected", snapshot.location.tree?.toString().orEmpty())
            .put("path", snapshot.location.path).put("available", snapshot.location.available))
    }
}
