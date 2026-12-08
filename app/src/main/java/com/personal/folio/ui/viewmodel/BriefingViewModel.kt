package com.personal.folio.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.personal.folio.data.ai.BriefingCitationParser
import com.personal.folio.data.local.entity.DailyBriefingEntity
import com.personal.folio.data.repository.FolioRepository
import com.personal.folio.domain.model.BriefingTimeRange
import com.personal.folio.domain.model.ParsedBriefing
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class BriefingUiState(
    val briefings: List<DailyBriefingEntity> = emptyList(),
    val selectedBriefing: DailyBriefingEntity? = null,
    val parsedBriefing: ParsedBriefing? = null,
    val selectedTimeRange: BriefingTimeRange = BriefingTimeRange.LAST_24H,
    val isGenerating: Boolean = false,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

@HiltViewModel
class BriefingViewModel @Inject constructor(
    private val repository: FolioRepository
) : ViewModel() {

    private data class BriefingStatusFlags(
        val isGenerating: Boolean,
        val statusMessage: String?,
        val errorMessage: String?
    )

    private val _selectedId = MutableStateFlow<Long?>(null)
    private val _timeRange = MutableStateFlow(BriefingTimeRange.LAST_24H)
    private val _isGenerating = MutableStateFlow(false)
    private val _statusMessage = MutableStateFlow<String?>(null)
    private val _errorMessage = MutableStateFlow<String?>(null)
    private val _parsedMap = MutableStateFlow<Pair<Long, ParsedBriefing>?>(null)

    private var parseJob: Job? = null

    val uiState: StateFlow<BriefingUiState> = combine(
        repository.briefingsFlow,
        _selectedId,
        _timeRange,
        _parsedMap,
        combine(_isGenerating, _statusMessage, _errorMessage) { generating, status, error ->
            BriefingStatusFlags(generating, status, error)
        }
    ) { list, selectedId, range, parsedPair, status ->
        val current = list.firstOrNull { it.id == selectedId } ?: list.firstOrNull()
        BriefingUiState(
            briefings = list,
            selectedBriefing = current,
            parsedBriefing = parsedPair?.takeIf { it.first == current?.id }?.second,
            selectedTimeRange = range,
            isGenerating = status.isGenerating,
            statusMessage = status.statusMessage,
            errorMessage = status.errorMessage
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), BriefingUiState())

    init {
        checkDailyBriefingReset()
        viewModelScope.launch {
            combine(repository.briefingsFlow, _selectedId) { list, selectedId ->
                list.firstOrNull { it.id == selectedId } ?: list.firstOrNull()
            }
                .distinctUntilChanged { old, new -> old?.id == new?.id && old?.markdownContent == new?.markdownContent }
                .collect { current ->
                    if (current == null) {
                        parseJob?.cancel()
                        _parsedMap.value = null
                    } else if (_parsedMap.value?.first != current.id) {
                        parseBriefingAsync(current)
                    }
                }
        }
    }

    fun checkDailyBriefingReset() {
        viewModelScope.launch {
            val purged = repository.purgeExpiredBriefings()
            if (purged > 0) {
                parseJob?.cancel()
                _selectedId.value = null
                _parsedMap.value = null
            }
        }
    }

    fun clearAllBriefings() {
        viewModelScope.launch {
            repository.clearAllBriefings()
            parseJob?.cancel()
            _selectedId.value = null
            _parsedMap.value = null
            _statusMessage.value = "已清空简报"
        }
    }

    private fun parseBriefingAsync(briefing: DailyBriefingEntity) {
        parseJob?.cancel()
        parseJob = viewModelScope.launch {
            val ids = withContext(Dispatchers.Default) {
                BriefingCitationParser.extractReferencedIds(briefing.markdownContent)
            }
            val sourceMap = repository.getArticleSourceMap(ids)
            val parsed = withContext(Dispatchers.Default) {
                BriefingCitationParser.parse(briefing.markdownContent, sourceMap)
            }
            _parsedMap.value = briefing.id to parsed
        }
    }

    fun selectTimeRange(range: BriefingTimeRange) {
        _timeRange.value = range
    }

    fun selectBriefing(briefingId: Long) {
        _selectedId.value = briefingId
    }

    fun selectPreviousBriefing() {
        val list = uiState.value.briefings
        val idx = list.indexOfFirst { it.id == uiState.value.selectedBriefing?.id }
        if (idx >= 0 && idx + 1 < list.size) {
            _selectedId.value = list[idx + 1].id
        }
    }

    fun selectNextBriefing() {
        val list = uiState.value.briefings
        val idx = list.indexOfFirst { it.id == uiState.value.selectedBriefing?.id }
        if (idx > 0) {
            _selectedId.value = list[idx - 1].id
        }
    }

    fun generateBriefing() {
        if (_isGenerating.value) return
        viewModelScope.launch {
            _isGenerating.value = true
            _errorMessage.value = null
            _statusMessage.value = null
            try {
                val created = repository.generateDailyBriefing(_timeRange.value)
                _selectedId.value = created.id
                parseBriefingAsync(created)
                _statusMessage.value = "今日简报已生成并归档"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _errorMessage.value = e.message ?: "生成简报失败"
            } finally {
                _isGenerating.value = false
            }
        }
    }

    fun clearFeedback() {
        _statusMessage.value = null
        _errorMessage.value = null
    }
}
