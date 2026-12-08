package com.personal.folio.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.personal.folio.data.local.dao.FeedWithUnreadCountRow
import com.personal.folio.data.local.entity.CategoryEntity
import com.personal.folio.data.repository.FolioRepository
import com.personal.folio.domain.model.DiscoveredFeed
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SourcesUiState(
    val categories: List<CategoryEntity> = emptyList(),
    val feeds: List<FeedWithUnreadCountRow> = emptyList(),
    val isAdding: Boolean = false,
    val isClassifyingAll: Boolean = false,
    val discoveredCandidates: List<DiscoveredFeed> = emptyList(),
    val feedbackMessage: String? = null
)

@HiltViewModel
class SourcesViewModel @Inject constructor(
    private val repository: FolioRepository
) : ViewModel() {

    private val _isAdding = MutableStateFlow(false)
    private val _isClassifyingAll = MutableStateFlow(false)
    private val _candidates = MutableStateFlow<List<DiscoveredFeed>>(emptyList())
    private val _feedback = MutableStateFlow<String?>(null)

    val uiState: StateFlow<SourcesUiState> = combine(
        repository.categoriesFlow,
        repository.feedsWithUnreadFlow,
        _isAdding,
        _isClassifyingAll,
        combine(_candidates, _feedback) { c, f -> c to f }
    ) { categories, feeds, isAdding, isClassifying, extra ->
        SourcesUiState(
            categories = categories,
            feeds = feeds,
            isAdding = isAdding,
            isClassifyingAll = isClassifying,
            discoveredCandidates = extra.first,
            feedbackMessage = extra.second
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SourcesUiState())

    fun addFeed(url: String, manualCategoryId: Long? = null, onSuccess: () -> Unit = {}) {
        if (_isAdding.value) return
        viewModelScope.launch {
            _isAdding.value = true
            try {
                val saved = repository.addFeedByUrl(
                    inputUrl = url,
                    manualCategoryId = manualCategoryId,
                    runAutoClassify = manualCategoryId == null
                )
                _feedback.value = "已添加订阅源：${saved.title}"
                onSuccess()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _feedback.value = e.message ?: "添加订阅源失败"
            } finally {
                _isAdding.value = false
            }
        }
    }

    fun probeHomepage(url: String) {
        if (_isAdding.value) return
        viewModelScope.launch {
            _isAdding.value = true
            try {
                val found = repository.discoverFeeds(url)
                _candidates.value = found
                _feedback.value = "探测到 ${found.size} 个可用订阅源"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _feedback.value = e.message ?: "主页探测失败"
            } finally {
                _isAdding.value = false
            }
        }
    }

    fun clearCandidates() {
        _candidates.value = emptyList()
    }

    fun syncSingleFeed(feedId: Long) {
        viewModelScope.launch {
            try {
                val res = repository.syncSingleFeed(feedId)
                _feedback.value = if (res.failedFeeds.isNotEmpty()) {
                    "刷新失败：${res.failedFeeds.first().second}"
                } else {
                    "刷新完成：新增 ${res.newArticles} 篇"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _feedback.value = e.message ?: "刷新失败"
            }
        }
    }

    fun updateFeedCategory(feedId: Long, categoryId: Long) {
        viewModelScope.launch {
            repository.updateFeedCategory(feedId, categoryId)
            _feedback.value = "已调整订阅源分类"
        }
    }

    fun toggleAutoFetchFullText(feedId: Long, enabled: Boolean) {
        viewModelScope.launch {
            repository.updateFeedAutoFetchFullText(feedId, enabled)
        }
    }

    fun deleteFeed(feedId: Long) {
        viewModelScope.launch {
            repository.deleteFeed(feedId)
            _feedback.value = "已删除订阅源"
        }
    }

    fun createCategory(name: String) {
        viewModelScope.launch {
            try {
                repository.createCategory(name)
                _feedback.value = "已新建分类：${name.trim()}"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _feedback.value = e.message ?: "新建分类失败"
            }
        }
    }

    fun renameCategory(category: CategoryEntity, newName: String) {
        viewModelScope.launch {
            try {
                repository.renameCategory(category, newName)
                _feedback.value = "分类已重命名为：${newName.trim()}"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _feedback.value = e.message ?: "重命名失败"
            }
        }
    }

    fun deleteCategory(category: CategoryEntity) {
        viewModelScope.launch {
            try {
                repository.deleteCategory(category)
                _feedback.value = "已删除分类：${category.name}"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _feedback.value = e.message ?: "删除分类失败"
            }
        }
    }

    fun classifyAllWithAi() {
        if (_isClassifyingAll.value) return
        viewModelScope.launch {
            _isClassifyingAll.value = true
            try {
                val res = repository.classifyAllFeedsWithAi()
                _feedback.value = if (res.failedCount > 0) {
                    "AI 分类整理完成：已更新 ${res.updatedCount} 个订阅源，${res.failedCount} 个因网络异常跳过（已保留原分类）"
                } else {
                    "AI 分类整理完成，已更新 ${res.updatedCount} 个订阅源"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _feedback.value = e.message ?: "AI 分类失败"
            } finally {
                _isClassifyingAll.value = false
            }
        }
    }

    fun importOpmlXml(xml: String) {
        viewModelScope.launch {
            try {
                val count = repository.importOpml(xml)
                _feedback.value = "OPML 导入完成：新增 $count 个订阅源"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _feedback.value = e.message ?: "OPML 解析失败"
            }
        }
    }

    suspend fun exportOpmlXml(): String = repository.exportOpml()

    fun clearFeedback() {
        _feedback.value = null
    }
}
