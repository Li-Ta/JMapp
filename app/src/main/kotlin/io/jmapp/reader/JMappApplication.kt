package io.jmapp.reader

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

internal class JMappApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val diskCache by lazy { ReaderDiskCache(this) }
    val account by lazy { AccountSource(this) }
    val source by lazy { JmComicSource(diskCache, account) }
    val downloadNetwork by lazy { DownloadNetwork(this) }
    val offline by lazy { OfflineDownloads(this, source, appScope, downloadNetwork) }
    val follows by lazy { FollowUpdates(this, appScope, source::updatedDetail) }
    val updates by lazy { AppUpdates(this, appScope) }
    val updateDownloads by lazy { AppUpdateDownloads(this, appScope) }
}
