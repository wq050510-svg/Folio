package com.personal.folio.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.personal.folio.data.ai.TranslationStreamState
import com.personal.folio.data.local.dao.ArticleWithFeedRow
import com.personal.folio.data.repository.FolioRepository
import com.personal.folio.domain.model.ArticleSummary
import com.personal.folio.domain.model.ReadingMode
import com.personal.folio.domain.model.TranslatedParagraph
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import javax.inject.Inject

data class ArticleDetailUiState(
    val articleRow: ArticleWithFeedRow? = null,
    val isLoading: Boolean = true,
    val isNotFound: Boolean = false,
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

    private data class ParsedArticleData(
        val paragraphs: List<String>,
        val cachedTranslation: List<TranslatedParagraph>?,
        val cachedSummary: ArticleSummary?,
        val shouldAutoExtract: Boolean
    )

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
        _uiState.value = ArticleDetailUiState(isLoading = true, isNotFound = false)

        // Mark as read automatically when opening — STRICTLY ZERO AI CALLS!
        viewModelScope.launch {
            repository.setArticleRead(articleId, true)
        }

        observeJob = viewModelScope.launch {
            repository.observeArticleWithFeed(articleId).collectLatest { row ->
                if (row == null) {
                    _uiState.update {
                        it.copy(
                            articleRow = null,
                            isLoading = false,
                            isNotFound = true
                        )
                    }
                    return@collectLatest
                }

                val parsed = withContext(Dispatchers.Default) {
                    val content = row.article.fullTextContent?.takeIf { it.isNotBlank() } ?: row.article.rawContent
                    val paragraphs = repository.extractCleanArticleParagraphs(content, row.article.title)
                    val cachedTranslation = row.article.translatedParagraphsJson?.let { raw ->
                        runCatching { json.decodeFromString<List<TranslatedParagraph>>(raw) }.getOrNull()
                    }
                    val cachedSummary = row.article.aiSummaryJson?.let { raw ->
                        runCatching { json.decodeFromString<ArticleSummary>(raw) }.getOrNull()
                    }
                    val shouldAuto = !didAutoExtract &&
                        row.article.fullTextContent.isNullOrBlank() &&
                        (row.feedAutoFetchFullText || repository.isLikelyTruncatedTeaser(row.article.rawContent))
                    ParsedArticleData(
                        paragraphs = paragraphs,
                        cachedTranslation = cachedTranslation,
                        cachedSummary = cachedSummary,
                        shouldAutoExtract = shouldAuto
                    )
                }

                _uiState.update { prev ->
                    prev.copy(
                        articleRow = row,
                        isLoading = false,
                        isNotFound = false,
                        originalParagraphs = parsed.paragraphs,
                        translatedParagraphs = if (prev.isTranslating) {
                            prev.translatedParagraphs
                        } else {
                            parsed.cachedTranslation.orEmpty()
                        },
                        summary = parsed.cachedSummary
                    )
                }

                // Auto-fetch full text when feed enables it OR when RSS only provided a truncated teaser
                // (Pure HTTP + Readability4J extraction, strictly 0 AI calls!)
                if (parsed.shouldAutoExtract && !didAutoExtract) {
                    didAutoExtract = true
                    extractFullText(silentOnError = true)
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
                        _uiState.update { prev ->
                            val keepExisting = prev.translatedParagraphs.any { it.translated.isNotBlank() }
                            prev.copy(
                                isTranslating = false,
                                translatedParagraphs = if (keepExisting) prev.translatedParagraphs else emptyList(),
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
            } catch (e: CancellationException) {
                throw e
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
            } catch (e: CancellationException) {
                throw e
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
        viewModelScope.launch {
            val synced = withContext(Dispatchers.IO) {
                repository.syncWebViewCookies(url)
            }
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

    fun showFeedback(message: String) {
        _uiState.update { it.copy(feedbackMessage = message) }
    }

    fun clearFeedback() {
        _uiState.update { it.copy(feedbackMessage = null) }
    }
}
