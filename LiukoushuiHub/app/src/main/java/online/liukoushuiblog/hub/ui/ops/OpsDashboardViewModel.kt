package online.liukoushuiblog.hub.ui.ops

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.data.model.OpsHealthResponse
import online.liukoushuiblog.hub.data.repository.OpsRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

data class OpsUiState(
    val isLoading: Boolean = false,
    val data: OpsHealthResponse? = null,
    val errorMessage: String? = null,
    val lastRefreshTime: String = "",
    val isStale: Boolean = false
)

@HiltViewModel
class OpsDashboardViewModel @Inject constructor(
    private val opsRepository: OpsRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(OpsUiState(isLoading = true))
    val uiState: StateFlow<OpsUiState> = _uiState.asStateFlow()
    private var refreshJob: kotlinx.coroutines.Job? = null

    init {
        refresh()
    }

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isLoading = true, errorMessage = null)
            opsRepository.getHealthDashboardData().fold(
                onSuccess = { res ->
                    val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                    _uiState.value = OpsUiState(
                        isLoading = false,
                        data = res,
                        errorMessage = null,
                        lastRefreshTime = timeStr,
                        isStale = false
                    )
                },
                onFailure = { err ->
                    _uiState.value = _uiState.value.copy(
                        isLoading = false,
                        errorMessage = err.localizedMessage ?: "拉取运维状态失败",
                        isStale = _uiState.value.data != null
                    )
                }
            )
        }
    }
}
