package io.jmapp.reader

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
import android.net.Uri
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
    val comics = store.data.catch { if (it is IOException) emit(emptyPreferences()) else throw it }
        .map { decode(it[followsKey]) }

    init {
        scope.launch { comics.collect { schedule(it.isNotEmpty()) } }
    }

    suspend fun setFollowed(selected: List<ComicSummary>, enabled: Boolean) {
        val changed = changes.withLock {
            val added = mutableSetOf<String>()
            store.edit { preferences ->
                val current = decode(preferences[followsKey]).associateBy(FollowedComic::id).toMutableMap()
                for (comic in selected) {
                    if (enabled && comic.id !in current) {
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
                val comic = loadComic(entry.id)
                if (comic.chapters.isEmpty()) continue
                changes.withLock applyUpdate@ {
                    val current = comics.first().firstOrNull { it.id == entry.id && it.token == entry.token }
                        ?: return@applyUpdate
                    val updated = current.recordChapters(comic, System.currentTimeMillis())
                    if (updated === current) return@applyUpdate
                    store.edit { preferences ->
                        preferences[followsKey] = encode(decode(preferences[followsKey]).map {
                            if (it.token == current.token) updated else it
                        })
                    }
                    if (current.seen.isNotEmpty() && notificationsEnabled()) {
                        val newChapters = comic.chapters.filterNot { it.id in current.seen }.distinctBy(Chapter::id)
                        notifyUpdate(comic.summary, newChapters)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                retry = true
                Log.d("JMapp", "Could not check a followed comic", error)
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
                    Log.w("JMapp", "Could not schedule follow updates")
                }
            }
        } catch (error: RuntimeException) {
            Log.w("JMapp", "Could not configure follow updates", error)
        }
    }

    private fun notifyUpdate(comic: ComicSummary, chapters: List<Chapter>) {
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "追更提醒", NotificationManager.IMPORTANCE_DEFAULT))
        val open = Intent(context, MainActivity::class.java).apply {
            action = OPEN_CHAPTER
            data = Uri.Builder().scheme("jmapp").authority("follow").appendPath(comic.id).appendPath(chapters.first().id).build()
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_more)
            .setContentTitle("JMapp 追更提醒")
            .setContentText("${comic.title} 新增 ${chapters.size} 章 · ${chapters.first().title}")
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()
        notifications.notify(comic.id, NOTIFICATION_ID, notification)
    }

    private fun decode(raw: String?): List<FollowedComic> = runCatching {
        val source = JSONArray(raw ?: "[]")
        List(source.length()) { index ->
            val item = source.getJSONObject(index)
            val chapters = item.getJSONArray("seen")
            val recent = item.optJSONArray("updates")
            val updates = (0 until minOf(recent?.length() ?: 0, FOLLOW_HISTORY_LIMIT)).mapNotNull { index ->
                val update = recent?.optJSONObject(index) ?: return@mapNotNull null
                val id = update.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
                val time = update.optLong("discoveredAt").takeIf { it > 0 } ?: return@mapNotNull null
                FollowedChapterUpdate(Chapter(id, update.optString("title").ifBlank { "JM$id" }), time)
            }
            FollowedComic(
                item.getString("id"), item.getString("title"), item.getString("token"),
                (0 until chapters.length()).mapTo(mutableSetOf(), chapters::getString),
                updates,
            )
        }
    }.getOrDefault(emptyList())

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
        const val OPEN_CHAPTER = "io.jmapp.reader.OPEN_FOLLOW_CHAPTER"
        private const val JOB_ID = 151
        private const val NOTIFICATION_ID = 12
        private const val CHANNEL = "follow-updates"
    }
}

// https://developer.android.com/reference/android/app/job/JobService
internal class FollowUpdateJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        work = scope.launch {
            val retry = (application as JMappApplication).follows.check()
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
