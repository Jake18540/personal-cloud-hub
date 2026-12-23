package online.liukoushuiblog.hub.ui.assistant

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import online.liukoushuiblog.hub.core.agent.AgentStepTrace
import online.liukoushuiblog.hub.core.agent.ConfirmActionCoordinator
import online.liukoushuiblog.hub.core.agent.ConfirmExecutionOutcome
import online.liukoushuiblog.hub.core.agent.HubToolExecutors
import online.liukoushuiblog.hub.core.agent.KoogAgentOrchestrator
import online.liukoushuiblog.hub.core.agent.ModelTier
import online.liukoushuiblog.hub.core.agent.PendingActionCardPayload
import online.liukoushuiblog.hub.core.database.AiMessageDao
import online.liukoushuiblog.hub.core.database.AiMessageEntity
import online.liukoushuiblog.hub.core.database.AiSessionDao
import online.liukoushuiblog.hub.core.database.AiSessionEntity
import online.liukoushuiblog.hub.core.rag.LocalRagEngine
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.common.AppConfig
import online.liukoushuiblog.hub.core.util.ImageCompressor
import online.liukoushuiblog.hub.data.repository.DeepSeekAiRepository
import java.io.File
import java.util.UUID
import javax.inject.Inject

const val MAX_ATTACHED_IMAGES: Int = 9

data class PendingAssistantImage(
    val localPath: String,
    val base64Content: String,
    val mimeType: String,
    val sizeBytes: Long
)

@Serializable
data class AiUserImageMeta(
    val localPath: String = "",
    val mimeType: String = "image/jpeg"
)

/** 多图消息（2026-12-18）：一条用户消息可附多张图片。 */
@Serializable
data class AiUserImageMetaList(
    val images: List<AiUserImageMeta> = emptyList()
)

/**
 * AI 助手对话与 Koog 1.4.0 多轮工具编排状态机：
 * - 多会话持久化在 ai_sessions / ai_messages；
 * - 接入 KoogAgentOrchestrator + LocalRagEngine 混合检索引擎；
 * - 实时暴露 activeToolTraces 工具调用时间线，写操作经 AiConfirmActionCard 二次确认执行；
 * - 零语音输入，严格遵循文字 + 快捷芯片 + 确认卡确认机制。
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class AssistantViewModel @Inject constructor(
    private val aiSessionDao: AiSessionDao,
    private val aiMessageDao: AiMessageDao,
    private val confirmCoordinator: ConfirmActionCoordinator,
    private val toolExecutors: HubToolExecutors,
    private val koogOrchestrator: KoogAgentOrchestrator,
    private val localRagEngine: LocalRagEngine,
    private val deepSeekAiRepository: DeepSeekAiRepository,
    private val tokenManager: TokenManager,
    private val json: Json,
    @ApplicationContext private val appContext: Context
) : ViewModel() {

    val sessions: StateFlow<List<AiSessionEntity>> = aiSessionDao
        .getAllSessionsFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _activeSessionId = MutableStateFlow<String?>(null)
    val activeSessionId: StateFlow<String?> = _activeSessionId.asStateFlow()

    val messages: StateFlow<List<AiMessageEntity>> = _activeSessionId
        .flatMapLatest { sid ->
            if (sid.isNullOrBlank()) flowOf(emptyList()) else aiMessageDao.getMessagesForSessionFlow(sid)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isSending = MutableStateFlow(false)
    val isSending: StateFlow<Boolean> = _isSending.asStateFlow()

    private val _selectedModelGroup = MutableStateFlow("FAST")
    val selectedModelGroup: StateFlow<String> = _selectedModelGroup.asStateFlow()

    private val _statusHint = MutableStateFlow<String?>(null)
    val statusHint: StateFlow<String?> = _statusHint.asStateFlow()

    private val _activeToolTraces = MutableStateFlow<List<AgentStepTrace>>(emptyList())
    val activeToolTraces: StateFlow<List<AgentStepTrace>> = _activeToolTraces.asStateFlow()

    private val _streamingReply = MutableStateFlow<String?>(null)
    val streamingReply: StateFlow<String?> = _streamingReply.asStateFlow()

    private val _pendingImages = MutableStateFlow<List<PendingAssistantImage>>(emptyList())
    val pendingImages: StateFlow<List<PendingAssistantImage>> = _pendingImages.asStateFlow()

    private val _isCompressingImage = MutableStateFlow(false)
    val isCompressingImage: StateFlow<Boolean> = _isCompressingImage.asStateFlow()

    /** B9：AI 助手界面填写凭据后落本机安全存储（TokenManager → HubAccountVault），前台不回显。 */
    fun saveAiCredential(apiKey: String) {
        val clean = apiKey.trim()
        if (clean.isBlank()) {
            _statusHint.value = "请输入 AI 访问密钥"
            return
        }
        viewModelScope.launch {
            runCatching { tokenManager.saveDeepSeekConfig(clean, AppConfig.DEFAULT_AI_MODEL) }
                .fold(
                    onSuccess = {
                        _statusHint.value = if (tokenManager.getCachedDeepSeekApiKey().isNotBlank()) {
                            "AI 凭据已保存（仅本机安全存储）"
                        } else {
                            "保存失败：请先完成统一账号登录"
                        }
                    },
                    onFailure = { _statusHint.value = "保存失败：${it.message ?: "未知错误"}" }
                )
        }
    }

    init {
        viewModelScope.launch {
            confirmCoordinator.recoverStuckExecutingCardsOnBoot()
            ensureActiveSession()
            runCatching { localRagEngine.syncIncremental() }
        }
    }

    suspend fun ensureActiveSession(): String {
        val current = _activeSessionId.value
        if (!current.isNullOrBlank() && aiSessionDao.getById(current) != null) {
            return current
        }
        val existing = aiSessionDao.getAllSessions().firstOrNull()
        if (existing != null) {
            _activeSessionId.value = existing.id
            _selectedModelGroup.value = existing.modelGroup
            return existing.id
        }
        return createNewSessionInternal("新对话")
    }

    fun createNewSession(title: String = "新对话") {
        viewModelScope.launch {
            createNewSessionInternal(title)
        }
    }

    private suspend fun createNewSessionInternal(title: String): String {
        val now = System.currentTimeMillis()
        val sid = "sess_${now}_${UUID.randomUUID().toString().take(6)}"
        val session = AiSessionEntity(
            id = sid,
            title = title,
            createdAt = now,
            updatedAt = now,
            modelGroup = _selectedModelGroup.value
        )
        aiSessionDao.upsert(session)
        _activeSessionId.value = sid
        _activeToolTraces.value = emptyList()
        return sid
    }

    fun selectSession(sessionId: String) {
        viewModelScope.launch {
            val found = aiSessionDao.getById(sessionId) ?: return@launch
            _activeSessionId.value = found.id
            _selectedModelGroup.value = found.modelGroup
            _activeToolTraces.value = emptyList()
        }
    }

    fun deleteSession(sessionId: String) {
        viewModelScope.launch {
            aiSessionDao.deleteById(sessionId)
            if (_activeSessionId.value == sessionId) {
                val next = aiSessionDao.getAllSessions().firstOrNull()
                if (next != null) {
                    _activeSessionId.value = next.id
                    _selectedModelGroup.value = next.modelGroup
                } else {
                    _activeSessionId.value = null
                    createNewSessionInternal("新对话")
                }
            }
        }
    }

    fun toggleModelGroup(group: String) {
        val normalized = if (group == "REASONING") "REASONING" else "FAST"
        _selectedModelGroup.value = normalized
        val sid = _activeSessionId.value ?: return
        viewModelScope.launch {
            val session = aiSessionDao.getById(sid) ?: return@launch
            aiSessionDao.upsert(session.copy(modelGroup = normalized, updatedAt = System.currentTimeMillis()))
        }
    }

    fun decodeCardPayload(rawJson: String?): PendingActionCardPayload? =
        confirmCoordinator.decodePayload(rawJson)

    fun decodeUserImagePath(message: AiMessageEntity): String? = decodeUserImagePaths(message).firstOrNull()

    /** 兼容旧单图消息（AiUserImageMeta）与新多图消息（AiUserImageMetaList）。 */
    fun decodeUserImagePaths(message: AiMessageEntity): List<String> {
        if (message.role != "user" || message.toolName != "image_attachment") return emptyList()
        val raw = message.pendingActionCardJson ?: return emptyList()
        val multi = runCatching { json.decodeFromString<AiUserImageMetaList>(raw) }.getOrNull()
        if (multi != null && multi.images.isNotEmpty()) {
            return multi.images.map { it.localPath }.filter { it.isNotBlank() }
        }
        return listOfNotNull(
            runCatching { json.decodeFromString<AiUserImageMeta>(raw).localPath.takeIf { it.isNotBlank() } }.getOrNull()
        )
    }

    /** 2026-12-18：多图附件——可一次选多张（上限 MAX_ATTACHED_IMAGES），逐张压缩后追加。 */
    fun attachImages(uris: List<Uri>) {
        if (_isSending.value || uris.isEmpty()) return
        viewModelScope.launch {
            _isCompressingImage.value = true
            val existing = _pendingImages.value
            val room = (MAX_ATTACHED_IMAGES - existing.size).coerceAtLeast(0)
            if (uris.size > room) _statusHint.value = "最多附 $MAX_ATTACHED_IMAGES 张图片，已截取前 $room 张"
            val added = mutableListOf<PendingAssistantImage>()
            for (uri in uris.take(room)) {
                val res = ImageCompressor.compressImage(appContext, uri, maxDimension = 1600, quality = 80)
                res.fold(
                    onSuccess = { compressed ->
                        val persisted = withContext(Dispatchers.IO) {
                            val dir = File(appContext.filesDir, "ai_attachments").apply { mkdirs() }
                            val dest = File(dir, "ai_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.jpg")
                            dest.writeBytes(compressed.bytes)
                            dest.absolutePath
                        }
                        added += PendingAssistantImage(
                            localPath = persisted,
                            base64Content = compressed.base64Content,
                            mimeType = compressed.mimeType,
                            sizeBytes = compressed.sizeBytes
                        )
                    },
                    onFailure = { err ->
                        _statusHint.value = "图片读取失败：${err.message ?: "请换一张图片"}"
                    }
                )
            }
            if (added.isNotEmpty()) _pendingImages.value = existing + added
            _isCompressingImage.value = false
        }
    }

    fun attachImage(uri: Uri) = attachImages(listOf(uri))

    fun removePendingImage(index: Int) {
        _pendingImages.value = _pendingImages.value.filterIndexed { i, _ -> i != index }
    }

    fun clearPendingImages() {
        _pendingImages.value = emptyList()
    }

    fun sendMessage(rawText: String) {
        val attachments = _pendingImages.value
        val clean = rawText.trim().ifBlank { if (attachments.isNotEmpty()) "请识别并分析这些图片的内容。" else "" }
        if (clean.isBlank() || _isSending.value) return
        _pendingImages.value = emptyList()
        viewModelScope.launch {
            _isSending.value = true
            _activeToolTraces.value = emptyList()
            try {
                val sid = ensureActiveSession()
                val now = System.currentTimeMillis()
                val existingMessages = aiMessageDao.getMessagesForSession(sid)
                if (existingMessages.isEmpty()) {
                    aiSessionDao.updateTitle(sid, (if (attachments.isNotEmpty()) "📷 " else "") + clean.take(16), now)
                }

                val metaJson = if (attachments.isNotEmpty()) {
                    json.encodeToString(AiUserImageMetaList(attachments.map { AiUserImageMeta(localPath = it.localPath, mimeType = it.mimeType) }))
                } else null
                aiMessageDao.upsert(
                    AiMessageEntity(
                        id = "msg_u_${now}_${UUID.randomUUID().toString().take(6)}",
                        sessionId = sid,
                        role = "user",
                        content = clean,
                        toolName = if (attachments.isNotEmpty()) "image_attachment" else null,
                        pendingActionCardJson = metaJson,
                        createdAt = now
                    )
                )

                val historyContext = existingMessages
                    .filter { it.role == "user" || it.role == "assistant" }
                    .takeLast(6)
                    .joinToString("\n") { "${it.role}: ${it.content.take(200)}" }

                val replyText: String = if (attachments.isNotEmpty()) {
                    _activeToolTraces.value = listOf(
                        AgentStepTrace(
                            toolName = "vision_chat",
                            title = "多模态识图对话",
                            state = "RUNNING",
                            summary = "已压缩 ${attachments.sumOf { it.sizeBytes } / 1024}KB（${attachments.size} 张），正在解析图片..."
                        )
                    )
                    val visionRes = withContext(Dispatchers.IO) {
                        deepSeekAiRepository.chatWithImages(
                            userPrompt = clean,
                            images = attachments.map { it.base64Content to it.mimeType },
                            historyContext = historyContext,
                            timeoutMs = if (_selectedModelGroup.value == "REASONING") 60_000L else 30_000L
                        )
                    }
                    visionRes.fold(
                        onSuccess = { reply ->
                            _activeToolTraces.value = listOf(
                                AgentStepTrace(
                                    toolName = "vision_chat",
                                    title = "多模态识图对话",
                                    state = "DONE",
                                    summary = "图文解析完成"
                                )
                            )
                            reply
                        },
                        onFailure = { err ->
                            _activeToolTraces.value = listOf(
                                AgentStepTrace(
                                    toolName = "vision_chat",
                                    title = "多模态识图对话",
                                    state = "FAILED",
                                    summary = err.message?.take(80) ?: "识图请求失败"
                                )
                            )
                            throw err
                        }
                    )
                } else {
                    val turnResult = withContext(Dispatchers.IO) {
                        koogOrchestrator.runTurn(
                            sessionId = sid,
                            userInput = clean,
                            tier = ModelTier.fromKey(_selectedModelGroup.value),
                            historyContext = historyContext,
                            onTraceUpdate = { traces -> _activeToolTraces.value = traces }
                        )
                    }
                    turnResult.replyText
                }

                emitStreamingPreview(replyText)

                val replyAt = System.currentTimeMillis()
                aiMessageDao.upsert(
                    AiMessageEntity(
                        id = "msg_a_${replyAt}_${UUID.randomUUID().toString().take(6)}",
                        sessionId = sid,
                        role = "assistant",
                        content = replyText,
                        createdAt = replyAt
                    )
                )
            } catch (e: SecurityException) {
                val sid = _activeSessionId.value
                if (!sid.isNullOrBlank()) {
                    aiMessageDao.upsert(
                        AiMessageEntity(
                            id = "msg_sec_${System.currentTimeMillis()}",
                            sessionId = sid,
                            role = "assistant",
                            content = "安全策略已拦截该请求：${e.message ?: "高危操作不可执行"}",
                            createdAt = System.currentTimeMillis()
                        )
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val sid = _activeSessionId.value
                if (!sid.isNullOrBlank()) {
                    aiMessageDao.upsert(
                        AiMessageEntity(
                            id = "msg_err_${System.currentTimeMillis()}",
                            sessionId = sid,
                            role = "assistant",
                            content = "对话服务暂时异常，已自动降级保护：${t.message?.take(120) ?: t.javaClass.simpleName}",
                            createdAt = System.currentTimeMillis()
                        )
                    )
                } else {
                    _statusHint.value = "对话异常：${t.message?.take(80) ?: t.javaClass.simpleName}"
                }
            } finally {
                _streamingReply.value = null
                _isSending.value = false
            }
        }
    }

    /**
     * A8：流式输出时的增量渲染预览。把最终回复按小块回放到 UI 的 streamingReply
     * （AssistantMarkdownPolicy.shouldRenderMarkdown 负责未闭合标记回退原文），
     * 结束后立即落正式 ai_messages 并清空预览，避免重复气泡。
     */
    private suspend fun emitStreamingPreview(text: String) {
        if (text.length < 40) return
        _streamingReply.value = ""
        var index = 0
        while (index < text.length) {
            index = (index + 6).coerceAtMost(text.length)
            _streamingReply.value = text.substring(0, index)
            delay(8)
        }
    }

    fun confirmCard(messageId: String, editedParams: Map<String, String>) {
        viewModelScope.launch {
            when (val outcome = toolExecutors.confirmCardAndExecute(messageId, editedParams)) {
                is ConfirmExecutionOutcome.Executed -> {
                    _statusHint.value = outcome.result.summary
                    runCatching { localRagEngine.syncIncremental(maxEntitiesPerType = 40) }
                }
                is ConfirmExecutionOutcome.Failed -> {
                    _statusHint.value = "执行失败：${outcome.reason}"
                }
                else -> Unit
            }
        }
    }

    fun cancelCard(messageId: String) {
        viewModelScope.launch {
            toolExecutors.cancelCard(messageId)
        }
    }

    fun markCardVerified(messageId: String) {
        viewModelScope.launch {
            toolExecutors.markCardVerified(messageId)
        }
    }

    fun clearStatusHint() {
        _statusHint.value = null
    }
}
