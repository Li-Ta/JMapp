package io.manyu.reader

import android.content.SharedPreferences
import java.io.IOException
import java.lang.reflect.Proxy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupDataTest {
    @Test
    fun backupSettingsRequireSuccessfulSynchronousWrites() {
        var writes = 0
        var canWrite = false
        val type = SharedPreferences.Editor::class.java
        val editor = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, _ ->
            assertEquals("commit", method.name)
            writes++
            canWrite
        } as SharedPreferences.Editor

        assertThrows(IOException::class.java) { editor.commitBackupSettings() }
        canWrite = true
        editor.commitBackupSettings()
        assertEquals(2, writes)
    }

    @Test
    fun importingOptionsCannotEnableCleanupOrMeteredDownloads() {
        val local = mapOf("privacy.keep" to 0, "download.auto" to false, "download.autoWifi" to true)
        val previousVersion = JSONObject().put("privacy.keep", 1).put("download.auto", true).put("download.autoWifi", false)
        assertEquals(0, backupOptions(local, emptySet()).length())
        for (replace in listOf(false, true)) {
            val changes = mergeBackupOptions(local, previousVersion, replace, emptySet(), emptySet())
            assertTrue(changes.keys.intersect(local.keys).isEmpty())
        }
    }

    @Test
    fun subscriptionsMergeBothBaselinesAndFilterPrivateIdentifiers() {
        val hidden = setOf("9988")
        val local = mapOf("discover.subs" to """{"test":{"seen":"1","fresh":"2"}}""")
        val incoming = JSONObject().put("discover.subs", """{"test":{"seen":"3\n9988","fresh":"4"},"hidden":{"term":{"text":"JM9988"}}}""")
            .put("discover.reset", "9988\n5")
        val merged = mergeBackupOptions(local, incoming, false, hidden, emptySet())
        assertEquals("5", merged["discover.reset"])
        val subs = JSONObject(merged["discover.subs"].toString())
        assertFalse(subs.has("hidden"))
        assertEquals("1\n3", subs.getJSONObject("test").getString("seen"))
        assertEquals("2\n4", subs.getJSONObject("test").getString("fresh"))
        val history = LibraryBackup(searches = listOf(SearchTerm("jm 9988"), SearchTerm("5")))
        assertEquals(listOf("5"), history.withoutPrivate(hidden).searches.map { it.text })
    }

    @Test
    fun olderReadingBackupCannotOverwritePrivateProgressOrCustomSettings() {
        val history = ReadingHistorySnapshot(mapOf("1" to ComicReading("1"), "2" to ComicReading("2")), emptyList())
        val settings = ReadingAppearanceSnapshot(Appearance(), mapOf("1" to ReaderPreferences(), "2" to ReaderPreferences()))
        val imported = decodeReadingBackup(encodeReadingBackup(ReadingBackupData(history, settings))).withoutPrivate(setOf("1"))
        assertEquals(setOf("2"), imported.history.books.keys)
        assertEquals(setOf("2"), imported.appearance.books.keys)
    }

    @Test
    fun oldFollowsAreSupportedButMalformedDataDoesNotBecomeAnEmptyShelf() {
        val item = JSONObject().put("title", "A").put("id", "1").put("seen", JSONArray(listOf("3"))).put("token", "abc")
        val rows = JSONArray().put(item)
        assertEquals(setOf("3"), decodeFollows(rows.toString()).single().seen)
        assertTrue(decodeFollows(null).isEmpty())
        assertThrows(Exception::class.java) { decodeFollows("[{") }
        assertThrows(IllegalArgumentException::class.java) { decodeFollows(JSONArray().put(item).put(item).toString()) }
        item.put("seen", JSONArray("[null]"))
        assertThrows(IllegalArgumentException::class.java) { decodeFollows(rows.toString()) }
    }

    @Test
    fun scheduledSnapshotNamesStayUniqueAfterAClockAdjustment() {
        val last = 1_800_000_000_000L
        assertEquals(last, nextSnapshotTime(last, null))
        assertEquals(last + 1, nextSnapshotTime(last, last))
        assertEquals(last + 1, nextSnapshotTime(last - 60_000L, last))
    }

    @Test
    fun fullBackupIsValidatedBeforeItCanReplaceAnotherCopy() {
        val defaults = Appearance()
        val reading = ReadingBackupData(ReadingHistorySnapshot(emptyMap(), emptyList()),
            ReadingAppearanceSnapshot(defaults, emptyMap()))
        val theme = JSONObject().put("style", defaults.uiStyle.name).put("lastLiquid", defaults.lastLiquidStyle.name)
            .put("theme", defaults.themeMode.name).put("warm", 0).put("dim", 0).put("speed", defaults.autoScrollSpeed.name)
        val data = JSONObject().put("format", "jmapp-data").put("version", 1)
            .put("reading", JSONObject(encodeReadingBackup(reading))).put("appearance", theme)
            .put("options", JSONObject()).put("library", LibraryBackup().encode()).put("favorites", LocalShelf().json())
            .put("tasks", JSONArray()).put("visits", JSONArray()).put("follows", JSONArray())
        assertTrue(decodeFullBackup(JSONObject(data.toString())).favorites.books.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { decodeFullBackup(data.put("version", 2)) }
        data.put("version", 1)
        data.put("follows", JSONArray("""[{"token":"test","id":"1","title":"A","seen":[null]}]"""))
        assertThrows(IllegalArgumentException::class.java) { decodeFullBackup(data) }
    }

    @Test
    fun webDavRequiresAUsableVersionBeforeChangingEitherCopy() {
        fun condition(etag: String?, time: String? = null) = RemoteBackup(byteArrayOf(), etag, time).writeCondition()
        assertEquals("If-None-Match" to "*", (null as RemoteBackup?).writeCondition())
        assertEquals("If-Match" to "\"42\"", condition("\"42\""))
        val modified = "Wed, 21 Oct 2015 07:28:00 GMT"
        assertEquals("If-Unmodified-Since" to modified, condition("W/\"42\"", modified))
        for (invalid in listOf(null, "*", "", "W/\"42\"", "\"a\",\"b\"")) {
            assertThrows(SourceException::class.java) { condition(invalid, "invalid date") }
        }
    }

    @Test
    fun encryptedBackupRoundTripsAndRejectsWrongPasswordOrTampering() {
        val secret = "仅测试-设备迁移"
        val data = """{"title":"不应出现在备份明文中的书名","n":6}"""
        val bytes = encryptBackup(data, secret)
        assertFalse(bytes.decodeToString().contains("不应出现在备份明文中的书名"))
        assertEquals(data, decryptBackup(bytes, secret))
        assertThrows(SourceException::class.java) { decryptBackup(bytes, "incorrect password") }
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        assertThrows(SourceException::class.java) { decryptBackup(bytes, secret) }
        assertThrows(SourceException::class.java) { encryptBackup(data, "short") }
        assertThrows(SourceException::class.java) { decryptBackup(byteArrayOf(0), secret) }
    }

    @Test
    fun webDavRequiresHttpsAndDoesNotAllowInlineCredentials() {
        fun endpoint(url: String) = DavConfig(url, "tester", "test-password").endpoint()
        assertEquals("https://example.org/path/JMapp-sync.jmb", endpoint("https://example.org/path/").toString())
        assertEquals("https://example.org/path/JMapp-sync.jmb", endpoint("https://example.org/path").toString())
        for (address in listOf("http://example.org/", "https://u:p@example.org/", "https://example.org/a?key=x",
            "https://example.org/a#other", "example.org")) {
            assertThrows(SourceException::class.java) { endpoint(address) }
        }
    }

    @Test
    fun optionsExcludeSecretsAndMergeSubscriptionsWithoutDisablingPrivacy() {
        val options = mapOf(
            "privacy.pin" to "pin", "reader.password" to "pw", "webdav.auth" to "secret",
            "reader.progress.12" to "hidden", "reader.progress.34" to "newer", "discover.authors" to "A\nB",
            "privacy.notices" to true, "privacy.stats" to false, "privacy.delay" to 0,
            "discover.subs" to """{"mine":{"name":"A"}}""",
        )
        val exported = backupOptions(options, setOf("12"))
        for (name in listOf("privacy.pin", "reader.password", "webdav.auth", "reader.progress.12")) assertFalse(exported.has(name))
        val imported = JSONObject().put("privacy.notices", false).put("privacy.stats", true).put("privacy.delay", 600)
            .put("reader.progress.34", "older").put("discover.authors", "B\nC")
            .put("discover.subs", """{"other":{"name":"B"}}""")
        val merged = mergeBackupOptions(options, imported, false, setOf("12"), setOf("34"))
        assertEquals("newer", merged["reader.progress.34"])
        assertEquals("A\nB\nC", merged["discover.authors"])
        assertEquals(2, JSONObject(merged.getValue("discover.subs") as String).length())
        val replaced = mergeBackupOptions(options, imported, true, setOf("12"), emptySet())
        assertEquals("B\nC", replaced["discover.authors"])
        assertEquals(true, replaced["privacy.notices"])
        assertEquals(false, replaced["privacy.stats"])
        assertEquals(0, replaced["privacy.delay"])
    }

    @Test
    fun libraryMergesDistinctSearchesAndTags() {
        val local = LibraryBackup(listOf(SearchTerm("a")), listOf("旅行"))
        val incoming = LibraryBackup(listOf(SearchTerm("a"), SearchTerm("b")), listOf("旅行", "日常"))
        val result = local.merge(LibraryBackup.decode(incoming.encode()))
        assertEquals(listOf("a", "b"), result.searches.map { it.text })
        assertEquals(2, result.blocked.size)
    }

    @Test
    fun hiddenTitlesStayOutOfHistoryAndDownloadManifests() {
        val id = "1201"
        val book = ComicSummary(id, "星空", "作者", null)
        val chapter = Chapter("9", "终章")
        val progress = ReadingProgress(book, chapter, ReadingPosition())
        val history = ReadingHistorySnapshot(mapOf(id to ComicReading(id)), listOf(progress)).withoutPrivate(setOf(id))
        assertTrue(history.books.isEmpty())
        assertTrue(history.recent.isEmpty())
        val detail = ComicDetail(book, "", emptyList(), listOf(chapter), false)
        val task = DownloadTask(detail, chapter, DownloadLocation("/device/private"), wifiOnly = true)
        assertEquals(0, backupTasks(listOf(task), setOf(id)).length())
        val saved = backupTasks(listOf(task), emptySet())
        assertFalse(saved.toString().contains("/device/private"))
        val restored = decodeBackupTasks(saved).single()
        assertTrue(restored.wifiOnly)
        assertEquals(setOf("9"), restored.chapterIds)
    }
}
