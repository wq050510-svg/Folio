package com.personal.folio.data.repository

import androidx.room.withTransaction
import com.personal.folio.data.ai.AiOrchestrator
import com.personal.folio.data.ai.OpenAiClient
import com.personal.folio.data.ai.TitleTranslationItem
import com.personal.folio.data.ai.TranslationStreamState
import com.personal.folio.data.local.FolioDatabase
import com.personal.folio.data.local.FolioSeedData
import com.personal.folio.data.local.dao.ArticleWithFeedRow
import com.personal.folio.data.local.dao.FeedArticleRow
import com.personal.folio.data.local.dao.FeedWithUnreadCountRow
import com.personal.folio.data.local.entity.AiProviderEntity
import com.personal.folio.data.local.entity.ArticleEntity
import com.personal.folio.data.local.entity.CategoryEntity
import com.personal.folio.data.local.entity.DailyBriefingEntity
import com.personal.folio.data.local.entity.FeedEntity
import com.personal.folio.data.local.entity.TokenUsageEntity
import com.personal.folio.data.network.NetworkClientProvider
import com.personal.folio.data.network.PersistentWebCookieJar
import com.personal.folio.data.preferences.UserPreferencesRepository
import com.personal.folio.data.rss.FeedDiscoveryService
import com.personal.folio.data.rss.FeedFetchOutcome
import com.personal.folio.data.rss.FullTextExtractor
import com.personal.folio.data.rss.OpmlProcessor
import com.personal.folio.data.rss.RssSyncEngine
import com.personal.folio.domain.model.ArticleSummary
import com.personal.folio.domain.model.BriefingTimeRange
import com.personal.folio.domain.model.DiscoveredFeed
import com.personal.folio.domain.model.PromptConfig
import com.personal.folio.domain.model.PromptDefaults
import com.personal.folio.domain.model.ProxySettings
import com.personal.folio.domain.model.SyncResult
import com.personal.folio.domain.model.ThemeMode
import com.personal.folio.domain.model.TokenUsageSummary
import com.personal.folio.domain.model.UserPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class FolioBackupPayload(
    val schemaVersion: Int = 1,
    val exportedAt: Long = System.currentTimeMillis(),
    val themeMode: String = ThemeMode.DAYLIGHT_PAPER.name,
    val followSystemDarkMode: Boolean = false,
    val darkThemeChoice: String = ThemeMode.CHARCOAL_DUSK.name,
    val fontSizeSp: Float = 16.5f,
    val proxySettings: ProxySettings = ProxySettings(),
    val classifyPrompt: String = PromptDefaults.CLASSIFY_FEED,
    val translatePrompt: String = PromptDefaults.TRANSLATE_ARTICLE,
    val summaryPrompt: String = PromptDefaults.SUMMARIZE_ARTICLE,
    val briefingPrompt: String = PromptDefaults.DAILY_BRIEFING,
    val categories: List<CategoryEntity> = emptyList(),
    val feeds: List<FeedEntity> = emptyList(),
    val articles: List<ArticleEntity> = emptyList(),
    val dailyBriefings: List<DailyBriefingEntity> = emptyList(),
    val aiProviders: List<AiProviderEntity> = emptyList(),
    val tokenUsages: List<TokenUsageEntity> = emptyList()
)

@Singleton
class FolioRepository @Inject constructor(
    private val database: FolioDatabase,
    private val preferencesRepository: UserPreferencesRepository,
    private val feedDiscoveryService: FeedDiscoveryService,
    private val rssSyncEngine: RssSyncEngine,
    private val fullTextExtractor: FullTextExtractor,
    private val opmlProcessor: OpmlProcessor,
    private val openAiClient: OpenAiClient,
    private val aiOrchestrator: AiOrchestrator,
    private val networkClientProvider: NetworkClientProvider,
    private val cookieJar: PersistentWebCookieJar,
    private val json: Json
) {
    private val categoryDao get() = database.categoryDao()
    private val feedDao get() = database.feedDao()
    private val articleDao get() = database.articleDao()
    private val dailyBriefingDao get() = database.dailyBriefingDao()
    private val aiProviderDao get() = database.aiProviderDao()
    private val tokenUsageDao get() = database.tokenUsageDao()

    val preferencesFlow: Flow<UserPreferences> = preferencesRepository.preferencesFlow
    val categoriesFlow: Flow<List<CategoryEntity>> = categoryDao.observeAll()
    val feedsWithUnreadFlow: Flow<List<FeedWithUnreadCountRow>> = feedDao.observeFeedsWithUnreadCount()
    val articlesWithFeedFlow: Flow<List<ArticleWithFeedRow>> = articleDao.observeAllWithFeed()
    val feedArticlesFlow: Flow<List<FeedArticleRow>> = articleDao.observeFeedArticles()
    val briefingsFlow: Flow<List<DailyBriefingEntity>> = dailyBriefingDao.observeAll()
    val aiProvidersFlow: Flow<List<AiProviderEntity>> = aiProviderDao.observeAll()
    val tokenUsageSummaryFlow: Flow<TokenUsageSummary> = tokenUsageDao.observeAll().map { list ->
        val today = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
        val todayItems = list.filter { it.dateString == today }
        TokenUsageSummary(
            todayPromptTokens = todayItems.sumOf { it.promptTokens.toLong() },
            todayCompletionTokens = todayItems.sumOf { it.completionTokens.toLong() },
            totalPromptTokens = list.sumOf { it.promptTokens.toLong() },
            totalCompletionTokens = list.sumOf { it.completionTokens.toLong() },
            totalRequests = list.size
        )
    }

    suspend fun ensureSeeded() {
        if (categoryDao.getAll().isEmpty()) {
            FolioSeedData.defaultCategories().forEach { categoryDao.insert(it) }
        }
        if (aiProviderDao.getAll().isEmpty()) {
            FolioSeedData.defaultAiProviders().forEach { aiProviderDao.insert(it) }
        }
    }

    fun observeArticleWithFeed(articleId: Long): Flow<ArticleWithFeedRow?> =
        articleDao.observeArticleWithFeed(articleId)

    suspend fun getArticleWithFeed(articleId: Long): ArticleWithFeedRow? =
        articleDao.getArticleWithFeed(articleId)

    suspend fun getArticleSourceMap(articleIds: List<Long>): Map<Long, String> {
        if (articleIds.isEmpty()) return emptyMap()
        return articleDao.getArticlesWithFeedByIds(articleIds)
            .associate { it.article.id to it.feedTitle }
    }

    // --- Categories ---
    suspend fun createCategory(name: String): Long {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "分类名称不能为空" }
        val existing = categoryDao.getAll()
        val maxOrder = existing.maxOfOrNull { it.sortOrder } ?: 0
        return categoryDao.insert(
            CategoryEntity(name = trimmed, sortOrder = maxOrder + 1, isSystemDefault = false)
        )
    }

    suspend fun renameCategory(category: CategoryEntity, newName: String) {
        val trimmed = newName.trim()
        require(trimmed.isNotEmpty()) { "分类名称不能为空" }
        categoryDao.update(category.copy(name = trimmed))
    }

    suspend fun deleteCategory(category: CategoryEntity) {
        categoryDao.delete(category)
    }

    // --- Feed Discovery, Subscription & Sync (Zero AI on sync/read!) ---
    suspend fun discoverFeeds(inputUrl: String): List<DiscoveredFeed> =
        feedDiscoveryService.discoverFeeds(inputUrl)

    suspend fun addFeedByUrl(
        inputUrl: String,
        manualCategoryId: Long? = null,
        runAutoClassify: Boolean = true
    ): FeedEntity {
        ensureSeeded()
        val discovered = feedDiscoveryService.discoverFeeds(inputUrl).first()
        val existing = feedDao.getByUrl(discovered.feedUrl)
        if (existing != null) {
            syncSingleFeed(existing.id)
            return feedDao.getById(existing.id) ?: existing
        }

        val outcome = rssSyncEngine.fetchFeed(discovered.feedUrl)
        val channel = when (outcome) {
            is FeedFetchOutcome.Success -> outcome.channel
            is FeedFetchOutcome.NotModified -> throw IllegalStateException("订阅源无数据")
        }

        val resolvedCategoryId = manualCategoryId ?: if (runAutoClassify) {
            aiOrchestrator.classifyFeed(
                feedTitle = channel.title,
                feedDescription = channel.description,
                sampleTitles = channel.articles.take(5).map { it.title }
            ).id
        } else {
            categoryDao.getByName(PromptDefaults.UNCATEGORIZED)?.id
        }

        val feedEntity = FeedEntity(
            title = channel.title.ifBlank { discovered.title },
            feedUrl = discovered.feedUrl,
            siteUrl = channel.siteUrl ?: discovered.siteUrl,
            description = channel.description,
            iconUrl = channel.iconUrl,
            categoryId = resolvedCategoryId,
            etag = outcome.etag,
            lastModified = outcome.lastModified,
            lastSyncedAt = System.currentTimeMillis(),
            lastError = null
        )
        val feedId = feedDao.insert(feedEntity)
        val savedFeed = feedEntity.copy(id = feedId)

        if (channel.articles.isNotEmpty()) {
            val entities = channel.articles.map { parsed ->
                ArticleEntity(
                    feedId = feedId,
                    guid = parsed.guid,
                    title = parsed.title,
                    url = parsed.url,
                    author = parsed.author,
                    publishedAt = parsed.publishedAt,
                    rawContent = parsed.rawContent,
                    createdAt = System.currentTimeMillis()
                )
            }
            articleDao.insertAllIgnore(entities)
        }
        return savedFeed
    }

    suspend fun syncAllFeeds(): SyncResult = syncFeeds(feedDao.getAll())

    suspend fun syncCategoryFeeds(categoryId: Long): SyncResult =
        syncFeeds(feedDao.getByCategory(categoryId))

    suspend fun syncSingleFeed(feedId: Long): SyncResult {
        val feed = feedDao.getById(feedId) ?: return SyncResult(0, 0, 0)
        return syncFeeds(listOf(feed))
    }

    private suspend fun syncFeeds(feeds: List<FeedEntity>): SyncResult = coroutineScope {
        if (feeds.isEmpty()) return@coroutineScope SyncResult(0, 0, 0)
        val syncedCount = AtomicInteger(0)
        val newArticlesCount = AtomicInteger(0)
        val skippedCount = AtomicInteger(0)
        val failed = Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        val semaphore = Semaphore(8)

        feeds.map { feed ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    try {
                        when (val outcome = rssSyncEngine.fetchFeed(feed.feedUrl, feed.etag, feed.lastModified)) {
                            is FeedFetchOutcome.NotModified -> {
                                skippedCount.incrementAndGet()
                                syncedCount.incrementAndGet()
                                feedDao.updateSyncSuccess(
                                    feedId = feed.id,
                                    etag = outcome.etag,
                                    lastModified = outcome.lastModified,
                                    syncedAt = System.currentTimeMillis()
                                )
                            }
                            is FeedFetchOutcome.Success -> {
                                syncedCount.incrementAndGet()
                                feedDao.updateSyncSuccess(
                                    feedId = feed.id,
                                    etag = outcome.etag,
                                    lastModified = outcome.lastModified,
                                    syncedAt = System.currentTimeMillis()
                                )
                                val entities = outcome.channel.articles.map { parsed ->
                                    ArticleEntity(
                                        feedId = feed.id,
                                        guid = parsed.guid,
                                        title = parsed.title,
                                        url = parsed.url,
                                        author = parsed.author,
                                        publishedAt = parsed.publishedAt,
                                        rawContent = parsed.rawContent,
                                        createdAt = System.currentTimeMillis()
                                    )
                                }
                                val inserted = articleDao.insertAllIgnore(entities)
                                newArticlesCount.addAndGet(inserted.count { it != -1L })
                            }
                        }
                    } catch (e: Exception) {
                        val msg = e.message ?: "同步失败"
                        feedDao.updateSyncError(feed.id, msg, System.currentTimeMillis())
                        failed.add(feed.title to msg)
                    }
                }
            }
        }.awaitAll()

        SyncResult(
            syncedFeeds = syncedCount.get(),
            newArticles = newArticlesCount.get(),
            skippedNotModified = skippedCount.get(),
            failedFeeds = failed.toList()
        )
    }

    suspend fun updateFeedCategory(feedId: Long, categoryId: Long?) =
        feedDao.updateCategory(feedId, categoryId)

    suspend fun updateFeedAutoFetchFullText(feedId: Long, enabled: Boolean) =
        feedDao.updateAutoFetchFullText(feedId, enabled)

    suspend fun deleteFeed(feedId: Long) = feedDao.deleteById(feedId)

    // --- OPML Import & Export ---
    suspend fun importOpml(opmlXml: String): Int {
        ensureSeeded()
        val parsedItems = opmlProcessor.parseOpml(opmlXml)
        if (parsedItems.isEmpty()) return 0

        val uncategorizedId = categoryDao.getByName(PromptDefaults.UNCATEGORIZED)?.id
        var importedCount = 0

        for (item in parsedItems) {
            if (feedDao.getByUrl(item.feedUrl) != null) continue
            val catId = if (!item.categoryName.isNullOrBlank()) {
                val existing = categoryDao.getByName(item.categoryName)
                existing?.id ?: createCategory(item.categoryName)
            } else {
                uncategorizedId
            }

            val inserted = feedDao.insert(
                FeedEntity(
                    title = item.title,
                    feedUrl = item.feedUrl,
                    siteUrl = item.siteUrl,
                    categoryId = catId
                )
            )
            if (inserted != -1L) importedCount++
        }
        return importedCount
    }

    suspend fun exportOpml(): String {
        val categories = categoryDao.getAll().associateBy { it.id }
        val feeds = feedDao.getAll()
        val grouped = feeds.groupBy { feed ->
            categories[feed.categoryId]?.name ?: PromptDefaults.UNCATEGORIZED
        }
        return opmlProcessor.exportOpml(grouped)
    }

    // --- Article Reading, Readability Fulltext, Cookie Sync ---
    suspend fun setArticleRead(articleId: Long, isRead: Boolean) =
        articleDao.setRead(articleId, isRead)

    suspend fun setArticleStarred(articleId: Long, isStarred: Boolean) =
        articleDao.setStarred(articleId, isStarred)

    suspend fun markAllRead(categoryId: Long? = null) {
        if (categoryId == null) articleDao.markAllRead()
        else articleDao.markCategoryRead(categoryId)
    }

    suspend fun markAllReadReturningIds(
        categoryId: Long? = null,
        feedId: Long? = null,
        starredOnly: Boolean = false
    ): List<Long> = database.withTransaction {
        val unreadIds = when {
            feedId != null -> articleDao.getFeedUnreadIds(feedId)
            categoryId != null -> articleDao.getCategoryUnreadIds(categoryId)
            starredOnly -> articleDao.getStarredUnreadIds()
            else -> articleDao.getAllUnreadIds()
        }
        if (unreadIds.isNotEmpty()) {
            when {
                feedId != null -> articleDao.markFeedRead(feedId)
                categoryId != null -> articleDao.markCategoryRead(categoryId)
                starredOnly -> articleDao.markStarredRead()
                else -> articleDao.markAllRead()
            }
        }
        unreadIds
    }

    suspend fun restoreArticlesUnread(articleIds: List<Long>) {
        if (articleIds.isEmpty()) return
        database.withTransaction {
            articleIds.chunked(500).forEach { chunk ->
                articleDao.setReadForIds(chunk, false)
            }
        }
    }

    suspend fun extractAndCacheFullText(articleId: Long): String {
        val article = articleDao.getById(articleId)
            ?: throw IllegalStateException("文章不存在")
        val extracted = fullTextExtractor.fetchAndExtract(article.url)
        val content = extracted.plainText.ifBlank { extracted.cleanHtml }
        if (content.isBlank()) {
            throw IllegalStateException("未能从该网页提取到有效正文")
        }
        articleDao.updateFullText(articleId, content)
        return content
    }

    fun extractParagraphs(content: String): List<String> =
        fullTextExtractor.extractParagraphs(content)

    fun isLikelyTruncatedTeaser(rawContent: String): Boolean =
        fullTextExtractor.isLikelyTruncatedTeaser(rawContent)

    fun syncWebViewCookies(url: String): Int =
        cookieJar.syncFromWebViewCookieManager(url)

    // --- AI Actions (100% Manual / User Triggered) ---
    suspend fun classifyAllFeedsWithAi(): Int = aiOrchestrator.classifyAllFeedsWithAi()

    suspend fun translateTitlesBatch(articles: List<ArticleEntity>): Int =
        aiOrchestrator.translateTitlesBatch(articles)

    suspend fun translateFeedTitlesBatch(articles: List<FeedArticleRow>): Int =
        aiOrchestrator.translateTitleItems(
            articles.map { TitleTranslationItem(it.id, it.title, it.translatedTitle) }
        )

    fun translateArticleStreaming(
        articleId: Long,
        forceRegenerate: Boolean = false
    ): Flow<TranslationStreamState> =
        aiOrchestrator.translateArticleStreaming(articleId, forceRegenerate)

    suspend fun summarizeArticle(
        articleId: Long,
        forceRegenerate: Boolean = false
    ): Pair<ArticleSummary, Boolean> =
        aiOrchestrator.summarizeArticle(articleId, forceRegenerate)

    suspend fun generateDailyBriefing(timeRange: BriefingTimeRange): DailyBriefingEntity =
        aiOrchestrator.generateDailyBriefing(timeRange)

    suspend fun purgeExpiredBriefings(
        todayDateString: String = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
    ): Int = dailyBriefingDao.deleteBeforeDate(todayDateString)

    suspend fun clearAllBriefings() = dailyBriefingDao.deleteAll()

    // --- AI Provider Config ---
    suspend fun saveAiProvider(provider: AiProviderEntity): Long {
        if (provider.isDefault) {
            aiProviderDao.clearDefault()
        }
        return if (provider.id == 0L) {
            aiProviderDao.insert(provider)
        } else {
            aiProviderDao.update(provider)
            provider.id
        }
    }

    suspend fun setDefaultAiProvider(id: Long) {
        aiProviderDao.clearDefault()
        aiProviderDao.setDefault(id)
    }

    suspend fun deleteAiProvider(provider: AiProviderEntity) {
        aiProviderDao.delete(provider)
    }

    suspend fun testAiProviderConnection(baseUrl: String, apiKey: String, modelId: String): String =
        openAiClient.testConnection(baseUrl, apiKey, modelId)

    suspend fun fetchProviderModels(baseUrl: String, apiKey: String): List<String> =
        openAiClient.listModels(baseUrl, apiKey)

    // --- Preferences & Proxy ---
    suspend fun setThemeMode(mode: ThemeMode) = preferencesRepository.setThemeMode(mode)
    suspend fun setFollowSystemDarkMode(enabled: Boolean) = preferencesRepository.setFollowSystemDarkMode(enabled)
    suspend fun setDarkThemeChoice(mode: ThemeMode) = preferencesRepository.setDarkThemeChoice(mode)
    suspend fun setFontSizeSp(sizeSp: Float) = preferencesRepository.setFontSizeSp(sizeSp)

    suspend fun updateProxySettings(settings: ProxySettings) {
        preferencesRepository.updateProxySettings(settings)
        networkClientProvider.applyProxySettings(settings)
    }

    suspend fun updatePrompts(config: PromptConfig) = preferencesRepository.updatePrompts(config)
    suspend fun resetPromptsToDefault() = preferencesRepository.resetPromptsToDefault()

    suspend fun updateAutoRefresh(enabled: Boolean, intervalHours: Int) =
        preferencesRepository.updateAutoRefresh(enabled, intervalHours)

    suspend fun updateDailyBriefingSchedule(enabled: Boolean, hour: Int, minute: Int) =
        preferencesRepository.updateDailyBriefingSchedule(enabled, hour, minute)

    // --- Local Full JSON Backup & Restore ---
    suspend fun exportFullBackupJson(): String = withContext(Dispatchers.IO) {
        val prefs = preferencesRepository.getPreferences()
        val payload = FolioBackupPayload(
            schemaVersion = 1,
            exportedAt = System.currentTimeMillis(),
            themeMode = prefs.themeMode.name,
            followSystemDarkMode = prefs.followSystemDarkMode,
            darkThemeChoice = prefs.darkThemeChoice.name,
            fontSizeSp = prefs.fontSizeSp,
            proxySettings = prefs.proxySettings,
            classifyPrompt = prefs.prompts.classifyPrompt,
            translatePrompt = prefs.prompts.translatePrompt,
            summaryPrompt = prefs.prompts.summaryPrompt,
            briefingPrompt = prefs.prompts.briefingPrompt,
            categories = categoryDao.getAll(),
            feeds = feedDao.getAll(),
            articles = articleDao.getAll(),
            dailyBriefings = dailyBriefingDao.getAll(),
            aiProviders = aiProviderDao.getAll(),
            tokenUsages = tokenUsageDao.getAll()
        )
        json.encodeToString(payload)
    }

    suspend fun restoreFromBackupJson(backupJson: String) = withContext(Dispatchers.IO) {
        val payload = json.decodeFromString<FolioBackupPayload>(backupJson)
        database.withTransaction {
            articleDao.deleteAll()
            feedDao.deleteAll()
            categoryDao.deleteAll()
            dailyBriefingDao.deleteAll()
            aiProviderDao.deleteAll()
            tokenUsageDao.deleteAll()

            if (payload.categories.isNotEmpty()) categoryDao.insertAllReplace(payload.categories)
            if (payload.feeds.isNotEmpty()) feedDao.insertAllReplace(payload.feeds)
            if (payload.articles.isNotEmpty()) articleDao.insertAllReplace(payload.articles)
            if (payload.dailyBriefings.isNotEmpty()) dailyBriefingDao.insertAllReplace(payload.dailyBriefings)
            if (payload.aiProviders.isNotEmpty()) aiProviderDao.insertAllReplace(payload.aiProviders)
            if (payload.tokenUsages.isNotEmpty()) tokenUsageDao.insertAllReplace(payload.tokenUsages)
        }
        val restoredPrefs = UserPreferences(
            themeMode = ThemeMode.entries.firstOrNull { it.name == payload.themeMode } ?: ThemeMode.DAYLIGHT_PAPER,
            followSystemDarkMode = payload.followSystemDarkMode,
            darkThemeChoice = ThemeMode.entries.firstOrNull {
                it.name == payload.darkThemeChoice && it != ThemeMode.DAYLIGHT_PAPER
            } ?: ThemeMode.CHARCOAL_DUSK,
            fontSizeSp = payload.fontSizeSp,
            proxySettings = payload.proxySettings,
            prompts = PromptConfig(
                classifyPrompt = payload.classifyPrompt,
                translatePrompt = payload.translatePrompt,
                summaryPrompt = payload.summaryPrompt,
                briefingPrompt = payload.briefingPrompt
            )
        )
        preferencesRepository.restoreFromBackup(restoredPrefs)
        networkClientProvider.applyProxySettings(payload.proxySettings)
        ensureSeeded()
    }

    suspend fun resetToCleanState() = withContext(Dispatchers.IO) {
        database.withTransaction {
            articleDao.deleteAll()
            feedDao.deleteAll()
            categoryDao.deleteAll()
            dailyBriefingDao.deleteAll()
            aiProviderDao.deleteAll()
            tokenUsageDao.deleteAll()
        }
        preferencesRepository.resetAllToCleanDefaults()
        cookieJar.clearAll()
        networkClientProvider.applyProxySettings(ProxySettings())
        networkClientProvider.resetRequestCounters()
        ensureSeeded()
    }
}
