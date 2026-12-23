package online.liukoushuiblog.hub.ui.memos

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.database.TodoDao
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.core.util.ImageCompressor
import online.liukoushuiblog.hub.data.model.AiBlogDraft
import online.liukoushuiblog.hub.data.model.MemoAttachmentDto
import online.liukoushuiblog.hub.data.model.MemoDto
import online.liukoushuiblog.hub.data.repository.BlogRepository
import online.liukoushuiblog.hub.data.repository.DeepSeekAiRepository
import online.liukoushuiblog.hub.data.repository.MemoArchiveExportResult
import online.liukoushuiblog.hub.data.repository.MemoArchiveFilter
import online.liukoushuiblog.hub.data.repository.MemoToTaskDraft
import online.liukoushuiblog.hub.data.repository.MemoToTaskUseCase
import online.liukoushuiblog.hub.data.repository.MemosArchiveExporter
import online.liukoushuiblog.hub.data.repository.MemosRepository
import online.liukoushuiblog.hub.data.repository.WeatherRepository
import online.liukoushuiblog.hub.ui.memos.components.filterMemosForPeriod
import online.liukoushuiblog.hub.ui.memos.components.parseMemoLocalDate
import java.io.File
import java.time.LocalDate
import javax.inject.Inject

data class WeatherUiState(
    val date: String = "",
    val weather: String = "☀️ 晴",
    val isFetching: Boolean = false,
    val hasLocationPermission: Boolean = false
)

data class UploadUiState(
    val isUploading: Boolean = false,
    val progressText: String? = null
)

internal class DiarySubmitGate {
    private val submitting = java.util.concurrent.atomic.AtomicBoolean(false)
    fun tryAcquire(): Boolean = submitting.compareAndSet(false, true)
    fun release() = submitting.set(false)
}

internal fun resolveDiaryWeatherState(
    currentSelected: String,
    incomingAutoWeather: String,
    weatherManuallyTouched: Boolean
): String {
    if (weatherManuallyTouched || incomingAutoWeather.isBlank()) {
        return currentSelected
    }
    return incomingAutoWeather
}

internal fun applyManualWeatherSelection(
    currentWeather: String,
    manualItem: String
): String {
    return if (currentWeather.contains(" · ")) {
        val cityPart = currentWeather.substringBefore(" · ")
        "$cityPart · $manualItem"
    } else {
        manualItem
    }
}

internal fun extractUriFileName(uriString: String): String? =
    uriString.substringBefore('?').substringBefore('#').substringAfterLast('/').takeIf { it.isNotBlank() }

internal fun cleanupUnusedCameraPhotos(cameraDir: File, activeUriStrings: Set<String>) {
    if (!cameraDir.exists() || !cameraDir.isDirectory) return
    val keepFileNames = activeUriStrings.mapNotNull(::extractUriFileName).toSet()
    try {
        cameraDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name !in keepFileNames) {
                file.delete()
            }
        }
    } catch (_: Exception) {}
}

internal fun deleteSubmittedCameraPhotos(cameraDir: File, submittedUriStrings: List<String>) {
    if (!cameraDir.exists() || !cameraDir.isDirectory) return
    val targetFileNames = submittedUriStrings.mapNotNull(::extractUriFileName).toSet()
    if (targetFileNames.isEmpty()) return
    try {
        cameraDir.listFiles()?.forEach { file ->
            if (file.isFile && file.name in targetFileNames) {
                file.delete()
            }
        }
    } catch (_: Exception) {}
}

data class AiReviewUiState(
    val periodDays: Int = 7,
    val isGenerating: Boolean = false,
    val isSavingToMemo: Boolean = false,
    val markdownReport: String = "",
    val errorMessage: String? = null
)

data class AiBlogDraftUiState(
    val isGenerating: Boolean = false,
    val isPushing: Boolean = false,
    val draft: AiBlogDraft? = null,
    val pushedPostTitle: String? = null,
    val errorMessage: String? = null
)

data class MemosUiState(
    val memos: List<MemoDto> = emptyList(),
    val allDiaryMemos: List<MemoDto> = emptyList(),
    val isLoading: Boolean = false,
    val isUploadingImage: Boolean = false,
    val uploadProgressText: String? = null,
    val selectedTag: String? = null,
    val selectedDate: LocalDate? = null,
    /** 2026-12-18 新增：不显示公开内容开关（只筛掉 visibility=PUBLIC 的日记）。 */
    val hidePublicContent: Boolean = false,
    val allTags: List<String> = emptyList(),
    val todayDate: String = "",
    val currentWeather: String = "☀️ 晴",
    val isFetchingWeather: Boolean = false,
    val hasLocationPermission: Boolean = false,
    val errorMessage: String? = null,
    val memosBaseUrl: String = "",
    val isCloudLoggedIn: Boolean = false,
    val currentUsername: String? = null,
    val currentUserId: String? = null,
    val currentUserRole: String = "USER",
    val isSessionExpired: Boolean = false
)

@HiltViewModel
class MemosViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val repository: MemosRepository,
    private val weatherRepository: WeatherRepository,
    private val tokenManager: TokenManager,
    private val memoToTaskUseCase: MemoToTaskUseCase,
    private val todoDao: TodoDao,
    private val deepSeekAiRepository: DeepSeekAiRepository,
    private val blogRepository: BlogRepository
) : ViewModel() {

    private fun hidePublicPrefKey(): String =
        "hide_public_content_${online.liukoushuiblog.hub.core.security.HubAccountScope.normalizeAccountId(online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount())}"

    private fun readHidePublicPref(): Boolean =
        appContext.getSharedPreferences("memos_ui_prefs", Context.MODE_PRIVATE).getBoolean(hidePublicPrefKey(), false)

    private val _selectedTag = MutableStateFlow<String?>(null)
    private val _selectedDate = MutableStateFlow<LocalDate?>(null)
    private val _hidePublicContent = MutableStateFlow(readHidePublicPref())
    private val _isLoading = MutableStateFlow(false)
    private val _errorMessage = MutableStateFlow<String?>(null)
    private val _uploadState = MutableStateFlow(UploadUiState())
    private val _isSessionExpired = MutableStateFlow(false)
    private val diarySubmitGate = DiarySubmitGate()

    private val _aiReviewState = MutableStateFlow(AiReviewUiState())
    val aiReviewState: StateFlow<AiReviewUiState> = _aiReviewState.asStateFlow()

    private val _aiBlogDraftState = MutableStateFlow(AiBlogDraftUiState())
    val aiBlogDraftState: StateFlow<AiBlogDraftUiState> = _aiBlogDraftState.asStateFlow()

    internal fun tryAcquireDiarySubmitLock(): Boolean = diarySubmitGate.tryAcquire()
    internal fun releaseDiarySubmitLock() {
        diarySubmitGate.release()
    }
    private val _isAiAnalyzing = MutableStateFlow(false)
    val isAiAnalyzing: StateFlow<Boolean> = _isAiAnalyzing.asStateFlow()
    private val _unsavedEditDrafts = MutableStateFlow<Map<String, Pair<String, String>>>(emptyMap())
    val unsavedEditDrafts: StateFlow<Map<String, Pair<String, String>>> = _unsavedEditDrafts.asStateFlow()

    fun getEditDraft(memo: MemoDto): Pair<String, String> {
        return _unsavedEditDrafts.value[memo.name] ?: (memo.displayContent to memo.visibility)
    }

    fun clearEditDraft(memoName: String) {
        _unsavedEditDrafts.value = _unsavedEditDrafts.value - memoName
    }

    private val _weatherState = MutableStateFlow(
        WeatherUiState(
            date = weatherRepository.getFormattedTodayDate(),
            weather = "☀️ 晴",
            isFetching = false,
            hasLocationPermission = weatherRepository.hasLocationPermission()
        )
    )

    private val _statusFlow = combine(
        _isLoading,
        _errorMessage,
        _uploadState,
        _isSessionExpired
    ) { isLoading, error, uploadState, sessionExpired ->
        MemosStatusData(isLoading, error, uploadState, sessionExpired)
    }

    private val _userFlow = combine(
        repository.isMemosLoggedInFlow,
        repository.memosUsernameFlow,
        repository.memosUserIdFlow,
        repository.memosUserRoleFlow
    ) { isLoggedIn, username, userId, role ->
        UserIdentityData(isLoggedIn, username, userId, role)
    }

    private val _filterFlow = combine(
        _selectedTag,
        _selectedDate
    ) { tag, date -> tag to date }

    private val _dataFlow = combine(
        repository.localMemosFlow,
        _filterFlow,
        _weatherState,
        tokenManager.memosBaseUrlFlow,
        _userFlow
    ) { memos, filterPair, weather, baseUrl, user ->
        MemosCombinedData(
            memos = memos,
            selectedTag = filterPair.first,
            selectedDate = filterPair.second,
            weatherState = weather,
            baseUrl = baseUrl,
            isLoggedIn = user.isLoggedIn,
            currentUsername = user.username,
            currentUserId = user.userId,
            currentUserRole = user.role
        )
    }

    val uiState: StateFlow<MemosUiState> = combine(_statusFlow, _dataFlow, _hidePublicContent) { status, data, hidePublic ->
        val (isLoading, error, uploadState, isSessionExpired) = status
        val (localMemos, selectedTag, selectedDate, weatherState, baseUrl, isCloudLoggedIn, currentUsername, currentUserId, currentUserRole) = data

        // 先按「不显示公开内容」过滤，再提取标签，避免隐藏后残留点开为空的幽灵标签
        val activeAcct = online.liukoushuiblog.hub.core.security.HubAccountScope.currentAccount()
        val visibleMemos = if (hidePublic) {
            localMemos.filter { memo ->
                when (memo.visibility.uppercase()) {
                    "PUBLIC" -> false
                    "PROTECTED" -> {
                        val creator = memo.creator.orEmpty()
                        val creatorName = memo.creatorName.orEmpty()
                        when {
                            !currentUserId.isNullOrBlank() && (creator == currentUserId || creator == "users/$currentUserId") -> true
                            !currentUsername.isNullOrBlank() && creatorName.equals(currentUsername, ignoreCase = true) -> true
                            creatorName.equals(activeAcct, ignoreCase = true) -> true
                            currentUserId.isNullOrBlank() && creator.isBlank() -> true
                            else -> false
                        }
                    }
                    else -> true
                }
            }
        } else {
            localMemos
        }

        // 自动提取可见便签与日记中包含的标签
        val extractedTags = visibleMemos
            .flatMap { memo ->
                val directTags = memo.tags
                val regexTags = Regex("#([\\w\\u4e00-\\u9fa5]+)")
                    .findAll(memo.content)
                    .map { it.groupValues[1] }
                    .toList()
                directTags + regexTags
            }
            .filter { it.isNotBlank() }
            .distinct()
            .sorted()

        // 标签与日期联合筛选过滤
        val filteredMemos = visibleMemos.filter { memo ->
            val matchesTag = selectedTag == null ||
                memo.tags.contains(selectedTag) ||
                memo.content.contains("#$selectedTag")
            val matchesDate = selectedDate == null ||
                parseMemoLocalDate(memo) == selectedDate
            matchesTag && matchesDate
        }

        MemosUiState(
            memos = filteredMemos,
            allDiaryMemos = visibleMemos,
            hidePublicContent = hidePublic,
            isLoading = isLoading,
            isUploadingImage = uploadState.isUploading,
            uploadProgressText = uploadState.progressText,
            selectedTag = selectedTag,
            selectedDate = selectedDate,
            allTags = extractedTags,
            todayDate = weatherState.date,
            currentWeather = weatherState.weather,
            isFetchingWeather = weatherState.isFetching,
            hasLocationPermission = weatherState.hasLocationPermission,
            errorMessage = error,
            memosBaseUrl = baseUrl,
            isCloudLoggedIn = isCloudLoggedIn,
            currentUsername = currentUsername,
            currentUserId = currentUserId,
            currentUserRole = currentUserRole,
            isSessionExpired = isSessionExpired
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = MemosUiState(
            isLoading = true,
            todayDate = weatherRepository.getFormattedTodayDate(),
            hasLocationPermission = weatherRepository.hasLocationPermission()
        )
    )

    init {
        viewModelScope.launch {
            tokenManager.clearLegacyAdminTokenIfNeeded()
            refresh()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                repository.cleanupOrphanLocalImages(File(appContext.filesDir, "local_memos_images"))
            }
        }
    }

    private var refreshJob: kotlinx.coroutines.Job? = null
    private var aiAnalyzeJob: kotlinx.coroutines.Job? = null

    /**
     * 自动从云端与本地刷新 Memos 列表
     */
    fun refresh() {
        _hidePublicContent.value = readHidePublicPref()
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _isLoading.value = true
            try {
                _errorMessage.value = null
                val hasPerm = weatherRepository.hasLocationPermission()
                _weatherState.update {
                    it.copy(
                        date = weatherRepository.getFormattedTodayDate(),
                        hasLocationPermission = hasPerm
                    )
                }
                loadRealtimeWeather(forceRefresh = false)
                val result = repository.refreshMemos()
                if (result.isFailure) {
                    val ex = result.exceptionOrNull()
                    val msg = ex?.message ?: "刷新日记失败"
                    if (msg.contains("登录会话已过期") || msg.contains("401")) {
                        _isSessionExpired.value = true
                    }
                    _errorMessage.value = msg
                } else {
                    _isSessionExpired.value = false
                }
            } finally {
                _isLoading.value = false
            }
        }
    }

    /**
     * 仅同步云端日记列表，不触发额外的天气接口请求（2026-12-08 N2）。
     */
    fun refreshMemosOnly() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _isLoading.value = true
            try {
                _errorMessage.value = null
                val result = repository.refreshMemos()
                if (result.isFailure) {
                    val ex = result.exceptionOrNull()
                    val msg = ex?.message ?: "刷新日记失败"
                    if (msg.contains("登录会话已过期") || msg.contains("401")) {
                        _isSessionExpired.value = true
                    }
                    _errorMessage.value = msg
                } else {
                    _isSessionExpired.value = false
                }
            } finally {
                _isLoading.value = false
            }
        }
    }

    /**
     * 自动按手机端定位（或网络备用）刷新实时天气
     */
    fun loadRealtimeWeather(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            val hasPerm = weatherRepository.hasLocationPermission()
            _weatherState.update { it.copy(isFetching = true, hasLocationPermission = hasPerm) }
            val weather = weatherRepository.fetchCurrentWeather(forceRefresh = forceRefresh)
            _weatherState.update {
                it.copy(
                    date = weatherRepository.getFormattedTodayDate(),
                    weather = weather,
                    isFetching = false,
                    hasLocationPermission = hasPerm
                )
            }
        }
    }

    /**
     * 手动触发刷新实时天气（强制穿透网络）
     */
    fun refreshWeather() {
        loadRealtimeWeather(forceRefresh = true)
    }

    /**
     * 当用户授予权限后触发立即更新
     */
    fun onLocationPermissionGranted() {
        _weatherState.update { it.copy(hasLocationPermission = true) }
        loadRealtimeWeather(forceRefresh = true)
    }

    /**
     * 手动微调或选择天气
     */
    fun selectWeather(weather: String) {
        _weatherState.update { it.copy(weather = weather) }
        weatherRepository.saveWeather(weather)
    }

    fun selectTag(tag: String?) {
        _selectedTag.value = if (_selectedTag.value == tag) null else tag
    }

    fun selectDate(date: LocalDate?) {
        _selectedDate.value = date
    }

    /** 2026-12-18：日记页「不显示公开内容」开关（按账号持久化到本机 SharedPreferences）。 */
    fun toggleHidePublicContent() {
        val next = !_hidePublicContent.value
        _hidePublicContent.value = next
        appContext.getSharedPreferences("memos_ui_prefs", Context.MODE_PRIVATE)
            .edit().putBoolean(hidePublicPrefKey(), next).apply()
    }

    fun clearFilters() {
        _selectedTag.value = null
        _selectedDate.value = null
    }

    /**
     * 保存小日记（按小型日记格式自动拼接当天日期、天气，并处理所选照片压缩与上传）
     */
    fun createDiary(
        context: Context,
        thought: String,
        imageUris: List<Uri> = emptyList(),
        includeDateAndWeather: Boolean = true,
        customWeather: String? = null,
        visibility: String = "PRIVATE",
        onSuccess: () -> Unit = {}
    ) {
        if (thought.isBlank() && imageUris.isEmpty()) return
        if (!tryAcquireDiarySubmitLock()) return
        _uploadState.value = UploadUiState(isUploading = false, progressText = "正在保存日记...")
        viewModelScope.launch {
            var committedSuccess = false
            val uploadedAttachments = mutableListOf<MemoAttachmentDto>()
            try {
                _errorMessage.value = null
                if (imageUris.isNotEmpty()) {
                    _uploadState.value = UploadUiState(
                        isUploading = true,
                        progressText = "正在压缩与上传照片 (1/${imageUris.size})..."
                    )
                    val localImagesDir = File(context.filesDir, "local_memos_images")
                    for ((index, uri) in imageUris.withIndex()) {
                        _uploadState.value = UploadUiState(
                            isUploading = true,
                            progressText = "正在压缩与上传照片 (${index + 1}/${imageUris.size})..."
                        )
                        val compressResult = ImageCompressor.compressImage(context, uri)
                        if (compressResult.isFailure) {
                            val err = compressResult.exceptionOrNull()?.localizedMessage ?: "未知错误"
                            _errorMessage.value = "照片读取或压缩失败: $err"
                            return@launch
                        }
                        val compressed = compressResult.getOrThrow()
                        val attResult = repository.uploadOrStageAttachment(
                            localImagesDir = localImagesDir,
                            filename = compressed.filename,
                            mimeType = compressed.mimeType,
                            base64Content = compressed.base64Content,
                            rawBytes = compressed.bytes
                        )
                        if (attResult.isFailure) {
                            _errorMessage.value = "照片上传及本地暂存失败，已取消提交以防丢图: ${attResult.exceptionOrNull()?.localizedMessage}"
                            return@launch
                        }
                        uploadedAttachments.add(attResult.getOrThrow())
                    }
                    _uploadState.value = UploadUiState(
                        isUploading = false,
                        progressText = "正在保存日记..."
                    )
                }

                val content = if (includeDateAndWeather) {
                    val date = weatherRepository.getFormattedTodayDate()
                    val weather = customWeather ?: _weatherState.value.weather
                    val header = "📅 $date · $weather"
                    if (thought.startsWith("📅")) {
                        thought.trim()
                    } else if (thought.isBlank()) {
                        header
                    } else {
                        "$header\n\n${thought.trim()}"
                    }
                } else {
                    thought.trim()
                }

                val result = repository.createMemo(
                    content = content,
                    visibility = visibility,
                    attachments = uploadedAttachments
                )

                if (result.isSuccess) {
                    committedSuccess = true
                    if (imageUris.isNotEmpty()) {
                        deleteSubmittedCameraPhotos(
                            cameraDir = File(context.cacheDir, "camera_photos"),
                            submittedUriStrings = imageUris.map { it.toString() }
                        )
                    }
                    // 写完新日记后自动重置标签与日期筛选，确保新日记立刻展示在第一项
                    _selectedTag.value = null
                    _selectedDate.value = null
                    onSuccess()
                    val created = result.getOrNull()
                    if (created?.name?.startsWith("memos/local_") == true && tokenManager.getCachedMemosToken().isNotBlank()) {
                        _errorMessage.value = "当前处于离线状态，日记与照片已暂存本地，网络恢复后将自动同步至云端"
                    }
                    viewModelScope.launch {
                        repository.refreshMemos()
                    }
                } else {
                    _errorMessage.value = result.exceptionOrNull()?.message ?: "发布日记失败"
                }
            } finally {
                if (!committedSuccess && uploadedAttachments.isNotEmpty()) {
                    deleteStagedLocalFiles(uploadedAttachments)
                }
                _uploadState.value = UploadUiState(isUploading = false, progressText = null)
                releaseDiarySubmitLock()
            }
        }
    }

    private fun deleteStagedLocalFiles(attachments: List<MemoAttachmentDto>) {
        attachments.forEach { att ->
            val link = att.externalLink ?: return@forEach
            if (link.startsWith("file://")) {
                val path = link.removePrefix("file://")
                runCatching { File(path).delete() }
            }
        }
    }

    fun deleteMemo(name: String) {
        viewModelScope.launch {
            val result = repository.deleteMemo(name)
            if (result.isFailure) {
                _errorMessage.value = result.exceptionOrNull()?.message ?: "删除失败"
            }
        }
    }

    fun register(
        username: String,
        password: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (_isLoading.value) return
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val result = repository.register(username.trim(), password)
                if (result.isSuccess) {
                    onSuccess()
                } else {
                    val err = result.exceptionOrNull()?.message ?: "注册失败"
                    onError(err)
                }
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun login(
        username: String,
        password: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (_isLoading.value) return
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val result = repository.login(username.trim(), password)
                if (result.isSuccess) {
                    _isSessionExpired.value = false
                    onSuccess()
                } else {
                    val err = result.exceptionOrNull()?.message ?: "登录失败，请检查账号密码"
                    onError(err)
                }
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun logout(onSuccess: () -> Unit = {}) {
        if (_isLoading.value) return
        viewModelScope.launch {
            _isLoading.value = true
            try {
                _isSessionExpired.value = false
                repository.logout()
                onSuccess()
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun dismissSessionExpired() {
        _isSessionExpired.value = false
    }

    private val memoEditInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    private val memoConvertInFlight = java.util.concurrent.atomic.AtomicBoolean(false)

    fun updateMemo(
        memo: MemoDto,
        newContent: String,
        newVisibility: String,
        onSuccess: () -> Unit = {},
        onFailure: (String) -> Unit = {}
    ) {
        if (!memoEditInFlight.compareAndSet(false, true)) {
            onFailure("正在提交修改，请稍后重试")
            return
        }
        viewModelScope.launch {
            try {
                repository.updateMemo(memo.name, newContent, newVisibility)
                    .onSuccess {
                        clearEditDraft(memo.name)
                        onSuccess()
                        refreshMemosOnly()
                    }
                    .onFailure { error ->
                        val msg = "修改日记失败（已为您暂存草稿）: ${error.localizedMessage ?: "网络异常"}"
                        _unsavedEditDrafts.value = _unsavedEditDrafts.value + (memo.name to (newContent to newVisibility))
                        _errorMessage.value = msg
                        onFailure(msg)
                    }
            } finally {
                memoEditInFlight.set(false)
            }
        }
    }

    fun parseMemoToTaskDraft(memo: MemoDto) = memoToTaskUseCase.parseDraft(memo)

    fun analyzeDraftWithAi(memo: MemoDto, onResult: (MemoToTaskDraft) -> Unit) {
        aiAnalyzeJob?.cancel()
        aiAnalyzeJob = viewModelScope.launch {
            _isAiAnalyzing.value = true
            try {
                val draft = memoToTaskUseCase.parseDraftWithAi(memo)
                onResult(draft)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                onResult(memoToTaskUseCase.parseDraft(memo))
            } finally {
                _isAiAnalyzing.value = false
            }
        }
    }

    fun convertMemoToTodo(
        memo: MemoDto,
        title: String,
        priority: Int,
        dueDate: String?,
        draftDescription: String? = null,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        if (!memoConvertInFlight.compareAndSet(false, true)) {
            onError("正在派生待办，请稍后重试")
            return
        }
        viewModelScope.launch {
            try {
                val defaultDraft = memoToTaskUseCase.parseDraft(memo)
                val draft = defaultDraft.copy(
                    title = title.ifBlank { defaultDraft.title },
                    priority = priority,
                    dueDate = dueDate,
                    description = draftDescription ?: defaultDraft.description
                )
                memoToTaskUseCase.execute(draft).fold(
                    onSuccess = {
                        onSuccess()
                    },
                    onFailure = { error ->
                        onError(error.localizedMessage ?: "转换失败")
                    }
                )
            } finally {
                memoConvertInFlight.set(false)
            }
        }
    }

    fun clearError() {
        _errorMessage.value = null
    }

    fun generatePeriodicReview(periodDays: Int) {
        viewModelScope.launch {
            _aiReviewState.update {
                it.copy(
                    periodDays = periodDays,
                    isGenerating = true,
                    errorMessage = null
                )
            }
            val periodLabel = if (periodDays <= 7) "最近 7 天周报" else "最近 30 天月报"
            val memosInPeriod = filterMemosForPeriod(
                memos = uiState.value.allDiaryMemos,
                periodDays = periodDays
            )
            val allTodos = try {
                todoDao.getAllTodos()
            } catch (_: Exception) {
                emptyList()
            }
            val completedTodos = allTodos.filter { it.done }.take(40).map { it.title }
            val pendingTodos = allTodos.filter { !it.done }.take(40).map { it.title }

            deepSeekAiRepository.generatePeriodicReview(
                periodLabel = periodLabel,
                memos = memosInPeriod,
                completedTodos = completedTodos,
                pendingTodos = pendingTodos
            ).onSuccess { report ->
                _aiReviewState.update {
                    it.copy(isGenerating = false, markdownReport = report, errorMessage = null)
                }
            }.onFailure { error ->
                _aiReviewState.update {
                    it.copy(
                        isGenerating = false,
                        errorMessage = error.localizedMessage ?: "生成复盘失败，请稍后重试"
                    )
                }
            }
        }
    }

    fun saveReviewAsMemo(markdown: String, periodDays: Int, onSuccess: () -> Unit) {
        val clean = markdown.trim()
        if (clean.isBlank()) return
        val tag = if (periodDays <= 7) "#周报" else "#月报"
        val date = weatherRepository.getFormattedTodayDate()
        val weather = _weatherState.value.weather
        val finalContent = "📅 $date · $weather\n\n$tag #AI复盘\n\n$clean"

        viewModelScope.launch {
            _aiReviewState.update { it.copy(isSavingToMemo = true, errorMessage = null) }
            val result = repository.createMemo(content = finalContent, visibility = "PRIVATE")
            _aiReviewState.update { it.copy(isSavingToMemo = false) }
            if (result.isSuccess) {
                _selectedTag.value = null
                _selectedDate.value = null
                onSuccess()
                repository.refreshMemos()
            } else {
                _aiReviewState.update {
                    it.copy(errorMessage = result.exceptionOrNull()?.localizedMessage ?: "保存日记失败")
                }
            }
        }
    }

    fun clearReviewState() {
        _aiReviewState.value = AiReviewUiState()
    }

    fun generateBlogDraftFromMemos(selectedMemos: List<MemoDto>) {
        viewModelScope.launch {
            _aiBlogDraftState.value = AiBlogDraftUiState(isGenerating = true)
            val memoTexts = selectedMemos.map { it.displayContent }
            deepSeekAiRepository.draftBlogFromMemos(memoTexts)
                .onSuccess { draft ->
                    _aiBlogDraftState.value = AiBlogDraftUiState(isGenerating = false, draft = draft)
                }
                .onFailure { error ->
                    _aiBlogDraftState.value = AiBlogDraftUiState(
                        isGenerating = false,
                        errorMessage = error.localizedMessage ?: "AI 整理草稿失败"
                    )
                }
        }
    }

    fun updateBlogDraft(updated: AiBlogDraft) {
        _aiBlogDraftState.update { it.copy(draft = updated, errorMessage = null) }
    }

    fun pushBlogDraftToHalo(onSuccess: () -> Unit) {
        val draft = _aiBlogDraftState.value.draft
        if (draft == null || _aiBlogDraftState.value.isPushing) return

        viewModelScope.launch {
            _aiBlogDraftState.update { it.copy(isPushing = true, errorMessage = null) }
            blogRepository.createPostDraft(
                title = draft.title,
                slug = draft.slug,
                excerpt = draft.excerpt,
                markdownContent = draft.markdownContent
            ).onSuccess { createdPost ->
                _aiBlogDraftState.update {
                    it.copy(isPushing = false, pushedPostTitle = createdPost.title)
                }
                onSuccess()
            }.onFailure { error ->
                _aiBlogDraftState.update {
                    it.copy(
                        isPushing = false,
                        errorMessage = error.localizedMessage ?: "推送 博客草稿失败"
                    )
                }
            }
        }
    }

    fun clearBlogDraftState() {
        _aiBlogDraftState.value = AiBlogDraftUiState()
    }

    fun exportArchiveToUri(
        context: Context,
        targetUri: Uri,
        filter: MemoArchiveFilter,
        onComplete: (Result<MemoArchiveExportResult>) -> Unit
    ) {
        val snapshotMemos = uiState.value.allDiaryMemos
        val baseUrl = tokenManager.getCachedMemosBaseUrl()
        val authToken = tokenManager.getCachedMemosToken().ifBlank { null }
        viewModelScope.launch {
            val result = runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val out = context.contentResolver.openOutputStream(targetUri)
                        ?: throw IllegalStateException("无法打开目标归档文件进行写入")
                    out.use { stream ->
                        MemosArchiveExporter.exportMemosZip(
                            memos = snapshotMemos,
                            filter = filter,
                            memosBaseUrl = baseUrl,
                            authToken = authToken,
                            outputStream = stream
                        )
                    }
                }
            }
            onComplete(result)
        }
    }
}

private data class MemosStatusData(
    val isLoading: Boolean,
    val error: String?,
    val uploadState: UploadUiState,
    val isSessionExpired: Boolean
)

private data class UserIdentityData(
    val isLoggedIn: Boolean,
    val username: String?,
    val userId: String?,
    val role: String
)

private data class MemosCombinedData(
    val memos: List<MemoDto>,
    val selectedTag: String?,
    val selectedDate: LocalDate?,
    val weatherState: WeatherUiState,
    val baseUrl: String,
    val isLoggedIn: Boolean,
    val currentUsername: String?,
    val currentUserId: String?,
    val currentUserRole: String
)
