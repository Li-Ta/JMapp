package io.jmapp.reader

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.Os
import android.system.OsConstants
import android.webkit.MimeTypeMap
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class SharedOfflineLibrary(val location: DownloadLocation, val chapters: List<OfflineChapter>)

internal const val EXTERNAL_STORAGE_DOCUMENTS = "com.android.externalstorage.documents"
internal const val DOWNLOADS_DOCUMENTS = "com.android.providers.downloads.documents"

internal fun Uri.isLocalDownloadTree(): Boolean =
    authority == EXTERNAL_STORAGE_DOCUMENTS || authority == DOWNLOADS_DOCUMENTS

// https://developer.android.com/training/data-storage/shared/documents-files#persist-permissions
internal class SharedOfflineChapters(private val resolver: ContentResolver) {
    private val projection = arrayOf(
        Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
        Document.COLUMN_FLAGS, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_SIZE,
    )
    private val bookName = Regex("JM(?:[0-9]{1,32}|[0-9a-f]{24}) - .+")
    private val pendingName = Regex("\\.jmapp-[0-9a-f]{24}\\.partial")
    private val downloadFileName = Regex("[0-9]{6,}\\.[A-Za-z0-9]+")

    suspend fun authorize(tree: Uri) = withContext(Dispatchers.IO) {
        if (tree.scheme != ContentResolver.SCHEME_CONTENT || !DocumentsContract.isTreeUri(tree)) {
            throw SourceException("请通过系统选择一个文件夹")
        }
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val existing = resolver.persistedUriPermissions.any { it.uri == tree }
        resolver.takePersistableUriPermission(tree, flags)
        try {
            val selected = document(tree, rootUri(tree))
            if (selected?.allowsCreate != true) throw SourceException("这个文件夹无法写入，请选择其他位置")
        } catch (error: Exception) {
            if (!existing) runCatching { resolver.releasePersistableUriPermission(tree, flags) }
            throw error
        }
    }

    suspend fun requireWritable(tree: Uri) = withContext(Dispatchers.IO) {
        val granted = resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission }
        if (!granted) throw DownloadAccessException()
        try {
            if (document(tree, rootUri(tree))?.allowsCreate != true) throw DownloadAccessException()
        } catch (error: SecurityException) {
            throw DownloadAccessException(error)
        } catch (error: FileNotFoundException) {
            throw DownloadAccessException(error)
        } catch (error: IllegalArgumentException) {
            throw DownloadAccessException(error)
        }
    }

    suspend fun scan(tree: Uri, cleanPartial: Boolean): SharedOfflineLibrary = withContext(Dispatchers.IO) {
        val fallback = DownloadLocation(storagePath(tree), tree, available = false)
        try {
            val permission = resolver.persistedUriPermissions.firstOrNull { it.uri == tree && it.isReadPermission }
                ?: return@withContext SharedOfflineLibrary(fallback, emptyList())
            val root = document(tree, rootUri(tree)) ?: return@withContext SharedOfflineLibrary(fallback, emptyList())
            val location = DownloadLocation(storagePath(tree, root.name), tree, permission.isWritePermission && root.allowsCreate)
            val chapters = mutableListOf<OfflineChapter>()
            val pending = ArrayDeque<Pair<DocumentEntry, String>>()
            val visited = mutableSetOf<Uri>()
            pending.add(root to location.path)
            while (pending.isNotEmpty()) {
                ensureActive()
                val (directory, path) = pending.removeFirst()
                if (!visited.add(directory.uri)) continue
                val contents = if (directory.uri == root.uri) children(tree, directory.uri)
                    else runCatching { children(tree, directory.uri) }.getOrDefault(emptyList())
                val chapter = readChapter(tree, if (directory.uri == root.uri) path else path.substringBeforeLast('/', location.path),
                    directory, contents)
                if (chapter != null) {
                    chapters.add(chapter)
                } else {
                    for (child in contents.filter(DocumentEntry::isDirectory)) {
                        if (cleanPartial && location.available && bookName.matches(directory.name) && pendingName.matches(child.name)) {
                            runCatching { DocumentsContract.deleteDocument(resolver, child.uri) }
                        } else if (!child.name.startsWith(".")) {
                            pending.add(child to "$path/${child.name}")
                        }
                    }
                }
            }
            SharedOfflineLibrary(location, chapters)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            SharedOfflineLibrary(fallback, emptyList())
        }
    }

    fun readPage(folder: OfflineChapterFolder.Shared, index: Int): ByteArray {
        val pages = if (folder.pageNames.isEmpty()) (reopen(folder)?.folder as? OfflineChapterFolder.Shared)?.pages.orEmpty()
            else folder.pages
        val uri = pages.getOrNull(index) ?: throw FileNotFoundException("第 ${index + 1} 页缺失")
        return resolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw DownloadAccessException()
    }

    fun repairPage(folder: OfflineChapterFolder.Shared, index: Int, data: ByteArray) {
        val current = reopen(folder)?.folder as? OfflineChapterFolder.Shared
            ?: throw DownloadAccessException()
        val name = current.pageNames.getOrNull(index) ?: throw SourceException("离线章节的图片清单有变化")
        val existing = current.pages[index]
        if (existing != null) {
            resolver.openOutputStream(existing, "wt")?.use { it.write(data) } ?: throw DownloadAccessException()
        } else {
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', ""))
                ?: offlineImageMimeType(data, index + 1)
            val written = createFile(current.directory, mime, name, data)
            if (document(current.tree, written)?.name != name) {
                runCatching { removeDocument(written) }
                throw SourceException("存放位置无法恢复原图片文件名")
            }
        }
    }

    suspend fun write(
        task: DownloadTask,
        pages: List<DownloadPage>,
        number: Int,
        savedAt: Long,
        checkpoint: DownloadCheckpoint?,
        availableBytes: () -> Long?,
        onProgress: suspend (Int, Int, Long) -> Unit,
    ): OfflineChapter = withContext(Dispatchers.IO) {
        if (pages.isEmpty()) throw SourceException("这一章没有可下载的图片")
        val tree = requireNotNull(task.location.tree)
        val root = rootUri(tree)
        val prefix = comicPrefix(task.key.comicId)
        val book = children(tree, root).firstOrNull { it.isDirectory && it.name.startsWith(prefix) }
            ?: createDirectory(tree, root, prefix + fileTitle(task.comic.summary.title))
        val path = "${task.location.path}/${book.name}"
        val siblings = children(tree, book.uri)
        val suffix = " [${fileId(task.key.chapterId)}]"
        siblings.asSequence().filter { it.isDirectory && it.name.endsWith(suffix) }
            .mapNotNull { readChapter(tree, path, it) }.firstOrNull { it.key == task.key }
            ?.let { return@withContext it }
        val name = number.coerceAtLeast(1).toString().padStart(6, '0') + " - " + fileTitle(task.chapter.title) + suffix
        if (siblings.any { it.name == name }) throw SourceException("存放位置已有同名文件夹，请检查后重试")

        val pending = stageName(task.key, resumable = checkpoint != null)
        val existing = siblings.firstOrNull { it.name == pending && it.isDirectory }
        if (checkpoint == null && existing != null) removeDocument(existing.uri)
        val stage = existing?.takeIf { checkpoint != null } ?: createDirectory(tree, book.uri, pending)
        var published = false
        try {
            val staged = children(tree, stage.uri).associateBy(DocumentEntry::name)
            val written = writeDownloadPages(
                pages, checkpoint,
                isIntact = { _, saved ->
                    val file = staged[saved.name]
                    file != null && !file.isDirectory && (file.size == null || file.size == saved.bytes) &&
                        resolver.openInputStream(file.uri)?.use(::digest) == saved.checksum
                },
                clearUnverified = { kept ->
                    val obsolete = staged.values.filter { it.name !in kept }
                    if (obsolete.any { !it.isManagedDownloadFile() }) {
                        throw SourceException("未完成的下载目录含有其他文件，请检查后重试")
                    }
                    obsolete.forEach { removeDocument(it.uri) }
                },
                writePage = { index, mime, image ->
                    val extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "img"
                    val imageName = (index + 1).toString().padStart(6, '0') + "." + extension
                    val page = writeWithDownloadSpace(image.size.toLong(), availableBytes()) {
                        createFile(stage.uri, mime, imageName, image)
                    }
                    document(tree, page)?.name ?: throw SourceException("存放位置未返回已写入的图片")
                },
                onProgress = onProgress,
            )
            val pageNames = written.map(StoredDownloadPage::name)
            val documents = children(tree, stage.uri).associateBy(DocumentEntry::name)
            val allPagesPresent = pageNames.all { documents[it]?.isDirectory == false }
            if (!allPagesPresent || (checkpoint != null && pageNames.toSet() != documents.keys)) {
                throw SourceException("存放位置的图片文件有变化，请检查后重试")
            }
            val folder = OfflineChapterFolder.Shared(tree, path, stage.uri, pageNames.map { documents.getValue(it).uri }, pageNames)
            val entry = OfflineChapter(task.comic, task.chapter, pages.size, written.sumOf(StoredDownloadPage::bytes), folder, savedAt,
                pageKeys = pages.map(DownloadPage::key))
            val manifest = entry.encode().put("jmappSharedVersion", 1).put("files", JSONArray(pageNames)).toString().toByteArray()
            writeWithDownloadSpace(manifest.size.toLong(), availableBytes()) {
                createFile(stage.uri, "application/json", "chapter.json", manifest)
            }
            ensureActive()
            // A provider can return a new document ID after renaming a directory.
            // https://developer.android.com/reference/android/provider/DocumentsContract#renameDocument(android.content.ContentResolver,%20android.net.Uri,%20java.lang.String)
            val finalUri = DocumentsContract.renameDocument(resolver, stage.uri, name)
                ?: throw SourceException("无法完成保存，请换一个支持重命名的文件夹")
            published = true
            val final = document(tree, finalUri)
            final?.let { readChapter(tree, path, it) }?.takeIf { it.key == task.key }
                ?: throw SourceException("无法核对保存后的章节，请检查存放位置")
        } finally {
            if (!published && checkpoint == null) {
                runCatching {
                    if (document(tree, stage.uri)?.name == pending) removeDocument(stage.uri)
                }
            }
        }
    }

    suspend fun discardStage(task: DownloadTask) = withContext(Dispatchers.IO) {
        val tree = requireNotNull(task.location.tree)
        val prefix = comicPrefix(task.key.comicId)
        val pending = stageName(task.key, resumable = true)
        for (book in children(tree, rootUri(tree)).filter { it.isDirectory && it.name.startsWith(prefix) }) {
            val stage = children(tree, book.uri).firstOrNull { it.isDirectory && it.name == pending } ?: continue
            if (children(tree, stage.uri).any { !it.isManagedDownloadFile() }) {
                throw SourceException("未完成的下载目录含有其他文件，请检查后重试")
            }
            removeDocument(stage.uri)
        }
    }

    suspend fun remove(folder: OfflineChapterFolder.Shared) = withContext(Dispatchers.IO) {
        val current = reopen(folder)?.folder as? OfflineChapterFolder.Shared
            ?: throw SourceException("下载文件夹已变化，请先重新扫描")
        val expected = current.pageNames.toSet() + "chapter.json"
        if (children(folder.tree, folder.directory).any { it.isDirectory || it.name !in expected }) {
            throw SourceException("章节文件夹中还有其他文件，请先整理后再清理")
        }
        removeDocument(folder.directory)
    }

    fun reopen(folder: OfflineChapterFolder.Shared): OfflineChapter? =
        document(folder.tree, folder.directory)?.let { readChapter(folder.tree, folder.bookPath, it) }

    // Confirm a regular local file and avoid deleting an alias of the destination.
    // https://developer.android.com/reference/android/system/Os#fstat(java.io.FileDescriptor)
    fun localFileIdentity(folder: OfflineChapterFolder.Shared): Pair<Long, Long>? {
        if (!folder.tree.isLocalDownloadTree()) return null
        val page = folder.pages.firstOrNull() ?: return null
        return resolver.openFileDescriptor(page, "r")?.use { descriptor ->
            val attributes = Os.fstat(descriptor.fileDescriptor)
            if (OsConstants.S_ISREG(attributes.st_mode)) attributes.st_dev to attributes.st_ino else null
        }
    }

    fun removeVerified(folder: OfflineChapterFolder.Shared) {
        if (folder.directory == rootUri(folder.tree)) throw SourceException("请先重新扫描下载目录")
        val contents = children(folder.tree, folder.directory)
        val manifest = contents.singleOrNull { !it.isDirectory && it.name == "chapter.json" }
        if (manifest == null || contents.any(DocumentEntry::isDirectory) ||
            contents.map(DocumentEntry::uri).toSet() != folder.pages.toSet() + manifest.uri
        ) {
            throw SourceException("原文件夹包含其他文件或内容有变化，已保留原件")
        }
        removeDocument(folder.directory)
    }

    private fun readChapter(
        tree: Uri,
        path: String,
        chapter: DocumentEntry,
        listing: List<DocumentEntry> = children(tree, chapter.uri),
    ): OfflineChapter? = runCatching {
        if (DocumentsContract.getDocumentId(chapter.uri) == DocumentsContract.getTreeDocumentId(tree)) return null
        val contents = listing.filterNot { it.isDirectory }.associateBy(DocumentEntry::name)
        val manifest = contents["chapter.json"] ?: return null
        val text = resolver.openInputStream(manifest.uri)?.bufferedReader()?.use { it.readText() } ?: return null
        val json = JSONObject(text)
        if (json.optInt("jmappSharedVersion") != 1) return null
        decodeOfflineChapter(json, chapter.modifiedAt) { count ->
            val files = json.getJSONArray("files")
            if (files.length() != count) return@decodeOfflineChapter null
            val names = List(count, files::getString)
            if (names.toSet().size != count || names.any { it.isBlank() || it.startsWith('.') ||
                    it.equals("chapter.json", ignoreCase = true) || '/' in it || '\\' in it }) return@decodeOfflineChapter null
            OfflineChapterFolder.Shared(tree, path, chapter.uri, names.map { contents[it]?.uri }, names)
        }?.let { entry ->
            val pageNames = json.getJSONArray("files")
            val sizes = List(entry.pageCount) { index ->
                val page = contents[pageNames.getString(index)]
                if (page == null) 0L else page.size
            }
            val imageBytes = if (sizes.all { it != null }) sizes.filterNotNull().sum() else entry.bytes
            entry.copy(storageBytes = imageBytes + (manifest.size ?: 0))
        }
    }.getOrNull()

    private fun createDirectory(tree: Uri, parent: Uri, name: String): DocumentEntry {
        val uri = DocumentsContract.createDocument(resolver, parent, Document.MIME_TYPE_DIR, name)
            ?: throw SourceException("无法创建下载文件夹，请检查存放位置")
        return document(tree, uri) ?: throw SourceException("无法读取新建的下载文件夹")
    }

    private fun createFile(parent: Uri, mime: String, name: String, data: ByteArray): Uri {
        val uri = DocumentsContract.createDocument(resolver, parent, mime, name)
            ?: throw SourceException("无法创建离线文件，请检查存放位置")
        resolver.openOutputStream(uri, "w")?.use { it.write(data) }
            ?: throw SourceException("无法写入离线文件，请检查存放位置")
        return uri
    }

    private fun removeDocument(uri: Uri) {
        if (!DocumentsContract.deleteDocument(resolver, uri)) throw IOException("Download document could not be removed")
    }

    private fun rootUri(tree: Uri): Uri =
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))

    private fun children(tree: Uri, parent: Uri): List<DocumentEntry> =
        query(tree, DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(parent)))

    private fun document(tree: Uri, uri: Uri): DocumentEntry? = query(tree, uri).firstOrNull()

    private fun query(tree: Uri, uri: Uri): List<DocumentEntry> =
        resolver.query(uri, projection, null, null, null)?.use { cursor ->
            buildList {
                while (cursor.moveToNext()) {
                    add(DocumentEntry(
                        DocumentsContract.buildDocumentUriUsingTree(tree, cursor.getString(0)),
                        cursor.getString(1), cursor.getString(2), cursor.getInt(3), cursor.getLong(4),
                        if (cursor.isNull(5)) null else cursor.getLong(5).takeIf { it >= 0 },
                    ))
                }
            }
        } ?: throw DownloadAccessException()

    private fun storagePath(tree: Uri, displayName: String? = null): String {
        val id = runCatching { DocumentsContract.getTreeDocumentId(tree) }.getOrDefault("")
        if (tree.authority == EXTERNAL_STORAGE_DOCUMENTS && ":" in id) {
            val volume = id.substringBefore(':').let { if (it == "primary") "内部存储" else it }
            val relative = id.substringAfter(':').trim('/')
            return listOf(volume, relative).filter(String::isNotEmpty).joinToString("/")
        }
        return id.removePrefix("raw:").takeIf { id.startsWith("raw:") } ?: displayName ?: "已授权的文件夹"
    }

    private fun comicPrefix(id: String) = "JM${fileId(id)} - "

    private fun stageName(key: OfflineKey, resumable: Boolean): String {
        val id = digest(key.comicId + "\n" + key.chapterId).take(24)
        return ".jmapp-$id." + if (resumable) "download" else "partial"
    }

    private fun DocumentEntry.isManagedDownloadFile(): Boolean =
        !isDirectory && (name == "chapter.json" || downloadFileName.matches(name))

    private fun fileId(id: String): String =
        id.takeIf { it.length in 1..32 && it.all { char -> char in '0'..'9' } } ?: digest(id).take(24)

    private fun fileTitle(title: String): String = title
        .replace(Regex("[\\p{Cntrl}\\\\/:*?\"<>|]"), " ")
        .replace(Regex("\\s+"), " ")
        .take(56).trim(' ', '.').trimEnd { it.isHighSurrogate() }
        .ifBlank { "未命名" }

    private data class DocumentEntry(
        val uri: Uri,
        val name: String,
        val mime: String,
        val flags: Int,
        val modifiedAt: Long,
        val size: Long?,
    ) {
        val isDirectory get() = mime == Document.MIME_TYPE_DIR
        val allowsCreate get() = isDirectory && flags and Document.FLAG_DIR_SUPPORTS_CREATE != 0
    }
}
