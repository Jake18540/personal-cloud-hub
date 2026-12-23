package online.liukoushuiblog.hub.data.repository

import online.liukoushuiblog.hub.data.model.AiParsedTodoItem
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

/**
 * 本地规则前置解析结果
 */
sealed interface LocalTodoParseOutcome {
    data class Hit(
        val items: List<AiParsedTodoItem>,
        val elapsedMs: Long
    ) : LocalTodoParseOutcome

    data class Miss(
        val reason: String,
        val elapsedMs: Long
    ) : LocalTodoParseOutcome
}

/**
 * 客户端混合分流「本地规则前置解析器」
 *
 * 在 1~5ms 内零网络与零 LLM Token 开销处理高频简单自然语言Vikunja，
 * 如："明天下午3点提交周报 #工作 !高"、"每周五交周报"、"今晚8点半取快递"。
 */
object LocalTodoParser {

    private val DATE_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

    private val TAG_REGEX = Regex("""(?:^|\s)#([^\s#，。；,;！!]+)""")

    private val HIGH_PRIORITY_REGEX = Regex("""(?:^|\s)(?:!紧急|！紧急|!高|！高|[!！]?p1)(?=\s|$)|高优""", RegexOption.IGNORE_CASE)
    private val MEDIUM_PRIORITY_REGEX = Regex("""(?:^|\s)(?:!中|！中|[!！]?p2)(?=\s|$)|中优""", RegexOption.IGNORE_CASE)
    private val LOW_PRIORITY_REGEX = Regex("""(?:^|\s)(?:!低|！低|[!！]?p3)(?=\s|$)|低优""", RegexOption.IGNORE_CASE)

    private val URGENT_REGEX = Regex("""(?:强提醒|全屏提醒|闹钟提醒|响铃提醒|闹钟)""")

    private val EVERY_N_DAYS_REGEX = Regex("""每\s*(\d+)\s*天(?:一次)?""")
    private val EVERY_DAY_REGEX = Regex("""(?:每天|每日)(?:一次)?""")
    private val EVERY_WEEK_WITH_DAY_REGEX = Regex("""每周(?=[一二三四五六日天])""")
    private val EVERY_WEEK_REGEX = Regex("""每周(?:一次)?""")
    private val EVERY_MONTH_WITH_DAY_REGEX = Regex("""每月\s*(\d{1,2})\s*[日号]""")
    private val EVERY_MONTH_REGEX = Regex("""每月(?:一次)?""")

    private val ISO_DATE_REGEX = Regex("""\b(\d{4})[-/](\d{1,2})[-/](\d{1,2})\b""")
    private val CN_MONTH_DAY_REGEX = Regex("""(\d{1,2})月(\d{1,2})[日号]""")
    private val RELATIVE_DAY_REGEX = Regex("""(大后天|后天|明天|明日|明早|明晚|今天|今日|今早|今晚)""")
    private val WEEKDAY_REGEX = Regex("""(本周|这周|下周|周|星期)([一二三四五六日天])""")

    private val CLOCK_COLON_REGEX = Regex("""(凌晨|早上|早|上午|中午|下午|晚上|晚|今晚)?\s*(\d{1,2}):(\d{2})(?=\s|$|[^\d:])""")
    private val CLOCK_CN_REGEX = Regex("""(凌晨|早上|早|上午|中午|下午|晚上|晚|今晚)?\s*(\d{1,2}|[零一二两三四五六七八九十]{1,3})\s*[点时](半|(\d{1,2}|[零一二两三四五六七八九十]{1,3})分?)?""")

    private val MULTI_TASK_OR_SEPARATOR_REGEX = Regex("""[\n;；]|顺便|还要|另外|并且|以及|然后|还有|(?:^|\s)\d+[.、]""")
    private val AMBIGUOUS_SEMANTIC_REGEX = Regex("""协调|空档|商量|规划|筹备|准备|拆解|如果|或者|大概|左右|看看情况|帮我|提醒我|记得|别忘|不要忘|一定|尽量|或许|可能|应该|打算|顺路|有空|一下|看看""")
    private val COLLOQUIAL_CLAUSE_REGEX = Regex("""[，,。！？!?]|(?:我|要|得|去|把|给|跟|和|找|让).{3,}""")

    private val CONNECTOR_PREFIX_TRIM_REGEX = Regex("""^[，,、。\s:：]+|[，,、。\s:：]+$""")
    private val ORPHAN_PREPOSITION_REGEX = Regex("""^(?:之前|前|以前|的时候|左右|在)\s*|\s*(?:之前|前|左右)$""")

    fun parse(
        input: String,
        splitComplex: Boolean = false,
        now: LocalDateTime = LocalDateTime.now()
    ): LocalTodoParseOutcome {
        val startNs = System.nanoTime()
        val raw = input.trim()
        if (raw.isBlank()) {
            return LocalTodoParseOutcome.Miss("blank_input", elapsedMs(startNs))
        }
        if (splitComplex) {
            return LocalTodoParseOutcome.Miss("split_complex_enabled", elapsedMs(startNs))
        }
        if (MULTI_TASK_OR_SEPARATOR_REGEX.containsMatchIn(raw)) {
            return LocalTodoParseOutcome.Miss("multi_task_or_list_syntax", elapsedMs(startNs))
        }
        if (AMBIGUOUS_SEMANTIC_REGEX.containsMatchIn(raw)) {
            return LocalTodoParseOutcome.Miss("ambiguous_semantics", elapsedMs(startNs))
        }

        // 1. 提取并剥离 #标签
        val tags = mutableListOf<String>()
        var working = TAG_REGEX.replace(raw) { match ->
            val tag = match.groupValues[1].trim()
            if (tag.isNotBlank() && tag !in tags) tags.add(tag)
            ""
        }

        // 2. 提取并剥离优先级 (!高 / p1 / !中 / p2 / !低 / p3)
        var priority = 0
        when {
            HIGH_PRIORITY_REGEX.containsMatchIn(working) -> {
                priority = 3
                working = HIGH_PRIORITY_REGEX.replace(working, "")
            }
            MEDIUM_PRIORITY_REGEX.containsMatchIn(working) -> {
                priority = 2
                working = MEDIUM_PRIORITY_REGEX.replace(working, "")
            }
            LOW_PRIORITY_REGEX.containsMatchIn(working) -> {
                priority = 1
                working = LOW_PRIORITY_REGEX.replace(working, "")
            }
        }

        val afterTagAndPriorityLength = working.replace(Regex("""\s+"""), " ").trim().length
        if (afterTagAndPriorityLength >= 20) {
            return LocalTodoParseOutcome.Miss("length_ge_20", elapsedMs(startNs))
        }

        // 3. 提取强提醒关键词
        var isUrgent = false
        if (URGENT_REGEX.containsMatchIn(working)) {
            isUrgent = true
            working = URGENT_REGEX.replace(working, "")
        }

        // 4. 提取重复周期（注意保留“每周五”中的“周五”与“每月15号”中的日期供后续时间识别）
        var repeatAfter = 0L
        var repeatMode = 0
        var implicitDailyDateFallback: LocalDate? = null
        var preResolvedDate: LocalDate? = null
        val everyNDaysMatch = EVERY_N_DAYS_REGEX.find(working)
        val everyMonthDayMatch = EVERY_MONTH_WITH_DAY_REGEX.find(working)
        when {
            everyNDaysMatch != null -> {
                val n = everyNDaysMatch.groupValues[1].toLongOrNull()?.coerceAtLeast(1L) ?: 1L
                repeatAfter = n * 86_400L
                working = EVERY_N_DAYS_REGEX.replace(working, "")
            }
            EVERY_DAY_REGEX.containsMatchIn(working) -> {
                repeatAfter = 86_400L
                implicitDailyDateFallback = now.toLocalDate()
                working = EVERY_DAY_REGEX.replace(working, "")
            }
            EVERY_WEEK_WITH_DAY_REGEX.containsMatchIn(working) -> {
                repeatAfter = 604_800L
                working = EVERY_WEEK_WITH_DAY_REGEX.replace(working, "周")
            }
            EVERY_WEEK_REGEX.containsMatchIn(working) -> {
                repeatAfter = 604_800L
                implicitDailyDateFallback = now.toLocalDate()
                working = EVERY_WEEK_REGEX.replace(working, "")
            }
            everyMonthDayMatch != null -> {
                repeatMode = 1
                val dom = everyMonthDayMatch.groupValues[1].toIntOrNull()
                if (dom != null && dom in 1..31) {
                    val today = now.toLocalDate()
                    val thisMonth = runCatching { today.withDayOfMonth(dom.coerceAtMost(today.lengthOfMonth())) }.getOrNull()
                    if (thisMonth != null) {
                        preResolvedDate = if (thisMonth.isBefore(today)) {
                            val nextM = today.plusMonths(1)
                            nextM.withDayOfMonth(dom.coerceAtMost(nextM.lengthOfMonth()))
                        } else {
                            thisMonth
                        }
                    }
                }
                working = working.removeRange(everyMonthDayMatch.range)
            }
            EVERY_MONTH_REGEX.containsMatchIn(working) -> {
                repeatMode = 1
                working = EVERY_MONTH_REGEX.replace(working, "")
            }
        }

        // 5. 提取基础日期与时刻
        val timeExtraction = extractDateAndTime(working, now, implicitDailyDateFallback, preResolvedDate)
        if (timeExtraction.unparseableClock) {
            return LocalTodoParseOutcome.Miss("unparseable_clock_expression", elapsedMs(startNs))
        }
        working = timeExtraction.remainingText

        // 6. 清洗残余标点与连接词，确认确实提取出结构化属性且剩余动作短语精炼无口语长句，否则放行给 LLM
        val cleanTitle = cleanResidualTitle(working)
        if (cleanTitle.isBlank()) {
            return LocalTodoParseOutcome.Miss("empty_title_after_strip", elapsedMs(startNs))
        }

        val hasStructuredSignal = tags.isNotEmpty() ||
            priority > 0 ||
            isUrgent ||
            repeatAfter > 0L ||
            repeatMode > 0 ||
            timeExtraction.formattedDueDate != null
        if (!hasStructuredSignal) {
            return LocalTodoParseOutcome.Miss("no_structured_signal", elapsedMs(startNs))
        }
        if (cleanTitle.length > 12 || COLLOQUIAL_CLAUSE_REGEX.containsMatchIn(cleanTitle)) {
            return LocalTodoParseOutcome.Miss("natural_sentence_needs_ai_refinement", elapsedMs(startNs))
        }

        val description = if (tags.isNotEmpty()) {
            tags.joinToString(" ") { "#$it" }
        } else {
            ""
        }

        val item = AiParsedTodoItem(
            title = cleanTitle,
            description = description,
            priority = priority,
            dueDate = timeExtraction.formattedDueDate,
            isUrgent = isUrgent,
            repeatAfter = repeatAfter,
            repeatMode = repeatMode,
            tags = tags,
            subtasks = emptyList()
        )
        return LocalTodoParseOutcome.Hit(
            items = listOf(item),
            elapsedMs = elapsedMs(startNs)
        )
    }

    /**
     * 轻量兜底：仅解析明确时间字符串（可用于清洗 LLM 偶尔输出的异常日期格式）
     */
    internal fun extractDueDateOnly(text: String, now: LocalDateTime = LocalDateTime.now()): String? {
        val extraction = extractDateAndTime(text, now, implicitDailyDateFallback = null)
        return if (extraction.unparseableClock) null else extraction.formattedDueDate
    }

    private data class TimeExtractionResult(
        val formattedDueDate: String?,
        val remainingText: String,
        val unparseableClock: Boolean = false
    )

    private fun extractDateAndTime(
        input: String,
        now: LocalDateTime,
        implicitDailyDateFallback: LocalDate?,
        preResolvedDate: LocalDate? = null
    ): TimeExtractionResult {
        var working = input
        var resolvedDate: LocalDate? = preResolvedDate
        var defaultTimeHint: LocalTime? = null

        // 优先匹配 YYYY-MM-DD / YYYY/MM/DD
        ISO_DATE_REGEX.find(working)?.let { match ->
            val y = match.groupValues[1].toIntOrNull()
            val m = match.groupValues[2].toIntOrNull()
            val d = match.groupValues[3].toIntOrNull()
            val parsed = runCatching { LocalDate.of(y ?: 0, m ?: 0, d ?: 0) }.getOrNull()
            if (parsed != null) {
                resolvedDate = parsed
                working = working.removeRange(match.range)
            }
        }

        // 匹配 M月D日 / M月D号
        if (resolvedDate == null) {
            CN_MONTH_DAY_REGEX.find(working)?.let { match ->
                val m = match.groupValues[1].toIntOrNull()
                val d = match.groupValues[2].toIntOrNull()
                val candidateYear = now.year
                var parsed = runCatching { LocalDate.of(candidateYear, m ?: 0, d ?: 0) }.getOrNull()
                if (parsed != null) {
                    if (parsed.isBefore(now.toLocalDate().minusDays(1))) {
                        parsed = runCatching { LocalDate.of(candidateYear + 1, m ?: 0, d ?: 0) }.getOrNull() ?: parsed
                    }
                    resolvedDate = parsed
                    working = working.removeRange(match.range)
                }
            }
        }

        // 匹配 本周X / 这周X / 下周X / 周X / 星期X
        if (resolvedDate == null) {
            WEEKDAY_REGEX.find(working)?.let { match ->
                val prefix = match.groupValues[1]
                val dow = parseChineseDayOfWeek(match.groupValues[2])
                if (dow != null) {
                    val today = now.toLocalDate()
                    val currentWeekMonday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    resolvedDate = when (prefix) {
                        "下周" -> currentWeekMonday.plusWeeks(1).with(TemporalAdjusters.nextOrSame(dow))
                        "本周", "这周" -> currentWeekMonday.with(TemporalAdjusters.nextOrSame(dow))
                        else -> today.with(TemporalAdjusters.nextOrSame(dow))
                    }
                    working = working.removeRange(match.range)
                }
            }
        }

        // 匹配 今天 / 明天 / 后天 / 大后天 / 明早 / 明晚 / 今晚
        var matchedDayToken: String? = null
        if (resolvedDate == null) {
            RELATIVE_DAY_REGEX.find(working)?.let { match ->
                val today = now.toLocalDate()
                val token = match.groupValues[1]
                matchedDayToken = token
                resolvedDate = when (token) {
                    "今天", "今日" -> today
                    "今早" -> {
                        defaultTimeHint = LocalTime.of(9, 0)
                        today
                    }
                    "今晚" -> {
                        defaultTimeHint = LocalTime.of(20, 0)
                        today
                    }
                    "明天", "明日" -> today.plusDays(1)
                    "明早" -> {
                        defaultTimeHint = LocalTime.of(9, 0)
                        today.plusDays(1)
                    }
                    "明晚" -> {
                        defaultTimeHint = LocalTime.of(20, 0)
                        today.plusDays(1)
                    }
                    "后天" -> today.plusDays(2)
                    "大后天" -> today.plusDays(3)
                    else -> null
                }
                if (resolvedDate != null) {
                    working = working.removeRange(match.range)
                }
            }
        }

        // 匹配时刻 HH:mm 或 中文 H点(半/MM分)
        var resolvedTime: LocalTime? = null
        var midnightDayOffset = 0L
        val inheritedPeriod = when (matchedDayToken) {
            "今晚", "明晚" -> "晚上"
            "今早", "明早" -> "早"
            else -> ""
        }
        val colonMatch = CLOCK_COLON_REGEX.find(working)
        if (colonMatch != null) {
            val period = colonMatch.groupValues[1].ifBlank { inheritedPeriod }
            val rawHour = colonMatch.groupValues[2].toIntOrNull()
            val m = colonMatch.groupValues[3].toIntOrNull()
            if (rawHour == null || rawHour !in 0..23 || m == null || m !in 0..59) {
                return TimeExtractionResult(null, working, unparseableClock = true)
            }
            val (adjustedHour, offset) = normalizePeriodHour(rawHour, period)
            midnightDayOffset = offset
            resolvedTime = LocalTime.of(adjustedHour, m)
            working = working.removeRange(colonMatch.range)
        } else {
            val cnMatch = CLOCK_CN_REGEX.find(working)
            if (cnMatch != null) {
                val period = cnMatch.groupValues[1].ifBlank { inheritedPeriod }
                val rawHour = parseChineseOrDigitInt(cnMatch.groupValues[2])
                val minToken = cnMatch.groupValues[3]
                val rawMinuteToken = cnMatch.groupValues[4]
                if (rawHour == null || rawHour !in 0..23) {
                    return TimeExtractionResult(null, working, unparseableClock = true)
                }
                val minute = when {
                    minToken == "半" -> 30
                    rawMinuteToken.isNotBlank() -> parseChineseOrDigitInt(rawMinuteToken) ?: -1
                    else -> 0
                }
                if (minute !in 0..59) {
                    return TimeExtractionResult(null, working, unparseableClock = true)
                }
                val (adjustedHour, offset) = normalizePeriodHour(rawHour, period)
                midnightDayOffset = offset
                resolvedTime = LocalTime.of(adjustedHour, minute)
                working = working.removeRange(cnMatch.range)
            }
        }

        if (resolvedDate != null && midnightDayOffset > 0L) {
            resolvedDate = resolvedDate.plusDays(midnightDayOffset)
        }

        if (resolvedDate == null && resolvedTime != null) {
            // 仅出现“下午3点”等时刻而未提日期：若该时刻尚未过去则归今天，否则归明天
            val today = now.toLocalDate()
            resolvedDate = if (resolvedTime.isAfter(now.toLocalTime())) today else today.plusDays(1)
        } else if (resolvedDate == null && implicitDailyDateFallback != null && defaultTimeHint != null) {
            resolvedDate = implicitDailyDateFallback
        }

        val effectiveTime = resolvedTime ?: defaultTimeHint
        val formattedDueDate = when {
            resolvedDate != null && effectiveTime != null ->
                LocalDateTime.of(resolvedDate, effectiveTime).format(DATE_TIME_FORMATTER)
            resolvedDate != null ->
                resolvedDate.format(DATE_FORMATTER)
            else -> null
        }

        return TimeExtractionResult(
            formattedDueDate = formattedDueDate,
            remainingText = working,
            unparseableClock = false
        )
    }

    private fun normalizePeriodHour(rawHour: Int, period: String): Pair<Int, Long> = when (period) {
        "下午" -> (if (rawHour in 1..11) rawHour + 12 else rawHour).coerceIn(0, 23) to 0L
        "晚上", "晚", "今晚" -> when {
            rawHour == 12 -> 0 to 1L
            rawHour in 1..11 -> (rawHour + 12) to 0L
            else -> rawHour.coerceIn(0, 23) to 0L
        }
        "凌晨", "早", "早上", "上午" -> when {
            rawHour == 12 -> 0 to 0L
            else -> rawHour.coerceIn(0, 23) to 0L
        }
        "中午" -> (if (rawHour in 1..10) rawHour + 12 else rawHour).coerceIn(0, 23) to 0L
        else -> rawHour.coerceIn(0, 23) to 0L
    }

    private fun cleanResidualTitle(raw: String): String {
        var text = raw.replace(Regex("""\s+"""), " ").trim()
        text = text.replace(CONNECTOR_PREFIX_TRIM_REGEX, "")
        text = text.replace(ORPHAN_PREPOSITION_REGEX, "")
        text = text.replace(CONNECTOR_PREFIX_TRIM_REGEX, "")
        return text.trim()
    }

    private fun parseChineseDayOfWeek(charStr: String): DayOfWeek? = when (charStr) {
        "一" -> DayOfWeek.MONDAY
        "二" -> DayOfWeek.TUESDAY
        "三" -> DayOfWeek.WEDNESDAY
        "四" -> DayOfWeek.THURSDAY
        "五" -> DayOfWeek.FRIDAY
        "六" -> DayOfWeek.SATURDAY
        "日", "天" -> DayOfWeek.SUNDAY
        else -> null
    }

    internal fun parseChineseOrDigitInt(token: String): Int? {
        token.toIntOrNull()?.let { return it }
        val clean = token.trim()
        if (clean.isEmpty()) return null
        val map = mapOf(
            '零' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
        )
        if (clean == "十") return 10
        if (clean.startsWith("十") && clean.length == 2) {
            return 10 + (map[clean[1]] ?: return null)
        }
        if (clean.endsWith("十") && clean.length == 2) {
            return (map[clean[0]] ?: return null) * 10
        }
        if (clean.contains("十") && clean.length == 3) {
            val tens = map[clean[0]] ?: return null
            val ones = map[clean[2]] ?: return null
            return tens * 10 + ones
        }
        if (clean.length == 1) return map[clean[0]]
        return null
    }

    private fun elapsedMs(startNs: Long): Long =
        ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
}
