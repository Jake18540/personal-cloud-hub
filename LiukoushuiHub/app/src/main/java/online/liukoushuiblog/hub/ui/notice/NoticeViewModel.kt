package online.liukoushuiblog.hub.ui.notice

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.NavController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.BuildConfig
import online.liukoushuiblog.hub.core.datastore.NoticeManager
import online.liukoushuiblog.hub.core.util.DeeplinkDispatcher
import online.liukoushuiblog.hub.data.model.NoticeActionDto
import online.liukoushuiblog.hub.data.model.NoticeDto
import online.liukoushuiblog.hub.data.repository.NoticeRepository
import javax.inject.Inject

@HiltViewModel
class NoticeViewModel @Inject constructor(
    private val noticeRepository: NoticeRepository,
    private val noticeManager: NoticeManager
) : ViewModel() {

    private val _activeNotice = MutableStateFlow<NoticeDto?>(null)
    val activeNotice: StateFlow<NoticeDto?> = _activeNotice.asStateFlow()

    // 节流机制：前后台切换最小拉取间隔为 5 分钟，防止短时间内频繁切前台造成网络与 IO 冲击
    private var lastFetchTimestamp = 0L
    private val THROTTLE_INTERVAL_MS = 5 * 60 * 1000L
    private var fetchNoticeJob: kotlinx.coroutines.Job? = null

    /**
     * 每次打开应用或从后台切回前台时触发异步检查
     */
    fun checkNoticeOnAppForeground(force: Boolean = false) {
        if (fetchNoticeJob?.isActive == true) return
        val now = System.currentTimeMillis()
        if (!force && (now - lastFetchTimestamp < THROTTLE_INTERVAL_MS)) {
            return
        }

        fetchNoticeJob = viewModelScope.launch {
            try {
                val notice = noticeRepository.fetchActiveNotice()
                lastFetchTimestamp = System.currentTimeMillis()
                if (notice != null) {
                    _activeNotice.value = notice
                    noticeManager.recordNoticeShown(notice.id, BuildConfig.VERSION_CODE)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // 静默失败，不锁定节流窗口以便恢复网络后及时重拉
            }
        }
    }

    /**
     * 用户点击动作按钮（如“我知道了”或“前往查看”）
     */
    fun handleAction(
        context: Context,
        navController: NavController,
        action: NoticeActionDto,
        onSelectTab: (Int) -> Unit
    ) {
        val currentNotice = _activeNotice.value
        _activeNotice.value = null

        if (currentNotice != null) {
            viewModelScope.launch {
                val isPermanent = shouldPersistPermanentDismiss(
                    frequency = currentNotice.frequency,
                    actionType = action.actionType
                )
                noticeManager.recordNoticeInteraction(
                    noticeId = currentNotice.id,
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    isPermanentDismiss = isPermanent
                )
            }
        }

        if (action.actionUrl.isNotBlank()) {
            DeeplinkDispatcher.dispatch(context, navController, action.actionUrl, onSelectTab)
        }
    }

    /**
     * 用户点击遮罩或系统返回键关闭弹窗
     */
    fun dismissNotice() {
        val currentNotice = _activeNotice.value
        _activeNotice.value = null

        if (currentNotice != null) {
            viewModelScope.launch {
                val isPermanent = currentNotice.frequency.equals("ONCE", ignoreCase = true)
                noticeManager.recordNoticeInteraction(
                    noticeId = currentNotice.id,
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    isPermanentDismiss = isPermanent
                )
            }
        }
    }

    companion object {
        internal fun shouldPersistPermanentDismiss(frequency: String, actionType: String): Boolean =
            actionType.equals("DISMISS_PERMANENT", ignoreCase = true) ||
                frequency.equals("ONCE", ignoreCase = true)
    }
}
