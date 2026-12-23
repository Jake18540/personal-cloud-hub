package online.liukoushuiblog.hub.ui.notice

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.data.model.NoticeConfigResponse
import online.liukoushuiblog.hub.data.model.NoticeDto
import online.liukoushuiblog.hub.data.model.NoticePublishRequest
import online.liukoushuiblog.hub.data.repository.NoticeRepository
import javax.inject.Inject

data class NoticePreset(
    val key: String,
    val icon: String,
    val label: String,
    val subtitle: String,
    val title: String,
    val content: String,
    val actionText: String,
    val actionUrl: String,
    val type: String,
    val frequency: String
)

@HiltViewModel
class NoticeAdminViewModel @Inject constructor(
    private val noticeRepository: NoticeRepository,
    private val tokenManager: TokenManager
) : ViewModel() {

    // 预设模板库
    val presets = listOf(
        NoticePreset(
            key = "upgrade",
            icon = "",
            label = "版本升级",
            subtitle = "新版亮点、升级导流",
            title = "版本升级通告",
            content = "新版本现已正式推送：\n- 随手日记启用永久凭据 (PAT)，避免重复登录\n- 优化实时天气显示与待办看板性能\n\n可前往设置界面检查更新。",
            actionText = "前往设置",
            actionUrl = "hub://tab/settings",
            type = "DIALOG",
            frequency = "ONCE_PER_VERSION"
        ),
        NoticePreset(
            key = "maintenance",
            icon = "",
            label = "服务维护",
            subtitle = "临时停机/降级通告",
            title = "服务维护通告",
            content = "为提供更稳定的云端体验，服务器将于今晚 02:00 ~ 03:00 进行基础设施维护。\n\n维护期间日记同步及博客阅读可能短暂闪断，维护完成后自动恢复。",
            actionText = "知道了",
            actionUrl = "",
            type = "DIALOG",
            frequency = "ALWAYS"
        ),
        NoticePreset(
            key = "incident",
            icon = "",
            label = "突发故障",
            subtitle = "已知异常说明",
            title = "服务同步异常说明",
            content = "目前监测到部分网络下随手日记附件加载缓慢，正在排查优化中。\n\n本地数据已完整缓存，不会丢失。",
            actionText = "查看诊断",
            actionUrl = "hub://tab/settings",
            type = "BANNER",
            frequency = "ONCE_PER_DAY"
        ),
        NoticePreset(
            key = "feature",
            icon = "",
            label = "功能上线",
            subtitle = "随手日记 PAT 升级导流",
            title = "随手日记免登升级通知",
            content = "新版已全面启用永久凭据 (PAT) 机制：\n- 彻底解决旧版会话过期问题\n- 重新登录一次即可永久保持在线状态\n\n如遇问题可在「设置 - 服务状态与诊断」中查看连接状态。",
            actionText = "前往日记页",
            actionUrl = "hub://tab/memos",
            type = "DIALOG",
            frequency = "ONCE"
        )
    )

    // 表单状态
    var title = MutableStateFlow("随手日记免登升级通知")
        private set
    var content = MutableStateFlow("亲爱的用户：\n\n新版已全面启用**永久凭据 (PAT)** 机制！\n- 彻底解决旧版会话过期问题\n- 重新登录一次即可永久保持在线状态\n\n如遇问题可在「设置 - 服务诊断」中查看连接状态。")
        private set
    var type = MutableStateFlow("DIALOG") // DIALOG, BOTTOM_SHEET, BANNER
        private set
    var frequency = MutableStateFlow("ONCE") // ONCE, ONCE_PER_DAY, ONCE_PER_VERSION, ALWAYS
        private set
    var imageUrl = MutableStateFlow("")
        private set
    var actionText = MutableStateFlow("前往日记页")
        private set
    var actionUrl = MutableStateFlow("hub://tab/memos")
        private set
    var minVersionCode = MutableStateFlow("")
        private set
    var maxVersionCode = MutableStateFlow("")
        private set
    var priority = MutableStateFlow("100")
        private set

    // 线上配置与加载状态
    private val _onlineConfig = MutableStateFlow<NoticeConfigResponse?>(null)
    val onlineConfig: StateFlow<NoticeConfigResponse?> = _onlineConfig.asStateFlow()

    private val _isLoadingOnline = MutableStateFlow(false)
    val isLoadingOnline: StateFlow<Boolean> = _isLoadingOnline.asStateFlow()

    private val _isPublishing = MutableStateFlow(false)
    val isPublishing: StateFlow<Boolean> = _isPublishing.asStateFlow()

    private val _isClearing = MutableStateFlow(false)
    val isClearing: StateFlow<Boolean> = _isClearing.asStateFlow()

    val adminToken: StateFlow<String> = tokenManager.noticeAdminTokenFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    companion object {
        const val TITLE_MAX_LENGTH = 40
    }

    private val _onlineError = MutableStateFlow<String?>(null)
    val onlineError: StateFlow<String?> = _onlineError.asStateFlow()

    init {
        refreshOnlineStatus()
    }

    fun updateTitle(v: String) { title.value = v.take(TITLE_MAX_LENGTH) }
    fun updateContent(v: String) { content.value = v }
    fun updateType(v: String) { type.value = v }
    fun updateFrequency(v: String) { frequency.value = v }
    fun updateImageUrl(v: String) { imageUrl.value = v }
    fun updateActionText(v: String) { actionText.value = v }
    fun updateActionUrl(v: String) { actionUrl.value = v }
    fun updateMinVersionCode(v: String) { minVersionCode.value = v }
    fun updateMaxVersionCode(v: String) { maxVersionCode.value = v }
    fun updatePriority(v: String) { priority.value = v }

    fun appendMarkdown(tag: String) {
        val current = content.value
        content.value = when (tag) {
            "BOLD" -> "$current **强调文字** "
            "H3" -> "$current\n\n### 小标题\n"
            "LIST" -> "$current\n- 列表要点 1\n- 列表要点 2"
            "LINK" -> "$current [链接文案](https://...)"
            "CODE" -> "$current `代码片段`"
            else -> current
        }
    }

    fun applyPreset(preset: NoticePreset) {
        title.value = preset.title
        content.value = preset.content
        actionText.value = preset.actionText
        actionUrl.value = preset.actionUrl
        type.value = preset.type
        frequency.value = preset.frequency
    }

    fun loadOnlineNoticeToForm(notice: NoticeDto) {
        title.value = notice.title
        content.value = notice.content
        type.value = notice.type
        frequency.value = notice.frequency
        imageUrl.value = notice.imageUrl.orEmpty()
        val primaryAction = notice.actions.firstOrNull { it.isPrimary } ?: notice.actions.firstOrNull()
        actionText.value = primaryAction?.text ?: "我知道了"
        actionUrl.value = primaryAction?.actionUrl.orEmpty()
        minVersionCode.value = notice.filter?.minVersionCode?.toString().orEmpty()
        maxVersionCode.value = notice.filter?.maxVersionCode?.toString().orEmpty()
        priority.value = notice.priority.toString()
    }

    private var refreshOnlineJob: kotlinx.coroutines.Job? = null

    fun refreshOnlineStatus() {
        refreshOnlineJob?.cancel()
        refreshOnlineJob = viewModelScope.launch {
            _isLoadingOnline.value = true
            try {
                noticeRepository.fetchOnlineNoticeConfig()
                    .onSuccess { config ->
                        _onlineConfig.value = config
                        _onlineError.value = null
                    }
                    .onFailure { err ->
                        // 问题 103：保留缓存以防离线闪烁，但显式暴露错误原因以免运营误判状态
                        _onlineError.value = err.localizedMessage ?: "拉取线上公告状态失败"
                    }
            } finally {
                _isLoadingOnline.value = false
            }
        }
    }

    fun publishNotice(
        onSuccess: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (_isPublishing.value || _isClearing.value) return
        val titleText = title.value.trim()
        val contentText = content.value.trim()

        if (titleText.isBlank()) {
            onError("请输入公告标题")
            return
        }
        if (titleText.length > 40) {
            onError("公告标题不能超过 40 个字符（当前 ${titleText.length} 字）")
            return
        }
        if (contentText.isBlank()) {
            onError("请输入公告正文内容")
            return
        }

        val minVerStr = minVersionCode.value.trim()
        val parsedMinVer = if (minVerStr.isNotEmpty()) minVerStr.toIntOrNull() else null
        if (minVerStr.isNotEmpty() && parsedMinVer == null) {
            onError("最小版本号必须为数字")
            return
        }
        val maxVerStr = maxVersionCode.value.trim()
        val parsedMaxVer = if (maxVerStr.isNotEmpty()) maxVerStr.toIntOrNull() else null
        if (maxVerStr.isNotEmpty() && parsedMaxVer == null) {
            onError("最大版本号必须为数字")
            return
        }
        val prioStr = priority.value.trim()
        val parsedPriority = if (prioStr.isNotEmpty()) prioStr.toIntOrNull() else 100
        if (prioStr.isNotEmpty() && parsedPriority == null) {
            onError("权重优先级必须为数字")
            return
        }

        val request = NoticePublishRequest(
            title = titleText,
            content = contentText,
            type = type.value,
            frequency = frequency.value,
            imageUrl = imageUrl.value.trim().ifBlank { null },
            actionText = actionText.value.trim().ifBlank { "我知道了" },
            actionUrl = actionUrl.value.trim(),
            minVersionCode = parsedMinVer,
            maxVersionCode = parsedMaxVer,
            priority = parsedPriority ?: 100
        )

        viewModelScope.launch {
            _isPublishing.value = true
            try {
                noticeRepository.publishNotice(request, adminToken.value)
                    .onSuccess { msg ->
                        _isPublishing.value = false
                        onSuccess(msg)
                        refreshOnlineStatus()
                    }
                    .onFailure { e ->
                        _isPublishing.value = false
                        onError(e.message ?: "发布失败")
                    }
            } finally {
                _isPublishing.value = false
            }
        }
    }

    fun clearOnlineNotices(
        onSuccess: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        if (_isClearing.value || _isPublishing.value) return
        viewModelScope.launch {
            _isClearing.value = true
            try {
                noticeRepository.clearOnlineNotices(adminToken.value)
                    .onSuccess { msg ->
                        _isClearing.value = false
                        onSuccess(msg)
                        refreshOnlineStatus()
                    }
                    .onFailure { e ->
                        _isClearing.value = false
                        onError(e.message ?: "下线失败")
                    }
            } finally {
                _isClearing.value = false
            }
        }
    }

    fun saveAdminToken(newToken: String, onSaved: () -> Unit) {
        viewModelScope.launch {
            tokenManager.saveNoticeAdminToken(newToken)
            onSaved()
            refreshOnlineStatus()
        }
    }
}
