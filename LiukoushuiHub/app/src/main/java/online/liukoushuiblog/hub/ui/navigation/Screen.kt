package online.liukoushuiblog.hub.ui.navigation

import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.Article
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.EventNote
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.ui.graphics.vector.ImageVector

sealed class Screen(val route: String, val title: String, val icon: ImageVector) {
    // Level 1: 5 Main Tabs
    data object Home : Screen("home", "首页", Icons.Default.Home)
    data object Todo : Screen("todo", "待办", Icons.Default.CheckCircle)
    data object Assistant : Screen("assistant", "AI", Icons.Default.AutoAwesome)
    data object Blog : Screen("blog", "博客", Icons.Default.Article)
    data object Memos : Screen("memos", "日记", Icons.AutoMirrored.Filled.MenuBook)

    // Level 2: Settings & Secondary Pages
    data object Settings : Screen("settings", "设置", Icons.Default.Settings)
    data object Timetable : Screen("timetable", "课程表", Icons.Default.EventNote)
    data object Notifications : Screen("notifications", "通知中心", Icons.Default.Notifications)
    data object AuditLog : Screen("settings/audit", "操作审计", Icons.Default.History)
    data object ToolPermissions : Screen("settings/tools", "工具权限", Icons.Default.Security)
    data object MemoryManager : Screen("settings/memory", "长期记忆", Icons.Default.Psychology)

    data object PostDetail : Screen("post_detail?url={url}&title={title}", "文章阅读", Icons.Default.Article) {
        fun createRoute(url: String, title: String): String {
            val encodedUrl = Uri.encode(url)
            val encodedTitle = Uri.encode(title)
            return "post_detail?url=$encodedUrl&title=$encodedTitle"
        }
    }

    data object HaloConsole : Screen("halo_console?initialPath={initialPath}", "后台管理", Icons.Default.Dashboard) {
        fun createRoute(initialPath: String = "/admin"): String {
            val encodedPath = Uri.encode(initialPath)
            return "halo_console?initialPath=$encodedPath"
        }
    }

    data object OpsDashboard : Screen("ops_dashboard", "中枢看板", Icons.Default.Settings)
    data object UnifiedSearch : Screen("unified_search", "全局搜索", Icons.Default.Settings)
    data object NoticeAdmin : Screen("notice_admin", "公告管理", Icons.Default.Campaign)
    data object Feedback : Screen("feedback", "问题反馈", Icons.Default.Campaign)
}
