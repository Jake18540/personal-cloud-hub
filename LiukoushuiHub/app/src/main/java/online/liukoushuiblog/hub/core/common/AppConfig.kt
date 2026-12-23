package online.liukoushuiblog.hub.core.common

import online.liukoushuiblog.hub.BuildConfig

object AppConfig {
    const val DEFAULT_BLOG_BASE_URL: String = "https://example.com/"
    const val DEFAULT_TODO_BASE_URL: String = "https://todo.example.com/"
    const val DEFAULT_FEEDBACK_BASE_URL: String = "https://example.com/"
    const val DEFAULT_MEMOS_BASE_URL: String = "https://memos.example.com/"
    const val DEFAULT_AI_BASE_URL: String = "https://magpie.example.com/v1/"
    const val DEFAULT_AI_MODEL: String = "group/never-stuck"
    const val DEFAULT_NOTICE_BASE_URL: String = "https://notice.example.com/"
    const val DEFAULT_HUB_ACCOUNTS_BASE_URL: String = "https://accounts.example.com/"
    const val DEFAULT_GITHUB_REPO: String = "your-org/obsidian-notes"

    // hub-accounts 请求体 HMAC-SHA256 签名共享密钥：由 hub-secrets.properties 或环境变量注入，开源构建默认为空
    val HUB_ACCOUNTS_SIGNING_SECRET: String = BuildConfig.HUB_ACCOUNTS_SIGNING_SECRET

    // 全服务凭据统一清零：禁止任何真实 Token/密钥硬编码入库，统一由 Hub 主账号安全保险库下发与独立吊销
    const val DEFAULT_VIKUNJA_TOKEN: String = ""
    const val DEFAULT_HALO_PAT: String = ""
    const val DEFAULT_VANBLOG_TOKEN: String = ""
    const val DEFAULT_GITHUB_PAT: String = ""
    const val DEFAULT_MEMOS_TOKEN: String = ""
    // AI 网关可选内置 Key：由 hub-secrets.properties 或环境变量 DEFAULT_AI_API_KEY 注入，开源构建默认为空
    val DEFAULT_AI_API_KEY: String = BuildConfig.DEFAULT_AI_API_KEY
    const val DEFAULT_NOTICE_ADMIN_TOKEN: String = ""

    // 兼容别名（保留无凭据默认地址与模型常量）
    const val DEFAULT_DEEPSEEK_BASE_URL: String = DEFAULT_AI_BASE_URL
    val DEFAULT_DEEPSEEK_API_KEY: String = DEFAULT_AI_API_KEY
    const val DEFAULT_DEEPSEEK_MODEL: String = DEFAULT_AI_MODEL

    // 最低受支持客户端 versionCode（<= 125 旧版本内置凭据已轮换停用）
    const val MIN_SUPPORTED_VERSION_CODE: Int = 126

    /**
     * 判断是否为官方/服务端代管的 AI 代理网关端点
     */
    fun isServerManagedEndpoint(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("ai.example.com") ||
               lower.contains("magpie.example.com")
    }
}
