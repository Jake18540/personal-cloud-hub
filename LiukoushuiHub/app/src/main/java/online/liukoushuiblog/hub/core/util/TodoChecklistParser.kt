package online.liukoushuiblog.hub.core.util

import online.liukoushuiblog.hub.data.model.stripSyncTag

data class TodoChecklistItem(
    val index: Int,
    val lineIndex: Int,
    val title: String,
    val checked: Boolean
)

data class TodoChecklistSummary(
    val items: List<TodoChecklistItem>,
    val proseLines: List<String>
) {
    val totalCount: Int get() = items.size
    val completedCount: Int get() = items.count { it.checked }
    val hasChecklist: Boolean get() = items.isNotEmpty()
}

/**
 * Vikunja 零协议破坏 Markdown Checklist 解析与写回工具：
 * 自动忽略 <!--sync:...--> / <!--urgent--> 控制标记，支持 `- [ ]` / `- [x]` / `* [ ]` / `* [x]`。
 */
object TodoChecklistParser {

    private val CHECKLIST_LINE_REGEX = Regex("""^\s*[-*]\s+\[([ xX])\]\s*(.+?)\s*$""")

    fun parse(rawDescription: String): TodoChecklistSummary {
        val cleanBody = stripSyncTag(rawDescription)
        if (cleanBody.isBlank()) {
            return TodoChecklistSummary(emptyList(), emptyList())
        }
        val lines = cleanBody.lines()
        val items = mutableListOf<TodoChecklistItem>()
        val prose = mutableListOf<String>()
        lines.forEachIndexed { lineIdx, line ->
            val match = CHECKLIST_LINE_REGEX.matchEntire(line)
            if (match != null) {
                val mark = match.groupValues[1]
                val title = match.groupValues[2].trim()
                if (title.isNotEmpty()) {
                    items += TodoChecklistItem(
                        index = items.size,
                        lineIndex = lineIdx,
                        title = title,
                        checked = mark.equals("x", ignoreCase = true)
                    )
                }
            } else if (line.isNotBlank()) {
                prose += line
            }
        }
        return TodoChecklistSummary(items = items, proseLines = prose)
    }

    fun toggleItem(rawDescription: String, itemIndex: Int): String {
        val cleanBody = stripSyncTag(rawDescription)
        val lines = cleanBody.lines().toMutableList()
        var currentChecklistIdx = 0
        for (i in lines.indices) {
            val match = CHECKLIST_LINE_REGEX.matchEntire(lines[i]) ?: continue
            val title = match.groupValues[2].trim()
            if (title.isEmpty()) continue
            if (currentChecklistIdx == itemIndex) {
                val isChecked = match.groupValues[1].equals("x", ignoreCase = true)
                val newMark = if (isChecked) " " else "x"
                lines[i] = "- [$newMark] $title"
                break
            }
            currentChecklistIdx++
        }
        return lines.joinToString("\n").trim()
    }

    fun appendItem(rawDescription: String, stepTitle: String): String {
        val cleanTitle = stepTitle.trim().replace("\n", " ")
        if (cleanTitle.isBlank()) return stripSyncTag(rawDescription).trim()
        val cleanBody = stripSyncTag(rawDescription).trim()
        val newLine = "- [ ] $cleanTitle"
        return if (cleanBody.isBlank()) newLine else "$cleanBody\n$newLine"
    }

    fun removeItem(rawDescription: String, itemIndex: Int): String {
        val cleanBody = stripSyncTag(rawDescription)
        val lines = cleanBody.lines().toMutableList()
        var currentChecklistIdx = 0
        for (i in lines.indices) {
            val match = CHECKLIST_LINE_REGEX.matchEntire(lines[i]) ?: continue
            val title = match.groupValues[2].trim()
            if (title.isEmpty()) continue
            if (currentChecklistIdx == itemIndex) {
                lines.removeAt(i)
                break
            }
            currentChecklistIdx++
        }
        return lines.joinToString("\n").trim()
    }
}
