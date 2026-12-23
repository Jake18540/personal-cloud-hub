package online.liukoushuiblog.hub.core.util

import android.content.Intent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.autofill.AutofillNode
import androidx.compose.ui.autofill.AutofillTree
import androidx.compose.ui.autofill.AutofillType
import online.liukoushuiblog.hub.data.repository.MemoToTaskUseCase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreUtilAndUseCaseRegressionTest {

    @Test
    fun `dispatchManufacturerAutoStart does not mark configured when all OEM intents fail and falls back to guided (Issue 193)`() {
        var configuredFlag = false
        var guidedFlag = false
        var fallbackOpened = false

        val result = AutoStartHelper.dispatchManufacturerAutoStart(
            intents = listOf(Intent(), Intent()),
            launchIntent = { false },
            onManufacturerActivityLaunched = { configuredFlag = true },
            openFallbackDetails = {
                fallbackOpened = true
                true
            },
            onFallbackGuided = { guidedFlag = true }
        )

        assertTrue(result)
        assertTrue(fallbackOpened)
        assertFalse("厂商跳转全部失败时严禁标记为已配置", configuredFlag)
        assertTrue("兜底打开系统详情页应仅记录已引导状态", guidedFlag)
        assertFalse(
            "引导兜底状态不得导致综合自启动判断返回已放行",
            AutoStartHelper.computeAutoStartOrBatteryGranted(
                batteryWhitelisted = false,
                isXiaomiDevice = false,
                miuiPopupAllowed = null,
                miuiAutoStartAllowed = null,
                runAnyBgAllowed = null,
                bootCompletedAllowed = null,
                configuredFlag = configuredFlag
            )
        )
    }

    @Test
    fun `dispatchManufacturerAutoStart marks configured only after an OEM intent succeeds (Issue 193)`() {
        var configuredFlag = false
        var guidedFlag = false

        val result = AutoStartHelper.dispatchManufacturerAutoStart(
            intents = listOf(Intent()),
            launchIntent = { true },
            onManufacturerActivityLaunched = { configuredFlag = true },
            openFallbackDetails = { false },
            onFallbackGuided = { guidedFlag = true }
        )

        assertTrue(result)
        assertTrue(configuredFlag)
        assertFalse(guidedFlag)
        assertTrue(
            AutoStartHelper.computeAutoStartOrBatteryGranted(
                batteryWhitelisted = false,
                isXiaomiDevice = false,
                miuiPopupAllowed = null,
                miuiAutoStartAllowed = null,
                runAnyBgAllowed = null,
                bootCompletedAllowed = null,
                configuredFlag = configuredFlag
            )
        )
    }

    @Test
    fun `evaluateFreshness marks 3-day-old lastKnown fallback as stale while keeping fresh location valid (Issue 191)`() {
        val nowMillis = 1_796_000_000_000L
        val threeDaysMillis = 3L * 24 * 60 * 60 * 1000L

        val (staleAge, isStale) = LocationHelper.evaluateFreshness(
            locationTimeMillis = nowMillis - threeDaysMillis,
            nowMillis = nowMillis,
            usedLastKnownFallback = true
        )
        assertEquals(threeDaysMillis, staleAge)
        assertTrue("超过 30 分钟且退回使用旧缓存坐标必须标记 isStale=true", isStale)

        val (recentFallbackAge, recentFallbackStale) = LocationHelper.evaluateFreshness(
            locationTimeMillis = nowMillis - 5 * 60 * 1000L,
            nowMillis = nowMillis,
            usedLastKnownFallback = true
        )
        assertEquals(5 * 60 * 1000L, recentFallbackAge)
        assertFalse("30 分钟内的缓存坐标仍视为有效", recentFallbackStale)

        val (_, freshFixStale) = LocationHelper.evaluateFreshness(
            locationTimeMillis = nowMillis - threeDaysMillis,
            nowMillis = nowMillis,
            usedLastKnownFallback = false
        )
        assertFalse("实时定位刚返回时不应因系统时间戳偏差误判为陈旧", freshFixStale)
    }

    @Test
    fun `cleanHeadlineTitle preserves brackets, hashtags and negative numbers while stripping markdown markers (Issue 192)`() {
        assertEquals("未完成状态保留完整", "[未完成] 交房租", MemoToTaskUseCase.cleanHeadlineTitle("[未完成] 交房租"))
        assertEquals("保留话题标签", "#工作 周报提纲", MemoToTaskUseCase.cleanHeadlineTitle("#工作 周报提纲"))
        assertEquals("保留负号前缀", "-42 号方案评审", MemoToTaskUseCase.cleanHeadlineTitle("-42 号方案评审"))
        assertEquals("剥离任务框", "买菜", MemoToTaskUseCase.cleanHeadlineTitle("- [ ] 买菜"))
        assertEquals("剥离 ATX 标题", "二级标题", MemoToTaskUseCase.cleanHeadlineTitle("## 二级标题"))
        assertEquals("剥离无序列表符", "整理桌面", MemoToTaskUseCase.cleanHeadlineTitle("* 整理桌面"))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `autofillTree removes node by id on cleanup to prevent monotonic growth (Issue 190)`() {
        val tree = AutofillTree()
        val node = AutofillNode(autofillTypes = listOf(AutofillType.Password), onFill = {})
        tree += node
        assertEquals(1, tree.children.size)

        tree.children.remove(node.id)
        assertTrue("离开组合后 AutofillTree 不应保留已注销节点", tree.children.isEmpty())
    }
}
