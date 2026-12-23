package online.liukoushuiblog.hub.ui.feedback

import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.BuildConfig
import online.liukoushuiblog.hub.core.datastore.TokenManager
import online.liukoushuiblog.hub.data.model.FeedbackRequest
import online.liukoushuiblog.hub.data.repository.FeedbackRepository
import online.liukoushuiblog.hub.data.repository.FeedbackSubmitResult
import javax.inject.Inject

data class FeedbackUiState(
    val type: String = "bug",
    val severity: String = "medium",
    val title: String = "",
    val content: String = "",
    val repro: String = "",
    val contact: String = "",
    val appVersion: String = BuildConfig.VERSION_NAME,
    val versionCode: Int = BuildConfig.VERSION_CODE,
    val androidVersion: String = "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
    val deviceModel: String = "${Build.MANUFACTURER} ${Build.MODEL}",
    val currentTab: String = "settings",
    val isEnvExpanded: Boolean = false,
    val isSubmitting: Boolean = false,
    val submissionResult: FeedbackSubmitResult? = null,
    val titleError: String? = null,
    val contentError: String? = null,
    val generalError: String? = null
)

@HiltViewModel
class FeedbackViewModel @Inject constructor(
    private val repository: FeedbackRepository,
    private val tokenManager: TokenManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(FeedbackUiState())
    val uiState: StateFlow<FeedbackUiState> = _uiState.asStateFlow()

    fun onTypeSelected(type: String) {
        _uiState.update { it.copy(type = type) }
    }

    fun onSeveritySelected(severity: String) {
        _uiState.update { it.copy(severity = severity) }
    }

    fun onTitleChanged(title: String) {
        _uiState.update {
            it.copy(
                title = title,
                titleError = if (it.titleError != null && title.trim().length in 4..200) null else it.titleError
            )
        }
    }

    fun onContentChanged(content: String) {
        _uiState.update {
            it.copy(
                content = content,
                contentError = if (it.contentError != null && content.trim().length in 10..5000) null else it.contentError
            )
        }
    }

    fun onReproChanged(repro: String) {
        _uiState.update { it.copy(repro = repro) }
    }

    fun onContactChanged(contact: String) {
        _uiState.update { it.copy(contact = contact) }
    }

    fun toggleEnvExpanded() {
        _uiState.update { it.copy(isEnvExpanded = !it.isEnvExpanded) }
    }

    fun dismissResult() {
        _uiState.update { it.copy(submissionResult = null, generalError = null) }
    }

    fun resetForm() {
        _uiState.update {
            FeedbackUiState(
                type = "bug",
                severity = "medium",
                title = "",
                content = "",
                repro = "",
                contact = "",
                currentTab = it.currentTab
            )
        }
    }

    fun submit() {
        val current = _uiState.value
        if (current.isSubmitting) return

        val trimmedTitle = current.title.trim()
        val trimmedContent = current.content.trim()
        val trimmedRepro = current.repro.trim()
        val trimmedContact = current.contact.trim()

        var hasError = false
        var tError: String? = null
        var cError: String? = null
        var gError: String? = null

        if (trimmedTitle.length < 4 || trimmedTitle.length > 200) {
            tError = "标题长度需在 4 至 200 字之间（当前 ${trimmedTitle.length} 字）"
            hasError = true
        }

        if (trimmedContent.length < 10 || trimmedContent.length > 5000) {
            cError = "详细描述需在 10 至 5000 字之间（当前 ${trimmedContent.length} 字）"
            hasError = true
        }

        if (trimmedRepro.length > 2000) {
            gError = "复现步骤请控制在 2000 字以内（当前 ${trimmedRepro.length} 字）"
            hasError = true
        } else if (trimmedContact.length > 100) {
            gError = "联系方式请控制在 100 字以内（当前 ${trimmedContact.length} 字）"
            hasError = true
        }

        if (hasError) {
            _uiState.update { it.copy(titleError = tError, contentError = cError, generalError = gError) }
            return
        }

        _uiState.update { it.copy(isSubmitting = true, generalError = null, titleError = null, contentError = null) }

        viewModelScope.launch {
            try {
                val clientId = tokenManager.getOrCreateClientId()
                val request = FeedbackRequest(
                    type = current.type,
                    severity = current.severity,
                    title = trimmedTitle,
                    content = trimmedContent,
                    repro = trimmedRepro.ifBlank { null },
                    contact = trimmedContact.ifBlank { null },
                    appVersion = current.appVersion,
                    versionCode = current.versionCode,
                    android = Build.VERSION.RELEASE,
                    device = "${Build.MANUFACTURER} ${Build.MODEL}",
                    tab = current.currentTab,
                    clientId = clientId
                )

                val result = repository.submitFeedback(request)
                _uiState.update { state ->
                    when (result) {
                        is FeedbackSubmitResult.Success,
                        is FeedbackSubmitResult.QueuedOffline -> {
                            state.copy(
                                isSubmitting = false,
                                submissionResult = result,
                                generalError = null
                            )
                        }
                        is FeedbackSubmitResult.FieldError -> {
                            state.copy(
                                isSubmitting = false,
                                titleError = if (result.field == "title") result.message else null,
                                contentError = if (result.field == "content") result.message else null,
                                generalError = if (result.field != "title" && result.field != "content") result.message else null
                            )
                        }
                        is FeedbackSubmitResult.Blocked,
                        is FeedbackSubmitResult.RateLimited,
                        is FeedbackSubmitResult.Error -> {
                            val msg = when (result) {
                                is FeedbackSubmitResult.Blocked -> result.message
                                is FeedbackSubmitResult.RateLimited -> result.message
                                is FeedbackSubmitResult.Error -> result.message
                                else -> ""
                            }
                            state.copy(
                                isSubmitting = false,
                                generalError = msg
                            )
                        }
                    }
                }
            } finally {
                _uiState.update { state ->
                    if (state.isSubmitting) state.copy(isSubmitting = false) else state
                }
            }
        }
    }
}
