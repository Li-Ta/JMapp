package io.manyu.reader

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import io.jmapp.reader.MainActivity
import io.jmapp.reader.OfflineDownloadService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal abstract class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val downloads get() = (application as ManyuApplication).offline
    private val notifications get() = getSystemService(NotificationManager::class.java)
    private val settings by lazy { applicationContext.extras }
    private val hideDetails get() = settings.getBoolean("privacy.notices", false)
    private val privacyListener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (foreground && key == "privacy.notices") {
            notifications.notify(NOTIFICATION_ID, notification(downloads.state.value.indicator()))
            if (hideDetails) notifications.cancel(RESULT_ID)
        }
    }
    private var foreground = false
    private var latestStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    // https://developer.android.com/develop/background-work/services/fgs/launch
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStart = startId
        if (!foreground) {
            try {
                notifications.createNotificationChannels(
                    listOf(
                        NotificationChannel(CHANNEL, "离线下载", NotificationManager.IMPORTANCE_LOW),
                        NotificationChannel(RESULT_CHANNEL, "下载结果", NotificationManager.IMPORTANCE_DEFAULT),
                    ),
                )
                val initial = notification(downloads.state.value.indicator())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(NOTIFICATION_ID, initial, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                } else {
                    startForeground(NOTIFICATION_ID, initial)
                }
                foreground = true
                settings.registerOnSharedPreferenceChangeListener(privacyListener)
                scheduled = true
            } catch (_: IllegalStateException) {
                return startDenied()
            } catch (_: SecurityException) {
                return startDenied()
            }
            scope.launch {
                try {
                    coroutineScope {
                        val updates = launch {
                            downloads.state.map { it.indicator() }.distinctUntilChanged().collect {
                                notifications.notify(NOTIFICATION_ID, notification(it))
                            }
                        }
                        try {
                            var completed = 0
                            var failed = 0
                            var spaceEvents = 0
                            var reported = 0
                            fun reportResult() {
                                val outcomes = completed + failed + spaceEvents
                                if (reported == outcomes) return
                                reported = outcomes
                                showResult(completed, failed)
                            }
                            downloads.runQueue { outcome ->
                                when (outcome) {
                                    DownloadOutcome.Completed -> completed++
                                    DownloadOutcome.Failed -> {
                                        failed++
                                        reportResult()
                                    }
                                    DownloadOutcome.StorageBlocked -> {
                                        spaceEvents++
                                        reportResult()
                                    }
                                }
                            }
                            reportResult()
                        } finally {
                            updates.cancel()
                            stopDownloadService()
                        }
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    downloads.reportWorkerIssue("后台下载已中断，重新打开应用后可继续")
                }
            }
        }
        if (intent?.action == PAUSE_DOWNLOADS) downloads.pauseAll()
        return START_STICKY
    }

    // https://developer.android.com/develop/background-work/services/fgs/timeout
    override fun onTimeout(startId: Int, fgsType: Int) {
        scope.cancel()
        stopDownloadService()
        downloads.reportWorkerIssue("系统已暂停后台下载，重新打开应用后可继续")
    }

    override fun onDestroy() {
        settings.unregisterOnSharedPreferenceChangeListener(privacyListener)
        scheduled = false
        scope.cancel()
        super.onDestroy()
    }

    private fun startDenied(): Int {
        scheduled = false
        stopSelf(latestStart)
        downloads.reportWorkerIssue(START_DENIED)
        return START_NOT_STICKY
    }

    private fun stopDownloadService() {
        if (foreground) {
            foreground = false
            scheduled = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(latestStart)
        }
    }

    private fun notification(indicator: DownloadIndicator): Notification {
        val appName = getString(R.string.app_name)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (hideDetails) appName else "$appName 离线下载")
            .setContentText(if (hideDetails) "正在处理后台任务" else indicator.text)
            .setContentIntent(openDownloads())
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setCategory(Notification.CATEGORY_PROGRESS)
        if (!hideDetails) builder.setProgress(indicator.total, indicator.done, indicator.total == 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        if (indicator.running) {
            val pause = Intent(this, OfflineDownloadService::class.java).setAction(PAUSE_DOWNLOADS)
            builder.addAction(
                Notification.Action.Builder(
                    android.graphics.drawable.Icon.createWithResource(this, android.R.drawable.ic_media_pause),
                    "暂停全部",
                    PendingIntent.getService(this, 0, pause, PendingIntent.FLAG_IMMUTABLE),
                ).build(),
            )
        }
        return builder.build()
    }

    // https://developer.android.com/develop/ui/compose/notifications/create-notification
    private fun showResult(completed: Int, failed: Int) {
        if (!notifications.areNotificationsEnabled() || !settings.getBoolean("download.notify", true)) return
        val tasks = downloads.state.value.tasks
        val waitingForSpace = tasks.count { it.waitingForSpace && it.error == null && !it.paused }
        val title = when {
            failed > 0 -> "有章节下载失败"
            waitingForSpace > 0 -> "空间不足，下载已暂停"
            tasks.isNotEmpty() -> "离线下载结果"
            else -> "离线下载完成"
        }
        val detail = listOfNotNull(
            "已下载 $completed 章".takeIf { completed > 0 },
            "$failed 章失败，点此查看".takeIf { failed > 0 },
            "$waitingForSpace 章等待可用空间".takeIf { waitingForSpace > 0 },
        ).joinToString(" · ")
        val result = Notification.Builder(this, RESULT_CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(if (hideDetails) getString(R.string.app_name) else title)
            .setContentText(if (hideDetails) "后台任务状态已更新" else detail)
            .setContentIntent(openDownloads())
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .build()
        notifications.notify(RESULT_ID, result)
    }

    private fun openDownloads(): PendingIntent {
        val open = Intent(this, MainActivity::class.java).apply {
            action = OPEN_DOWNLOADS
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun DownloadsState.indicator(): DownloadIndicator {
        val task = tasks.firstOrNull { it.key == active } ?: tasks.firstOrNull(DownloadTask::runnable)
        if (task == null) return DownloadIndicator("正在准备下载队列")
        val waiting = waitReason(task)
        val status = when {
            waiting != null -> waiting.label
            task.pageCount == 0 -> "准备下载"
            else -> "${task.pagesDone} / ${task.pageCount} 页"
        }
        return DownloadIndicator("${task.chapter.title} · $status", task.pageCount, task.pagesDone, hasRunnable)
    }

    private data class DownloadIndicator(val text: String, val total: Int = 0, val done: Int = 0, val running: Boolean = false)

    companion object {
        const val OPEN_DOWNLOADS = "${BuildConfig.APPLICATION_ID}.OPEN_DOWNLOADS"
        private const val PAUSE_DOWNLOADS = "${BuildConfig.APPLICATION_ID}.PAUSE_DOWNLOADS"
        private const val CHANNEL = "offline-downloads"
        private const val RESULT_CHANNEL = "offline-download-results"
        private const val NOTIFICATION_ID = 10
        private const val RESULT_ID = 11
        private const val START_DENIED = "暂时无法启动后台下载，重新打开应用后可继续"
        private var scheduled = false

        // Called while an activity is visible. The service owns the worker once launched.
        fun start(context: Context, downloads: OfflineDownloads) {
            if (scheduled) return
            scheduled = true
            try {
                ContextCompat.startForegroundService(context, Intent(context, OfflineDownloadService::class.java))
            } catch (_: IllegalStateException) {
                scheduled = false
                downloads.reportWorkerIssue(START_DENIED)
            } catch (_: SecurityException) {
                scheduled = false
                downloads.reportWorkerIssue(START_DENIED)
            }
        }
    }
}
