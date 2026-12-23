package online.liukoushuiblog.hub.ui.memos.components

import online.liukoushuiblog.hub.core.util.DateTimeUtils
import online.liukoushuiblog.hub.data.model.MemoDto
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.abs

internal enum class MemoryHighlightKind {
    ON_THIS_DAY,
    RANDOM_WALK
}

internal data class MemoMemoryHighlight(
    val kind: MemoryHighlightKind,
    val memo: MemoDto,
    val memoDate: LocalDate,
    val yearsAgo: Int
)

internal data class GalleryPhotoItem(
    val url: String,
    val memoName: String,
    val memoDate: LocalDate?,
    val memoImages: List<String>,
    val indexInMemo: Int
)

private val DIARY_CN_DATE_REGEX = Regex("""📅\s*(\d{4})年(\d{1,2})月(\d{1,2})日""")
private val YEAR_PREFIX_REGEX = Regex("""^\d{4}年\s*""")
private val LONG_WEEKDAY_REGEX = Regex("""星期([一二三四五六日天])""")
private val MEMO_TAG_EXTRACT_REGEX = Regex("""#([\w\u4e00-\u9fa5]+)""")
private val STANDALONE_TAG_LINE_REGEX = Regex("""^[ \t]*(?:#[\w\u4e00-\u9fa5]+[ \t]*)+$""")

/**
 * 提取便签归属的本地日期：优先解析 `createTime` ISO 时间戳，缺失或失败时回落解析正文首行 `📅 yyyy年M月d日`。
 */
internal fun parseMemoLocalDate(
    memo: MemoDto,
    zoneId: ZoneId = ZoneId.systemDefault()
): LocalDate? {
    val instant = DateTimeUtils.parseInstantOrNull(memo.createTime)
    if (instant != null) {
        return instant.atZone(zoneId).toLocalDate()
    }
    val rawCreate = memo.createTime?.trim().orEmpty()
    if (rawCreate.length >= 10) {
        runCatching { LocalDate.parse(rawCreate.take(10)) }.getOrNull()?.let { return it }
    }
    val match = DIARY_CN_DATE_REGEX.find(memo.content)
    if (match != null) {
        val y = match.groupValues[1].toIntOrNull()
        val m = match.groupValues[2].toIntOrNull()
        val d = match.groupValues[3].toIntOrNull()
        if (y != null && m != null && d != null) {
            return runCatching { LocalDate.of(y, m, d) }.getOrNull()
        }
    }
    return null
}

/**
 * 按本地日期聚合非反馈类个人日记，供月度日历热力图计数与点击筛选使用。
 */
internal fun groupMemosByLocalDate(
    memos: List<MemoDto>,
    zoneId: ZoneId = ZoneId.systemDefault()
): Map<LocalDate, List<MemoDto>> {
    val grouped = LinkedHashMap<LocalDate, MutableList<MemoDto>>()
    for (memo in memos) {
        if (isFeedbackMemo(memo)) continue
        val date = parseMemoLocalDate(memo, zoneId) ?: continue
        grouped.getOrPut(date) { mutableListOf() }.add(memo)
    }
    return grouped
}

/**
 * 优先匹配往年今日（同月同日且年份早于今年），无匹配时回落为过去日记的“记忆漫步”。
 * 默认只从距今超过 [minDaysAgo] 天（7天）的历史日记中抽取，防止抽中近期日记与首页顶部内容撞车。
 */
internal fun resolveOnThisDayOrRandom(
    memos: List<MemoDto>,
    today: LocalDate = LocalDate.now(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    randomIndexSeed: Int = 0,
    minDaysAgo: Long = 7L
): MemoMemoryHighlight? {
    val cutoffDate = today.minusDays(minDaysAgo.coerceAtLeast(1L))
    val historical = memos.asSequence()
        .filterNot(::isFeedbackMemo)
        .filter { it.displayContent.isNotBlank() }
        .mapNotNull { memo ->
            val date = parseMemoLocalDate(memo, zoneId) ?: return@mapNotNull null
            if (date.isAfter(cutoffDate)) null else memo to date
        }
        .toList()

    if (historical.isEmpty()) return null

    val onThisDayMatches = historical.filter { (_, date) ->
        date.year < today.year &&
            date.monthValue == today.monthValue &&
            date.dayOfMonth == today.dayOfMonth
    }.sortedByDescending { it.second }

    if (onThisDayMatches.isNotEmpty()) {
        val pickedIndex = abs(randomIndexSeed) % onThisDayMatches.size
        val (memo, date) = onThisDayMatches[pickedIndex]
        return MemoMemoryHighlight(
            kind = MemoryHighlightKind.ON_THIS_DAY,
            memo = memo,
            memoDate = date,
            yearsAgo = (today.year - date.year).coerceAtLeast(1)
        )
    }

    val pickedIndex = abs(randomIndexSeed) % historical.size
    val (memo, date) = historical[pickedIndex]
    return MemoMemoryHighlight(
        kind = MemoryHighlightKind.RANDOM_WALK,
        memo = memo,
        memoDate = date,
        yearsAgo = (today.year - date.year).coerceAtLeast(0)
    )
}

/**
 * 构建时间线照片墙（按年月降序分组，过滤反馈便签并对重复图链接去重）
 */
internal fun buildMemoPhotoGallery(
    memos: List<MemoDto>,
    memosBaseUrl: String,
    zoneId: ZoneId = ZoneId.systemDefault()
): List<Pair<YearMonth, List<GalleryPhotoItem>>> {
    val grouped = LinkedHashMap<YearMonth, MutableList<GalleryPhotoItem>>()
    val fallbackYm = YearMonth.from(Instant.now().atZone(zoneId))

    for (memo in memos) {
        if (isFeedbackMemo(memo)) continue
        val images = extractMemoImages(memo, memosBaseUrl)
        if (images.isEmpty()) continue
        val memoDate = parseMemoLocalDate(memo, zoneId)
        val ym = memoDate?.let { YearMonth.from(it) } ?: fallbackYm
        val bucket = grouped.getOrPut(ym) { mutableListOf() }
        images.forEachIndexed { idx, url ->
            bucket.add(
                GalleryPhotoItem(
                    url = url,
                    memoName = memo.name,
                    memoDate = memoDate,
                    memoImages = images,
                    indexInMemo = idx
                )
            )
        }
    }

    return grouped.entries
        .sortedByDescending { it.key }
        .map { it.key to it.value }
}

/**
 * 筛选近 N 天内的非反馈日记文本，按最新时间优先供 AI 周期复盘使用。
 */
internal fun filterMemosForPeriod(
    memos: List<MemoDto>,
    periodDays: Int,
    today: LocalDate = LocalDate.now(),
    zoneId: ZoneId = ZoneId.systemDefault()
): List<String> {
    val cutoffDate = today.minusDays((periodDays - 1).coerceAtLeast(0).toLong())
    return memos.asSequence()
        .filterNot(::isFeedbackMemo)
        .filter { memo ->
            val date = parseMemoLocalDate(memo, zoneId)
            date == null || (!date.isBefore(cutoffDate) && !date.isAfter(today))
        }
        .mapNotNull { memo ->
            val body = memo.displayContent
                .replace(Regex("""<!--[\s\S]*?-->"""), "")
                .trim()
            if (body.isBlank()) null else body
        }
        .toList()
}

/**
 * 将完整中文日期（如 "2026年12月12日 星期六"）精简为顶栏与元信息使用的紧凑形式（"12月12日 周六"）
 */
internal fun formatCompactDateHeader(rawDate: String): String {
    val trimmed = rawDate.trim()
    if (trimmed.isBlank()) return ""
    return trimmed
        .replace(YEAR_PREFIX_REGEX, "")
        .replace(LONG_WEEKDAY_REGEX, "周$1")
        .replace(Regex("""\s+"""), " ")
        .trim()
}

/**
 * 精简天气文本：移除冗余定位图钉 `📍 ` 与多余中点分隔符，保留城市与完整天况温度（如 "天津市 ☁️ 阴 0°C"）
 */
internal fun formatCompactWeather(rawWeather: String): String {
    val clean = rawWeather.trim()
    if (clean.isBlank()) return ""
    return clean
        .removePrefix("📍")
        .trim()
        .replace(Regex("""\s*·\s*"""), " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
}

/**
 * 合并日记日期、时刻与城市天气为单行紧次元信息（如 "12月10日 周四 12:46 · 天津市 ⛅ 多云 0°C"）
 */
internal fun formatCompactCardMetaLine(
    diaryDate: String,
    timeStr: String,
    diaryWeather: String
): String {
    val compactDate = formatCompactDateHeader(diaryDate)
    val compactWeather = formatCompactWeather(diaryWeather)
    val dateTimePart = listOf(compactDate, timeStr.trim())
        .filter { it.isNotBlank() }
        .joinToString(" ")
    return listOf(dateTimePart, compactWeather)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
}

/**
 * 分离日记正文与独立尾行/纯标签行：
 * 将仅包含 `#标签` 的独立行从正文剥离，避免与卡片底部状态栏标签重复显示；同时返回去重后的全部标签供底部展示。
 */
internal fun splitBodyAndFooterTags(
    cleanBody: String,
    memoTags: List<String>
): Pair<String, List<String>> {
    val discovered = mutableListOf<String>()
    memoTags.forEach { raw ->
        val t = raw.trim().removePrefix("#")
        if (t.isNotBlank() && t !in discovered) discovered.add(t)
    }
    MEMO_TAG_EXTRACT_REGEX.findAll(cleanBody).forEach { m ->
        val t = m.groupValues[1].trim()
        if (t.isNotBlank() && t !in discovered) discovered.add(t)
    }

    val keptLines = cleanBody.lines().filterNot { line ->
        STANDALONE_TAG_LINE_REGEX.matches(line)
    }
    val compactedBody = keptLines.joinToString("\n").trim()
    return compactedBody to discovered
}

/**
 * 列表滚动联动头部折叠防抖状态机：
 * - 距顶部超过 [collapseMinOffsetPx]（40px）且连续向列表下方滚动超过 [hysteresisPx]（15px）时收起；
 * - 回到顶部附近或反向回滚超过 [hysteresisPx] 时展开；轻触抖动内保持当前态。
 */
internal fun resolveMemoHeaderExpandedState(
    currentExpanded: Boolean,
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffsetPx: Int,
    accumulatedDeltaPx: Int,
    collapseMinOffsetPx: Int,
    hysteresisPx: Int
): Boolean {
    if (firstVisibleItemIndex == 0 && firstVisibleItemScrollOffsetPx <= collapseMinOffsetPx / 3) {
        return true
    }
    val pastTopThreshold = firstVisibleItemIndex > 0 || firstVisibleItemScrollOffsetPx > collapseMinOffsetPx
    return if (currentExpanded) {
        !(pastTopThreshold && accumulatedDeltaPx > hysteresisPx)
    } else {
        accumulatedDeltaPx < -hysteresisPx
    }
}
