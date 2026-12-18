package io.manyu.reader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.jmapp.reader.FollowUpdateJob
import io.jmapp.reader.MainActivity
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

internal data class FollowedComic(
    val id: String,
    val title: String,
    val token: String,
    val seen: Set<String>,
    val updates: List<FollowedChapterUpdate> = emptyList(),
)

internal data class FollowedChapterUpdate(val chapter: Chapter, val discoveredAt: Long)

private const val FOLLOW_HISTORY_LIMIT = 30

// Older rows did not have "updates". A corrupted list must never be treated
// as an empty collection during backup or the next write to the datastore.
internal fun decodeFollows(raw: String?): List<FollowedComic> {
    val source = JSONArray(raw ?: "[]")
    val ids = mutableSetOf<String>()
    val tokens = mutableSetOf<String>()
    fun identifier(value: Any) = (value as? String)?.takeIf(String::isNotBlank)
        ?: throw IllegalArgumentException("Missing follow identifier")
    return List(source.length()) { index ->
        val item = source.getJSONObject(index)
        val id = identifier(item.get("id"))
        val token = identifier(item.get("token"))
        require(ids.add(id) && tokens.add(token))
        val chapters = item.getJSONArray("seen")
        val recent = if (item.has("updates")) item.getJSONArray("updates") else JSONArray()
        val updates = List(recent.length()) { position ->
            val update = recent.getJSONObject(position)
            val chapter = identifier(update.get("id"))
            val time = update.getLong("discoveredAt").also { require(it > 0) }
            FollowedChapterUpdate(Chapter(chapter, update.optString("title").ifBlank { "JM$chapter" }), time)
        }
        FollowedComic(
            id, item.getString("title"), token,
            (0 until chapters.length()).mapTo(mutableSetOf()) { identifier(chapters.get(it)) },
            updates.take(FOLLOW_HISTORY_LIMIT),
        )
    }
}

internal fun FollowedComic.recordChapters(comic: ComicDetail, now: Long): FollowedComic {
    val newChapters = comic.chapters.filterNot { it.id in seen }.distinctBy(Chapter::id)
    if (newChapters.isEmpty()) return this
    val recent = if (seen.isEmpty()) updates else {
        (newChapters.asReversed().map { FollowedChapterUpdate(it, now) } + updates)
            .distinctBy { it.chapter.id }.take(FOLLOW_HISTORY_LIMIT)
    }
    return copy(title = comic.summary.title, seen = seen + newChapters.map(Chapter::id), updates = recent)
}

private val Context.followPreferences by preferencesDataStore(name = "follow_updates")
private val followsKey = stringPreferencesKey("comics")

internal class FollowUpdates(
    private val context: Context,
    private val scope: CoroutineScope,
    private val loadComic: suspend (String) -> ComicDetail,
) {
    private val store = context.followPreferences
    private val changes = Mutex()
    private val checks = Mutex()
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val scheduler = context.getSystemService(JobScheduler::class.java)
    private val settings = context.extras
    private val local = LocalFavorites(context)
    private val privacyListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (key == "privacy.notices" && prefs.getBoolean(key, false)) {
            scope.launch { clearDetailedNotices() }
        }
    }
    val comics = combine(store.data, local.privateIds) { values, hidden ->
        decodeFollows(values[followsKey]).filterNot { it.id in hidden }
    }.catch { emit(emptyList()) }

    init {
        settings.registerOnSharedPreferenceChangeListener(privacyListener)
        if (settings.getBoolean("privacy.notices", false)) scope.launch { clearDetailedNotices() }
        scope.launch { comics.collect { schedule(it.isNotEmpty()) } }
        scope.launch {
            local.privateIds.catch { emit(emptySet()) }.collect { hidden ->
                changes.withLock { hidden.forEach { notifications.cancel(it, NOTIFICATION_ID) } }
            }
        }
    }

    private suspend fun clearDetailedNotices() = changes.withLock {
        // Notifications already displayed before hiding details are not redacted by Android.
        notifications.activeNotifications.filter {
            it.id == NOTIFICATION_ID && it.notification.channelId == CHANNEL &&
                it.notification.visibility != Notification.VISIBILITY_SECRET
        }.forEach { notifications.cancel(it.tag, NOTIFICATION_ID) }
    }

    suspend fun backup(excludeIds: Set<String>): String {
        val hidden = local.privateIds.first() + excludeIds
        return encode(decodeFollows(store.data.first()[followsKey]).filterNot { it.id in hidden })
    }

    suspend fun restore(raw: String, replace: Boolean) {
        val incoming = decodeFollows(raw)
        changes.withLock {
            val hidden = local.privateIds.first()
            var removed: Set<String> = emptySet()
            store.edit { values ->
                val existing = decodeFollows(values[followsKey])
                val keep = if (replace) existing.filter { it.id in hidden } else existing
                val restored = incoming.filterNot { it.id in hidden }.map { it.copy(token = UUID.randomUUID().toString()) }
                val merged = keep.associateBy { it.id }.toMutableMap()
                for (item in restored) {
                    val old = merged[item.id]
                    merged[item.id] = if (old == null) item else old.copy(
                        seen = old.seen + item.seen,
                        updates = (old.updates + item.updates).sortedByDescending { it.discoveredAt }
                            .distinctBy { it.chapter.id }.take(FOLLOW_HISTORY_LIMIT),
                    )
                }
                if (replace) removed = existing.mapTo(mutableSetOf()) { it.id } - merged.keys
                values[followsKey] = encode(merged.values)
            }
            removed.forEach { notifications.cancel(it, NOTIFICATION_ID) }
        }
    }

    suspend fun setFollowed(selected: List<ComicSummary>, enabled: Boolean) {
        val changed = changes.withLock {
            val added = mutableSetOf<String>()
            val hidden = if (enabled) local.privateIds.first() else emptySet()
            store.edit { preferences ->
                val current = decodeFollows(preferences[followsKey]).associateBy(FollowedComic::id).toMutableMap()
                for (comic in selected) {
                    if (enabled && comic.id !in current && comic.id !in hidden) {
                        current[comic.id] = FollowedComic(comic.id, comic.title, UUID.randomUUID().toString(), emptySet())
                        added.add(comic.id)
                    } else if (!enabled) {
                        current.remove(comic.id)
                    }
                }
                preferences[followsKey] = encode(current.values)
            }
            if (!enabled) selected.forEach { notifications.cancel(it.id, NOTIFICATION_ID) }
            added
        }
        if (changed.isNotEmpty()) scope.launch { check(changed) }
    }

    suspend fun check(ids: Set<String>? = null): Boolean = checks.withLock {
        var retry = false
        for (entry in comics.first().filter { ids == null || it.id in ids }) {
            try {
                if (entry.id in local.privateIds.first()) continue
                val comic = loadComic(entry.id)
                require(comic.summary.id == entry.id)
                if (comic.chapters.isEmpty()) continue
                changes.withLock applyUpdate@ {
                    val current = comics.first().firstOrNull { it.id == entry.id && it.token == entry.token }
                        ?: return@applyUpdate
                    val updated = current.recordChapters(comic, System.currentTimeMillis())
                    if (updated === current) return@applyUpdate
                    val newChapters = if (current.seen.isEmpty()) emptyList()
                        else comic.chapters.filterNot { it.id in current.seen }.distinctBy(Chapter::id)
                    if (newChapters.isNotEmpty() && !comic.needsPurchase && settings.getBoolean("download.auto", false)) {
                        if (current.id in local.privateIds.first()) return@applyUpdate
                        val downloads = (context.applicationContext as ManyuApplication).offline
                        val request = ChapterDownloadRequest(
                            comic, newChapters.mapTo(mutableSetOf(), Chapter::id),
                            wifiOnly = settings.getBoolean("download.autoWifi", true),
                        )
                        if (downloads.enqueue(listOf(request)) > 0) DownloadService.start(context, downloads)
                    }
                    store.edit { preferences ->
                        preferences[followsKey] = encode(decodeFollows(preferences[followsKey]).map {
                            if (it.token == current.token) updated else it
                        })
                    }
                    if (newChapters.isNotEmpty() && notificationsEnabled() && current.id !in local.privateIds.first()) {
                        notifyUpdate(comic.summary, newChapters)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                retry = true
                Log.d("Manyu", "Could not check a followed comic", error)
            }
        }
        retry
    }

    fun notificationsEnabled(): Boolean = notifications.areNotificationsEnabled() &&
        notifications.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE

    // https://developer.android.com/reference/android/app/job/JobInfo.Builder#setPersisted(boolean)
    private fun schedule(enabled: Boolean) {
        try {
            if (!enabled) {
                scheduler.cancel(JOB_ID)
            } else if (scheduler.getPendingJob(JOB_ID) == null) {
                val job = JobInfo.Builder(JOB_ID, ComponentName(context, FollowUpdateJob::class.java))
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPeriodic(TimeUnit.HOURS.toMillis(6))
                    .setPersisted(true)
                    .build()
                if (scheduler.schedule(job) != JobScheduler.RESULT_SUCCESS) {
                    Log.w("Manyu", "Could not schedule follow updates")
                }
            }
        } catch (error: RuntimeException) {
            Log.w("Manyu", "Could not configure follow updates", error)
        }
    }

    private fun notifyUpdate(comic: ComicSummary, chapters: List<Chapter>) {
        val hide = settings.getBoolean("privacy.notices", false)
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "追更提醒", NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(context, MainActivity::class.java).apply {
            action = OPEN_CHAPTER
            data = Uri.Builder().scheme("jmapp").authority("follow").appendPath(comic.id).appendPath(chapters.first().id).build()
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_more)
            .setContentTitle("${context.getString(R.string.app_name)} 追更提醒")
            .setContentText(if (hide) "关注的作品有新章节，点此查看" else "${comic.title} 新增 ${chapters.size} 章 · ${chapters.first().title}")
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(if (hide) Notification.VISIBILITY_SECRET else Notification.VISIBILITY_PRIVATE)
            .build()
        notifications.notify(comic.id, NOTIFICATION_ID, notification)
    }

    private fun encode(items: Collection<FollowedComic>): String = JSONArray().apply {
        for (entry in items) {
            put(JSONObject().put("id", entry.id).put("title", entry.title).put("token", entry.token)
                .put("seen", JSONArray(entry.seen.toList()))
                .put("updates", JSONArray().apply {
                    for (update in entry.updates) {
                        put(JSONObject().put("id", update.chapter.id).put("title", update.chapter.title)
                            .put("discoveredAt", update.discoveredAt))
                    }
                }))
        }
    }.toString()

    companion object {
        const val OPEN_CHAPTER = "${BuildConfig.APPLICATION_ID}.OPEN_FOLLOW_CHAPTER"
        private const val JOB_ID = 151
        private const val NOTIFICATION_ID = 12
        private const val CHANNEL = "follow-updates"
    }
}

// https://developer.android.com/reference/android/app/job/JobService
internal abstract class FollowJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch {
            val retry = (application as ManyuApplication).follows.check()
            ensureActive()
            work = null
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        work = null
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
