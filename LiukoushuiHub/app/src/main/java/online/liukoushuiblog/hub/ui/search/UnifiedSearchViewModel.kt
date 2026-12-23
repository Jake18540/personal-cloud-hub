package online.liukoushuiblog.hub.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import online.liukoushuiblog.hub.core.datastore.UiPreferenceStore
import online.liukoushuiblog.hub.data.model.SearchResultType
import online.liukoushuiblog.hub.data.model.UnifiedSearchResults
import online.liukoushuiblog.hub.data.repository.DeepSeekAiRepository
import online.liukoushuiblog.hub.data.repository.UnifiedSearchRepository
import javax.inject.Inject

enum class SearchMode {
    KEYWORD,
    SEMANTIC
}

data class SearchUiState(
    val query: String = "",
    val searchMode: SearchMode = SearchMode.KEYWORD,
    val isSearching: Boolean = false,
    val results: UnifiedSearchResults = UnifiedSearchResults(),
    val semanticAnswer: String? = null,
    val semanticError: String? = null,
    val searchHistory: List<String> = emptyList()
)

@OptIn(FlowPreview::class)
@HiltViewModel
class UnifiedSearchViewModel @Inject constructor(
    private val searchRepository: UnifiedSearchRepository,
    private val uiPreferenceStore: UiPreferenceStore,
    private val deepSeekAiRepository: DeepSeekAiRepository? = null
) : ViewModel() {

    constructor(searchRepository: UnifiedSearchRepository) : this(searchRepository, UiPreferenceStore(), null)

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _searchMode = MutableStateFlow(SearchMode.KEYWORD)
    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _results = MutableStateFlow(UnifiedSearchResults())
    val results: StateFlow<UnifiedSearchResults> = _results.asStateFlow()

    private val _semanticAnswer = MutableStateFlow<String?>(null)
    private val _semanticError = MutableStateFlow<String?>(null)
    private var semanticJob: kotlinx.coroutines.Job? = null

    private data class ModeAndStatus(
        val mode: SearchMode,
        val isSearching: Boolean,
        val semanticAnswer: String?,
        val semanticError: String?
    )

    private val modeAndStatusFlow = combine(
        _searchMode,
        _isSearching,
        _semanticAnswer,
        _semanticError
    ) { mode, searching, answer, err ->
        ModeAndStatus(mode, searching, answer, err)
    }

    val uiState: StateFlow<SearchUiState> = combine(
        _query,
        modeAndStatusFlow,
        _results,
        uiPreferenceStore.searchHistoryFlow
    ) { q, status, res, history ->
        SearchUiState(
            query = q,
            searchMode = status.mode,
            isSearching = status.isSearching,
            results = res,
            semanticAnswer = status.semanticAnswer,
            semanticError = status.semanticError,
            searchHistory = history
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        SearchUiState()
    )

    init {
        viewModelScope.launch {
            combine(_query, _searchMode) { q, mode -> q to mode }
                .debounce { (q, _) -> if (q.isBlank()) 0L else 250L }
                .distinctUntilChanged()
                .collectLatest { (q, mode) ->
                    if (mode == SearchMode.SEMANTIC) {
                        if (q.isBlank()) {
                            _results.value = UnifiedSearchResults()
                            _semanticAnswer.value = null
                            _semanticError.value = null
                        }
                        return@collectLatest
                    }
                    if (q.isBlank()) {
                        _isSearching.value = false
                        _results.value = UnifiedSearchResults()
                    } else {
                        _isSearching.value = true
                        try {
                            val searchRes = searchRepository.searchAll(q)
                            _results.value = searchRes
                            if (!searchRes.isEmpty && q.trim().length >= 2) {
                                uiPreferenceStore.recordSearchQuery(q.trim())
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            _results.value = UnifiedSearchResults()
                        } finally {
                            _isSearching.value = false
                        }
                    }
                }
        }
    }

    fun setSearchMode(mode: SearchMode) {
        if (_searchMode.value == mode) return
        semanticJob?.cancel()
        _searchMode.value = mode
        _semanticError.value = null
        if (mode == SearchMode.KEYWORD) {
            _semanticAnswer.value = null
        } else if (_query.value.isNotBlank()) {
            runSemanticQuery(_query.value)
        }
    }

    fun onQueryChange(newQuery: String) {
        _query.value = newQuery
    }

    fun commitSearchToHistory(rawQuery: String) {
        val clean = rawQuery.trim()
        if (clean.isBlank()) return
        _query.value = clean
        viewModelScope.launch {
            uiPreferenceStore.recordSearchQuery(clean)
        }
        if (_searchMode.value == SearchMode.SEMANTIC) {
            runSemanticQuery(clean)
        }
    }

    fun runSemanticQuery(rawQuery: String = _query.value) {
        val clean = rawQuery.trim()
        if (clean.isBlank()) return
        val aiRepo = deepSeekAiRepository
        if (aiRepo == null) {
            _semanticError.value = "AI 语义服务未初始化"
            return
        }
        semanticJob?.cancel()
        semanticJob = viewModelScope.launch {
            _isSearching.value = true
            _semanticError.value = null
            try {
                val paired = searchRepository.buildSemanticCandidates(clean)
                val candidates = paired.map { it.first }
                val itemByKey = paired.associate { it.first.key to it.second }
                val aiRes = aiRepo.answerSemanticSearch(clean, candidates)
                aiRes.fold(
                    onSuccess = { answer ->
                        _semanticAnswer.value = answer.answer
                        val matchedItems = answer.matchedKeys.mapNotNull { itemByKey[it] }
                        _results.value = UnifiedSearchResults(
                            query = clean,
                            memos = matchedItems.filter { it.type == SearchResultType.MEMO },
                            todos = matchedItems.filter { it.type == SearchResultType.TODO },
                            posts = matchedItems.filter { it.type == SearchResultType.BLOG }
                        )
                    },
                    onFailure = { err ->
                        _semanticError.value = err.localizedMessage ?: "AI 语义检索失败，已显示关键词匹配"
                        _results.value = searchRepository.searchAll(clean)
                    }
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _semanticError.value = e.localizedMessage ?: "语义检索异常"
            } finally {
                _isSearching.value = false
            }
        }
    }

    fun removeHistoryItem(query: String) {
        viewModelScope.launch {
            uiPreferenceStore.removeSearchHistoryItem(query)
        }
    }

    fun clearSearchHistory() {
        viewModelScope.launch {
            uiPreferenceStore.clearSearchHistory()
        }
    }

    fun clearQuery() {
        semanticJob?.cancel()
        _query.value = ""
        _isSearching.value = false
        _semanticAnswer.value = null
        _semanticError.value = null
        _results.value = UnifiedSearchResults()
    }
}
