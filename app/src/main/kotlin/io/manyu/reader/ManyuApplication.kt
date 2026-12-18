package io.manyu.reader

import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

internal class ManyuApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val diskCache by lazy { ReaderDiskCache(this) }
    val account by lazy { AccountSource(this) }
    private val sourceDelegate = lazy {
        JmComicSource(
            diskCache, account,
            privateReading = { extras.getBoolean("privacy.read", false) },
            privateSearch = { extras.getBoolean("privacy.search", false) },
        )
    }
    val source by sourceDelegate
    val downloadNetwork by lazy { DownloadNetwork(this) }
    val offline by lazy { OfflineDownloads(this, source, appScope, downloadNetwork) }
    val follows by lazy { FollowUpdates(this, appScope, source::updatedDetail) }
    val updates by lazy { AppUpdates(this, appScope) }
    val updateDownloads by lazy { AppUpdateDownloads(this, appScope) }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Android 14 stopped dispatching foreground memory pressure callbacks.
        @Suppress("DEPRECATION")
        val threshold = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        } else {
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        }
        if (sourceDelegate.isInitialized() && level >= threshold) {
            source.clearImageMemory()
        }
    }
}
