package online.liukoushuiblog.hub.data.model

import kotlinx.serialization.Serializable

@Serializable
data class VersionHistoryItem(
    val versionCode: Int = 0,
    val versionName: String = "",
    val changelog: String = "",
    val publishTime: String = ""
)

@Serializable
data class AppUpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val changelog: String = "",
    val downloadUrl: String,
    val fileSize: Long = 0L,
    val publishTime: String = "",
    val sha256: String = "",
    val isFromFallback: Boolean = false,
    val history: List<VersionHistoryItem> = emptyList()
) {
    companion object {
        internal fun compareVersionNames(left: String, right: String): Int {
            val lNorm = left.removePrefix("v").trim()
            val rNorm = right.removePrefix("v").trim()
            val lParts = lNorm.substringBefore("-").split(".").mapNotNull { it.toIntOrNull() }
            val rParts = rNorm.substringBefore("-").split(".").mapNotNull { it.toIntOrNull() }
            val maxLen = maxOf(lParts.size, rParts.size)
            for (i in 0 until maxLen) {
                val l = lParts.getOrElse(i) { 0 }
                val r = rParts.getOrElse(i) { 0 }
                if (l != r) return l.compareTo(r)
            }
            val lPre = lNorm.contains("-")
            val rPre = rNorm.contains("-")
            return when {
                !lPre && rPre -> 1
                lPre && !rPre -> -1
                lPre && rPre -> lNorm.substringAfter("-").compareTo(rNorm.substringAfter("-"))
                else -> 0
            }
        }
    }

    /**
     * 针对跳过版本的用户，智能聚合从当前本机版本到最新版本之间的全部跨版本更新日志
     */
    fun getCumulativeChangelog(currentVersionCode: Int): String {
        val pendingReleases = history
            .filter { it.versionCode > currentVersionCode }
            .sortedWith { a, b ->
                val codeCmp = b.versionCode.compareTo(a.versionCode)
                if (codeCmp != 0) codeCmp else compareVersionNames(b.versionName, a.versionName)
            }

        if (pendingReleases.isEmpty()) {
            return changelog
        }

        // 仅跨 1 个版本时直接展示该版本说明
        if (pendingReleases.size == 1) {
            val single = pendingReleases.first()
            val timeStr = if (single.publishTime.isNotBlank()) " (${single.publishTime})" else ""
            return "【v${single.versionName}】$timeStr\n${single.changelog.trim()}"
        }

        // 仅允许最高版本号那唯一一条标注「最新」，防止备用源无 code 时并列多条「最新」(Issue 105)
        val latestIdx = pendingReleases.indexOfFirst {
            it.versionCode == versionCode && it.versionName == versionName
        }.takeIf { it >= 0 } ?: 0

        // 跨多个版本时，按版本倒序聚合所有更新日志
        return pendingReleases.mapIndexed { index, item ->
            val tag = if (index == latestIdx) "【v${item.versionName} 最新】" else "【v${item.versionName}】"
            val timeStr = if (item.publishTime.isNotBlank()) " (${item.publishTime})" else ""
            "$tag$timeStr\n${item.changelog.trim()}"
        }.joinToString(separator = "\n\n")
    }
}
