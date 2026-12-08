package com.personal.folio.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.personal.folio.data.local.entity.AiProviderEntity
import com.personal.folio.data.repository.FolioRepository
import com.personal.folio.domain.model.PromptConfig
import com.personal.folio.domain.model.ProxySettings
import com.personal.folio.domain.model.ThemeMode
import com.personal.folio.domain.model.TokenUsageSummary
import com.personal.folio.domain.model.UserPreferences
import com.personal.folio.worker.WorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SettingsUiState(
    val preferences: UserPreferences = UserPreferences(),
    val providers: List<AiProviderEntity> = emptyList(),
    val tokenSummary: TokenUsageSummary = TokenUsageSummary(),
    val fetchedModels: List<String> = emptyList(),
    val isTestingProvider: Boolean = false,
    val isFetchingModels: Boolean = false,
    val feedbackMessage: String? = null
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: FolioRepository,
    private val workScheduler: WorkScheduler
) : ViewModel() {

    private data class SettingsStatusFlags(
        val fetchedModels: List<String>,
        val isTestingProvider: Boolean,
        val isFetchingModels: Boolean,
        val feedbackMessage: String?
    )

    private val _fetchedModels = MutableStateFlow<List<String>>(emptyList())
    private val _isTesting = MutableStateFlow(false)
    private val _isFetchingModels = MutableStateFlow(false)
    private val _feedback = MutableStateFlow<String?>(null)

    val uiState: StateFlow<SettingsUiState> = combine(
        repository.preferencesFlow,
        repository.aiProvidersFlow,
        repository.tokenUsageSummaryFlow,
        combine(_fetchedModels, _isTesting, _isFetchingModels, _feedback) { models, testing, fetching, feedback ->
            SettingsStatusFlags(models, testing, fetching, feedback)
        }
    ) { prefs, providers, tokenSummary, status ->
        SettingsUiState(
            preferences = prefs,
            providers = providers,
            tokenSummary = tokenSummary,
            fetchedModels = status.fetchedModels,
            isTestingProvider = status.isTestingProvider,
            isFetchingModels = status.isFetchingModels,
            feedbackMessage = status.feedbackMessage
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            repository.setThemeMode(mode)
        }
    }

    fun setFollowSystemDarkMode(enabled: Boolean) {
        viewModelScope.launch { repository.setFollowSystemDarkMode(enabled) }
    }

    fun setDarkThemeChoice(mode: ThemeMode) {
        viewModelScope.launch { repository.setDarkThemeChoice(mode) }
    }

    fun setFontSizeSp(sizeSp: Float) {
        viewModelScope.launch { repository.setFontSizeSp(sizeSp) }
    }

    fun updateProxySettings(settings: ProxySettings) {
        viewModelScope.launch {
            repository.updateProxySettings(settings)
            _feedback.value = "代理配置已保存并立即生效"
        }
    }

    fun saveProvider(provider: AiProviderEntity) {
        viewModelScope.launch {
            repository.saveAiProvider(provider)
            _feedback.value = "已保存 AI 服务商：${provider.name}"
        }
    }

    fun setDefaultProvider(id: Long) {
        viewModelScope.launch {
            repository.setDefaultAiProvider(id)
            _feedback.value = "已切换默认 AI 服务商"
        }
    }

    fun deleteProvider(provider: AiProviderEntity) {
        viewModelScope.launch {
            repository.deleteAiProvider(provider)
            _feedback.value = "已删除服务商：${provider.name}"
        }
    }

    fun testConnection(baseUrl: String, apiKey: String, modelId: String) {
        if (_isTesting.value) return
        viewModelScope.launch {
            _isTesting.value = true
            try {
                val msg = repository.testAiProviderConnection(baseUrl, apiKey, modelId)
                _feedback.value = msg
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _feedback.value = e.message ?: "连接测试失败"
            } finally {
                _isTesting.value = false
            }
        }
    }

    fun fetchModels(baseUrl: String, apiKey: String) {
        if (_isFetchingModels.value) return
        viewModelScope.launch {
            _isFetchingModels.value = true
            try {
                val models = repository.fetchProviderModels(baseUrl, apiKey)
                _fetchedModels.value = models
                _feedback.value = if (models.isNotEmpty()) {
                    "已拉取 ${models.size} 个可用模型"
                } else {
                    "接口未返回模型列表"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _feedback.value = e.message ?: "拉取模型失败"
            } finally {
                _isFetchingModels.value = false
            }
        }
    }

    fun clearFetchedModels() {
        _fetchedModels.value = emptyList()
    }

    fun updatePrompts(config: PromptConfig) {
        viewModelScope.launch {
            repository.updatePrompts(config)
            _feedback.value = "System Prompt 已保存"
        }
    }

    fun resetPrompts() {
        viewModelScope.launch {
            repository.resetPromptsToDefault()
            _feedback.value = "已恢复默认中文纸媒 System Prompt"
        }
    }

    fun updateAutoRefresh(enabled: Boolean, intervalHours: Int) {
        viewModelScope.launch {
            repository.updateAutoRefresh(enabled, intervalHours)
            workScheduler.scheduleFeedRefresh(enabled, intervalHours)
            _feedback.value = if (enabled) "已开启定时后台刷新（每 ${intervalHours}h）" else "已关闭后台定时刷新"
        }
    }

    fun updateDailyBriefingSchedule(enabled: Boolean, hour: Int, minute: Int) {
        viewModelScope.launch {
            repository.updateDailyBriefingSchedule(enabled, hour, minute)
            workScheduler.scheduleDailyBriefing(enabled, hour, minute)
            val hhmm = "%02d:%02d".format(hour, minute)
            _feedback.value = if (enabled) "已开启每日 $hhmm 自动生成简报" else "已关闭每日定时简报"
        }
    }

    suspend fun exportOpml(): String = repository.exportOpml()

    suspend fun exportBackupJson(): String = repository.exportFullBackupJson()

    fun restoreBackupJson(jsonStr: String) {
        viewModelScope.launch {
            try {
                repository.restoreFromBackupJson(jsonStr)
                _feedback.value = "本地 JSON 备份已完整恢复"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _feedback.value = "恢复失败：${e.message}"
            }
        }
    }

    fun clearFeedback() {
        _feedback.value = null
    }
}
