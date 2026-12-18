package io.manyu.reader

import java.util.Base64
import java.util.UUID
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

internal const val DEFAULT_LOCAL_FOLDER = "default"
private val defaultFolder = LocalFolder(DEFAULT_LOCAL_FOLDER, "默认收藏")

internal data class LocalFolder(
    val id: String,
    val name: String,
    val pinned: Boolean = false,
    val coverId: String? = null,
    val vault: FolderVault? = null,
)

internal data class LocalBook(
    val comic: ComicSummary,
    val folderId: String = DEFAULT_LOCAL_FOLDER,
    val addedAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = 0L,
    val checkedAt: Long = 0L,
    val chapters: List<String> = emptyList(),
    val newChapters: Set<String> = emptySet(),
    val pinned: Boolean = false,
) {
    val id get() = comic.id

    fun refresh(detail: ComicDetail, now: Long): LocalBook {
        require(detail.summary.id == id && detail.chapters.isNotEmpty())
        val ids = detail.chapters.map(Chapter::id).distinct()
        val added = if (chapters.isEmpty()) emptyList() else ids - chapters.toSet()
        return copy(
            comic = detail.summary.copy(tags = detail.tags.ifEmpty { comic.tags }),
            chapters = ids,
            newChapters = (newChapters + added).intersect(ids.toSet()),
            checkedAt = now,
            updatedAt = detail.updatedAt?.takeIf { it > 0 } ?: if (added.isNotEmpty()) now else updatedAt,
        )
    }

    fun unreadUpdates(reading: ComicReading?, follow: FollowedComic?): Set<String> {
        val seen = reading?.chapters.orEmpty()
        return (newChapters + follow?.updates.orEmpty().map { it.chapter.id })
            .filterTo(mutableSetOf()) { seen[it]?.finished != true }
    }

    fun readState(reading: ComicReading?): LocalReadState {
        val marks = reading?.chapters.orEmpty()
        if (marks.isEmpty()) return LocalReadState.Unread
        val done = if (chapters.isEmpty()) marks.values.all { it.finished }
            else chapters.all { marks[it]?.finished == true }
        return if (done) LocalReadState.Finished else LocalReadState.Reading
    }
}

internal enum class LocalReadState(val label: String) {
    All("全部"), Unread("未读"), Reading("阅读中"), Finished("已读"),
}

internal enum class LocalBookOrder(val label: String) {
    Added("添加时间"), Updated("更新时间"), Recent("最近阅读"), Name("名称"), Randomized("随机"),
}

internal data class LocalBookFilter(
    val query: String = "",
    val read: LocalReadState = LocalReadState.All,
    val order: LocalBookOrder = LocalBookOrder.Added,
    val onlyUpdates: Boolean = false,
    val onlyDownloaded: Boolean = false,
    val onlyFollowed: Boolean = false,
    val randomSeed: Int = 0,
) {
    fun apply(
        books: List<LocalBook>,
        reading: Map<String, ComicReading>,
        followed: Map<String, FollowedComic>,
        downloaded: Set<String>,
    ): List<LocalBook> {
        val term = query.trim()
        val number = if (term.startsWith("JM", true)) term.drop(2).trim() else term
        val matching = books.filter { book ->
            val comic = book.comic
            (term.isEmpty() || comic.title.contains(term, true) || comic.author.contains(term, true) ||
                number.isNotEmpty() && comic.id.contains(number) || comic.tags.any { it.contains(term, true) }) &&
                (read == LocalReadState.All || book.readState(reading[book.id]) == read) &&
                (!onlyUpdates || book.unreadUpdates(reading[book.id], followed[book.id]).isNotEmpty()) &&
                (!onlyDownloaded || book.id in downloaded) && (!onlyFollowed || book.id in followed)
        }
        val sorted = when (order) {
            LocalBookOrder.Added -> matching.sortedByDescending { it.addedAt }
            LocalBookOrder.Updated -> matching.sortedByDescending {
                it.updatedAt.takeIf { time -> time > 0 } ?: followed[it.id]?.updates?.maxOfOrNull { update -> update.discoveredAt } ?: 0L
            }
            LocalBookOrder.Recent -> matching.sortedByDescending { reading[it.id]?.lastReadAt ?: 0L }
            LocalBookOrder.Name -> matching.sortedBy { it.comic.title.lowercase() }
            LocalBookOrder.Randomized -> matching.shuffled(Random(randomSeed))
        }
        return sorted.sortedByDescending { it.pinned }
    }
}

// Only IDs are indexed outside the encrypted book list so other screens can hide private records.
internal data class FolderVault(val salt: String, val nonce: String, val ciphertext: String, val ids: Set<String>)
internal class FolderAccess(val id: String, val salt: String, val key: SecretKeySpec)

private fun randomBytes(n: Int) = ByteArray(n).also { SecureRandom().nextBytes(it) }
private fun ByteArray.encoded() = Base64.getEncoder().encodeToString(this)
private fun String.bytes() = Base64.getDecoder().decode(this)

internal fun LocalFolder.deriveAccess(password: String): FolderAccess {
    require(password.length in 6..80)
    val salt = vault?.salt ?: randomBytes(16).encoded()
    val spec = PBEKeySpec(password.toCharArray(), salt.bytes(), 210_000, 256)
    return try {
        val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        FolderAccess(id, salt, SecretKeySpec(bytes, "AES"))
    } finally {
        spec.clearPassword()
    }
}

private fun FolderAccess.cipher(mode: Int, nonce: ByteArray, ids: Set<String>): Cipher =
    Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, GCMParameterSpec(128, nonce))
        updateAAD(("JMapp.folder.v1/" + ids.sorted().joinToString(",")).toByteArray())
    }

internal data class LocalShelf(
    val folders: List<LocalFolder> = listOf(defaultFolder),
    val books: List<LocalBook> = emptyList(),
) {
    val privateIds: Set<String> = folders.flatMapTo(mutableSetOf()) { it.vault?.ids.orEmpty() }
    val ids = books.mapTo(mutableSetOf(), LocalBook::id)
    val sortedFolders = folders.sortedByDescending { it.pinned }

    fun folder(id: String) = folders.first { it.id == id }
    fun inFolder(id: String) = if (id.isEmpty()) books else books.filter { it.folderId == id }

    fun addFolder(name: String): LocalShelf {
        val title = name.trim()
        require(title.isNotBlank() && title.length <= 48 && folders.none { it.name == title })
        return copy(folders = folders + LocalFolder(UUID.randomUUID().toString(), title))
    }

    fun changeFolder(folder: LocalFolder): LocalShelf {
        require(folder.name.isNotBlank() && folder.name.length <= 48)
        require(folders.none { it.id != folder.id && it.name == folder.name })
        require(folder(folder.id).vault == null && folder.vault == null)
        return copy(folders = folders.map { if (it.id == folder.id) folder else it })
    }

    fun deleteFolder(id: String): LocalShelf {
        require(id != DEFAULT_LOCAL_FOLDER && folder(id).vault == null)
        return copy(folders = folders.filterNot { it.id == id },
            books = books.map { if (it.folderId == id) it.copy(folderId = DEFAULT_LOCAL_FOLDER) else it })
    }

    fun add(comics: List<ComicSummary>, folderId: String = DEFAULT_LOCAL_FOLDER): LocalShelf {
        require(folder(folderId).vault == null)
        val pending = comics.distinctBy { it.id }.filter { it.id !in ids && it.id !in privateIds }
        require(pending.all { it.id.isNotBlank() })
        val now = System.currentTimeMillis()
        return copy(books = pending.map { LocalBook(it, folderId, now) } + books)
    }

    fun move(selected: Set<String>, target: String?): LocalShelf {
        require(ids.containsAll(selected))
        if (target != null) require(folder(target).vault == null)
        return copy(
            folders = folders.map {
                if (it.coverId in selected && target != it.id) it.copy(coverId = null) else it
            },
            books = books.mapNotNull { if (it.id !in selected) it else target?.let { id -> it.copy(folderId = id) } },
        )
    }

    fun seal(access: FolderAccess): LocalShelf {
        val folder = folder(access.id)
        require(folder.id != DEFAULT_LOCAL_FOLDER && folder.vault == null)
        val content = inFolder(folder.id)
        val ids = content.mapTo(mutableSetOf(), LocalBook::id)
        val nonce = randomBytes(12)
        val plain = JSONObject().put("cover", folder.coverId.orEmpty()).put("books", content.toBookArray()).toString()
        val encrypted = access.cipher(Cipher.ENCRYPT_MODE, nonce, ids).doFinal(plain.toByteArray())
        val locked = folder.copy(coverId = null, vault = FolderVault(access.salt, nonce.encoded(), encrypted.encoded(), ids))
        return copy(folders = folders.map { if (it.id == folder.id) locked else it }, books = books.filterNot { it.folderId == folder.id })
    }

    fun open(access: FolderAccess): LocalShelf {
        val folder = folder(access.id)
        val vault = requireNotNull(folder.vault)
        require(access.salt == vault.salt)
        val plain = access.cipher(Cipher.DECRYPT_MODE, vault.nonce.bytes(), vault.ids).doFinal(vault.ciphertext.bytes())
        val content = JSONObject(plain.decodeToString())
        val entries = content.getJSONArray("books").readBooks().map { it.copy(folderId = folder.id) }
        require(entries.map { it.id }.toSet() == vault.ids)
        val unlocked = folder.copy(coverId = content.optString("cover").ifBlank { null }, vault = null)
        return copy(folders = folders.map { if (it.id == folder.id) unlocked else it }, books = books + entries)
    }

    fun merge(incoming: LocalShelf): LocalShelf {
        // Never overwrite an existing encrypted folder or expose a private book through a plain import.
        val merged = folders.toMutableList()
        val destinations = mutableMapOf<String, String>()
        for (folder in incoming.folders) {
            if (folder.vault == null && merged.any { it.id == folder.id && it.vault != null } &&
                incoming.inFolder(folder.id).all { it.id in privateIds }
            ) continue
            // An existing ID wins over a name that was reused after a rename.
            val same = if (folder.vault != null) merged.firstOrNull { it.vault == folder.vault }
                else merged.firstOrNull { it.id == folder.id && it.vault == null }
                    ?: merged.firstOrNull { it.name == folder.name && it.vault == null && it.id != DEFAULT_LOCAL_FOLDER }
            if (same != null) {
                if (same == defaultFolder && folder.id == DEFAULT_LOCAL_FOLDER &&
                    inFolder(DEFAULT_LOCAL_FOLDER).isEmpty() && merged.none { it.id != same.id && it.name == folder.name }
                ) merged[merged.indexOf(same)] = folder
                destinations[folder.id] = same.id
                continue
            }
            if (folder.vault?.ids?.any { it in privateIds || it in ids } == true) {
                throw SourceException("加锁目录与本机收藏有重复，请在原设备解除对应目录的密码保护后重新备份")
            }
            val id = if (merged.any { it.id == folder.id }) UUID.randomUUID().toString() else folder.id
            var name = folder.name
            var suffix = 1
            while (merged.any { it.name == name }) name = folder.name.take(36) + "（导入${suffix++}）"
            merged.add(folder.copy(id = id, name = name))
            destinations[folder.id] = id
        }
        val hidden = privateIds + incoming.privateIds
        val added = incoming.books.filter { it.id !in ids && it.id !in hidden }
            .map { it.copy(folderId = destinations.getValue(it.folderId)) }
        val combined = books + added
        val destinationsByBook = combined.associate { it.id to it.folderId }
        return LocalShelf(merged.map {
            if (it.coverId != null && destinationsByBook[it.coverId] != it.id) it.copy(coverId = null) else it
        }, combined)
    }

    // A normal import may not remove a local folder protected by a separate password.
    fun replacePublic(incoming: LocalShelf): LocalShelf {
        val keep = folders.filter { it.vault != null }
        return if (keep.isEmpty()) incoming else LocalShelf(listOf(defaultFolder) + keep).merge(incoming)
    }

    fun json(): JSONObject = JSONObject().put("version", 1).put("books", books.toBookArray())
        .put("folders", JSONArray().apply {
            for (folder in folders) {
                val item = JSONObject().put("id", folder.id).put("name", folder.name)
                    .put("pinned", folder.pinned).put("cover", folder.coverId.orEmpty())
                folder.vault?.let {
                    item.put("vault", JSONObject().put("salt", it.salt).put("nonce", it.nonce)
                        .put("encrypted", it.ciphertext).put("ids", JSONArray(it.ids.toList())))
                }
                put(item)
            }
        })

    companion object {
        fun decode(raw: String?): LocalShelf {
            if (raw == null) return LocalShelf()
            if (raw.trimStart().startsWith("[")) return LocalShelf(books = JSONArray(raw).readBooks())
            val root = JSONObject(raw)
            require(root.getInt("version") == 1)
            val items = root.getJSONArray("folders")
            val folders = List(items.length()) { index ->
                val item = items.getJSONObject(index)
                val id = item.getString("id")
                val name = item.getString("name")
                require(id.isNotBlank() && name.isNotBlank() && name.length <= 48)
                val vault = (if (item.has("vault")) item.getJSONObject("vault") else null)?.let {
                    FolderVault(it.getString("salt"), it.getString("nonce"), it.getString("encrypted"),
                        it.getJSONArray("ids").strings().toSet()).also { lock ->
                        require(lock.ids.none { value -> value.isBlank() } && lock.ids.size == it.getJSONArray("ids").length())
                        require(lock.salt.bytes().size == 16 && lock.nonce.bytes().size == 12 && lock.ciphertext.bytes().size >= 16)
                    }
                }
                LocalFolder(id, name, item.optBoolean("pinned"), item.optString("cover").ifBlank { null }, vault)
            }
            val public = folders.filter { it.vault == null }.map { it.id }.toSet()
            require(DEFAULT_LOCAL_FOLDER in public && folders.distinctBy { it.id }.size == folders.size)
            val books = root.getJSONArray("books").readBooks()
            require(books.size == root.getJSONArray("books").length() && books.all { it.folderId in public })
            return LocalShelf(folders, books).also { shelf ->
                require(shelf.ids.none(shelf.privateIds::contains))
                require(shelf.privateIds.size == folders.sumOf { it.vault?.ids?.size ?: 0 })
            }
        }
    }
}

private fun List<LocalBook>.toBookArray() = JSONArray().apply {
    for (book in this@toBookArray) {
        val comic = book.comic
        put(JSONObject().put("id", comic.id).put("title", comic.title)
            .put("author", comic.author).put("cover", comic.cover.orEmpty()).put("tags", JSONArray(comic.tags))
            .put("folder", book.folderId).put("addedAt", book.addedAt).put("updatedAt", book.updatedAt)
            .put("checkedAt", book.checkedAt).put("chapters", JSONArray(book.chapters))
            .put("new", JSONArray(book.newChapters.toList())).put("pinned", book.pinned))
    }
}

private fun JSONArray.strings() = List(length(), ::getString)

private fun JSONArray.readBooks() = List(length()) { index ->
    val item = getJSONObject(index)
    val id = item.getString("id").also { require(it.isNotBlank()) }
    val comic = ComicSummary(id, item.optString("title").ifBlank { "JM$id" }, item.optString("author"),
        item.optString("cover").takeIf { it.startsWith("https://") }, item.optJSONArray("tags")?.strings().orEmpty())
    LocalBook(
        comic = comic,
        folderId = item.optString("folder", DEFAULT_LOCAL_FOLDER),
        addedAt = item.optLong("addedAt", (length() - index).toLong()),
        updatedAt = item.optLong("updatedAt"),
        checkedAt = item.optLong("checkedAt"),
        chapters = item.optJSONArray("chapters")?.strings().orEmpty(),
        newChapters = item.optJSONArray("new")?.strings().orEmpty().toSet(),
        pinned = item.optBoolean("pinned"),
    )
}.distinctBy(LocalBook::id)
