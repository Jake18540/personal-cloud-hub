package online.liukoushuiblog.hub.data.model

enum class SearchResultType {
    MEMO,
    TODO,
    BLOG
}

data class SearchResultItem(
    val id: String,
    val type: SearchResultType,
    val title: String,
    val snippet: String,
    val dateOrExtra: String? = null,
    val actionUrl: String? = null
)

data class UnifiedSearchResults(
    val query: String = "",
    val memos: List<SearchResultItem> = emptyList(),
    val todos: List<SearchResultItem> = emptyList(),
    val posts: List<SearchResultItem> = emptyList(),
    /** E25：因板块未登录而被跳过的板块名（如“便签”“Vikunja”）。 */
    val skippedModules: List<String> = emptyList()
) {
    val totalCount: Int get() = memos.size + todos.size + posts.size
    val isEmpty: Boolean get() = totalCount == 0
}
