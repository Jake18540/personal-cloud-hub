package online.liukoushuiblog.hub.core.util

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object DateTimeUtils {

    private val DEFAULT_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    private val DATE_ONLY_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd")

    /**
     * 将 ISO 8601 字符串（如 "2026-10-24T14:03:03Z" 或 "2026-10-31T23:59:59+08:00"）安全转换为本地时区时间
     */
    fun formatIsoToLocal(isoString: String?, includeTime: Boolean = true): String {
        if (isoString.isNullOrBlank()) return ""
        return try {
            val instant = try {
                Instant.parse(isoString)
            } catch (_: Exception) {
                OffsetDateTime.parse(isoString).toInstant()
            }
            val localDateTime = LocalDateTime.ofInstant(instant, ZoneId.systemDefault())
            if (includeTime) {
                localDateTime.format(DEFAULT_FORMATTER)
            } else {
                localDateTime.format(DATE_ONLY_FORMATTER)
            }
        } catch (_: Exception) {
            // 降级截断处理
            isoString.replace("T", " ").substringBefore("Z").take(if (includeTime) 16 else 10)
        }
    }

    /**
     * 针对Vikunja截止时间或创建时间的本地格式化
     */
    fun formatTodoDueDate(isoString: String?, showTimeIfPresent: Boolean = true): String {
        if (isoString.isNullOrBlank() || isoString.startsWith("0001-01-01")) return ""
        return try {
            val instant = try {
                Instant.parse(isoString)
            } catch (_: Exception) {
                OffsetDateTime.parse(isoString).toInstant()
            }
            val localDateTime = LocalDateTime.ofInstant(instant, ZoneId.systemDefault())
            if (showTimeIfPresent && !(localDateTime.hour == 23 && localDateTime.minute == 59 && (localDateTime.second == 59 || localDateTime.second == 0))) {
                localDateTime.format(DEFAULT_FORMATTER)
            } else {
                localDateTime.format(DATE_ONLY_FORMATTER)
            }
        } catch (_: Exception) {
            formatIsoToLocal(isoString, includeTime = false)
        }
    }

    /**
     * 解析标准 ISO-8601 字符串（`Z` 或偏移格式如 `+08:00`）为 [Instant]
     */
    fun parseInstantOrNull(isoString: String?): Instant? {
        if (isoString.isNullOrBlank()) return null
        val trimmed = isoString.trim()
        if (trimmed.startsWith("0001-01-01")) return null
        return try {
            Instant.parse(trimmed)
        } catch (_: Exception) {
            try {
                OffsetDateTime.parse(trimmed).toInstant()
            } catch (_: Exception) {
                null
            }
        }
    }

    /**
     * 将任意 ISO-8601 时间戳或本地日期统一归一化为 UTC `Z` 标准表示（如 `2026-11-13T10:30:00Z`），
     * 确保存储与 SQLite 字典序排序严格等价于真实时间先后。
     */
    fun normalizeIsoToUtc(isoString: String?): String? {
        if (isoString.isNullOrBlank()) return null
        val trimmed = isoString.trim()
        if (trimmed.startsWith("0001-01-01")) return null
        val instant = parseInstantOrNull(trimmed)
        return if (instant != null) {
            DateTimeFormatter.ISO_INSTANT.format(instant)
        } else {
            buildLocalDeadlineIso(trimmed)
        }
    }

    sealed interface DeadlineParseResult {
        data object Empty : DeadlineParseResult
        data class Valid(val utcIso: String) : DeadlineParseResult
        data class Invalid(val rawInput: String, val reason: String) : DeadlineParseResult
    }

    /**
     * 严格校验并归一化本地日期时间或 ISO-8601 字符串，区分「无截止时间 / 合法 / 非法格式」。
     * 严禁对含 'T' 无偏移时间、多空格输入或越界时分执行静默降级或丢失时间。
     */
    fun parseDeadlineInput(dateStr: String?): DeadlineParseResult {
        if (dateStr.isNullOrBlank()) return DeadlineParseResult.Empty
        val trimmed = dateStr.trim()
        if (trimmed.startsWith("0001-01-01")) return DeadlineParseResult.Empty

        // 含 'T' 优先按带偏移 ISO 解析；失败后按本地无偏移 ISO_LOCAL_DATE_TIME 保留原始时分秒
        if (trimmed.contains("T")) {
            val offsetInstant = parseInstantOrNull(trimmed)
            if (offsetInstant != null) {
                return DeadlineParseResult.Valid(DateTimeFormatter.ISO_INSTANT.format(offsetInstant))
            }
            return try {
                val localDateTime = LocalDateTime.parse(trimmed)
                val instant = localDateTime.atZone(ZoneId.systemDefault()).toInstant()
                DeadlineParseResult.Valid(DateTimeFormatter.ISO_INSTANT.format(instant))
            } catch (_: Exception) {
                DeadlineParseResult.Invalid(trimmed, "截止时间格式不正确，请使用 YYYY-MM-DD HH:mm")
            }
        }

        return try {
            val parts = trimmed.split(Regex("\\s+"))
            val localDateTime = when (parts.size) {
                1 -> {
                    val cleanDate = parts[0].replace("/", "-")
                    LocalDate.parse(cleanDate).atTime(23, 59, 59)
                }
                2 -> {
                    val cleanDate = parts[0].replace("/", "-")
                    val parsedDate = LocalDate.parse(cleanDate)
                    val timeParts = parts[1].split(":")
                    if (timeParts.size !in 2..3) {
                        return DeadlineParseResult.Invalid(trimmed, "时间格式不正确，请使用 HH:mm")
                    }
                    val hour = timeParts[0].toIntOrNull()
                    val minute = timeParts[1].toIntOrNull()
                    val second = if (timeParts.size == 3) timeParts[2].toIntOrNull() else 0
                    if (hour == null || hour !in 0..23 ||
                        minute == null || minute !in 0..59 ||
                        second == null || second !in 0..59
                    ) {
                        return DeadlineParseResult.Invalid(trimmed, "小时或分钟超出合法范围 (00:00–23:59)")
                    }
                    parsedDate.atTime(hour, minute, second)
                }
                else -> {
                    return DeadlineParseResult.Invalid(trimmed, "截止时间格式不正确，请使用 YYYY-MM-DD HH:mm")
                }
            }
            val instant = localDateTime.atZone(ZoneId.systemDefault()).toInstant()
            DeadlineParseResult.Valid(DateTimeFormatter.ISO_INSTANT.format(instant))
        } catch (_: Exception) {
            DeadlineParseResult.Invalid(trimmed, "截止时间格式不正确，请使用 YYYY-MM-DD HH:mm")
        }
    }

    /**
     * 将本地输入的日期（如 "2026-11-04" 或 "2026-11-04 18:30"）按照当前系统时区解析后
     * 统一输出为 UTC `Z` 标准 ISO-8601 字符串（如 "2026-11-04T10:30:00Z"），
     * 兼顾 Vikunja 后端 RFC3339 校验与客户端/SQLite 单一时区字典序排序一致性。
     */
    fun buildLocalDeadlineIso(dateStr: String?): String? =
        (parseDeadlineInput(dateStr) as? DeadlineParseResult.Valid)?.utcIso

    /**
     * 将 ISO 8601 或Vikunja截止时间转换为毫秒级时间戳 (Epoch Millis)，供 AlarmManager 调度使用
     */
    fun parseIsoToEpochMillis(isoString: String?): Long? {
        val instant = parseInstantOrNull(isoString)
        if (instant != null) return instant.toEpochMilli()
        val normalized = buildLocalDeadlineIso(isoString) ?: return null
        return parseInstantOrNull(normalized)?.toEpochMilli()
    }
}
