package online.liukoushuiblog.hub.core.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.navigation.NavController
import online.liukoushuiblog.hub.ui.navigation.Screen
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

sealed interface DeeplinkTarget {
    data class SwitchTab(val tabIndex: Int, val prompt: String? = null) : DeeplinkTarget
    data class NavigateRoute(val route: String) : DeeplinkTarget
    data class OpenExternalUrl(val url: String) : DeeplinkTarget
    data object Ignored : DeeplinkTarget
}

object DeeplinkDispatcher {

    /**
     * 纯 Kotlin 路由解析（17+ 条标准 hub:// 深链 + 向后兼容旧版 hub://tab/... 与 hub://page/...），可直接进行 JVM 单测。
     */
    fun parseRouteAction(actionUrl: String?): DeeplinkTarget {
        if (actionUrl.isNullOrBlank()) return DeeplinkTarget.Ignored
        val trimmed = actionUrl.trim()

        if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
            return DeeplinkTarget.OpenExternalUrl(trimmed)
        }
        if (!trimmed.startsWith("hub://", ignoreCase = true)) {
            return DeeplinkTarget.Ignored
        }

        val uri = runCatching { URI.create(trimmed) }.getOrNull() ?: return DeeplinkTarget.Ignored
        val host = uri.host?.lowercase().orEmpty()
        val path = uri.path?.trim('/').orEmpty()
        val pathLower = path.lowercase()
        val query = parseQueryParams(uri.rawQuery)

        return when (host) {
            // 新版一级 5-Tab 协议
            "home" -> DeeplinkTarget.SwitchTab(tabIndex = 0)
            "todos", "todo" -> DeeplinkTarget.SwitchTab(tabIndex = 1)
            "assistant" -> DeeplinkTarget.SwitchTab(tabIndex = 2, prompt = query["prompt"])
            "blog" -> when (pathLower) {
                "new" -> DeeplinkTarget.NavigateRoute(Screen.HaloConsole.createRoute("/admin/posts/edit"))
                else -> DeeplinkTarget.SwitchTab(tabIndex = 3)
            }
            "diary", "memos" -> DeeplinkTarget.SwitchTab(tabIndex = 4)
            "focus" -> DeeplinkTarget.SwitchTab(tabIndex = 1)

            // 二级页面协议
            "timetable" -> DeeplinkTarget.NavigateRoute(Screen.Timetable.route)
            "notifications" -> DeeplinkTarget.NavigateRoute(Screen.Notifications.route)
            "settings" -> when (pathLower) {
                "ops" -> DeeplinkTarget.NavigateRoute(Screen.OpsDashboard.route)
                "audit" -> DeeplinkTarget.NavigateRoute(Screen.AuditLog.route)
                "tools" -> DeeplinkTarget.NavigateRoute(Screen.ToolPermissions.route)
                "memory" -> DeeplinkTarget.NavigateRoute(Screen.MemoryManager.route)
                else -> DeeplinkTarget.NavigateRoute(Screen.Settings.route)
            }

            // 向后兼容旧版公告深链 hub://tab/* & hub://page/*
            "tab" -> when (pathLower) {
                "home" -> DeeplinkTarget.SwitchTab(0)
                "todo" -> DeeplinkTarget.SwitchTab(1)
                "assistant" -> DeeplinkTarget.SwitchTab(2, prompt = query["prompt"])
                "blog" -> DeeplinkTarget.SwitchTab(3)
                "memos", "diary" -> DeeplinkTarget.SwitchTab(4)
                "settings" -> DeeplinkTarget.NavigateRoute(Screen.Settings.route)
                else -> DeeplinkTarget.Ignored
            }
            "page" -> when (pathLower) {
                "post_detail" -> {
                    val url = query["url"].orEmpty()
                    val title = query["title"].orEmpty()
                    DeeplinkTarget.NavigateRoute(Screen.PostDetail.createRoute(url, title))
                }
                "console" -> {
                    val initialPath = query["path"] ?: "/admin"
                    DeeplinkTarget.NavigateRoute(Screen.HaloConsole.createRoute(initialPath))
                }
                "update" -> DeeplinkTarget.NavigateRoute(Screen.Settings.route)
                else -> DeeplinkTarget.Ignored
            }
            else -> DeeplinkTarget.Ignored
        }
    }

    /**
     * 处理来自公告、首页时间轴、AI 确认卡或外部动作的通用深层链接跳转。
     * @param onSelectTab 切换 5 个底部一级 Tab (0:首页, 1:Vikunja, 2:AI助手, 3:VanBlog, 4:日记)
     */
    fun dispatch(
        context: Context,
        navController: NavController,
        actionUrl: String?,
        onSelectTab: (Int) -> Unit = {},
        onOpenAssistantPrompt: (String) -> Unit = {}
    ) {
        when (val target = parseRouteAction(actionUrl)) {
            is DeeplinkTarget.OpenExternalUrl -> {
                try {
                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(target.url)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(intent)
                } catch (_: Exception) { }
            }
            is DeeplinkTarget.SwitchTab -> {
                if (target.tabIndex == 2 && !target.prompt.isNullOrBlank()) {
                    onOpenAssistantPrompt(target.prompt)
                }
                onSelectTab(target.tabIndex)
            }
            is DeeplinkTarget.NavigateRoute -> {
                navController.navigate(target.route)
            }
            DeeplinkTarget.Ignored -> Unit
        }
    }

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        return rawQuery.split("&")
            .mapNotNull { pair ->
                val idx = pair.indexOf('=')
                if (idx <= 0) {
                    null
                } else {
                    val k = URLDecoder.decode(pair.substring(0, idx), StandardCharsets.UTF_8.name())
                    val v = URLDecoder.decode(pair.substring(idx + 1), StandardCharsets.UTF_8.name())
                    k to v
                }
            }
            .toMap()
    }
}
