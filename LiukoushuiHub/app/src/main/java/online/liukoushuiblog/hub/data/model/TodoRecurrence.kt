package online.liukoushuiblog.hub.data.model

import online.liukoushuiblog.hub.core.util.DateTimeUtils
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 周期性Vikunja重复辅助工具（对齐 Vikunja `repeat_after` 秒数与 `repeat_mode` 枚举）
 * - `repeatMode == 0`: 按原截止时间间隔 `repeatAfter` 秒重复（每天 86400、每周 604800、每 N 天等）
 * - `repeatMode == 1`: 按自然月同一日重复（每月）
 * - `repeatMode == 2`: 从任务完成时刻起间隔 `repeatAfter` 秒重复
 */
object TodoRecurrenceUtils {
    const val SECONDS_PER_HOUR = 3600L
    const val SECONDS_PER_DAY = 86_400L
    const val SECONDS_PER_WEEK = 604_800L

    const val MODE_DEFAULT = 0
    const val MODE_MONTH = 1
    const val MODE_FROM_COMPLETION = 2

    fun isRecurring(repeatAfter: Long, repeatMode: Int): Boolean =
        repeatAfter > 0L || repeatMode == MODE_MONTH

    fun formatLabel(repeatAfter: Long, repeatMode: Int): String {
        if (!isRecurring(repeatAfter, repeatMode)) return ""
        if (repeatMode == MODE_MONTH) return "每月"
        return when {
            repeatAfter == SECONDS_PER_DAY -> "每天"
            repeatAfter == SECONDS_PER_WEEK -> "每周"
            repeatAfter % SECONDS_PER_WEEK == 0L && repeatAfter > SECONDS_PER_WEEK ->
                "每 ${repeatAfter / SECONDS_PER_WEEK} 周"
            repeatAfter % SECONDS_PER_DAY == 0L ->
                "每 ${repeatAfter / SECONDS_PER_DAY} 天"
            repeatAfter % SECONDS_PER_HOUR == 0L ->
                "每 ${repeatAfter / SECONDS_PER_HOUR} 小时"
            else -> "定期重复"
        }
    }

    /**
     * 用于无服务端凭据的纯本地模式：按周期规则推算下一期 UTC `Z` 截止时间。
     */
    fun advanceDueDateUtc(
        currentDueDate: String?,
        repeatAfter: Long,
        repeatMode: Int,
        nowInstant: Instant = Instant.now(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String? {
        if (!isRecurring(repeatAfter, repeatMode)) return currentDueDate
        val currentInstant = DateTimeUtils.parseInstantOrNull(currentDueDate)
        val anchor = when {
            repeatMode == MODE_FROM_COMPLETION -> nowInstant
            currentInstant != null -> currentInstant
            else -> nowInstant
        }
        val nextInstant = if (repeatMode == MODE_MONTH) {
            ZonedDateTime.ofInstant(anchor, zoneId).plusMonths(1).toInstant()
        } else {
            anchor.plusSeconds(repeatAfter.coerceAtLeast(1L))
        }
        return DateTimeFormatter.ISO_INSTANT.format(nextInstant)
    }
}
