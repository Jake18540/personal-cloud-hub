package online.liukoushuiblog.hub.core.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import online.liukoushuiblog.hub.core.database.AiMessageDao
import online.liukoushuiblog.hub.core.database.AiMessageEntity
import online.liukoushuiblog.hub.core.database.AuditLogDao
import online.liukoushuiblog.hub.core.database.AuditLogEntity
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

enum class ConfirmCardStatus(val label: String) {
    PENDING("待确认"),
    EXECUTING("执行中"),
    EXECUTED("已完成"),
    CANCELLED("已取消"),
    FAILED("执行失败"),
    NEEDS_VERIFICATION("待核对")
}

@Serializable
data class PendingActionCardPayload(
    val clientSyncKey: String,
    val toolName: String,
    val title: String,
    val summary: String,
    val riskLevel: String = ToolRiskLevel.WRITE_CONFIRM_CARD.name,
    val params: Map<String, String> = emptyMap(),
    val editableKeys: List<String> = emptyList(),
    val status: ConfirmCardStatus = ConfirmCardStatus.PENDING,
    val errorMessage: String? = null,
    val resultEntityType: String? = null,
    val resultEntityId: String? = null,
    val resultRoute: String? = null,
    val createdAt: Long = System.currentTimeMillis()
)

sealed interface ConfirmExecutionOutcome {
    data class Executed(val payload: PendingActionCardPayload, val result: AgentToolCallResult) : ConfirmExecutionOutcome
    data class Failed(val payload: PendingActionCardPayload, val reason: String) : ConfirmExecutionOutcome
    data object AlreadyProcessed : ConfirmExecutionOutcome
    data object NotFound : ConfirmExecutionOutcome
}

/**
 * Agent 写操作确认卡全生命周期状态机：
 * 1. 预分配 clientSyncKey（Room 唯一索引防重）；
 * 2. CAS 原子条件更新防连点与并发竞态；
 * 3. 冷启动扫描残留 EXECUTING 并自愈迁移至 NEEDS_VERIFICATION；
 * 4. 执行完毕同步落库 audit_log 审计记录。
 */
@Singleton
class ConfirmActionCoordinator @Inject constructor(
    private val aiMessageDao: AiMessageDao,
    private val auditLogDao: AuditLogDao,
    private val json: Json
) {

    fun encodePayload(payload: PendingActionCardPayload): String = json.encodeToString(payload)

    fun decodePayload(rawJson: String?): PendingActionCardPayload? {
        if (rawJson.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<PendingActionCardPayload>(rawJson) }.getOrNull()
    }

    suspend fun createPendingCardMessage(
        sessionId: String,
        toolName: String,
        title: String,
        summary: String,
        params: Map<String, String>,
        editableKeys: List<String> = emptyList(),
        riskLevel: ToolRiskLevel = ToolRiskLevel.WRITE_CONFIRM_CARD
    ): AiMessageEntity {
        if (ToolRegistry.isForbiddenToolName(toolName) || riskLevel == ToolRiskLevel.FORBIDDEN) {
            throw SecurityException("禁止为高危/禁用工具生成确认卡: $toolName")
        }
        val now = System.currentTimeMillis()
        val syncKey = UUID.randomUUID().toString()
        val msgId = "msg_${now}_${syncKey.take(8)}"
        val cardPayload = PendingActionCardPayload(
            clientSyncKey = syncKey,
            toolName = toolName,
            title = title,
            summary = summary,
            riskLevel = riskLevel.name,
            params = params,
            editableKeys = editableKeys,
            status = ConfirmCardStatus.PENDING,
            createdAt = now
        )
        val entity = AiMessageEntity(
            id = msgId,
            sessionId = sessionId,
            role = "tool",
            content = summary,
            toolName = toolName,
            toolState = ConfirmCardStatus.PENDING.name,
            pendingActionCardJson = encodePayload(cardPayload),
            clientSyncKey = syncKey,
            createdAt = now
        )
        aiMessageDao.upsert(entity)
        return entity
    }

    /**
     * 冷启动自愈：将意外残留在 EXECUTING 状态的确认卡迁移至 NEEDS_VERIFICATION，提示用户核对结果。
     */
    suspend fun recoverStuckExecutingCardsOnBoot(): Int {
        val stuck = aiMessageDao.getExecutingMessages()
        var recovered = 0
        for (msg in stuck) {
            val payload = decodePayload(msg.pendingActionCardJson) ?: continue
            val nextPayload = payload.copy(
                status = ConfirmCardStatus.NEEDS_VERIFICATION,
                errorMessage = "检测到上次执行时应用退出或中断，请先核对对应列表是否已生效"
            )
            val rows = aiMessageDao.compareAndSetActionCard(
                messageId = msg.id,
                allowedStates = listOf(ConfirmCardStatus.EXECUTING.name),
                newState = ConfirmCardStatus.NEEDS_VERIFICATION.name,
                newCardJson = encodePayload(nextPayload)
            )
            if (rows == 1) recovered++
        }
        return recovered
    }

    suspend fun confirmAndExecute(
        messageId: String,
        editedParams: Map<String, String>? = null,
        executor: suspend (toolName: String, finalParams: Map<String, String>, clientSyncKey: String) -> AgentToolCallResult
    ): ConfirmExecutionOutcome {
        val msg = aiMessageDao.getById(messageId) ?: return ConfirmExecutionOutcome.NotFound
        val currentPayload = decodePayload(msg.pendingActionCardJson) ?: return ConfirmExecutionOutcome.NotFound
        if (ToolRegistry.isForbiddenToolName(currentPayload.toolName)) {
            return ConfirmExecutionOutcome.Failed(currentPayload, "安全拦截：禁止执行未授权高危工具")
        }

        val mergedParams = if (editedParams.isNullOrEmpty()) {
            currentPayload.params
        } else {
            currentPayload.params + editedParams
        }
        val executingPayload = currentPayload.copy(
            params = mergedParams,
            status = ConfirmCardStatus.EXECUTING,
            errorMessage = null
        )

        // CAS 原子抢占：仅允许 PENDING / FAILED / NEEDS_VERIFICATION 跃迁为 EXECUTING，杜绝连点或重放
        val casRows = aiMessageDao.compareAndSetActionCard(
            messageId = messageId,
            allowedStates = listOf(
                ConfirmCardStatus.PENDING.name,
                ConfirmCardStatus.FAILED.name,
                ConfirmCardStatus.NEEDS_VERIFICATION.name
            ),
            newState = ConfirmCardStatus.EXECUTING.name,
            newCardJson = encodePayload(executingPayload)
        )
        if (casRows != 1) {
            return ConfirmExecutionOutcome.AlreadyProcessed
        }

        return try {
            val result = executor(currentPayload.toolName, mergedParams, currentPayload.clientSyncKey)
            val finalStatus = if (result.success) ConfirmCardStatus.EXECUTED else ConfirmCardStatus.FAILED
            val finalPayload = executingPayload.copy(
                status = finalStatus,
                summary = result.summary.ifBlank { executingPayload.summary },
                errorMessage = if (result.success) null else result.summary,
                resultEntityType = result.entityType,
                resultEntityId = result.entityId,
                resultRoute = result.navigateRoute
            )
            aiMessageDao.compareAndSetActionCard(
                messageId = messageId,
                allowedStates = listOf(ConfirmCardStatus.EXECUTING.name),
                newState = finalStatus.name,
                newCardJson = encodePayload(finalPayload)
            )
            auditLogDao.insert(
                AuditLogEntity(
                    toolName = currentPayload.toolName,
                    paramsSummary = formatParamsSummary(mergedParams),
                    riskLevel = currentPayload.riskLevel,
                    confirmMethod = "卡片",
                    entityType = result.entityType,
                    entityId = result.entityId,
                    undoPayloadJson = result.undoPayloadJson,
                    reversible = if (!result.undoPayloadJson.isNullOrBlank()) 1 else 0,
                    createdAt = System.currentTimeMillis()
                )
            )
            if (result.success) {
                ConfirmExecutionOutcome.Executed(finalPayload, result)
            } else {
                ConfirmExecutionOutcome.Failed(finalPayload, result.summary)
            }
        } catch (t: Throwable) {
            val errText = t.localizedMessage ?: t.javaClass.simpleName
            val failedPayload = executingPayload.copy(
                status = ConfirmCardStatus.FAILED,
                errorMessage = errText
            )
            aiMessageDao.compareAndSetActionCard(
                messageId = messageId,
                allowedStates = listOf(ConfirmCardStatus.EXECUTING.name),
                newState = ConfirmCardStatus.FAILED.name,
                newCardJson = encodePayload(failedPayload)
            )
            ConfirmExecutionOutcome.Failed(failedPayload, errText)
        }
    }

    suspend fun cancelAction(messageId: String): Boolean {
        val msg = aiMessageDao.getById(messageId) ?: return false
        val payload = decodePayload(msg.pendingActionCardJson) ?: return false
        val cancelledPayload = payload.copy(status = ConfirmCardStatus.CANCELLED)
        val rows = aiMessageDao.compareAndSetActionCard(
            messageId = messageId,
            allowedStates = listOf(
                ConfirmCardStatus.PENDING.name,
                ConfirmCardStatus.FAILED.name,
                ConfirmCardStatus.NEEDS_VERIFICATION.name
            ),
            newState = ConfirmCardStatus.CANCELLED.name,
            newCardJson = encodePayload(cancelledPayload)
        )
        return rows == 1
    }

    suspend fun markVerifiedCompleted(messageId: String): Boolean {
        val msg = aiMessageDao.getById(messageId) ?: return false
        val payload = decodePayload(msg.pendingActionCardJson) ?: return false
        val verifiedPayload = payload.copy(
            status = ConfirmCardStatus.EXECUTED,
            errorMessage = null
        )
        val rows = aiMessageDao.compareAndSetActionCard(
            messageId = messageId,
            allowedStates = listOf(ConfirmCardStatus.NEEDS_VERIFICATION.name),
            newState = ConfirmCardStatus.EXECUTED.name,
            newCardJson = encodePayload(verifiedPayload)
        )
        if (rows == 1) {
            auditLogDao.insert(
                AuditLogEntity(
                    toolName = payload.toolName,
                    paramsSummary = formatParamsSummary(payload.params),
                    riskLevel = payload.riskLevel,
                    confirmMethod = "人工核对",
                    entityType = payload.resultEntityType,
                    entityId = payload.resultEntityId,
                    createdAt = System.currentTimeMillis()
                )
            )
            return true
        }
        return false
    }

    private fun formatParamsSummary(params: Map<String, String>): String =
        params.entries.joinToString("; ") { (k, v) -> "$k=${v.take(40)}" }.take(240)
}
