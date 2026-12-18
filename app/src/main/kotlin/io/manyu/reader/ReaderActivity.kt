
package io.manyu.reader

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.KeyEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.animation.doOnEnd
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

abstract class ReaderActivity : ComponentActivity() {
    private var openDownloadRequests by mutableIntStateOf(0)
    private val readerModel: ReaderViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        // https://developer.android.com/develop/ui/compose/system/setup-e2e
        enableEdgeToEdge()
        // https://developer.android.com/develop/ui/views/launch/splash-screen#customize-animation
        if (savedInstanceState == null && ValueAnimator.areAnimatorsEnabled() && !Options(extras.all).reduced) {
            splashScreen.setOnExitAnimationListener { splash ->
                val rise = 14f * resources.displayMetrics.density
                AnimatorSet().apply {
                    playTogether(
                        ObjectAnimator.ofFloat(splash.iconView, View.TRANSLATION_Y, -rise),
                        ObjectAnimator.ofFloat(splash.view, View.ALPHA, 0f),
                    )
                    duration = 260L
                    interpolator = AccelerateDecelerateInterpolator()
                    doOnEnd { splash.remove() }
                    start()
                }
            }
        }
        if (savedInstanceState == null) handleLaunch(intent)
        val app = application as ManyuApplication
        val offline = app.offline
        val updateDownloads = app.updateDownloads
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                offline.state.map { state -> state.queueRevision.takeIf { state.hasRunnable } }.distinctUntilChanged().collect {
                    if (it != null) DownloadService.start(applicationContext, offline)
                }
            }
        }
        // https://developer.android.com/guide/components/activities/secure-bal
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                updateDownloads.state.collect { state ->
                    val ready = state as? AppUpdateDownloadState.Ready ?: return@collect
                    if (!ready.installRequested || !packageManager.canRequestPackageInstalls()) return@collect
                    updateDownloads.requestInstall(ready.version, false)
                    try {
                        startActivity(updateInstallerIntent(this@ReaderActivity, ready.file))
                    } catch (_: ActivityNotFoundException) {
                        updateDownloads.requestInstall(ready.version, false, "找不到系统安装器")
                    } catch (_: SecurityException) {
                        updateDownloads.requestInstall(ready.version, false, "系统未允许${getString(R.string.app_name)}安装应用，可重试授权")
                    } catch (_: IllegalArgumentException) {
                        updateDownloads.requestInstall(ready.version, false, "无法打开新版安装包，请清除安装包后重试")
                    }
                }
            }
        }
        setContent {
            // Never compose private screens with the temporary defaults during cold start.
            val appearance = when (val state = readerModel.storedAppearance.collectAsStateWithLifecycle(LoadState.Loading).value) {
                LoadState.Loading -> return@setContent
                is LoadState.Ready -> state.data
                is LoadState.Failed -> {
                    JMTheme {
                        Surface(Modifier.fillMaxSize()) {
                            Box(contentAlignment = Alignment.Center) {
                                StatusPanel(state.message, "重试") { recreate() }
                            }
                        }
                    }
                    return@setContent
                }
            }
            JMTheme(style = appearance.uiStyle, themeMode = appearance.themeMode) {
                ManyuApp(window, readerModel, viewModel(), openDownloadRequests, app.updates, updateDownloads, appearance)
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (readerHandlesVolume(keyCode)) {
            readerModel.moveReaderByScreen(if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) 1 else -1)
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        readerHandlesVolume(keyCode) || super.onKeyUp(keyCode, event)

    private fun readerHandlesVolume(keyCode: Int): Boolean =
        (keyCode == KeyEvent.KEYCODE_VOLUME_UP || keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) &&
            readerModel.screen.value is Screen.Reader && readerModel.appearance.value.volumeKeyScroll &&
            readerModel.pages.value is LoadState.Ready

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunch(intent)
    }

    private fun handleLaunch(intent: Intent) {
        when (intent.action) {
            // https://developer.android.com/develop/ui/compose/sharing/receive
            Intent.ACTION_SEND -> {
                if (intent.type != "text/plain") return
                val text = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }.getOrNull()
                val link = text?.let(::parseJmLink)
                if (link != null) readerModel.openJmLink(link)
                else Toast.makeText(this, "未识别到 JM 漫画链接", Toast.LENGTH_SHORT).show()
            }
            "${BuildConfig.APPLICATION_ID}.SUBSCRIPTIONS" -> readerModel.showTool(ToolPage.Subscriptions)
            DownloadService.OPEN_DOWNLOADS -> openDownloadRequests++
            FollowUpdates.OPEN_CHAPTER -> {
                val address = intent.data ?: return
                if (address.scheme != "jmapp" || address.authority != "follow") return
                val ids = address.pathSegments
                if (ids.size == 2 && ids.all { id -> id.length in 1..32 && id.all { it in '0'..'9' } }) {
                    readerModel.openFollowNotification(ids[0], ids[1])
                }
            }
        }
    }
}

@Composable
private fun ManyuApp(
    window: Window,
    model: ReaderViewModel,
    accountModel: AccountViewModel,
    openDownloadRequests: Int,
    updates: AppUpdates,
    updateDownloads: AppUpdateDownloads,
    appearance: Appearance,
) {
    val destination by model.screen.collectAsStateWithLifecycle()
    val appName = stringResource(R.string.app_name)
    val tab by model.tab.collectAsStateWithLifecycle()
    val allRecent by model.recent.collectAsStateWithLifecycle()
    val options = LocalOptions.current
    val reader = destination as? Screen.Reader
    val readerComicId = reader?.comic?.summary?.id
    val readerPreferences = if (readerComicId == null) null else key(readerComicId) {
        remember(model, readerComicId) { model.readerPreferences(readerComicId) }
            .collectAsStateWithLifecycle(initialValue = null).value
    }
    var immersive by rememberSaveable(reader?.comic?.summary?.id) { mutableStateOf(false) }
    var showReaderSettings by rememberSaveable { mutableStateOf(false) }
    val favoriteEditor by accountModel.favoriteEditor.collectAsStateWithLifecycle()
    val favorites by accountModel.favorites.collectAsStateWithLifecycle()
    val localModel: LocalFavoritesViewModel = viewModel()
    val local by localModel.state.collectAsStateWithLifecycle()
    val recent = remember(allRecent, local) {
        if (local.loading || local.error != null) emptyList() else allRecent.filterNot { it.comic.id in local.privateIds }
    }
    val latest = recent.firstOrNull()?.takeUnless { options.flag("privacy.hideRecent") || options.flag("privacy.read") }
    val readerSession = rememberSaveable(readerComicId, saver = ReaderSession.Saver) { ReaderSession() }
    var readerComments by rememberSaveable(readerComicId) { mutableStateOf(false) }
    var quickComic by remember { mutableStateOf<ComicSummary?>(null) }
    val shelf = rememberShelf(model, local, recent, favorites.comics) { quickComic = it }
    LaunchedEffect(favorites.comics) { model.discovery.cloudIds = favorites.comics.map { it.id }.toSet() }
    val favoriteActions: (ComicSummary) -> Unit = { comic ->
        if (comic.id in local.ids || comic.id in local.privateIds) quickComic = comic
        else localModel.setSaved(comic, true)
    }
    val updateState by updates.state.collectAsStateWithLifecycle()
    val updateDownload by updateDownloads.state.collectAsStateWithLifecycle()
    var authorizationTarget by rememberSaveable { mutableStateOf<String?>(null) }
    // https://developer.android.com/reference/androidx/activity/result/contract/ActivityResultContracts.OpenDocumentTree
    val downloadLocationPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val expected = authorizationTarget?.let(android.net.Uri::parse)
        authorizationTarget = null
        if (tree != null) {
            if (expected == null) model.selectDownloadLocation(tree)
            else model.reauthorizeDownloadLocation(expected, tree)
        }
    }
    // https://developer.android.com/training/data-storage/shared/documents-files
    val exportReadingPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri?.let(model::exportReadingBackup)
    }
    val importReadingPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::importReadingBackup)
    }
    val reauthorizeDownload: (android.net.Uri) -> Unit = { tree ->
        authorizationTarget = tree.toString()
        downloadLocationPicker.launch(tree)
    }
    var followNotificationsReady by remember { mutableStateOf(model.followNotificationsEnabled()) }
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        followNotificationsReady = model.followNotificationsEnabled()
    }
    val context = LocalContext.current
    var installAllowed by remember { mutableStateOf(context.packageManager.canRequestPackageInstalls()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        followNotificationsReady = model.followNotificationsEnabled()
        installAllowed = context.packageManager.canRequestPackageInstalls()
        updates.check()
    }
    // Keep the grid's item keys when the first reading adds a resume card above the comics.
    // https://developer.android.com/reference/kotlin/androidx/compose/foundation/lazy/grid/package-summary
    val homeScroll = key(tab) { rememberLazyGridState() }
    LaunchedEffect(destination, readerPreferences?.mode) {
        model.journal.trace("界面 " + destination.javaClass.simpleName)
        readerPreferences?.let { model.journal.trace("模式 " + it.mode.name) }
    }
    LaunchedEffect(options.feeds) {
        if (model.homeFeed.value !in options.feeds) model.selectHomeFeed(options.feeds.first())
    }
    val snackbar = remember { SnackbarHostState() }
    var showCache by rememberSaveable { mutableStateOf(false) }
    var showReadingBackup by rememberSaveable { mutableStateOf(false) }
    var showBlockedTags by rememberSaveable { mutableStateOf(false) }
    var showPrivacy by rememberSaveable { mutableStateOf(false) }
    var showNetworkRoutes by rememberSaveable { mutableStateOf(false) }
    var showChapters by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(showChapters, showReaderSettings, readerComments) {
        if (showChapters || showReaderSettings || readerComments) readerSession.autoScrolling = false
    }
    var downloadComic by remember { mutableStateOf<ComicDetail?>(null) }
    var pendingDownloads by remember { mutableStateOf(emptyList<ChapterDownloadRequest>()) }
    var favoriteUpdatesOnly by rememberSaveable { mutableStateOf(false) }
    var commentLogin by rememberSaveable(destination, readerComments) { mutableStateOf(false) }
    var appLocked by remember { mutableStateOf(appearance.privacyLockEnabled) }
    var lastPausedAt by rememberSaveable { mutableLongStateOf(0L) }
    val dark = LocalDarkTheme.current

    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        lastPausedAt = android.os.SystemClock.elapsedRealtime()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_START) {
        if (appearance.privacyLockEnabled && lastPausedAt > 0L &&
            android.os.SystemClock.elapsedRealtime() - lastPausedAt >= options.number("privacy.delay", 15).coerceIn(0, 99999) * 1000L
        ) {
            appLocked = true
        }
    }
    DisposableEffect(window, dark) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        bars.isAppearanceLightStatusBars = !dark
        bars.isAppearanceLightNavigationBars = !dark
        onDispose {}
    }
    DisposableEffect(window, appearance.privacyScreenSecure) {
        if (appearance.privacyScreenSecure) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
        onDispose {}
    }
    DisposableEffect(window, reader != null, appearance.readerBrightness) {
        val params = window.attributes
        val brightness = appearance.readerBrightness
        params.screenBrightness = if (reader != null && brightness != null) {
            brightness
        } else {
            WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        window.attributes = params
        onDispose {
            val reset = window.attributes
            reset.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = reset
        }
    }
    val askDownloadNotifications: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shouldAskForDownloadNotifications(context)) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val enqueueDownloads: (List<ChapterDownloadRequest>) -> Unit = {
        model.enqueueDownloads(it)
        askDownloadNotifications()
    }
    val submitDownloads: (List<ChapterDownloadRequest>) -> Unit = {
        if (!appLocked) pendingDownloads = pendingDownloads + it
    }
    val openProgress: (ReadingProgress) -> Unit = { model.showDetail(it.comic.id, continueWhenReady = true) }
    val goBack: () -> Unit = {
        when {
            (destination is Screen.Comments || readerComments) && commentLogin -> commentLogin = false
            readerComments -> readerComments = false
            destination == Screen.Browse.Favorites && favorites.selecting -> accountModel.clearFavoriteSelection()
            else -> model.goBack()
        }
    }

    LaunchedEffect(accountModel, snackbar) {
        accountModel.favoriteMessages.collectLatest { snackbar.showSnackbar(it) }
    }
    LaunchedEffect(localModel, snackbar) {
        localModel.messages.collectLatest { snackbar.showSnackbar(it) }
    }
    LaunchedEffect(model, snackbar) {
        model.messages.collectLatest {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(it)
        }
    }
    LaunchedEffect(openDownloadRequests) {
        if (openDownloadRequests > 0) model.showDownloads()
    }
    LaunchedEffect(destination, updateState.prompt) {
        if (destination == Screen.Browse.About) updates.dismissPrompt()
    }
    // https://developer.android.com/develop/ui/views/layout/immersive
    DisposableEffect(window, reader != null && immersive) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        if (reader != null && immersive) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose { bars.show(WindowInsetsCompat.Type.systemBars()) }
    }
    DisposableEffect(window, reader != null && appearance.keepReaderAwake) {
        if (reader != null && appearance.keepReaderAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    // Dialogs use separate windows. Remove their content too while the app is locked.
    if (appLocked && appearance.privacyLockEnabled) {
        BackHandler {}
        PrivacyLockOverlay(pinHash = appearance.privacyPinHash, onUnlocked = {
            lastPausedAt = 0L
            appLocked = false
        })
        return
    }
    BackHandler(destination != Screen.Browse.Main, onBack = goBack)

    val isLiquid = LocalUiStyle.current.isLiquid
    Box(Modifier.fillMaxSize()) {
        if (isLiquid && reader == null) {
            LiquidAuroraBackdrop(appearance.uiStyle)
        }
        Scaffold(
            containerColor = if (isLiquid && reader == null) Color.Transparent else MaterialTheme.colorScheme.background,
            snackbarHost = {
                SnackbarHost(
                    snackbar,
                    modifier = if (isLiquid && destination == Screen.Browse.Main) Modifier.padding(bottom = 86.dp) else Modifier,
                )
            },
            topBar = {
                when (val screen = destination) {
                    Screen.Browse.Main -> AppBar(
                        if (tab == MainTab.Home) appName else tab.title,
                        action = {
                            if (tab == MainTab.Home || tab == MainTab.Categories) {
                                LayoutPicker(appearance.catalog, model::selectCatalogLayout)
                            }
                        },
                    )
                    is Screen.Browse.Search -> SearchAppBar(model, shelf, appearance.catalog, enqueueDownloads)
                    Screen.Browse.History -> AppBar("阅读历史", onBack = model::goBack)
                    is Screen.Browse.Tools -> AppBar(screen.page.title, onBack = model::goBack)
                    Screen.Browse.Favorites -> AppBar("收藏", onBack = goBack, action = {
                        LayoutPicker(appearance.catalog, model::selectCatalogLayout)
                    })
                    Screen.Browse.FollowUpdates -> {
                        val checking by model.checkingFollows.collectAsStateWithLifecycle()
                        AppBar("追更总览", onBack = model::goBack, action = {
                            TextButton(onClick = model::refreshFollowUpdates, enabled = !checking) {
                                Text(if (checking) "检查中" else "刷新")
                            }
                        })
                    }
                    Screen.Browse.Downloads -> AppBar("离线下载", onBack = model::goBack)
                    Screen.Browse.About -> AppBar("关于$appName", onBack = model::goBack)
                    is Screen.Browse.DownloadFolder -> AppBar(
                        screen.comic.title, "离线下载 · JM${screen.comic.id}", onBack = model::goBack,
                    )
                    is Screen.Detail -> AppBar("漫画详情", onBack = model::goBack, action = {
                        val detail by model.detail.collectAsStateWithLifecycle()
                        val count = (detail as? LoadState.Ready)?.data?.commentCount
                        TextButton(onClick = model::showComments, enabled = detail is LoadState.Ready) {
                            Text(count?.let { "评论 · $it" } ?: "查看评论")
                        }
                    })
                    is Screen.Comments -> AppBar(if (commentLogin) "登录" else "评论", screen.comic.title, onBack = goBack)
                    is Screen.Reader -> if (!immersive) AppBar(
                        title = screen.chapter.title,
                        subtitle = screen.comic.summary.title.takeUnless { it == screen.chapter.title },
                        onBack = model::goBack,
                        action = {
                            TextButton(onClick = { showChapters = true }) { Text("章节") }
                            TextButton(
                                onClick = { showReaderSettings = true },
                                modifier = Modifier.semantics { contentDescription = "阅读设置" },
                            ) {
                                Text("阅读设置")
                            }
                        },
                    )
                }
            },
            bottomBar = {
                if (destination == Screen.Browse.Main && !isLiquid) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        options.tabs.forEach { entry ->
                            NavigationBarItem(
                                selected = tab == entry,
                                onClick = { model.selectTab(entry) },
                                icon = { Glyph(entry.icon) },
                                label = { Text(entry.title, maxLines = 1) },
                            )
                        }
                    }
                }
            },
            contentWindowInsets = WindowInsets.safeDrawing,
        ) { insets ->
            val modifier = Modifier.fillMaxSize().padding(insets).consumeWindowInsets(insets).imePadding()
            CompositionLocalProvider(LocalCatalog provides shelf) {
            SaveableScreenContent(destination, tab) {
                when (val screen = destination) {
                    Screen.Browse.Main -> when (tab) {
                        MainTab.Home -> {
                            val homeFeed by model.homeFeed.collectAsStateWithLifecycle()
                            val recommendations by model.recommendations.collectAsStateWithLifecycle()
                            val weeklyPicks by model.weeklyPicks.collectAsStateWithLifecycle()
                            val serialization by model.serialization.collectAsStateWithLifecycle()
                            val promotes by model.promotes.collectAsStateWithLifecycle()
                            HomeScreen(
                                feed = homeFeed,
                                recommendations = recommendations,
                                weeklyPicks = weeklyPicks,
                                serialization = serialization,
                                promotes = promotes,
                                layout = appearance.catalog,
                                latest = latest,
                                scroll = homeScroll,
                                onSelectFeed = model::selectHomeFeed,
                                onSelectWeeklyIssue = model::loadWeeklyPicks,
                                onReloadWeekly = { model.loadWeeklyPicks((weeklyPicks as? LoadState.Ready)?.data?.selectedIssueId) },
                                onLoadMoreSerialization = { model.loadSerialization(reset = false) },
                                onReloadSerialization = { model.loadSerialization(reset = true) },
                                onReloadPromotes = model::loadPromotes,
                                onSearch = model::showSearch,
                                onExplore = { model.showTool(ToolPage.Discover) },
                                onSubscriptions = { model.showTool(ToolPage.Subscriptions) },
                                onRefresh = model::refreshHome,
                                onComic = { model.showDetail(it) },
                                onContinue = openProgress,
                                modifier = modifier,
                            )
                        }
                        MainTab.Categories -> {
                            val categories by model.categories.collectAsStateWithLifecycle()
                            val category by model.category.collectAsStateWithLifecycle()
                            CategoriesScreen(
                                categories = categories,
                                selected = category,
                                layout = appearance.catalog,
                                onReload = model::loadCategories,
                                onSelect = model::selectCategory,
                                onSortOrder = model::setCategorySortOrder,
                                onTimeRange = model::setCategoryTimeRange,
                                onLoadMore = model::loadMoreCategory,
                                onComic = { model.showDetail(it) },
                                modifier = modifier,
                            )
                        }
                        MainTab.Profile -> {
                            val account by accountModel.state.collectAsStateWithLifecycle()
                            val blockedTags by model.blockedTags.collectAsStateWithLifecycle()
                            val accountId = account.account?.id
                            val lifecycle = LocalLifecycleOwner.current.lifecycle
                            LaunchedEffect(lifecycle, accountId) {
                                if (accountId == null) return@LaunchedEffect
                                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                                    accountModel.refreshDailyWhileVisible(accountId)
                                }
                            }
                            ProfileScreen(
                                state = account,
                                latest = latest,
                                uiStyle = appearance.uiStyle,
                                themeMode = appearance.themeMode,
                                blockedTagsCount = blockedTags.size,
                                privacyLockEnabled = appearance.privacyLockEnabled,
                                privacyScreenSecure = appearance.privacyScreenSecure,
                                onToggleLiquidUi = model::setLiquidUiEnabled,
                                onSelectUiStyle = model::selectUiStyle,
                                onSelectThemeMode = model::selectThemeMode,
                                onSignIn = accountModel::signIn,
                                onSignOut = accountModel::signOut,
                                onClearExpiredSession = accountModel::clearExpiredSession,
                                onCheckIn = accountModel::checkIn,
                                onRefreshDaily = accountModel::refreshDaily,
                                onFavorites = model::showFavorites,
                                onFollowUpdates = model::showFollowUpdates,
                                onHistory = model::showHistory,
                                onBlockedTags = { showBlockedTags = true },
                                onReadingBackup = { showReadingBackup = true },
                                onDownloads = model::showDownloads,
                                onCache = { showCache = true },
                                onPrivacy = { showPrivacy = true },
                                onNetworkRoutes = {
                                    showNetworkRoutes = true
                                    model.inspectDomains(reprobe = false)
                                },
                                onAbout = model::showAbout,
                                onTool = model::showTool,
                                onContinue = openProgress,
                                modifier = modifier,
                            )
                        }
                        else -> Unit // Secondary shortcuts open their own screen in selectTab.
                    }
                    is Screen.Browse.Tools -> when (screen.page) {
                        ToolPage.Customize -> CustomizeScreen(modifier)
                        ToolPage.Privacy -> PrivacyPreferences(modifier) { showPrivacy = true }
                        ToolPage.Stats -> when {
                            local.loading -> CenteredContent(modifier) { LoadingPanel("正在读取隐私设置") }
                            local.error != null -> CenteredContent(modifier) { StatusPanel("暂时无法读取收藏夹", "重试", localModel::retry) }
                            else -> StatsScreen(model.journal, local.privateIds, modifier)
                        }
                        ToolPage.Backup -> DataBackupScreen(model, modifier)
                        ToolPage.Diagnose -> DiagnosticsScreen(model, modifier)
                        ToolPage.Discover -> ExploreScreen(model, modifier)
                        ToolPage.Subscriptions -> SubscriptionsScreen(model, localModel, submitDownloads, askDownloadNotifications, modifier)
                        ToolPage.Inbox -> CommentInbox(accountModel, { model.showDetail(it) }, modifier)
                    }
                    is Screen.Browse.Search -> {
                        val search by model.search.collectAsStateWithLifecycle()
                        val tagCatalog by model.tagCatalog.collectAsStateWithLifecycle()
                        val tagPresets by model.tagPresets.collectAsStateWithLifecycle()
                        val blockedTags by model.blockedTags.collectAsStateWithLifecycle()
                        val searches by model.recentSearches.collectAsStateWithLifecycle()
                        SearchScreen(
                            state = search,
                            layout = appearance.catalog,
                            tagCatalog = tagCatalog,
                            tagPresets = tagPresets,
                            blockedTags = blockedTags,
                            recent = latest,
                            model = model,
                            onSubscribe = askDownloadNotifications,
                            searches = searches,
                            onModeChange = model::selectSearchMode,
                            onChange = model::editSearch,
                            onSearch = model::submitSearch,
                            onSortOrder = model::setSearchSortOrder,
                            onTimeRange = model::setSearchTimeRange,
                            onToggleTag = model::toggleSearchTag,
                            onToggleExcludedTag = model::toggleExcludedTag,
                            onAddTagsFromDraft = model::addSearchTagsFromDraft,
                            onRemoveTag = model::removeSearchTag,
                            onRemoveExcludedTag = model::removeExcludedTag,
                            onClearSelectedTags = model::clearSelectedTags,
                            onTagMatchMode = model::setTagMatchMode,
                            onSavePreset = { model.saveCurrentTagPreset() },
                            onApplyPreset = model::applyTagPreset,
                            onDeletePreset = model::deleteTagPreset,
                            onManageBlockedTags = { showBlockedTags = true },
                            onReloadTagCatalog = { model.loadTagCatalog(force = true) },
                            onRecentSearch = model::startSearch,
                            onClearSearches = model::clearSearchHistory,
                            onComic = { model.showDetail(it) },
                            onContinue = openProgress,
                            onRetry = model::retrySearch,
                            onNext = model::nextPage,
                            modifier = modifier,
                        )
                    }
                    Screen.Browse.History -> HistoryScreen(model, recent, openProgress, modifier)
                    Screen.Browse.FollowUpdates -> {
                        val followed by model.followedComics.collectAsStateWithLifecycle(emptyList())
                        val checking by model.checkingFollows.collectAsStateWithLifecycle()
                        val adding by model.addingFollowDownloads.collectAsStateWithLifecycle()
                        val downloads by model.downloads.collectAsStateWithLifecycle()
                        val saved = remember(downloads.saved) { downloads.saved.mapTo(mutableSetOf(), OfflineChapter::key) }
                        val queued = remember(downloads.tasks) { downloads.tasks.mapTo(mutableSetOf(), DownloadTask::key) }
                        FollowUpdatesScreen(
                            followed = if (local.loading || local.error != null) emptyList() else followed.filterNot { it.id in local.privateIds },
                            checking = checking,
                            saved = saved,
                            queued = queued,
                            adding = adding,
                            onRead = { comic, chapter -> model.showDetail(comic, openChapterId = chapter) },
                            onDownload = { comic, chapter ->
                                model.downloadFollowedChapter(comic, chapter, submitDownloads)
                            },
                            modifier = modifier,
                        )
                    }
                    Screen.Browse.About -> AboutScreen(
                        status = updateState.status,
                        download = updateDownload,
                        onCheck = { updates.check(manual = true) },
                        onDownload = updateDownloads::enqueue,
                        onInstall = { updateDownloads.requestInstall(it, true) },
                        onDiscard = updateDownloads::discard,
                        modifier = modifier,
                    )
                    Screen.Browse.Downloads -> {
                        val downloads by model.downloads.collectAsStateWithLifecycle()
                        val order by model.offlineOrder.collectAsStateWithLifecycle(OfflineLibraryOrder.Title)
                        val filter by model.offlineFilter.collectAsStateWithLifecycle()
                        val comicIds = remember(downloads.saved) { downloads.saved.map { it.key.comicId }.toSet() }
                        DownloadsScreen(
                            state = downloads.publicOnly(local),
                            reading = bookReadings(model, comicIds),
                            recent = recent,
                            order = order,
                            onOrder = model::setOfflineOrder,
                            filter = filter,
                            onFilter = model::setOfflineFilter,
                            onFolder = model::showDownloadFolder,
                            onResume = model::resumeDownload,
                            onContinueDownload = model::continueDownload,
                            onContinueAll = model::continueAllDownloads,
                            onPause = model::pauseDownload,
                            onPauseAll = model::pauseAllDownloads,
                            onPrioritize = model::prioritizeDownload,
                            onPauseComic = model::pauseDownloadComic,
                            onContinueComic = model::continueDownloadComic,
                            onPrioritizeComic = model::prioritizeDownloadComic,
                            onRetryNetwork = model::retryNetworkDownloads,
                            onReauthorize = reauthorizeDownload,
                            onRecheckSpace = model::recheckDownloadSpace,
                            onClearReaderCache = { showCache = true },
                            onRescan = model::rescanDownloads,
                            onWifiOnly = model::setDownloadWifiOnly,
                            onAllowMobile = model::allowMobileDownloads,
                            onDiscard = model::discardDownload,
                            onCancel = model::cancelDownloads,
                            onChooseLocation = {
                                val start = downloads.location.tree ?: DocumentsContract.buildDocumentUri(
                                    EXTERNAL_STORAGE_DOCUMENTS, "primary:Download",
                                )
                                downloadLocationPicker.launch(start)
                            },
                            onUsePrivateLocation = { model.selectDownloadLocation(null) },
                            onTransferDownloads = model::transferExistingDownloads,
                            modifier = modifier,
                        )
                    }
                    is Screen.Browse.DownloadFolder -> {
                        val downloads by model.downloads.collectAsStateWithLifecycle()
                        val folder = remember(downloads.saved, screen.comic.id) {
                            val entries = downloads.saved.filter { it.key.comicId == screen.comic.id }
                            entries.firstOrNull()?.let { OfflineComic(it.comic, entries) }
                        }
                        val reading = bookReadings(model, setOf(screen.comic.id))[screen.comic.id] ?: ComicReading(screen.comic.id)
                        DownloadFolderScreen(
                            folder = folder,
                            state = downloads,
                            reading = reading,
                            onOpen = model::openDownload,
                            onResume = model::resumeDownload,
                            onRemove = model::removeDownload,
                            onClean = model::cleanDownloads,
                            onInspect = { model.inspectDownload(screen.comic.id) },
                            onRepair = {
                                model.enqueueRepairs(it)
                                askDownloadNotifications()
                            },
                            modifier = modifier,
                        )
                    }
                    Screen.Browse.Favorites -> {
                        val account by accountModel.state.collectAsStateWithLifecycle()
                        var showLocal by rememberSaveable { mutableStateOf(account.account == null) }
                        Column(modifier) {
                            FavoriteSourceTabs(showLocal, !favorites.selecting, onSelect = { showLocal = it })
                            if (showLocal) {
                                LocalFavoritesScreen(
                                    state = local,
                                    layout = appearance.catalog,
                                    reading = bookReadings(model, local.ids + local.privateIds),
                                    model = localModel,
                                    accountModel = accountModel,
                                    followed = model.followedComics.collectAsStateWithLifecycle(emptyList()).value,
                                    downloads = model.downloads.collectAsStateWithLifecycle().value,
                                    onFollow = { comics, enabled ->
                                        model.setFollowedComics(comics, enabled)
                                        if (enabled) askDownloadNotifications()
                                    },
                                    onDownload = submitDownloads,
                                    onOpen = { model.showDetail(it) },
                                    onResume = { model.showDetail(it, continueWhenReady = true) },
                                    onRemove = { localModel.setSaved(it, false) },
                                    onRetry = localModel::retry,
                                    modifier = Modifier.weight(1f),
                                )
                                return@Column
                            }
                            val tracking by accountModel.favoriteCatalogs.collectAsStateWithLifecycle()
                            val downloads by model.downloads.collectAsStateWithLifecycle()
                            val followed by model.followedComics.collectAsStateWithLifecycle(emptyList())
                            val accountId = account.account?.id
                            var needsFavoriteRefresh by remember(accountId) { mutableStateOf(true) }
                            LaunchedEffect(accountId, account.busy, favorites.attempted, favoriteUpdatesOnly, needsFavoriteRefresh) {
                                val firstLoad = !favorites.attempted
                                if (accountId != null && !account.busy && (firstLoad || favoriteUpdatesOnly && needsFavoriteRefresh)) {
                                    if (accountModel.refreshFavorites(refreshFolders = firstLoad)) needsFavoriteRefresh = false
                                }
                            }
                            val favoriteScope = accountId?.let { FavoriteUpdateScope(it, favorites.folderId, favorites.updateRevision) }
                            val comicIds = remember(favorites.comics) { favorites.comics.map(ComicSummary::id).toSet() }
                            val books = bookReadings(model, comicIds)
                            val bookmarks = remember(books) { books.mapNotNull { (id, book) -> book.bookmark()?.let { id to it } }.toMap() }
                            val checked = tracking.takeIf { it.updateScope == favoriteScope && !needsFavoriteRefresh }
                            val canCheck = favoriteScope != null && !account.busy && !needsFavoriteRefresh && favorites.readyForUpdateCheck
                            val checkedCount = comicIds.count { checked?.isChecked(it) == true }
                            val updating = favoriteUpdatesOnly && (needsFavoriteRefresh || checkedCount < comicIds.size || checked?.checking == true)
                            val updates = remember(checked, books, comicIds) {
                                comicIds.mapNotNull { id -> checked?.catalogs?.get(id)?.updatesSince(books[id])?.let { id to it } }.toMap()
                            }
                            val queuedKeys = downloads.tasks.map(DownloadTask::key)
                            val occupied = remember(downloads.saved, queuedKeys) {
                                downloads.saved.mapTo(mutableSetOf(), OfflineChapter::key).apply { addAll(queuedKeys) }
                            }
                            val downloadable = remember(updates, favoriteUpdatesOnly, occupied, downloads.loading) {
                                if (!favoriteUpdatesOnly || downloads.loading) emptyMap()
                                else updates.mapNotNull { (id, update) ->
                                    val pending = update.chapters.filterNot { OfflineKey(id, it.id) in occupied }
                                    if (update.cached || update.comic.needsPurchase || pending.isEmpty()) null else id to update.copy(chapters = pending)
                                }.toMap()
                            }
                            DisposableEffect(accountModel) { onDispose { accountModel.pauseFavoriteUpdates() } }
                            LaunchedEffect(favoriteScope, favoriteUpdatesOnly, comicIds, canCheck) {
                                if (favoriteUpdatesOnly && favoriteScope != null && canCheck) accountModel.checkFavoriteUpdates(favoriteScope)
                                else accountModel.pauseFavoriteUpdates()
                            }
                            LaunchedEffect(favoriteUpdatesOnly, canCheck, checkedCount, updating, favorites.nextPage) {
                                if (favoriteUpdatesOnly && canCheck && !updating && favorites.nextPage != null) accountModel.moreFavorites()
                            }
                            FavoritesScreen(
                                state = favorites,
                                account = account,
                                layout = appearance.catalog,
                                onLogin = { model.selectTab(MainTab.Profile) },
                                onCopyToLocal = localModel::copyFromCloud,
                                onRefresh = { accountModel.refreshFavorites() },
                                onRetryUpdates = {
                                    if (canCheck) accountModel.checkFavoriteUpdates(favoriteScope, retryFailures = true)
                                },
                                onFolder = accountModel::selectFavoriteFolder,
                                onOrder = accountModel::selectFavoriteOrder,
                                onCreate = accountModel::createFavoriteFolder,
                                onRename = accountModel::renameFavoriteFolder,
                                onDelete = accountModel::deleteFavoriteFolder,
                                bookmarks = bookmarks,
                                tracking = FavoriteUpdateResults(
                                    updates = updates,
                                    downloadable = downloadable,
                                    onlyUpdates = favoriteUpdatesOnly,
                                    checking = updating || favoriteUpdatesOnly && favorites.nextPage != null && favorites.error == null,
                                    checked = checkedCount,
                                    failures = comicIds.count { it in checked?.failed.orEmpty() },
                                ),
                                onToggleUpdates = {
                                    if (favoriteUpdatesOnly) {
                                        favoriteUpdatesOnly = false
                                        accountModel.pauseFavoriteUpdates()
                                    } else if (accountModel.refreshFavorites(refreshFolders = false)) {
                                        needsFavoriteRefresh = false
                                        favoriteUpdatesOnly = true
                                    }
                                },
                                onOpenUpdate = { id, chapter -> model.showDetail(id, openChapterId = chapter) },
                                onDownloadUpdates = { updatesToDownload ->
                                    submitDownloads(updatesToDownload.map { update ->
                                        ChapterDownloadRequest(update.comic, update.chapters.mapTo(mutableSetOf(), Chapter::id))
                                    })
                                },
                                followed = followed,
                                followNotificationsEnabled = followNotificationsReady,
                                onFollow = { comics, enabled ->
                                    model.setFollowedComics(comics, enabled)
                                    if (enabled) askDownloadNotifications()
                                },
                                onFollowNotificationSettings = {
                                    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                                },
                                onNext = accountModel::moreFavorites,
                                onOpen = { model.showDetail(it) },
                                onResume = { model.showDetail(it, continueWhenReady = true) },
                                onManage = accountModel::editFavorite,
                                onMultiselect = accountModel::startFavoriteSelection,
                                onSelect = accountModel::toggleFavoriteSelection,
                                onClearSelection = accountModel::clearFavoriteSelection,
                                onBatch = accountModel::submitFavoriteBatch,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    is Screen.Comments -> CommentsScreen(
                        screen.comic.id, accountModel, commentLogin, onLogin = { commentLogin = it }, modifier = modifier,
                        onAlbum = { model.showDetail(it) },
                    )
                    is Screen.Detail -> {
                        val detail by model.detail.collectAsStateWithLifecycle()
                        val account by accountModel.state.collectAsStateWithLifecycle()
                        val reading by model.comicReading.collectAsStateWithLifecycle()
                        val saved = model.downloads.collectAsStateWithLifecycle().value.saved
                        val downloaded = remember(saved, screen.id) {
                            saved.asSequence().filter { it.key.comicId == screen.id }.map { it.key.chapterId }.toSet()
                        }
                        DetailScreen(
                            state = detail,
                            model = model,
                            reading = reading,
                            downloaded = downloaded,
                            signedIn = account.account != null,
                            favoriteEnabled = account.account != null && !account.busy,
                            local = local,
                            onLocalFavorite = { comic, save ->
                                if (comic.id in local.privateIds) quickComic = comic else localModel.setSaved(comic, save)
                            },
                            onRetryLocal = localModel::retry,
                            onSubscribe = askDownloadNotifications,
                            onRetry = { model.retryDetail(screen) },
                            onRead = { comic, chapter, position -> model.showReader(comic, chapter, position) },
                            onMark = model::markChapter,
                            onDownload = { downloadComic = it },
                            onFavorite = accountModel::editFavorite,
                            onTag = model::searchTag,
                            onAuthor = model::searchAuthor,
                            modifier = modifier,
                        )
                    }
                    is Screen.Reader -> {
                        val pages by model.pages.collectAsStateWithLifecycle()
                        val saveMessage by model.saveMessage.collectAsStateWithLifecycle()
                        val downloads = if (screen.offlineOnly) model.downloads.collectAsStateWithLifecycle().value else null
                        val canPrefetch = !screen.offlineOnly && model.canPrefetchChapter.collectAsStateWithLifecycle().value
                        TrackReading(model, screen, pages is LoadState.Ready && !readerComments && !appLocked &&
                            !local.loading && local.error == null && readerComicId !in local.privateIds)
                        if (readerPreferences == null) {
                            CenteredContent(modifier) { LoadingPanel("正在读取阅读设置") }
                        } else key(screen.chapter.id) {
                            ReaderScreen(
                                destination = screen,
                                initialPosition = remember(screen, options.paused) {
                                    if (options.paused) screen.temporaryPosition ?: screen.start
                                    else screen.resumePosition(model.comicReading.value)
                                },
                                state = pages,
                                width = readerPreferences.width ?: appearance.defaultReaderWidth,
                                mode = readerPreferences.mode,
                                warmFilter = appearance.readerWarmFilter,
                                dimFilter = appearance.readerDimFilter,
                                autoScrollSpeed = appearance.autoScrollSpeed,
                                onCycleAutoScrollSpeed = {
                                    val values = AutoScrollSpeed.entries
                                    val next = values[(values.indexOf(appearance.autoScrollSpeed) + 1) % values.size]
                                    model.setAutoScrollSpeed(next)
                                },
                                canPrefetchChapter = canPrefetch,
                                saveMessage = saveMessage,
                                onRetry = { model.loadChapter(screen) },
                                onPosition = { model.savePosition(screen.comic.summary.copy(tags = screen.comic.tags), screen.chapter, it) },
                                onChapter = { model.showReader(screen.comic, it) },
                                incognito = options.paused,
                                session = readerSession,
                                isLocalFavorite = readerComicId in local.ids || readerComicId in local.privateIds,
                                onToggleLocalFavorite = { favoriteActions(screen.comic.summary.copy(tags = screen.comic.tags)) },
                                onComments = { readerComments = true },
                                onOpenChapterPicker = { showChapters = true },
                                onOpenReaderSettings = { showReaderSettings = true },
                                onChapterAt = { chapter, position -> model.showReader(screen.comic, chapter, position) },
                                onLoadAdjacent = { model.adjacentPages(screen, it) },
                                onCloseReader = {
                                    showReaderSettings = false
                                    showChapters = false
                                    readerComments = false
                                    quickComic = null
                                    if (model.screen.value is Screen.Reader) model.goBack()
                                },
                                onPrefetchNext = { chapter, width -> model.prefetchNextChapter(screen, chapter, width) },
                                onDownloadNext = { chapter, task ->
                                    if (task == null) submitDownloads(listOf(ChapterDownloadRequest(screen.comic, setOf(chapter.id))))
                                    else if (task.failureType == DownloadFailureType.Location && task.location.tree != null) {
                                        reauthorizeDownload(task.location.tree)
                                    } else {
                                        model.continueDownload(task)
                                        askDownloadNotifications()
                                    }
                                },
                                downloadState = downloads,
                                immersive = immersive,
                                onToggleImmersive = { immersive = !immersive },
                                screenMoves = model.readerScroll,
                                modifier = modifier,
                            )
                        }
                    }
                }
            }
            }
        }
        if (readerComments && reader != null && !appLocked) {
            ReaderCommentPanel(
                reader.comic.summary.id, accountModel, commentLogin, { commentLogin = it }, goBack,
                onAlbum = { readerComments = false; model.showDetail(it) },
            )
        }
        if (destination == Screen.Browse.Main && isLiquid) {
            LiquidBottomBar(
                selectedTab = tab,
                onSelect = model::selectTab,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }

    if (!appLocked) quickComic?.let { comic ->
        QuickComicDialog(comic, localModel, local, model, askDownloadNotifications) { quickComic = null }
    }
    if (!appLocked) RecoveryPrompt(model, destination, local)
    downloadComic?.let { comic ->
        val downloads by model.downloads.collectAsStateWithLifecycle()
        val reading by model.comicReading.collectAsStateWithLifecycle()
        DownloadChapterDialog(
            comic = comic,
            reading = reading.takeIf { it.comicId == comic.summary.id } ?: ComicReading(comic.summary.id),
            state = downloads,
            onDismiss = { downloadComic = null },
            onDownload = { chapters, quality ->
                downloadComic = null
                enqueueDownloads(listOf(ChapterDownloadRequest(comic, chapters.mapTo(mutableSetOf(), Chapter::id), quality = quality)))
            },
        )
    }
    if (!appLocked && downloadComic == null && pendingDownloads.isNotEmpty()) {
        DownloadQualityDialog(
            chapterCount = pendingDownloads.sumOf { it.chapterIds.size },
            onClose = { pendingDownloads = emptyList() },
            onDownload = { quality ->
                val requests = pendingDownloads.map { it.copy(quality = quality) }
                pendingDownloads = emptyList()
                enqueueDownloads(requests)
            },
        )
    }
    favoriteEditor?.let { editor ->
        val account by accountModel.state.collectAsStateWithLifecycle()
        FavoriteFolderDialog(
            editor, account.busy, accountModel::submitFavorite, accountModel::retryFavoriteEditor,
            accountModel::closeFavoriteEditor,
        )
    }
    val reading = destination as? Screen.Reader
    if (showChapters && reading != null) {
        val status by model.comicReading.collectAsStateWithLifecycle()
        val downloaded = downloadedIds(model, reading)
        ChapterPicker(
            chapters = reading.comic.chapters.filter { downloaded == null || it.id in downloaded },
            progress = status.chapters,
            current = reading.chapter,
            onSelect = { chapter ->
                showChapters = false
                if (chapter.id != reading.chapter.id) model.showReader(reading.comic, chapter)
            },
            onClose = { showChapters = false },
        )
    }
    if (showCache) {
        val cache by model.readerCache.collectAsStateWithLifecycle()
        LaunchedEffect(Unit) { model.refreshReaderCache() }
        ReaderCacheDialog(cache, model::setReaderCacheLimit, model::clearReaderCache) { showCache = false }
    }
    if (showReaderSettings && readerComicId != null && readerPreferences != null) {
        ReaderControlsDialog(
            appearance = appearance,
            preferences = readerPreferences,
            onWidth = { model.setReaderWidth(readerComicId, it) },
            onMode = { model.setReaderMode(readerComicId, it) },
            onVolume = model::setVolumeKeyScroll,
            onKeepAwake = model::setKeepReaderAwake,
            onBrightness = model::setReaderBrightness,
            onWarmFilter = model::setReaderWarmFilter,
            onDimFilter = model::setReaderDimFilter,
            onAutoScrollSpeed = model::setAutoScrollSpeed,
            onClose = { showReaderSettings = false },
        )
    }
    if (showBlockedTags) {
        val blockedTags by model.blockedTags.collectAsStateWithLifecycle()
        BlockedTagsDialog(
            blockedTags = blockedTags,
            onAdd = model::addBlockedTags,
            onRemove = model::removeBlockedTag,
            onClear = model::clearBlockedTags,
            onClose = { showBlockedTags = false },
        )
    }
    if (showPrivacy) {
        PrivacySettingsDialog(
            appearance = appearance,
            onScreenSecure = model::setPrivacyScreenSecure,
            onSetLock = model::setPrivacyLock,
            onClose = { showPrivacy = false },
        )
    }
    if (showNetworkRoutes) {
        val domains by model.domains.collectAsStateWithLifecycle()
        NetworkRoutesDialog(
            state = domains,
            onReprobe = { model.inspectDomains(reprobe = true) },
            onSelect = model::selectDomain,
            onClose = { showNetworkRoutes = false },
        )
    }
    val update = updateState.prompt
    val updateIdle = updateDownload == AppUpdateDownloadState.Idle || updateDownload is AppUpdateDownloadState.Failed
    if (showReadingBackup) {
        val busy by model.readingBackupBusy.collectAsStateWithLifecycle()
        ReadingBackupDialog(
            busy = busy,
            onExport = {
                showReadingBackup = false
                exportReadingPicker.launch("$appName-阅读备份.json")
            },
            onImport = {
                showReadingBackup = false
                importReadingPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            },
            onClose = { showReadingBackup = false },
        )
    }
    if (update != null && updateIdle && destination == Screen.Browse.Main && !showCache && !showReadingBackup &&
        downloadComic == null && pendingDownloads.isEmpty() && favoriteEditor == null
    ) {
        AppUpdateDialog(
            release = update,
            onDownload = {
                updates.dismissPrompt()
                model.showAbout()
                updateDownloads.enqueue(update)
            },
            onDismiss = updates::dismissPrompt,
        )
    }
    val readyUpdate = updateDownload as? AppUpdateDownloadState.Ready
    if (readyUpdate?.installRequested == true && !installAllowed) {
        AppUpdateInstallPermissionDialog(
            onSettings = {
                // https://developer.android.com/reference/android/provider/Settings#ACTION_MANAGE_UNKNOWN_APP_SOURCES
                try {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.fromParts("package", context.packageName, null)))
                } catch (_: ActivityNotFoundException) {
                    updateDownloads.requestInstall(readyUpdate.version, false, "找不到系统的安装授权设置")
                } catch (_: SecurityException) {
                    updateDownloads.requestInstall(readyUpdate.version, false, "系统限制了安装授权，请检查设备设置")
                }
            },
            onDismiss = { updateDownloads.requestInstall(readyUpdate.version, false) },
        )
    }
}

@Composable
private fun SaveableScreenContent(screen: Screen, tab: MainTab, content: @Composable () -> Unit) {
    // https://developer.android.com/reference/kotlin/androidx/compose/runtime/saveable/SaveableStateHolder
    val holder = rememberSaveableStateHolder()
    val keys = remember(screen, tab) { screen.stateKeys(tab) }
    val current = keys.last()
    val registeredKeys = rememberSaveable { arrayListOf<String>() }
    SideEffect {
        val removed = registeredKeys.filterNot(keys::contains)
        removed.forEach(holder::removeState)
        registeredKeys.removeAll(removed)
        if (current !in registeredKeys) registeredKeys.add(current)
    }
    holder.SaveableStateProvider(current, content)
}

// https://developer.android.com/develop/ui/views/notifications/notification-permission
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun shouldAskForDownloadNotifications(context: Context): Boolean {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
        return false
    }
    val preferences = context.getSharedPreferences("download-notifications", Context.MODE_PRIVATE)
    if (preferences.getBoolean("asked", false)) return false
    preferences.edit { putBoolean("asked", true) }
    return true
}

@Composable
private fun bookReadings(model: ReaderViewModel, comicIds: Set<String>): Map<String, ComicReading> {
    val flow = remember(model, comicIds) { model.observeReading(comicIds) }
    return flow.collectAsStateWithLifecycle(emptyMap()).value
}

@Composable
private fun downloadedIds(model: ReaderViewModel, reading: Screen.Reader): Set<String>? {
    if (!reading.offlineOnly) return null
    val downloads by model.downloads.collectAsStateWithLifecycle()
    val id = reading.comic.summary.id
    return remember(downloads.saved, id) {
        downloads.saved.filter { it.key.comicId == id }.map { it.key.chapterId }.toSet()
    }
}

internal val MainTab.icon: Symbol
    get() = when (this) {
        MainTab.Home -> Symbol.Home
        MainTab.Categories -> Symbol.Grid
        MainTab.Profile -> Symbol.Profile
        MainTab.Favorites -> Symbol.Book
        MainTab.Downloads -> Symbol.Folder
        MainTab.Search -> Symbol.Search
        MainTab.Updates -> Symbol.Calendar
        MainTab.Discover -> Symbol.More
        MainTab.History -> Symbol.History
    }

@Composable
private fun SearchAppBar(
    model: ReaderViewModel,
    shelf: CatalogShelf,
    layout: CatalogLayout,
    enqueue: (List<ChapterDownloadRequest>) -> Unit,
) {
    val state by model.search.collectAsStateWithLifecycle()
    val visible = remember(state.entries, shelf) { state.entries.filter(shelf::accepts) }
    val selection = state.selection
    if (selection == null) {
        AppBar("搜索", onBack = model::goBack) {
            if (visible.isNotEmpty()) {
                TextButton(onClick = model::selectSearchDownloads) { Text("批量下载") }
            }
            LayoutPicker(layout, model::selectCatalogLayout)
        }
        return
    }

    val chosen = remember(selection, visible) { selection.selectedFrom(visible) }
    val author = state.mode == SearchMode.Author
    val more = author && (state.startPage > 1 || state.nextPage != null)
    val allSelected = !more && chosen.isNotEmpty() && chosen.size == visible.size
    var confirming by rememberSaveable { mutableStateOf(false) }
    AppBar("已选 ${chosen.size} 部", onBack = model::clearSearchSelection) {
        TextButton(onClick = if (allSelected) model::selectSearchDownloads else model::selectAllSearchDownloads) {
            Text(if (allSelected) "取消全选" else if (author) "全选" else "全选已加载")
        }
        Button(onClick = { confirming = true }, enabled = chosen.isNotEmpty() && !selection.loadingAll) {
            Text("下载")
        }
    }
    if (selection.loadingAll) {
        AlertDialog(
            onDismissRequest = model::stopSelectingAll,
            title = { Text("正在全选作者作品") },
            text = { Text("已选 ${chosen.size} 部，正在读取第 ${state.nextPage} 页。停止后会保留已勾选的作品。") },
            confirmButton = { TextButton(onClick = model::stopSelectingAll) { Text("停止") } },
        )
    } else if (confirming) {
        SearchDownloadDialog(
            model = model,
            items = chosen,
            onDismiss = { confirming = false },
            onDownload = {
                confirming = false
                model.clearSearchSelection()
                enqueue(it)
            },
        )
    }
}

@Composable
private fun AppBar(
    title: String,
    subtitle: String? = null,
    onBack: (() -> Unit)? = null,
    action: (@Composable () -> Unit)? = null,
) {
    val style = LocalUiStyle.current
    val dark = LocalDarkTheme.current
    val scheme = MaterialTheme.colorScheme
    val barContent: @Composable () -> Unit = {
        Column(
            Modifier.windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
            ),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp)
                    .padding(horizontal = if (onBack == null) 20.dp else 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                if (onBack == null) {
                    ManyuLogo(34.dp)
                } else {
                    IconButton(onClick = onBack, modifier = Modifier.semantics { contentDescription = "返回" }) {
                        Glyph(Symbol.Back)
                    }
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    subtitle?.let {
                        Text(
                            it,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                action?.invoke()
            }
            HorizontalDivider(
                color = if (style.isLiquid) {
                    if (dark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.65f)
                } else MaterialTheme.colorScheme.outlineVariant,
                thickness = if (style.isLiquid) 0.75.dp else 1.dp,
            )
        }
    }
    if (style.isLiquid) {
        Box(
            Modifier
                .fillMaxWidth()
                .liquidGlass(LiquidMaterial.Clear, 0.dp, scheme, dark),
        ) {
            CompositionLocalProvider(LocalContentColor provides scheme.onSurface) {
                barContent()
            }
        }
    } else {
        Surface(color = MaterialTheme.colorScheme.surface) {
            barContent()
        }
    }
}
