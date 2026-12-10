package io.jmapp.reader

import io.github.jukomu.jmcomic.api.enums.OrderBy
import io.github.jukomu.jmcomic.api.enums.SearchMainTag
import io.github.jukomu.jmcomic.api.enums.TimeOption
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal enum class ComicSortOrder(val title: String, val apiValue: OrderBy) {
    Latest("最新", OrderBy.LATEST),
    MostViewed("最多观看", OrderBy.MOST_VIEWED),
    MostLiked("最多喜欢", OrderBy.MOST_LIKED),
    MostImages("最多图片", OrderBy.MOST_IMAGES),
}

internal enum class ComicTimeRange(val title: String, val apiValue: TimeOption) {
    All("全部时间", TimeOption.ALL),
    Month("本月", TimeOption.MONTH),
    Week("本周", TimeOption.WEEK),
    Today("今天", TimeOption.TODAY),
}

internal data class SavedTagPreset(
    val id: String,
    val name: String,
    val includeTags: List<String>,
    val excludeTags: List<String> = emptyList(),
    val matchMode: TagMatchMode = TagMatchMode.AllRequired,
)

internal data class TagScanProgress(
    val currentPage: Int,
    val maxPages: Int,
    val matchedCount: Int,
)

internal enum class TagMatchMode(val title: String, val description: String) {
    AllRequired(
        title = "同时包含",
        description = "必须同时包含全部已选标签，不显示只含其中某一个的作品",
    ),
    ExactOnly(
        title = "严格仅含",
        description = "作品标签必须仅有已选的这些，多出或缺少任意标签都不显示",
    ),
}

internal data class TagGroup(
    val title: String,
    val tags: List<String>,
)

internal data class TagRecallPlan(
    val queryText: String,
    val mainTag: SearchMainTag,
)

internal data class RawTagCandidate(
    val summary: ComicSummary,
    val inlineTags: List<String> = emptyList(),
)

internal data class RawTagSearchPage(
    val candidates: List<RawTagCandidate>,
    val hasNext: Boolean,
)

private val tagSplitPattern = Regex("""[\s,，、+/|;；]+""")

// 常见漫画/JM 标签简繁映射，避免用户输入简体标签名时在精准匹配阶段漏掉繁体标签。
private val simplifiedToTraditional: Map<Char, Char> = mapOf(
    '无' to '無', '汉' to '漢', '纯' to '純', '爱' to '愛', '单' to '單', '长' to '長',
    '后' to '後', '宫' to '宮', '萝' to '蘿', '学' to '學', '姐' to '姊', '画' to '畫',
    '师' to '師', '语' to '語', '体' to '體', '装' to '裝', '连' to '連', '载' to '載',
    '结' to '結', '动' to '動', '游' to '遊', '戏' to '戲', '兽' to '獸', '触' to '觸',
    '恶' to '惡', '堕' to '墮', '调' to '調', '丝' to '絲', '袜' to '襪', '双' to '雙',
    '飞' to '飛', '乱' to '亂', '伦' to '倫', '强' to '強', '奸' to '姦', '痴' to '癡',
    '伪' to '偽', '机' to '機', '关' to '關', '园' to '園', '护' to '護', '猫' to '貓',
    '龙' to '龍', '灵' to '靈', '异' to '異', '转' to '轉', '战' to '戰', '斗' to '鬥',
    '历' to '歷', '猎' to '獵', '轻' to '輕', '松' to '鬆', '愈' to '癒', '温' to '溫',
    '宠' to '寵', '恋' to '戀', '马' to '馬', '网' to '網', '页' to '頁', '扫' to '掃',
    '图' to '圖', '韩' to '韓', '国' to '國', '产' to '產', '台' to '臺', '湾' to '灣',
    '译' to '譯', '组' to '組', '编' to '編', '辑' to '輯', '剧' to '劇', '场' to '場',
    '续' to '續', '话' to '話', '节' to '節', '选' to '選', '总' to '總', '线' to '線',
    '条' to '條', '风' to '風', '类' to '類', '种' to '種', '别' to '別', '属' to '屬',
    '极' to '極', '终' to '終', '绝' to '絕', '对' to '對', '实' to '實', '际' to '際',
    '现' to '現', '视' to '視', '频' to '頻', '声' to '聲', '乐' to '樂', '艺' to '藝',
    '术' to '術', '书' to '書', '记' to '記', '录' to '錄', '约' to '約', '会' to '會',
    '团' to '團', '队' to '隊', '员' to '員', '职' to '職', '业' to '業', '医' to '醫',
    '蓝' to '藍', '红' to '紅', '绿' to '綠', '黄' to '黃', '银' to '銀', '发' to '髮',
    '镜' to '鏡', '饰' to '飾', '裤' to '褲', '脚' to '腳', '头' to '頭', '脸' to '臉',
    '肤' to '膚', '晒' to '曬', '伤' to '傷', '纹' to '紋', '妇' to '婦', '妈' to '媽',
    '亲' to '親', '义' to '義', '爷' to '爺', '邻' to '鄰', '级' to '級', '辈' to '輩',
    '驯' to '馴', '纱' to '紗', '礼' to '禮', '着' to '著', '竞' to '競', '库' to '庫',
    '运' to '運', '仆' to '僕', '执' to '執', '骑' to '騎', '剑' to '劍', '枪' to '槍',
    '舰' to '艦', '东' to '東', '坏' to '壞', '铁' to '鐵', '档' to '檔', '赛' to '賽',
    '宝' to '寶', '梦' to '夢', '贼' to '賊', '灭' to '滅', '进' to '進', '击' to '擊',
    '间' to '間', '谍' to '諜', '过' to '過', '电' to '電', '锯' to '鋸', '独' to '獨',
    '摇' to '搖', '滚' to '滾', '圣' to '聖', '诞' to '誕', '万' to '萬', '泪' to '淚',
    '湿' to '濕', '绑' to '綁', '缚' to '縛', '监' to '監', '隶' to '隸', '袭' to '襲',
    '娇' to '嬌', '气' to '氣', '艳' to '豔', '热' to '熱', '悬' to '懸', '复' to '復',
    '险' to '險', '侠' to '俠', '贵' to '貴', '军' to '軍', '争' to '爭', '丧' to '喪',
    '尸' to '屍', '亚' to '亞', '莱' to '萊', '鱼' to '魚', '虫' to '蟲', '变' to '變',
    '缩' to '縮', '凭' to '憑', '换' to '換', '时' to '時', '隐' to '隱', '脑' to '腦',
    '识' to '識', '药' to '藥', '窥' to '窺', '车' to '車', '滩' to '灘', '馆' to '館',
    '办' to '辦', '诊' to '診', '审' to '審', '讯' to '訊', '狱' to '獄', '码' to '碼',
    '涂' to '塗', '雾' to '霧', '润' to '潤', '制' to '製', '杂' to '雜', '志' to '誌',
    '写' to '寫', '欧' to '歐', '竖' to '豎', '设' to '設', '创' to '創', '个' to '個',
    '简' to '簡', '静' to '靜',
)

internal fun normalizeTagToken(raw: String): String =
    raw.trim().trimStart('+', '#', '＃').trim()

internal fun parseTagTokens(raw: String): List<String> {
    if (raw.isBlank()) return emptyList()
    val result = mutableListOf<String>()
    val seen = mutableSetOf<String>()
    for (part in raw.split(tagSplitPattern)) {
        val cleaned = normalizeTagToken(part)
        if (cleaned.isEmpty()) continue
        val key = canonicalTagKey(cleaned)
        if (key.isNotEmpty() && seen.add(key)) {
            result += cleaned
        }
    }
    return result
}

internal fun mergeTagLists(existing: List<String>, additions: List<String>): List<String> {
    val result = mutableListOf<String>()
    val seen = mutableSetOf<String>()
    for (tag in existing + additions) {
        val cleaned = normalizeTagToken(tag)
        if (cleaned.isEmpty()) continue
        val key = canonicalTagKey(cleaned)
        if (key.isNotEmpty() && seen.add(key)) {
            result += cleaned
        }
    }
    return result
}

internal fun canonicalTagKey(raw: String): String {
    val normalized = normalizeTagToken(raw).lowercase(Locale.ROOT)
    if (normalized.isEmpty()) return ""
    val builder = StringBuilder(normalized.length)
    for (ch in normalized) {
        builder.append(simplifiedToTraditional[ch] ?: ch)
    }
    return builder.toString()
}

internal fun matchesComicTags(
    comicTags: Collection<String>,
    requiredTags: Collection<String>,
    matchMode: TagMatchMode,
    excludedTags: Collection<String> = emptyList(),
): Boolean {
    val requiredKeys = requiredTags.map(::canonicalTagKey).filter(String::isNotEmpty).toSet()
    if (requiredKeys.isEmpty()) return false
    val actualKeys = comicTags.map(::canonicalTagKey).filter(String::isNotEmpty).toSet()
    if (actualKeys.isEmpty()) return false
    if (excludedTags.isNotEmpty()) {
        val excludedKeys = excludedTags.map(::canonicalTagKey).filter(String::isNotEmpty).toSet()
        if (actualKeys.any { it in excludedKeys }) return false
    }
    return when (matchMode) {
        TagMatchMode.AllRequired -> actualKeys.containsAll(requiredKeys)
        TagMatchMode.ExactOnly -> actualKeys == requiredKeys
    }
}

internal fun prioritizeMatchedTags(comicTags: List<String>, requiredTags: List<String>): List<String> {
    val requiredKeys = requiredTags.map(::canonicalTagKey).filter(String::isNotEmpty).toSet()
    val deduped = comicTags.map(::normalizeTagToken).filter(String::isNotEmpty).distinctBy(::canonicalTagKey)
    val matched = deduped.filter { canonicalTagKey(it) in requiredKeys }
    val others = deduped.filterNot { canonicalTagKey(it) in requiredKeys }
    return matched + others
}

internal fun defaultRecallPlans(tags: List<String>): List<TagRecallPlan> {
    val cleaned = mergeTagLists(emptyList(), tags)
    if (cleaned.isEmpty()) return emptyList()
    if (cleaned.size == 1) {
        return listOf(TagRecallPlan(cleaned[0], SearchMainTag.TAG))
    }
    val combined = cleaned.joinToString(" ") { "+$it" }
    val anchor = cleaned.maxBy { it.length }
    return listOf(
        TagRecallPlan(combined, SearchMainTag.TAG),
        TagRecallPlan(combined, SearchMainTag.SITE_SEARCH),
        TagRecallPlan(anchor, SearchMainTag.TAG),
    )
}

internal suspend fun scanMatchingTagPages(
    requiredTags: List<String>,
    matchMode: TagMatchMode,
    startPage: Int,
    excludedTags: List<String> = emptyList(),
    preferredPlan: TagRecallPlan? = null,
    alreadySeenIds: Set<String> = emptySet(),
    maxPagesToScan: Int = 4,
    targetMatches: Int = if (matchMode == TagMatchMode.ExactOnly) 8 else 12,
    concurrency: Int = 6,
    onProgress: ((TagScanProgress) -> Unit)? = null,
    fetchPage: suspend (TagRecallPlan, Int) -> RawTagSearchPage,
    fetchAlbumTags: suspend (String) -> List<String>?,
): SearchPage {
    val cleanedTags = mergeTagLists(emptyList(), requiredTags)
    if (cleanedTags.isEmpty()) {
        return SearchPage(entries = emptyList(), hasNext = false)
    }
    val cleanedExcluded = mergeTagLists(emptyList(), excludedTags)

    val plans = if (preferredPlan != null) listOf(preferredPlan) else defaultRecallPlans(cleanedTags)
    val basePage = startPage.coerceAtLeast(1)
    var lastError: Exception? = null
    var lastResult: SearchPage? = null

    for ((planIndex, plan) in plans.withIndex()) {
        currentCoroutineContext().ensureActive()
        val result = try {
            scanWithPlan(
                plan = plan,
                cleanedTags = cleanedTags,
                cleanedExcluded = cleanedExcluded,
                matchMode = matchMode,
                startPage = basePage,
                alreadySeenIds = alreadySeenIds,
                maxPagesToScan = maxPagesToScan,
                targetMatches = targetMatches,
                concurrency = concurrency,
                onProgress = onProgress,
                fetchPage = fetchPage,
                fetchAlbumTags = fetchAlbumTags,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            lastError = error
            if (preferredPlan != null || planIndex == plans.lastIndex) {
                if (lastResult != null) return lastResult
                throw error
            }
            continue
        }
        lastResult = result
        // 如果已找到匹配结果、或者当前策略还有更多页可继续扫、或者已是最后一个策略，立即返回。
        if (result.entries.isNotEmpty() || result.hasNext || preferredPlan != null || planIndex == plans.lastIndex) {
            return result
        }
    }

    if (lastResult != null) return lastResult
    if (lastError != null) throw lastError
    return SearchPage(entries = emptyList(), hasNext = false, recallPlan = plans.firstOrNull())
}

private suspend fun scanWithPlan(
    plan: TagRecallPlan,
    cleanedTags: List<String>,
    cleanedExcluded: List<String>,
    matchMode: TagMatchMode,
    startPage: Int,
    alreadySeenIds: Set<String>,
    maxPagesToScan: Int,
    targetMatches: Int,
    concurrency: Int,
    onProgress: ((TagScanProgress) -> Unit)?,
    fetchPage: suspend (TagRecallPlan, Int) -> RawTagSearchPage,
    fetchAlbumTags: suspend (String) -> List<String>?,
): SearchPage {
    val matched = mutableListOf<ComicSummary>()
    val seen = alreadySeenIds.toMutableSet()
    val slots = Semaphore(concurrency.coerceAtLeast(1))
    var currentPage = startPage
    var scannedPages = 0
    var serverHasNext = false

    while (scannedPages < maxPagesToScan && matched.size < targetMatches) {
        currentCoroutineContext().ensureActive()
        onProgress?.invoke(TagScanProgress(scannedPages + 1, maxPagesToScan, matched.size))
        val rawPage = fetchPage(plan, currentPage)
        scannedPages++
        serverHasNext = rawPage.hasNext

        val freshCandidates = rawPage.candidates.filter { candidate ->
            candidate.summary.id.isNotBlank() && seen.add(candidate.summary.id)
        }

        if (freshCandidates.isNotEmpty()) {
            val evaluated = coroutineScope {
                freshCandidates.map { candidate ->
                    async {
                        val tags = candidate.inlineTags.ifEmpty {
                            slots.withPermit {
                                try {
                                    fetchAlbumTags(candidate.summary.id)
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    null
                                }
                            }.orEmpty()
                        }
                        candidate to tags
                    }
                }.awaitAll()
            }

            for ((candidate, tags) in evaluated) {
                if (matchesComicTags(tags, cleanedTags, matchMode, cleanedExcluded)) {
                    val orderedTags = prioritizeMatchedTags(tags, cleanedTags)
                    matched += candidate.summary.copy(tags = orderedTags)
                }
            }
            onProgress?.invoke(TagScanProgress(scannedPages, maxPagesToScan, matched.size))
        }

        if (!serverHasNext) break
        currentPage++
    }

    return SearchPage(
        entries = matched,
        hasNext = serverHasNext,
        nextPage = currentPage.takeIf { serverHasNext },
        recallPlan = plan,
        scannedPages = scannedPages,
    )
}
