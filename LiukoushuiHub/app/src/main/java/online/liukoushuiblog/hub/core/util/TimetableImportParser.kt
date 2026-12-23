package online.liukoushuiblog.hub.core.util

import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** 2.3.4 课表导入（朋友空白专属版）：手动录入 / JSON / CSV / 分享链接文本解析。 */
data class ImportedCourse(
    val name: String,
    val teacher: String = "",
    val room: String = "",
    val weekday: Int,
    val startTime: String,
    val endTime: String,
    val startWeek: Int = 1,
    val endWeek: Int = 20
)

object TimetableImportParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun parseShareText(text: String): List<ImportedCourse> {
        val t = text.trim()
        if (t.startsWith("liukoushuihub://timetable", ignoreCase = true) || t.startsWith("hub-timetable:", ignoreCase = true)) {
            val payload = when {
                t.contains("data=", ignoreCase = true) -> t.substringAfter("data=").substringBefore("&")
                t.startsWith("hub-timetable:", ignoreCase = true) -> t.substringAfter(":")
                else -> ""
            }.trim()
            if (payload.isNotBlank()) {
                val decoded = runCatching {
                    val urlSafe = payload.replace('+', '-').replace('/', '_')
                    String(Base64.getUrlDecoder().decode(urlSafe), Charsets.UTF_8)
                }.getOrElse { "" }
                if (decoded.isNotBlank()) {
                    return parseShareText(decoded)
                }
            }
        }
        if (t.startsWith("[") || t.startsWith("{")) return parseJson(t)
        return parseCsv(t)
    }

    fun parseJson(text: String): List<ImportedCourse> {
        val arr = runCatching { json.parseToJsonElement(text).jsonArray }.getOrNull() ?: return emptyList()
        return arr.mapNotNull { e ->
            val o = e.jsonObject
            val weekday = o["weekday"]?.jsonPrimitive?.content?.toIntOrNull()
                ?: weekdayFromZh(o["weekday"]?.jsonPrimitive?.content ?: "") ?: return@mapNotNull null
            val name = o["name"]?.jsonPrimitive?.content?.trim().orEmpty()
            if (name.isBlank()) return@mapNotNull null
            ImportedCourse(
                name = name,
                teacher = o["teacher"]?.jsonPrimitive?.content.orEmpty(),
                room = o["room"]?.jsonPrimitive?.content.orEmpty(),
                weekday = weekday,
                startTime = o["startTime"]?.jsonPrimitive?.content.orEmpty(),
                endTime = o["endTime"]?.jsonPrimitive?.content.orEmpty(),
                startWeek = o["startWeek"]?.jsonPrimitive?.content?.toIntOrNull() ?: 1,
                endWeek = o["endWeek"]?.jsonPrimitive?.content?.toIntOrNull() ?: 20
            )
        }
    }

    fun parseCsv(text: String): List<ImportedCourse> {
        return text.lines().map { it.trim() }.filter { it.isNotBlank() }.mapNotNull { line ->
            val c = line.split(",", "，").map { it.trim() }
            if (c.size < 6 || c[0] == "name" || c[0] == "课程") return@mapNotNull null
            val weekday = c[3].toIntOrNull() ?: weekdayFromZh(c[3]) ?: return@mapNotNull null
            ImportedCourse(
                name = c[0], teacher = c[1], room = c[2], weekday = weekday,
                startTime = c[4], endTime = c[5],
                startWeek = c.getOrNull(6)?.toIntOrNull() ?: 1,
                endWeek = c.getOrNull(7)?.toIntOrNull() ?: 20
            )
        }
    }

    private fun weekdayFromZh(raw: String): Int? = when (raw.trim().removePrefix("周").removePrefix("星期")) {
        "一" -> 1; "二" -> 2; "三" -> 3; "四" -> 4; "五" -> 5; "六" -> 6; "日", "天" -> 7
        else -> null
    }

    fun encodeShareLink(courses: List<ImportedCourse>): String {
        val esc = { s: String ->
            "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        }
        val itemsJson = courses.joinToString(prefix = "[", postfix = "]") { c ->
            """{"name":${esc(c.name)},"teacher":${esc(c.teacher)},"room":${esc(c.room)},"weekday":${c.weekday},"startTime":${esc(c.startTime)},"endTime":${esc(c.endTime)},"startWeek":${c.startWeek},"endWeek":${c.endWeek}}"""
        }
        val b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(itemsJson.toByteArray(Charsets.UTF_8))
        return "liukoushuihub://timetable?data=$b64"
    }
}
