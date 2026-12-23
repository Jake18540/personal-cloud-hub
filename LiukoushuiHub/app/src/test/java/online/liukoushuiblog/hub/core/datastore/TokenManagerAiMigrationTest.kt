package online.liukoushuiblog.hub.core.datastore

import online.liukoushuiblog.hub.core.common.AppConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenManagerAiMigrationTest {

    @Test
    fun testResolveEffectiveApiKeyDefaultsToBuiltInKey() {
        // 空白或未配置时回退到官方内置 Magpie Key
        assertEquals(AppConfig.DEFAULT_AI_API_KEY, TokenManager.resolveEffectiveApiKey(""))
        assertEquals(AppConfig.DEFAULT_AI_API_KEY, TokenManager.resolveEffectiveApiKey(null))

        // 验证用户合法的私有 DeepSeek / 自定义代理 Key 正常放行
        assertEquals("sk-valid-user-key-12345", TokenManager.resolveEffectiveApiKey("sk-valid-user-key-12345"))
        assertEquals("sk-custom-user-key", TokenManager.resolveEffectiveApiKey("sk-custom-user-key"))
    }

    @Test
    fun testResolveAiMigrationPopulatesDefaultMagpieKey() {
        val legacyUrl = "https://magpie.example.com/v1/"
        val legacyKey = AppConfig.DEFAULT_AI_API_KEY

        val config = TokenManager.resolveAiMigration(
            isMigrated = false,
            rawUrl = legacyUrl,
            rawModel = "deepseek-flash",
            rawApiKey = legacyKey
        )

        // 1. 端点配置为官方 Magpie 默认端点
        assertEquals(AppConfig.DEFAULT_AI_BASE_URL, config.baseUrl)
        // 2. 模型迁移至官方默认高可用模型
        assertEquals(AppConfig.DEFAULT_AI_MODEL, config.model)
        // 3. 官方内置 Magpie Key 正常生效
        assertEquals(AppConfig.DEFAULT_AI_API_KEY, config.apiKey)
        assertFalse(config.shouldClearKey)
    }

    @Test
    fun testResolveAiMigrationPreservesUserConfiguredCustomKey() {
        val customUrl = "https://custom.api.org/v1/"
        val validUserKey = "sk-user-valid-key-12345678"

        val config = TokenManager.resolveAiMigration(
            isMigrated = false,
            rawUrl = customUrl,
            rawModel = "custom-model",
            rawApiKey = validUserKey
        )

        assertEquals("https://custom.api.org/v1/", config.baseUrl)
        assertEquals("custom-model", config.model)
        assertEquals(validUserKey, config.apiKey)
        assertFalse(config.shouldClearKey)
    }

    @Test
    fun testResolveAiMigrationPreservesCustomProxyIfAlreadyMigrated() {
        val customUrl = "https://my-custom-proxy.org/v1/"
        val customKey = "sk-custom-proxy-key"

        val config = TokenManager.resolveAiMigration(
            isMigrated = true,
            rawUrl = customUrl,
            rawModel = "custom-model",
            rawApiKey = customKey
        )

        assertEquals("https://my-custom-proxy.org/v1/", config.baseUrl)
        assertEquals("custom-model", config.model)
        assertEquals(customKey, config.apiKey)
        assertFalse(config.needsPersist)
        assertFalse(config.shouldClearKey)
    }

    @Test
    fun testResolveAiMigrationAutoAlignsLegacyDeepSeekOfficialWithMagpie() {
        // 关键防护：即使历史上已标记迁移过 (isMigrated=true)，若 DataStore 中残留 v1.4.34/35 的
        // api.deepseek.com / deepseek-chat / legacy key，必须自动纠偏对齐到 Magpie 默认配置并持久化
        val config = TokenManager.resolveAiMigration(
            isMigrated = true,
            rawUrl = "https://api.deepseek.com/v1/",
            rawModel = "deepseek-chat",
            rawApiKey = "sk-0e357-legacy"
        )

        assertEquals(AppConfig.DEFAULT_AI_BASE_URL, config.baseUrl)
        assertEquals(AppConfig.DEFAULT_AI_MODEL, config.model)
        assertEquals(AppConfig.DEFAULT_AI_API_KEY, config.apiKey)
        assertTrue(config.needsPersist)
    }

    @Test
    fun testResolveAiMigrationAutoAlignsLegacyAiProxyWithMagpie() {
        val config = TokenManager.resolveAiMigration(
            isMigrated = true,
            rawUrl = "https://ai.example.com/v1/",
            rawModel = "deepseek-chat",
            rawApiKey = ""
        )

        assertEquals(AppConfig.DEFAULT_AI_BASE_URL, config.baseUrl)
        assertEquals(AppConfig.DEFAULT_AI_MODEL, config.model)
        assertEquals(AppConfig.DEFAULT_AI_API_KEY, config.apiKey)
        assertTrue(config.needsPersist)
    }
}
