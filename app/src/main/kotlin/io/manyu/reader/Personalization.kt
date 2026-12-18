package io.manyu.reader

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.core.content.edit

internal enum class ToolPage(val title: String) {
    Customize("首页与显示"), Privacy("隐私偏好"), Stats("阅读统计"), Backup("数据备份与同步"),
    Discover("发现更多"), Subscriptions("作者与搜索订阅"), Inbox("我的评论与回复"), Diagnose("诊断与缓存"),
}

internal val Context.extras: SharedPreferences get() = getSharedPreferences("jmapp_extras", Context.MODE_PRIVATE)
internal class Options(private val values: Map<String, *>) {
    fun flag(key: String, default: Boolean = false) = values[key] as? Boolean ?: default
    fun number(key: String, default: Int = 0) = values[key] as? Int ?: default
    fun text(key: String, default: String = "") = values[key] as? String ?: default
    fun tokens(key: String) = text(key).split('\n').filter(String::isNotBlank).toSet()
    val tabs: List<MainTab> by lazy {
        val saved = text("ui.tabs", "Home,Categories,Favorites,Profile").split(',')
        val chosen = saved.mapNotNull { name -> MainTab.entries.find { it.name == name } }.distinct()
        if (MainTab.Home in chosen && MainTab.Profile in chosen && chosen.size <= 5) chosen
        else listOf(MainTab.Home, MainTab.Categories, MainTab.Favorites, MainTab.Profile)
    }
    val feeds: List<HomeFeed> by lazy {
        text("ui.feeds", HomeFeed.entries.joinToString(",") { it.name }).split(',')
            .mapNotNull { name -> HomeFeed.entries.find { it.name == name } }.distinct().ifEmpty { listOf(HomeFeed.Recommend) }
    }
    val paused get() = flag("privacy.read") || flag("privacy.pause")
    val reduced get() = flag("ui.lite") || flag("ui.static")
}

internal val LocalOptions = staticCompositionLocalOf { Options(emptyMap<String, Any>()) }

@Composable
internal fun rememberOptions(): Options {
    val prefs = LocalContext.current.extras
    var opts by remember { mutableStateOf(Options(prefs.all)) }
    DisposableEffect(prefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { source, key ->
            if (key == null || !key.startsWith("reader.progress.")) opts = Options(source.all)
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return opts
}

@Composable
internal fun ToolsColumn(modifier: Modifier = Modifier, body: @Composable ColumnScope.() -> Unit) {
    CenteredContent(modifier) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp), content = body,
        )
    }
}

@Composable
internal fun ToolsGroup(title: String, body: @Composable ColumnScope.() -> Unit) {
    GlassSurface(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            body()
        }
    }
}

@Composable
internal fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun ToggleSetting(key: String, label: String, default: Boolean = false) {
    val prefs = LocalContext.current.extras
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Switch(LocalOptions.current.flag(key, default), onCheckedChange = { prefs.edit { putBoolean(key, it) } })
    }
}

@Composable
private fun ScaleSetting(key: String, label: String, default: Int, range: IntRange, unit: String = "") {
    val prefs = LocalContext.current.extras
    val saved = LocalOptions.current.number(key, default).coerceIn(range)
    var draft by remember(saved) { mutableIntStateOf(saved) }
    Text("$label · $draft$unit", style = MaterialTheme.typography.bodyMedium)
    Slider(draft.toFloat(), { draft = it.toInt() }, valueRange = range.first.toFloat()..range.last.toFloat(),
        onValueChangeFinished = { prefs.edit { putInt(key, draft) } })
}

@Composable
private fun <T : Enum<T>> ArrangeOptions(
    key: String, selected: List<T>, all: List<T>, required: Set<T>, max: Int, label: (T) -> String,
) {
    val prefs = LocalContext.current.extras
    fun save(items: List<T>) = prefs.edit { putString(key, items.joinToString(",") { it.name }) }
    selected.forEachIndexed { index, item ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label(item), Modifier.weight(1f))
            TextButton({ save(selected.toMutableList().apply { add(index - 1, removeAt(index)) }) }, enabled = index > 0) { Text("上移") }
            TextButton({ save(selected - item) }, enabled = item !in required && selected.size > 1) { Text("隐藏") }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        (all - selected.toSet()).forEach { item ->
            AssistChip(onClick = { save(selected + item) }, label = { Text("＋ " + label(item)) }, enabled = selected.size < max)
        }
    }
}

@Composable
internal fun CustomizeScreen(modifier: Modifier) {
    val options = LocalOptions.current
    val prefs = LocalContext.current.extras
    ToolsColumn(modifier) {
        ToolsGroup("底部导航") {
            Note("保留首页和个人中心，最多放 5 个入口。可按常用顺序排列。")
            ArrangeOptions("ui.tabs", options.tabs, MainTab.entries, setOf(MainTab.Home, MainTab.Profile), 5) { it.title }
            Text("启动页面")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MainTab.entries.forEach { tab ->
                    FilterChip(options.text("ui.start", "Home") == tab.name,
                        { prefs.edit { putString("ui.start", tab.name) } }, { Text(tab.title) })
                }
            }
        }
        ToolsGroup("首页频道") {
            ArrangeOptions("ui.feeds", options.feeds, HomeFeed.entries, emptySet(), HomeFeed.entries.size) { it.title }
            ToggleSetting("ui.guess", "显示个性化推荐", true)
            ToggleSetting("ui.restore", "重启后恢复上次浏览的列表位置", true)
            ToggleSetting("ui.recover", "阅读意外中断时提示续读", true)
        }
        ToolsGroup("封面与列表") {
            ScaleSetting("ui.columns", "每行封面数（0 自动）", 0, 0..6)
            ScaleSetting("ui.radius", "封面圆角", 10, 0..28, " dp")
            ScaleSetting("ui.spacing", "卡片间距", 12, 2..22, " dp")
            ToggleSetting("ui.author", "显示作者", true)
            ToggleSetting("ui.number", "显示 JM 编号", true)
            ToggleSetting("ui.tags", "显示标签", true)
            for ((key, label) in listOf("saved" to "收藏", "offline" to "下载", "reading" to "阅读进度", "update" to "更新", "new" to "新发现")) {
                ToggleSetting("ui.badge.$key", label + "角标", true)
            }
            ToggleSetting("ui.dual", "宽屏双栏详情", true)
        }
        ToolsGroup("颜色与性能") {
            ScaleSetting("ui.font", "应用字号", 100, 80..145, "%")
            ToggleSetting("ui.oled", "纯黑模式")
            var hex by rememberSaveable { mutableStateOf(options.text("ui.accent")) }
            OutlinedTextField(hex, { hex = it.removePrefix("#").take(6) }, label = { Text("主题色 · 6 位十六进制") }, singleLine = true,
                modifier = Modifier.fillMaxWidth())
            Row {
                TextButton({ prefs.edit { putString("ui.accent", hex) } }, enabled = hex.matches(Regex("[0-9a-fA-F]{6}"))) { Text("应用颜色") }
                TextButton({ hex = ""; prefs.edit { remove("ui.accent") } }) { Text("跟随配色") }
            }
            ScaleSetting("ui.opacity", "玻璃不透明度", 100, 40..140, "%")
            ScaleSetting("ui.frost", "玻璃柔化强度", 12, 0..32, " dp")
            ToggleSetting("ui.static", "关闭界面动效")
            ToggleSetting("ui.lite", "低性能模式")
            Note("低性能模式会使用经典界面并减少动画和图片预读。")
        }
    }
}

@Composable
internal fun PrivacyPreferences(modifier: Modifier, onSecurity: () -> Unit) {
    val prefs = LocalContext.current.extras
    val options = LocalOptions.current
    ToolsColumn(modifier) {
        ToolsGroup("无痕模式") {
            val keys = listOf("privacy.read", "privacy.search", "privacy.blur", "privacy.hideRecent", "privacy.notices")
            FilledTonalButton(onClick = {
                val turnOn = keys.any { !options.flag(it) }
                prefs.edit { keys.forEach { putBoolean(it, turnOn) } }
            }) { Text(if (keys.all { options.flag(it) }) "关闭全部隐私快捷选项" else "一键开启隐私快捷选项") }
            ToggleSetting("privacy.read", "无痕阅读")
            ToggleSetting("privacy.search", "无痕搜索")
            ToggleSetting("privacy.hideRecent", "隐藏首页和个人中心的续读卡片")
            ToggleSetting("privacy.blur", "遮挡封面，点按后显示")
            ToggleSetting("privacy.notices", "通知隐藏作品信息")
            Note("无痕阅读不保存新进度、足迹或统计。无痕搜索不写入搜索记录。网络访问、手动收藏和下载仍会正常进行。")
        }
        ToolsGroup("阅读记录") {
            ToggleSetting("privacy.pause", "暂停记录阅读历史与进度")
            ToggleSetting("privacy.stats", "记录本机阅读统计", true)
            var days by rememberSaveable { mutableStateOf(options.number("privacy.keep").toString()) }
            OutlinedTextField(days, { days = it.filter(Char::isDigit).take(4) }, label = { Text("记录保留天数 · 0 不清理") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            TextButton({ prefs.edit { putInt("privacy.keep", days.toInt()) } }, enabled = days.toIntOrNull() != null && days != options.number("privacy.keep").toString()) {
                Text("保存 · 启动时清理过期记录")
            }
        }
        ToolsGroup("后台锁定") {
            TextButton(onSecurity) { Text("设置防截屏与应用锁") }
            val seconds = options.number("privacy.delay", 15)
            var custom by rememberSaveable { mutableStateOf(seconds.toString()) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0, 15, 60, 300).forEach { n ->
                    FilterChip(seconds == n, { custom = n.toString(); prefs.edit { putInt("privacy.delay", n) } },
                        { Text(if (n == 0) "立即" else "$n 秒") })
                }
            }
            OutlinedTextField(custom, { custom = it.filter(Char::isDigit).take(5) }, label = { Text("自定义秒数") }, singleLine = true)
            TextButton({ prefs.edit { putInt("privacy.delay", custom.toInt()) } },
                enabled = custom.toIntOrNull() != null && custom != seconds.toString()) { Text("应用锁定时间") }
            Note("开启应用锁后生效。还可以在本机收藏里创建单独加锁的目录。")
        }
    }
}
