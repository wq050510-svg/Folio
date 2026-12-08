package com.personal.folio.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.personal.folio.data.local.dao.FeedArticleRow
import com.personal.folio.data.local.dao.FeedWithUnreadCountRow
import com.personal.folio.data.local.entity.CategoryEntity
import com.personal.folio.data.repository.FolioRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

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

    init {
        // Automatically reset stale Category/Source filter if the referenced item was deleted,
        // or refresh display title if renamed.
        viewModelScope.launch {
            combine(repository.categoriesFlow, repository.feedsWithUnreadFlow) { categories, feeds ->
                categories to feeds
            }.collect { (categories, feeds) ->
                _queryState.update { query ->
                    when (val active = query.filter) {
                        is FeedFilter.Category -> {
                            val match = categories.firstOrNull { it.id == active.categoryId }
                            when {
                                match == null -> query.withFilter(FeedFilter.All)
                                match.name != active.name -> query.copy(filter = FeedFilter.Category(match.id, match.name))
                                else -> query
                            }
                        }
                        is FeedFilter.Source -> {
                            val match = feeds.firstOrNull { it.feed.id == active.feedId }
                            when {
                                match == null -> query.withFilter(FeedFilter.All)
                                match.feed.title != active.title -> query.copy(filter = FeedFilter.Source(match.feed.id, match.feed.title))
                                else -> query
                            }
                        }
                        FeedFilter.All, FeedFilter.Starred -> query
                    }
                }
            }
        }
    }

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
            } catch (e: CancellationException) {
                throw e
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
            } catch (e: CancellationException) {
                throw e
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
            } catch (e: CancellationException) {
                throw e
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
