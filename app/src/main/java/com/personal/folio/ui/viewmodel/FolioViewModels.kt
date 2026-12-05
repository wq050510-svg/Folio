package com.personal.folio.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.personal.folio.data.ai.BriefingCitationParser
import com.personal.folio.data.ai.TranslationStreamState
import com.personal.folio.data.local.dao.ArticleWithFeedRow
import com.personal.folio.data.local.dao.FeedArticleRow
import com.personal.folio.data.local.dao.FeedWithUnreadCountRow
import com.personal.folio.data.local.entity.AiProviderEntity
import com.personal.folio.data.local.entity.CategoryEntity
import com.personal.folio.data.local.entity.DailyBriefingEntity
import com.personal.folio.data.repository.FolioRepository
import com.personal.folio.domain.model.ArticleSummary
import com.personal.folio.domain.model.BriefingTimeRange
import com.personal.folio.domain.model.DiscoveredFeed
import com.personal.folio.domain.model.ParsedBriefing
import com.personal.folio.domain.model.PromptConfig
import com.personal.folio.domain.model.ProxySettings
import com.personal.folio.domain.model.ReadingMode
import com.personal.folio.domain.model.ThemeMode
import com.personal.folio.domain.model.TokenUsageSummary
import com.personal.folio.domain.model.TranslatedParagraph
import com.personal.folio.domain.model.UserPreferences
import com.personal.folio.worker.WorkScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import javax.inject.Inject

// ======================== App Root Preferences ========================

@HiltViewModel
class AppViewModel @Inject constructor(
    repository: FolioRepository
) : ViewModel() {
    val preferences: StateFlow<UserPreferences> = repository.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UserPreferences())
}

// ======================== Tab 1: Briefing ========================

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

    private val _selectedId = MutableStateFlow<Long?>(null)
    private val _timeRange = MutableStateFlow(BriefingTimeRange.LAST_24H)
    private val _isGenerating = MutableStateFlow(false)
    private val _statusMessage = MutableStateFlow<String?>(null)
    private val _errorMessage = MutableStateFlow<String?>(null)
    private val _parsedMap = MutableStateFlow<Pair<Long, ParsedBriefing>?>(null)

    private val _uiState = MutableStateFlow(BriefingUiState())
    val uiState: StateFlow<BriefingUiState> = _uiState.asStateFlow()

    init {
        checkDailyBriefingReset()
        viewModelScope.launch {
            combine(
                repository.briefingsFlow,
                _selectedId,
                _timeRange,
                _isGenerating,
                _statusMessage
            ) { list, selectedId, range, generating, status ->
                val current = list.firstOrNull { it.id == selectedId } ?: list.firstOrNull()
                BriefingUiState(
                    briefings = list,
                    selectedBriefing = current,
                    parsedBriefing = _parsedMap.value?.takeIf { it.first == current?.id }?.second,
                    selectedTimeRange = range,
                    isGenerating = generating,
                    statusMessage = status,
                    errorMessage = _errorMessage.value
                )
            }.collect { state ->
                _uiState.value = state
                val current = state.selectedBriefing
                if (current != null && _parsedMap.value?.first != current.id) {
                    parseBriefingAsync(current)
                }
            }
        }
    }

    fun checkDailyBriefingReset() {
        viewModelScope.launch {
            val purged = repository.purgeExpiredBriefings()
            if (purged > 0) {
                _selectedId.value = null
                _parsedMap.value = null
            }
        }
    }

    fun clearAllBriefings() {
        viewModelScope.launch {
            repository.clearAllBriefings()
            _selectedId.value = null
            _parsedMap.value = null
            _statusMessage.value = "已清空简报"
        }
    }

    private fun parseBriefingAsync(briefing: DailyBriefingEntity) {
        viewModelScope.launch {
            val ids = BriefingCitationParser.extractReferencedIds(briefing.markdownContent)
            val sourceMap = repository.getArticleSourceMap(ids)
            val parsed = BriefingCitationParser.parse(briefing.markdownContent, sourceMap)
            _parsedMap.value = briefing.id to parsed
            _uiState.update {
                if (it.selectedBriefing?.id == briefing.id) it.copy(parsedBriefing = parsed) else it
            }
        }
    }

    fun selectTimeRange(range: BriefingTimeRange) {
        _timeRange.value = range
    }

    fun selectBriefing(briefingId: Long) {
        _selectedId.value = briefingId
    }

    fun selectPreviousBriefing() {
        val list = _uiState.value.briefings
        val idx = list.indexOfFirst { it.id == _uiState.value.selectedBriefing?.id }
        if (idx >= 0 && idx + 1 < list.size) {
            _selectedId.value = list[idx + 1].id
        }
    }

    fun selectNextBriefing() {
        val list = _uiState.value.briefings
        val idx = list.indexOfFirst { it.id == _uiState.value.selectedBriefing?.id }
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
            } catch (e: Exception) {
                _errorMessage.value = e.message ?: "生成简报失败"
                _uiState.update { it.copy(errorMessage = _errorMessage.value) }
            } finally {
                _isGenerating.value = false
            }
        }
    }

    fun clearFeedback() {
        _statusMessage.value = null
        _errorMessage.value = null
        _uiState.update { it.copy(statusMessage = null, errorMessage = null) }
    }
}

// ======================== Tab 2: Feed ========================

sealed class FeedFilter {
    data object All : FeedFilter()
    data object Starred : FeedFilter()
    data class Category(val categoryId: Long, val name: String) : FeedFilter()
    data class Source(val feedId: Long, val title: String) : FeedFilter()
}

data class FeedQueryState(
    val filter: FeedFilter = FeedFilter.All,
    val unreadOnly: Boolean = false,
    val scrollResetVersion: Long = 0L
) {
    fun withFilter(newFilter: FeedFilter): FeedQueryState =
        if (filter == newFilter) this
        else copy(filter = newFilter, scrollResetVersion = scrollResetVersion + 1L)

    fun withToggledUnreadOnly(): FeedQueryState =
        copy(unreadOnly = !unreadOnly, scrollResetVersion = scrollResetVersion + 1L)
}

class FeedScrollResetTracker(initialConsumedVersion: Long = 0L) {
    var consumedVersion: Long = initialConsumedVersion
        private set

    fun shouldScrollToTop(version: Long): Boolean = version > consumedVersion

    fun markConsumed(version: Long) {
        if (version > consumedVersion) {
            consumedVersion = version
        }
    }
}

data class FeedFeedback(
    val id: Long = System.nanoTime(),
    val message: String,
    val undoMarkReadIds: List<Long> = emptyList()
)

data class FeedUiState(
    val categories: List<CategoryEntity> = emptyList(),
    val feeds: List<FeedWithUnreadCountRow> = emptyList(),
    val articles: List<FeedArticleRow> = emptyList(),
    val unreadCount: Int = 0,
    val filter: FeedFilter = FeedFilter.All,
    val unreadOnly: Boolean = false,
    val scrollResetVersion: Long = 0L,
    val isRefreshing: Boolean = false,
    val isAddingFeed: Boolean = false,
    val isTranslatingTitles: Boolean = false,
    val feedback: FeedFeedback? = null
)

@HiltViewModel
class FeedViewModel @Inject constructor(
    private val repository: FolioRepository
) : ViewModel() {

    private data class FeedStatusFlags(
        val isRefreshing: Boolean,
        val isAddingFeed: Boolean,
        val isTranslatingTitles: Boolean,
        val feedback: FeedFeedback?
    )

    private val _queryState = MutableStateFlow(FeedQueryState())
    private val scrollResetTracker = FeedScrollResetTracker()
    private val _isRefreshing = MutableStateFlow(false)
    private val _isAddingFeed = MutableStateFlow(false)
    private val _isTranslatingTitles = MutableStateFlow(false)
    private val _feedback = MutableStateFlow<FeedFeedback?>(null)

    val uiState: StateFlow<FeedUiState> = combine(
        combine(repository.categoriesFlow, repository.feedsWithUnreadFlow) { c, fs -> c to fs },
        repository.feedArticlesFlow,
        _queryState,
        combine(_isRefreshing, _isAddingFeed, _isTranslatingTitles, _feedback) { r, a, t, f ->
            FeedStatusFlags(r, a, t, f)
        }
    ) { (categories, feeds), allArticles, query, status ->
        val filtered = allArticles.filter { row ->
            val matchFilter = when (val filter = query.filter) {
                is FeedFilter.All -> true
                is FeedFilter.Starred -> row.isStarred
                is FeedFilter.Category -> row.categoryId == filter.categoryId
                is FeedFilter.Source -> row.feedId == filter.feedId
            }
            val matchUnread = !query.unreadOnly || !row.isRead
            matchFilter && matchUnread
        }
        val unreadInView = if (query.unreadOnly) filtered.size else filtered.count { !it.isRead }
        FeedUiState(
            categories = categories,
            feeds = feeds,
            articles = filtered,
            unreadCount = unreadInView,
            filter = query.filter,
            unreadOnly = query.unreadOnly,
            scrollResetVersion = query.scrollResetVersion,
            isRefreshing = status.isRefreshing,
            isAddingFeed = status.isAddingFeed,
            isTranslatingTitles = status.isTranslatingTitles,
            feedback = status.feedback
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FeedUiState())

    fun setFilter(filter: FeedFilter) {
        _queryState.update { it.withFilter(filter) }
    }

    fun toggleUnreadOnly() {
        _queryState.update { it.withToggledUnreadOnly() }
    }

    fun hasPendingScrollReset(version: Long): Boolean =
        scrollResetTracker.shouldScrollToTop(version)

    fun markScrollResetConsumed(version: Long) {
        scrollResetTracker.markConsumed(version)
    }

    fun refreshFeeds() {
        if (_isRefreshing.value) return
        viewModelScope.launch {
            _isRefreshing.value = true
            try {
                val res = when (val f = _queryState.value.filter) {
                    is FeedFilter.Category -> repository.syncCategoryFeeds(f.categoryId)
                    is FeedFilter.Source -> repository.syncSingleFeed(f.feedId)
                    else -> repository.syncAllFeeds()
                }
                val message = when {
                    res.syncedFeeds == 0 && res.failedFeeds.isEmpty() -> "暂无订阅源，请先添加订阅源"
                    res.failedFeeds.isNotEmpty() -> "更新完成：新增 ${res.newArticles} 篇，${res.failedFeeds.size} 个信源暂不可达"
                    else -> "更新完成：新增 ${res.newArticles} 篇（跳过未变更 ${res.skippedNotModified} 源）"
                }
                _feedback.value = FeedFeedback(message = message)
            } catch (e: Exception) {
                _feedback.value = FeedFeedback(message = e.message ?: "刷新失败")
            } finally {
                _isRefreshing.value = false
            }
        }
    }

    fun addFeedQuick(url: String, onSuccess: () -> Unit = {}) {
        if (_isAddingFeed.value) return
        viewModelScope.launch {
            _isAddingFeed.value = true
            try {
                val saved = repository.addFeedByUrl(inputUrl = url, runAutoClassify = true)
                _feedback.value = FeedFeedback(message = "已订阅并拉取：${saved.title}")
                onSuccess()
            } catch (e: Exception) {
                _feedback.value = FeedFeedback(message = e.message ?: "添加订阅源失败")
            } finally {
                _isAddingFeed.value = false
            }
        }
    }

    fun translateCurrentTitles() {
        if (_isTranslatingTitles.value) return
        viewModelScope.launch {
            _isTranslatingTitles.value = true
            try {
                val currentList = uiState.value.articles
                val count = repository.translateFeedTitlesBatch(currentList)
                _feedback.value = FeedFeedback(
                    message = if (count > 0) {
                        "已翻译 $count 条外文标题（中文标题自动跳过）"
                    } else {
                        "当前列表前 20 篇无需翻译"
                    }
                )
            } catch (e: Exception) {
                _feedback.value = FeedFeedback(message = e.message ?: "标题翻译失败")
            } finally {
                _isTranslatingTitles.value = false
            }
        }
    }

    fun markAllRead() {
        viewModelScope.launch {
            val markedIds = when (val f = _queryState.value.filter) {
                is FeedFilter.Category -> repository.markAllReadReturningIds(categoryId = f.categoryId)
                is FeedFilter.Source -> repository.markAllReadReturningIds(feedId = f.feedId)
                is FeedFilter.Starred -> repository.markAllReadReturningIds(starredOnly = true)
                is FeedFilter.All -> repository.markAllReadReturningIds()
            }
            _feedback.value = if (markedIds.isEmpty()) {
                FeedFeedback(message = "当前栏目没有未读文章")
            } else {
                FeedFeedback(
                    message = "已将 ${markedIds.size} 篇标为已读",
                    undoMarkReadIds = markedIds
                )
            }
        }
    }

    fun undoMarkAllRead(ids: List<Long>) {
        if (ids.isEmpty()) return
        viewModelScope.launch {
            repository.restoreArticlesUnread(ids)
            _feedback.value = FeedFeedback(message = "已撤销，恢复 ${ids.size} 篇未读")
        }
    }

    fun toggleRead(articleId: Long, currentIsRead: Boolean) {
        viewModelScope.launch { repository.setArticleRead(articleId, !currentIsRead) }
    }

    fun toggleStar(articleId: Long, currentIsStarred: Boolean) {
        viewModelScope.launch { repository.setArticleStarred(articleId, !currentIsStarred) }
    }

    fun clearFeedback() {
        _feedback.value = null
    }
}

// ======================== Tab 3: Sources ========================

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
            val res = repository.syncSingleFeed(feedId)
            _feedback.value = if (res.failedFeeds.isNotEmpty()) {
                "刷新失败：${res.failedFeeds.first().second}"
            } else {
                "刷新完成：新增 ${res.newArticles} 篇"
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
            runCatching { repository.createCategory(name) }
                .onSuccess { _feedback.value = "已新建分类：$name" }
                .onFailure { _feedback.value = it.message ?: "新建分类失败" }
        }
    }

    fun renameCategory(category: CategoryEntity, newName: String) {
        viewModelScope.launch {
            runCatching { repository.renameCategory(category, newName) }
                .onSuccess { _feedback.value = "分类已重命名为：$newName" }
                .onFailure { _feedback.value = it.message ?: "重命名失败" }
        }
    }

    fun deleteCategory(category: CategoryEntity) {
        viewModelScope.launch {
            repository.deleteCategory(category)
            _feedback.value = "已删除分类：${category.name}"
        }
    }

    fun classifyAllWithAi() {
        if (_isClassifyingAll.value) return
        viewModelScope.launch {
            _isClassifyingAll.value = true
            try {
                val count = repository.classifyAllFeedsWithAi()
                _feedback.value = "AI 分类整理完成，已更新 $count 个订阅源"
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

// ======================== Article Detail ========================

data class ArticleDetailUiState(
    val articleRow: ArticleWithFeedRow? = null,
    val originalParagraphs: List<String> = emptyList(),
    val readingMode: ReadingMode = ReadingMode.ORIGINAL,
    val translatedParagraphs: List<TranslatedParagraph> = emptyList(),
    val isTranslating: Boolean = false,
    val summary: ArticleSummary? = null,
    val isSummaryExpanded: Boolean = false,
    val isSummarizing: Boolean = false,
    val isExtractingFullText: Boolean = false,
    val isWebViewMode: Boolean = false,
    val feedbackMessage: String? = null
)

@HiltViewModel
class ArticleDetailViewModel @Inject constructor(
    private val repository: FolioRepository,
    private val json: Json
) : ViewModel() {

    private val _uiState = MutableStateFlow(ArticleDetailUiState())
    val uiState: StateFlow<ArticleDetailUiState> = _uiState.asStateFlow()

    private var loadedArticleId: Long = -1L
    private var observeJob: Job? = null
    private var translationJob: Job? = null
    private var didAutoExtract = false

    fun loadArticle(articleId: Long) {
        if (loadedArticleId == articleId) return
        loadedArticleId = articleId
        didAutoExtract = false
        observeJob?.cancel()
        translationJob?.cancel()

        // Mark as read automatically when opening — STRICTLY ZERO AI CALLS!
        viewModelScope.launch {
            repository.setArticleRead(articleId, true)
        }

        observeJob = viewModelScope.launch {
            repository.observeArticleWithFeed(articleId).collect { row ->
                if (row == null) return@collect
                val content = row.article.fullTextContent?.takeIf { it.isNotBlank() } ?: row.article.rawContent
                val rawParas = repository.extractParagraphs(content)
                val paragraphs = if (rawParas.firstOrNull()?.removePrefix("## ")?.trim()
                        ?.equals(row.article.title.trim(), ignoreCase = true) == true
                ) {
                    rawParas.drop(1)
                } else {
                    rawParas
                }
                val cachedTranslation = row.article.translatedParagraphsJson?.let { raw ->
                    runCatching { json.decodeFromString<List<TranslatedParagraph>>(raw) }.getOrNull()
                }
                val cachedSummary = row.article.aiSummaryJson?.let { raw ->
                    runCatching { json.decodeFromString<ArticleSummary>(raw) }.getOrNull()
                }

                _uiState.update { prev ->
                    prev.copy(
                        articleRow = row,
                        originalParagraphs = paragraphs,
                        translatedParagraphs = if (prev.isTranslating) prev.translatedParagraphs else (cachedTranslation ?: prev.translatedParagraphs),
                        summary = cachedSummary ?: prev.summary
                    )
                }

                // Auto-fetch full text when feed enables it OR when RSS only provided a truncated teaser
                // (Pure HTTP + Readability4J extraction, strictly 0 AI calls!)
                if (!didAutoExtract && row.article.fullTextContent.isNullOrBlank()) {
                    val shouldAuto = row.feedAutoFetchFullText ||
                        repository.isLikelyTruncatedTeaser(row.article.rawContent)
                    if (shouldAuto) {
                        didAutoExtract = true
                        extractFullText(silentOnError = true)
                    }
                }
            }
        }
    }

    fun selectReadingMode(mode: ReadingMode) {
        _uiState.update { it.copy(readingMode = mode, isWebViewMode = false) }
        if (mode == ReadingMode.BILINGUAL || mode == ReadingMode.CHINESE_ONLY) {
            triggerTranslation(forceRegenerate = false)
        }
    }

    fun retranslateArticle() {
        if (_uiState.value.readingMode == ReadingMode.ORIGINAL) {
            _uiState.update { it.copy(readingMode = ReadingMode.BILINGUAL) }
        }
        triggerTranslation(forceRegenerate = true)
    }

    private fun triggerTranslation(forceRegenerate: Boolean) {
        val articleId = loadedArticleId
        if (articleId <= 0L) return
        translationJob?.cancel()
        translationJob = viewModelScope.launch {
            repository.translateArticleStreaming(articleId, forceRegenerate).collect { state ->
                when (state) {
                    is TranslationStreamState.Loading -> {
                        _uiState.update {
                            it.copy(
                                isTranslating = true,
                                translatedParagraphs = state.paragraphs
                            )
                        }
                    }
                    is TranslationStreamState.Streaming -> {
                        _uiState.update {
                            it.copy(
                                isTranslating = true,
                                translatedParagraphs = state.paragraphs
                            )
                        }
                    }
                    is TranslationStreamState.Completed -> {
                        _uiState.update {
                            it.copy(
                                isTranslating = false,
                                translatedParagraphs = state.paragraphs,
                                feedbackMessage = if (state.fromCache) null else "全文翻译完成并已本地缓存"
                            )
                        }
                    }
                    is TranslationStreamState.Error -> {
                        _uiState.update {
                            it.copy(
                                isTranslating = false,
                                feedbackMessage = state.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun toggleOrGenerateSummary(forceRegenerate: Boolean = false) {
        val current = _uiState.value
        if (!forceRegenerate && current.summary != null) {
            _uiState.update { it.copy(isSummaryExpanded = !it.isSummaryExpanded) }
            return
        }
        if (current.isSummarizing || loadedArticleId <= 0L) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSummarizing = true, isSummaryExpanded = true) }
            try {
                val (summary, fromCache) = repository.summarizeArticle(loadedArticleId, forceRegenerate)
                _uiState.update {
                    it.copy(
                        summary = summary,
                        isSummaryExpanded = true,
                        isSummarizing = false,
                        feedbackMessage = if (fromCache) null else "AI 速览已生成并缓存"
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isSummarizing = false,
                        feedbackMessage = e.message ?: "生成 AI 速览失败"
                    )
                }
            }
        }
    }

    fun extractFullText(silentOnError: Boolean = false) {
        if (_uiState.value.isExtractingFullText || loadedArticleId <= 0L) return
        viewModelScope.launch {
            _uiState.update { it.copy(isExtractingFullText = true) }
            try {
                repository.extractAndCacheFullText(loadedArticleId)
                _uiState.update {
                    it.copy(
                        isExtractingFullText = false,
                        isWebViewMode = false,
                        feedbackMessage = if (silentOnError) null else "正文全文已提取并缓存"
                    )
                }
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        isExtractingFullText = false,
                        feedbackMessage = if (silentOnError) null else (e.message ?: "全文抽取失败，可切换网页模式查看")
                    )
                }
            }
        }
    }

    fun toggleWebViewMode() {
        _uiState.update { it.copy(isWebViewMode = !it.isWebViewMode) }
    }

    fun syncWebViewCookies(currentUrl: String?) {
        val url = currentUrl?.takeIf { it.isNotBlank() } ?: _uiState.value.articleRow?.article?.url ?: return
        val synced = repository.syncWebViewCookies(url)
        _uiState.update {
            it.copy(
                feedbackMessage = if (synced > 0) {
                    "已同步 $synced 条网页 Cookie 供后续抓取复用"
                } else {
                    "已执行 Cookie 同步（当前站点暂无登录 Cookie）"
                }
            )
        }
    }

    fun toggleStar() {
        val row = _uiState.value.articleRow ?: return
        viewModelScope.launch {
            repository.setArticleStarred(row.article.id, !row.article.isStarred)
        }
    }

    fun toggleRead() {
        val row = _uiState.value.articleRow ?: return
        viewModelScope.launch {
            repository.setArticleRead(row.article.id, !row.article.isRead)
        }
    }

    fun clearFeedback() {
        _uiState.update { it.copy(feedbackMessage = null) }
    }
}

// ======================== Tab 4: Settings ========================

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

    private val _fetchedModels = MutableStateFlow<List<String>>(emptyList())
    private val _isTesting = MutableStateFlow(false)
    private val _isFetchingModels = MutableStateFlow(false)
    private val _feedback = MutableStateFlow<String?>(null)

    val uiState: StateFlow<SettingsUiState> = combine(
        repository.preferencesFlow,
        repository.aiProvidersFlow,
        repository.tokenUsageSummaryFlow,
        combine(_fetchedModels, _isTesting, _isFetchingModels, _feedback) { m, t, fm, fb ->
            listOf(m, t, fm, fb)
        }
    ) { prefs, providers, tokenSummary, extra ->
        @Suppress("UNCHECKED_CAST")
        SettingsUiState(
            preferences = prefs,
            providers = providers,
            tokenSummary = tokenSummary,
            fetchedModels = extra[0] as List<String>,
            isTestingProvider = extra[1] as Boolean,
            isFetchingModels = extra[2] as Boolean,
            feedbackMessage = extra[3] as String?
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            repository.setFollowSystemDarkMode(false)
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
            } catch (e: Exception) {
                _feedback.value = "恢复失败：${e.message}"
            }
        }
    }

    fun clearFeedback() {
        _feedback.value = null
    }
}
