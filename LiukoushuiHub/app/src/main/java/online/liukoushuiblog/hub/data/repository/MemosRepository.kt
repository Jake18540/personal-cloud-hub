package online.liukoushuiblog.hub.data.repository

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import online.liukoushuiblog.hub.core.database.MemoDao
import online.liukoushuiblog.hub.core.database.toDto
import online.liukoushuiblog.hub.core.database.toEntity
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.sync.OfflineSyncEngine
import online.liukoushuiblog.hub.core.sync.OfflineSyncWorker
import online.liukoushuiblog.hub.data.api.MemosApiService
import online.liukoushuiblog.hub.data.model.*
import retrofit2.HttpException
import java.io.File
import java.time.Instant
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MemosRepository private constructor(
    private val context: Context?,
    private val apiService: MemosApiService,
    private val memoDao: MemoDao,
    private val tokenManager: TokenManager,
    private val syncEngine: OfflineSyncEngine,
    @Suppress("UNUSED_PARAMETER") isTest: Boolean
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        apiService: MemosApiService,
        memoDao: MemoDao,
        tokenManager: TokenManager,
        syncEngine: OfflineSyncEngine
    ) : this(context, apiService, memoDao, tokenManager, syncEngine, false)

    constructor(
        apiService: MemosApiService,
        memoDao: MemoDao,
        tokenManager: TokenManager,
        syncEngine: OfflineSyncEngine
    ) : this(null, apiService, memoDao, tokenManager, syncEngine, true)
    val localMemosFlow: Flow<List<MemoDto>> = memoDao.getAllMemos().map { entities ->
        entities.map { it.toDto() }
    }

    val isMemosLoggedInFlow: Flow<Boolean> = tokenManager.isMemosLoggedInFlow
    val memosUsernameFlow: Flow<String?> = tokenManager.memosUsernameFlow
    val memosUserIdFlow: Flow<String?> = tokenManager.memosUserIdFlow
    val memosUserRoleFlow: Flow<String> = tokenManager.memosUserRoleFlow

    private val userMapCache = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val memoCacheMutex = kotlinx.coroutines.sync.Mutex()

    suspend fun fetchAndCacheUsers(): Map<String, String> {
        val token = tokenManager.getMemosToken()
        if (token.isBlank()) return userMapCache
        val isAdminRole = tokenManager.getCachedMemosUserRole().equals("ADMIN", ignoreCase = true)
        val isMainAcct = online.liukoushuiblog.hub.core.security.HubAccountScope.isMainAccount()
        if (!isAdminRole && !isMainAcct) {
            // Memos v0.31 非管理员 USER 调用 /api/v1/users 会返回 403 PermissionDenied，直接用本地当前账号映射兜底
            val cachedId = tokenManager.getCachedMemosUserId()
            val cachedName = tokenManager.getCachedMemosUsername()
                ?: online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
            if (!cachedId.isNullOrBlank() && cachedName.isNotBlank()) {
                userMapCache["users/$cachedId"] = cachedName
                userMapCache[cachedName] = cachedName
            }
            return userMapCache
        }
        return try {
            val response = apiService.getUsers()
            for (user in response.users) {
                val displayName = user.effectiveDisplayName
                if (user.name.isNotBlank() && displayName.isNotBlank()) {
                    userMapCache[user.name] = displayName
                }
                if (user.username.isNotBlank() && displayName.isNotBlank()) {
                    userMapCache[user.username] = displayName
                }
            }
            userMapCache
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            userMapCache
        }
    }

    suspend fun refreshMemos(): Result<List<MemoDto>> {
        return try {
            val token = tokenManager.getMemosToken()
            if (token.isBlank()) {
                // 本地单机私密模式：无需访问云端接口，直接加载 Room 缓存
                val local = memoDao.getAllMemos().first().map { it.toDto() }
                return Result.success(local)
            }

            // 若当前凭据仍是旧版 15 分钟临时 JWT (以 "ey" 开头)，尝试静默升级为永久 PAT
            if (token.startsWith("ey")) {
                upgradeToPersonalAccessTokenIfNeeded()
            }

            // 预加载/刷新用户映射表（将 users/7 映射为真实用户名如 mahaoyang）
            val userMap = fetchAndCacheUsers()
            val currentUserId = tokenManager.getCachedMemosUserId()
            val currentUsername = tokenManager.getCachedMemosUsername()

            val refreshStartMillis = System.currentTimeMillis()
            val allRemoteMemos = mutableListOf<MemoDto>()
            var pageToken: String? = null
            var loopCount = 0
            var isEnumerationComplete = false
            while (true) {
                val response = apiService.getMemos(pageSize = 100, pageToken = pageToken)
                allRemoteMemos.addAll(response.memos)
                loopCount++
                if (response.nextPageToken.isNullOrBlank()) {
                    isEnumerationComplete = true
                    break
                }
                if (loopCount >= 50) {
                    // 安全上限：避免无限翻页，达到上限时判定为未完整枚举，保留既有本地缓存
                    isEnumerationComplete = false
                    break
                }
                pageToken = response.nextPageToken
            }

            val populatedMemos = allRemoteMemos.map { memo ->
                val resolvedName = memo.creator?.let { userMap[it] }
                    ?: (if (!currentUserId.isNullOrBlank() && memo.creator == currentUserId) currentUsername else null)
                    ?: memo.creator?.substringAfter("users/")
                memo.copy(creatorName = resolvedName)
            }

            var filteredMemos: List<MemoDto> = emptyList()
            memoCacheMutex.lock()
            try {
                val pendingDeleteNames = syncEngine.getPendingDeleteMemoNames()
                val recentlySyncedNames = syncEngine.getRecentlySyncedMemoNames(sinceMillis = refreshStartMillis - 30_000L)
                filteredMemos = populatedMemos.filter { it.name !in pendingDeleteNames }

                // 仅在完整枚举成功时才清除旧远端缓存，通过数据库事务原子替换，杜绝短暂清空导致的页面闪烁与滚动重置
                // 关键保护 (Vikunja 3 / 问题 75): 传入 recentlySyncedNames 保证在线新建/刚同步成功的日记不被较旧快照冲掉，并排除待删除日记
                if (isEnumerationComplete) {
                    memoDao.syncRemoteMemos(filteredMemos.map { it.toEntity() }, recentlySyncedNames.toList())
                } else {
                    memoDao.insertMemos(filteredMemos.map { it.toEntity() })
                }
            } finally {
                memoCacheMutex.unlock()
            }
            Result.success(filteredMemos)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is HttpException && e.code() == 401) {
                Result.failure(Exception("登录会话已过期，请重新登录账号（新版登录后将永久保持在线）"))
            } else {
                Result.failure(e)
            }
        }
    }

    suspend fun uploadAttachment(
        filename: String,
        type: String,
        base64Content: String
    ): Result<MemoAttachmentDto> {
        val token = tokenManager.getMemosToken()
        if (token.isBlank()) {
            return Result.failure(Exception("当前为本地私密模式，照片同步需登录云端账号"))
        }

        return try {
            val request = CreateAttachmentRequest(
                filename = filename,
                type = type,
                content = base64Content
            )
            val attachment = apiService.uploadAttachment(request)
            Result.success(attachment)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(handleAuthException(e))
        }
    }

    suspend fun uploadOrStageAttachment(
        localImagesDir: File,
        filename: String,
        mimeType: String,
        base64Content: String,
        rawBytes: ByteArray
    ): Result<MemoAttachmentDto> {
        val token = tokenManager.getMemosToken()
        if (token.isNotBlank()) {
            val uploadResult = uploadAttachment(filename, mimeType, base64Content)
            if (uploadResult.isSuccess) {
                val uploaded = uploadResult.getOrNull()
                if (uploaded != null) {
                    return Result.success(uploaded)
                }
            }
        }
        return try {
            if (!localImagesDir.exists()) localImagesDir.mkdirs()
            val destFile = File(localImagesDir, "${System.currentTimeMillis()}_${filename}")
            destFile.writeBytes(rawBytes)
            Result.success(
                MemoAttachmentDto(
                    filename = filename,
                    type = mimeType,
                    externalLink = "file://${destFile.absolutePath}"
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun createMemo(
        content: String,
        visibility: String = "PRIVATE",
        attachments: List<MemoAttachmentDto> = emptyList()
    ): Result<MemoDto> {
        val token = tokenManager.getMemosToken()
        if (token.isBlank()) {
            // 本地私密单机模式：直接保存至 Room 本地数据库
            return saveLocalOrOfflineMemo(
                content = content,
                visibility = visibility,
                attachments = attachments,
                enqueueSync = false
            )
        }

        val clientSyncKey = java.util.UUID.randomUUID().toString()

        // 若存在尚未上传的 file:// 本地附件，必须走离线队列分步上传（先传附件再创 memo），严禁把 file:// 直接提交给云端
        if (attachments.any { it.externalLink?.startsWith("file://") == true }) {
            return saveLocalOrOfflineMemo(
                content = content,
                visibility = visibility,
                attachments = attachments,
                enqueueSync = true,
                clientSyncKey = clientSyncKey
            )
        }

        val taggedContent = if (content.contains("<!--sync:")) {
            content
        } else if (content.isBlank()) {
            "<!--sync:$clientSyncKey-->"
        } else {
            "$content\n<!--sync:$clientSyncKey-->"
        }

        return try {
            val memo = apiService.createMemo(
                CreateMemoRequest(
                    content = taggedContent,
                    visibility = visibility,
                    attachments = attachments
                )
            )
            val currentUserId = tokenManager.getCachedMemosUserId()
            val currentUsername = tokenManager.getCachedMemosUsername()
            val populated = memo.copy(
                creator = memo.creator ?: currentUserId,
                creatorName = currentUsername
            )
            // 修复 问题75 在线创建竞争窗口：互斥锁内同步登记白名单后再落库，杜绝并发 refreshMemos 抹除刚发布的日记
            memoCacheMutex.lock()
            try {
                syncEngine.markMemoRecentlySynced(populated.name)
                memoDao.insertMemo(populated.toEntity())
            } finally {
                memoCacheMutex.unlock()
            }
            Result.success(populated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is HttpException && e.code() in listOf(400, 401, 403, 413, 422)) {
                val mapped = when (e.code()) {
                    401 -> handleAuthException(e)
                    403 -> Exception("权限不足，无法发布便签 (HTTP 403)")
                    413 -> Exception("附件或内容过大，超出服务器限制 (HTTP 413)")
                    else -> Exception("请求参数错误，无法发布便签 (HTTP ${e.code()})")
                }
                Result.failure(mapped)
            } else {
                // 网络异常、超时或服务端临时错误时，透传直提同一 clientSyncKey 转入离线队列，杜绝重放重复建单 (2026-12-08 W1)
                saveLocalOrOfflineMemo(
                    content = content,
                    visibility = visibility,
                    attachments = attachments,
                    enqueueSync = true,
                    fallbackError = e,
                    clientSyncKey = clientSyncKey
                )
            }
        }
    }

    private suspend fun saveLocalOrOfflineMemo(
        content: String,
        visibility: String,
        attachments: List<MemoAttachmentDto>,
        enqueueSync: Boolean,
        fallbackError: Exception? = null,
        clientSyncKey: String? = null
    ): Result<MemoDto> {
        return try {
            val now = DateTimeFormatter.ISO_INSTANT.format(Instant.now())
            val localId = "memos/local_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}"
            val regexTags = Regex("#([\\w\\u4e00-\\u9fa5]+)")
                .findAll(content)
                .map { it.groupValues[1] }
                .toList()
            // 本地私密模式统一记录明确本地身份，避免列表渲染缺失作者字段 (Issue 100)
            val currentUserId = if (enqueueSync) tokenManager.getCachedMemosUserId() else "local"
            val currentUsername = if (enqueueSync) tokenManager.getCachedMemosUsername() else "本地日记"
            val localMemo = MemoDto(
                name = localId,
                content = content,
                visibility = visibility,
                pinned = false,
                createTime = now,
                updateTime = now,
                tags = regexTags,
                attachments = attachments,
                creator = currentUserId,
                creatorName = currentUsername
            )
            memoDao.insertMemo(localMemo.toEntity())
            if (enqueueSync) {
                val payloadJson = if (!clientSyncKey.isNullOrBlank()) {
                    org.json.JSONObject().put("clientSyncKey", clientSyncKey).toString()
                } else {
                    ""
                }
                syncEngine.enqueueAction(
                    entityType = "MEMO",
                    actionType = "CREATE",
                    localEntityId = localId,
                    payloadJson = payloadJson
                )
                context?.let { OfflineSyncWorker.schedule(it) }
            }
            Result.success(localMemo)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ex: Exception) {
            Result.failure(if (fallbackError != null) handleAuthException(fallbackError) else ex)
        }
    }

    suspend fun updateMemo(name: String, content: String, visibility: String): Result<MemoDto> {
        val token = tokenManager.getMemosToken()
        val currentUserId = tokenManager.getCachedMemosUserId()
        val currentUsername = tokenManager.getCachedMemosUsername()

        if (name.startsWith("memos/local_")) {
            return try {
                val existing = memoDao.getAllMemos().first().find { it.name == name }
                if (existing != null) {
                    val finalContent = online.liukoushuiblog.hub.data.model.preserveOrAppendSyncTag(content, existing.content)
                    val regexTags = Regex("#([\\w\\u4e00-\\u9fa5]+)")
                        .findAll(finalContent)
                        .map { it.groupValues[1] }
                        .toList()
                    val updated = existing.copy(
                        content = finalContent,
                        visibility = visibility,
                        tagsString = regexTags.joinToString(","),
                        updateTime = DateTimeFormatter.ISO_INSTANT.format(Instant.now())
                    )
                    memoDao.insertMemo(updated)
                    Result.success(updated.toDto())
                } else {
                    Result.failure(Exception("未找到待修改的本地日记"))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

        if (token.isBlank()) {
            return Result.failure(Exception("未登录，无法修改云端日记"))
        }

        // 云端日记修改：严格执行作者所有权校验，杜绝他人（或非作者）篡改原创日记
        val existing = memoDao.getAllMemos().first().find { it.name == name }
        if (existing != null) {
            val isAuthor = when {
                existing.creator.isNullOrBlank() -> true
                !currentUserId.isNullOrBlank() && existing.creator == currentUserId -> true
                !currentUsername.isNullOrBlank() && (
                    existing.creator == currentUsername ||
                    existing.creator.substringAfter("users/").equals(currentUsername, ignoreCase = true) ||
                    existing.creatorName.equals(currentUsername, ignoreCase = true)
                ) -> true
                else -> false
            }
            if (!isAuthor) {
                return Result.failure(Exception("权限不足：日记属于其他成员，您不能修改他人的日记内容"))
            }
        }

        val finalContent = online.liukoushuiblog.hub.data.model.preserveOrAppendSyncTag(content, existing?.content)
        return try {
            val updated = apiService.updateMemo(name, UpdateMemoRequest(content = finalContent, visibility = visibility))
            val creator = updated.creator ?: existing?.creator ?: currentUserId
            val creatorName = updated.creatorName ?: existing?.creatorName ?: currentUsername
            val populated = updated.copy(creator = creator, creatorName = creatorName)
            memoCacheMutex.lock()
            try {
                syncEngine.markMemoRecentlySynced(populated.name)
                memoDao.insertMemo(populated.toEntity())
            } finally {
                memoCacheMutex.unlock()
            }
            Result.success(populated)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 4xx 客户端/权限/会话错误不进入离线死循环，返回失败并由上层保留用户草稿；
            // 瞬态网络/5xx/408/429 降级至乐观写本地 + 离线队列 (MEMO/UPDATE)
            if (e is HttpException && e.code() in listOf(400, 401, 403, 413, 422)) {
                Result.failure(handleAuthException(e))
            } else {
                try {
                    val now = DateTimeFormatter.ISO_INSTANT.format(Instant.now())
                    val regexTags = Regex("#([\\w\\u4e00-\\u9fa5]+)")
                        .findAll(finalContent)
                        .map { it.groupValues[1] }
                        .toList()
                    val optimisticEntity = if (existing != null) {
                        existing.copy(
                            content = finalContent,
                            visibility = visibility,
                            tagsString = regexTags.joinToString(","),
                            updateTime = now
                        )
                    } else {
                        MemoDto(
                            name = name,
                            content = finalContent,
                            visibility = visibility,
                            pinned = false,
                            createTime = now,
                            updateTime = now,
                            tags = regexTags,
                            creator = currentUserId,
                            creatorName = currentUsername
                        ).toEntity()
                    }
                    memoCacheMutex.lock()
                    try {
                        syncEngine.markMemoRecentlySynced(name)
                        memoDao.insertMemo(optimisticEntity)
                    } finally {
                        memoCacheMutex.unlock()
                    }
                    val payload = org.json.JSONObject().apply {
                        put("content", finalContent)
                        put("visibility", visibility)
                    }.toString()
                    syncEngine.enqueueAction(
                        entityType = "MEMO",
                        actionType = "UPDATE",
                        localEntityId = name,
                        payloadJson = payload
                    )
                    context?.let { OfflineSyncWorker.schedule(it) }
                    Result.success(optimisticEntity.toDto())
                } catch (_: Exception) {
                    Result.failure(handleAuthException(e))
                }
            }
        }
    }

    suspend fun deleteMemo(name: String): Result<Unit> {
        return try {
            val token = tokenManager.getMemosToken()
            val currentUserId = tokenManager.getCachedMemosUserId()
            val currentUsername = tokenManager.getCachedMemosUsername()
            val currentRole = tokenManager.getCachedMemosUserRole()

            if (token.isNotBlank() && !name.startsWith("memos/local_")) {
                val existing = memoDao.getAllMemos().first().find { it.name == name }
                if (existing != null) {
                    val isAuthor = when {
                        existing.creator.isNullOrBlank() -> true
                        !currentUserId.isNullOrBlank() && existing.creator == currentUserId -> true
                        !currentUsername.isNullOrBlank() && (
                            existing.creator == currentUsername ||
                            existing.creator.substringAfter("users/").equals(currentUsername, ignoreCase = true) ||
                            existing.creatorName.equals(currentUsername, ignoreCase = true)
                        ) -> true
                        else -> false
                    }
                    val isAdmin = currentRole.equals("ADMIN", ignoreCase = true)
                    if (!isAuthor && !isAdmin) {
                        return Result.failure(Exception("权限不足：您无权删除他人发布的日记"))
                    }
                }
                try {
                    val resp = apiService.deleteMemo(name)
                    if (resp.isSuccessful || resp.code() == 404) {
                        memoDao.deleteByName(name)
                    } else {
                        throw HttpException(resp)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    when {
                        e is HttpException && e.code() == 404 -> memoDao.deleteByName(name)
                        e is HttpException && e.code() in 400..499 && e.code() !in listOf(408, 429) -> {
                            return Result.failure(
                                if (e.code() == 401) handleAuthException(e)
                                else Exception("删除失败 (HTTP ${e.code()})")
                            )
                        }
                        else -> {
                            // 网络异常或临时 5xx/408/429 时，乐观删除本地缓存并转入离线删除队列
                            memoDao.deleteByName(name)
                            syncEngine.enqueueAction(
                                entityType = "MEMO",
                                actionType = "DELETE",
                                localEntityId = name
                            )
                            context?.let { OfflineSyncWorker.schedule(it) }
                        }
                    }
                }
            } else {
                // 删除尚未同步至云端的本地日记时，同步回收其暂存原图（问题114 第二入口）
                val existingLocal = try {
                    memoDao.getLocalMemos().find { it.name == name }
                } catch (_: Exception) {
                    null
                }
                memoDao.deleteByName(name)
                existingLocal?.toDto()?.attachments?.forEach { att ->
                    val link = att.externalLink
                    if (!link.isNullOrBlank() && link.startsWith("file://")) {
                        try {
                            val stagedFile = java.io.File(link.removePrefix("file://"))
                            if (stagedFile.exists() && stagedFile.isFile) {
                                stagedFile.delete()
                            }
                        } catch (_: Exception) {}
                    }
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(handleAuthException(e))
        }
    }

    suspend fun register(username: String, password: String): Result<UserDto> {
        return try {
            val user = apiService.createUser(CreateUserRequest(username = username, password = password))
            val signinResult = login(username, password)
            if (signinResult.isSuccess) {
                Result.success(user)
            } else {
                Result.failure(Exception("注册成功，但自动登录失败: ${signinResult.exceptionOrNull()?.message}"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun login(username: String, password: String): Result<SignInResponse> {
        return try {
            val cleanUsername = username.trim()
            val response = apiService.signIn(SignInRequest(PasswordCredentials(username = cleanUsername, password = password)))
            val temporaryToken = response.accessToken
            if (temporaryToken.isBlank()) {
                return Result.failure(Exception("登录响应未包含有效 AccessToken"))
            }

            val effectiveUser = response.user?.username?.ifBlank { null }
                ?: response.user?.name?.substringAfter("users/")?.ifBlank { null }
                ?: cleanUsername
            val userId = response.user?.name?.ifBlank { null }
            val userRole = response.user?.role?.ifBlank { null } ?: "USER"

            // 核心步骤 1: 必须先保存临时 Token 到 DataStore，使 AuthInterceptor 立即获得有效凭据
            tokenManager.saveMemosUser(
                username = effectiveUser,
                token = temporaryToken,
                userId = userId,
                role = userRole
            )

            // 核心步骤 2: 自动换取专属永久个人访问令牌 (Personal Access Token, PAT)
            // Memos 的 accessToken 仅有 15 分钟有效期，而 PAT (expiresInDays=0) 永不过期，彻底杜绝非管理员用户频繁 401
            val persistentToken = try {
                val patResponse = apiService.createPersonalAccessToken(
                    user = effectiveUser,
                    request = CreatePersonalAccessTokenRequest(
                        description = "LiuKoushuiHub Mobile Client",
                        expiresInDays = 0
                    )
                )
                if (patResponse.token.isNotBlank()) {
                    patResponse.token
                } else {
                    temporaryToken
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // 若服务端受限或网络临时抖动，降级保留 temporaryToken
                temporaryToken
            }

            tokenManager.saveMemosUser(
                username = effectiveUser,
                token = persistentToken,
                userId = userId,
                role = userRole
            )

            // 核心步骤 3: 仅清除旧云端缓存，保留本地撰写但未同步的便签
            memoDao.clearRemoteMemos()
            // 核心步骤 4: 通过 OfflineSyncEngine 逐条将本地单机便签（含附件/幂等键）同步至云端账号
            syncLocalMemosToCloud()
            refreshMemos()
            Result.success(response)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun logout(): Result<Unit> {
        return try {
            tokenManager.clearMemosAuth()
            // 退出登录时仅清理云端缓存，严格保留用户在本地撰写的单机日记
            memoDao.clearRemoteMemos()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun upgradeToPersonalAccessTokenIfNeeded() {
        try {
            val username = tokenManager.getMemosUsername()
            if (!username.isNullOrBlank()) {
                val patResponse = apiService.createPersonalAccessToken(
                    user = username,
                    request = CreatePersonalAccessTokenRequest(
                        description = "LiuKoushuiHub Mobile Client",
                        expiresInDays = 0
                    )
                )
                if (patResponse.token.isNotBlank()) {
                    tokenManager.saveMemosUser(username = username, token = patResponse.token)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            // 静默尝试，不中断主流程
        }
    }

    private fun handleAuthException(e: Exception): Exception {
        return if (e is HttpException && e.code() == 401) {
            Exception("登录会话已过期，请重新登录账号（新版登录后将永久保持在线）")
        } else {
            e
        }
    }

    /**
     * 清理超过保留期（默认 7 天）且未被任何本地日记或离线队列引用的暂存图片 (Issue 99)
     */
    suspend fun cleanupOrphanLocalImages(
        localImagesDir: File,
        maxAgeMs: Long = 7L * 24 * 60 * 60 * 1000L,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        if (!localImagesDir.exists() || !localImagesDir.isDirectory) return 0
        val protectedPaths = syncEngine.collectAllReferencedMemoFilePaths()
        var deletedCount = 0
        val files = localImagesDir.listFiles() ?: return 0
        for (file in files) {
            if (!file.isFile) continue
            val isExpired = (nowMs - file.lastModified()) > maxAgeMs
            if (isExpired && file.absolutePath !in protectedPaths && file.canonicalPath !in protectedPaths) {
                if (file.delete()) {
                    deletedCount++
                }
            }
        }
        return deletedCount
    }

    internal suspend fun syncLocalMemosToCloud() {
        try {
            val localEntities = memoDao.getLocalMemos()
            if (localEntities.isEmpty()) return
            val alreadyQueuedIds = syncEngine.getPendingMemoCreateIds()
            for (entity in localEntities) {
                if (entity.name !in alreadyQueuedIds) {
                    syncEngine.enqueueAction(
                        entityType = "MEMO",
                        actionType = "CREATE",
                        localEntityId = entity.name
                    )
                }
            }
            syncEngine.processPendingQueue()
            context?.let { OfflineSyncWorker.schedule(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }
}
