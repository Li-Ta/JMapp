package io.jmapp.reader

import androidx.core.content.FileProvider
import io.manyu.reader.BackupJobService
import io.manyu.reader.DownloadService
import io.manyu.reader.FollowJobService
import io.manyu.reader.ReaderActivity
import io.manyu.reader.SubscriptionJobService

// Android persists these names in launcher shortcuts, pending intents and scheduled jobs.
// Keep the system entry points stable when updating an existing installation.
class MainActivity : ReaderActivity()
internal class OfflineDownloadService : DownloadService()
internal class BackupJob : BackupJobService()
internal class FollowUpdateJob : FollowJobService()
internal class SubscriptionJob : SubscriptionJobService()
internal class UpdateApkProvider : FileProvider()
