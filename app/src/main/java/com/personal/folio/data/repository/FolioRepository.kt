package com.personal.folio.data.repository

import androidx.room.withTransaction
import com.personal.folio.data.ai.AiOrchestrator
import com.personal.folio.data.ai.ClassifyAllResult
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
import com.personal.folio.worker.WorkScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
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
    val autoRefreshEnabled: Boolean = false,
    val autoRefreshIntervalHours: Int = 4,
    val dailyBriefingScheduleEnabled: Boolean = false,
    val dailyBriefingHour: Int = 7,
    val dailyBriefingMinute: Int = 30,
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
    private val workScheduler: WorkScheduler,
    private val json: Json
) {
    private val categoryDao get() = database.categoryDao()
    private val feedDao get() = database.feedDao()
    private val articleDao get() = database.articleDao()
    private val dailyBriefingDao get() = database.dailyBriefingDao()
    private val aiProviderDao get() = database.aiProviderDao()
    private val tokenUsageDao get() = database.tokenUsageDao()

    private val seedMutex = Mutex()
    private val prettyJson = Json(json) { prettyPrint = true }

    val preferencesFlow: Flow<UserPreferences> = preferencesRepository.preferencesFlow
    val categoriesFlow: Flow<List<CategoryEntity>> = categoryDao.observeAll()
    val feedsWithUnreadFlow: Flow<List<FeedWithUnreadCountRow>> = feedDao.observeFeedsWithUnreadCount()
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
        seedMutex.withLock {
            if (categoryDao.getAll().isEmpty()) {
                FolioSeedData.defaultCategories().forEach { categoryDao.insert(it) }
            }
            if (aiProviderDao.getAll().isEmpty()) {
                FolioSeedData.defaultAiProviders().forEach { aiProviderDao.insert(it) }
            }
        }
    }

    suspend fun ensureNetworkReady() {
        networkClientProvider.awaitInitialized()
    }

    fun observeArticleWithFeed(articleId: Long): Flow<ArticleWithFeedRow?> =
        articleDao.observeArticleWithFeed(articleId)

    suspend fun getArticleSourceMap(articleIds: List<Long>): Map<Long, String> {
        if (articleIds.isEmpty()) return emptyMap()
        return articleIds.distinct()
            .chunked(500)
            .flatMap { chunk -> articleDao.getArticlesWithFeedByIds(chunk) }
            .associate { it.article.id to it.feedTitle }
    }

    // --- Categories ---
    suspend fun createCategory(name: String): Long {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "分类名称不能为空" }
        val existingByName = categoryDao.getByName(trimmed)
        if (existingByName != null) {
            throw IllegalArgumentException("分类「$trimmed」已存在")
        }
        val existing = categoryDao.getAll()
        val maxOrder = existing.maxOfOrNull { it.sortOrder } ?: 0
        val insertedId = categoryDao.insert(
            CategoryEntity(name = trimmed, sortOrder = maxOrder + 1, isSystemDefault = false)
        )
        if (insertedId != -1L) return insertedId
        return categoryDao.getByName(trimmed)?.id
            ?: throw IllegalStateException("创建分类「$trimmed」失败")
    }

    private suspend fun getOrCreateCategoryId(name: String): Long? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        categoryDao.getByName(trimmed)?.let { return it.id }
        val existing = categoryDao.getAll()
        val maxOrder = existing.maxOfOrNull { it.sortOrder } ?: 0
        val insertedId = categoryDao.insert(
            CategoryEntity(name = trimmed, sortOrder = maxOrder + 1, isSystemDefault = false)
        )
        return if (insertedId != -1L) insertedId else categoryDao.getByName(trimmed)?.id
    }

    suspend fun renameCategory(category: CategoryEntity, newName: String) {
        require(category.name != PromptDefaults.UNCATEGORIZED) { "默认「未分类」不可重命名" }
        val trimmed = newName.trim()
        require(trimmed.isNotEmpty()) { "分类名称不能为空" }
        val conflict = categoryDao.getByName(trimmed)
        require(conflict == null || conflict.id == category.id) { "分类「$trimmed」已存在" }
        categoryDao.update(category.copy(name = trimmed))
    }

    suspend fun deleteCategory(category: CategoryEntity) {
        require(category.name != PromptDefaults.UNCATEGORIZED) { "默认「未分类」不可删除" }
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

        val now = System.currentTimeMillis()
        val feedEntity = FeedEntity(
            title = channel.title.ifBlank { discovered.title },
            feedUrl = discovered.feedUrl,
            siteUrl = channel.siteUrl ?: discovered.siteUrl,
            description = channel.description,
            iconUrl = channel.iconUrl,
            categoryId = resolvedCategoryId,
            etag = outcome.etag,
            lastModified = outcome.lastModified,
            lastSyncedAt = now,
            lastError = null
        )
        val insertedId = feedDao.insert(feedEntity)
        val feedId = if (insertedId != -1L) {
            insertedId
        } else {
            feedDao.getByUrl(discovered.feedUrl)?.id
                ?: throw IllegalStateException("保存订阅源失败")
        }
        val savedFeed = feedDao.getById(feedId) ?: feedEntity.copy(id = feedId)

        if (channel.articles.isNotEmpty()) {
            val entities = channel.articles.map { it.toEntity(feedId = feedId, createdAt = now) }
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
        networkClientProvider.awaitInitialized()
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
                                val now = System.currentTimeMillis()
                                syncedCount.incrementAndGet()
                                feedDao.updateSyncSuccess(
                                    feedId = feed.id,
                                    etag = outcome.etag,
                                    lastModified = outcome.lastModified,
                                    syncedAt = now
                                )
                                val entities = outcome.channel.articles.map {
                                    it.toEntity(feedId = feed.id, createdAt = now)
                                }
                                val inserted = articleDao.insertAllIgnore(entities)
                                newArticlesCount.addAndGet(inserted.count { it != -1L })
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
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
                getOrCreateCategoryId(item.categoryName) ?: uncategorizedId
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
        val previousEffective = article.fullTextContent?.takeIf { it.isNotBlank() } ?: article.rawContent
        val materiallyChanged = previousEffective.trim() != content.trim()
        database.withTransaction {
            articleDao.updateFullText(articleId, content)
            if (materiallyChanged) {
                articleDao.updateTranslatedParagraphs(articleId, null)
                articleDao.updateAiSummary(articleId, null)
            }
        }
        return content
    }

    fun extractCleanArticleParagraphs(content: String, articleTitle: String? = null): List<String> =
        fullTextExtractor.extractCleanArticleParagraphs(content, articleTitle)

    fun isLikelyTruncatedTeaser(rawContent: String): Boolean =
        fullTextExtractor.isLikelyTruncatedTeaser(rawContent)

    fun syncWebViewCookies(url: String): Int =
        cookieJar.syncFromWebViewCookieManager(url)

    // --- AI Actions (100% Manual / User Triggered) ---
    suspend fun classifyAllFeedsWithAi(): ClassifyAllResult = aiOrchestrator.classifyAllFeedsWithAi()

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
    suspend fun saveAiProvider(provider: AiProviderEntity): Long = database.withTransaction {
        if (provider.isDefault) {
            aiProviderDao.clearDefault()
        }
        if (provider.id == 0L) {
            aiProviderDao.insert(provider)
        } else {
            aiProviderDao.update(provider)
            provider.id
        }
    }

    suspend fun setDefaultAiProvider(id: Long) = database.withTransaction {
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
        networkClientProvider.awaitInitialized()
        val normalized = settings.copy(
            host = settings.host.trim().ifBlank { "127.0.0.1" },
            port = settings.port.coerceIn(1, 65535)
        )
        preferencesRepository.updateProxySettings(normalized)
        networkClientProvider.applyProxySettings(normalized)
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
        val payload = buildBackupPayload(
            prefs = prefs,
            categories = categoryDao.getAll(),
            feeds = feedDao.getAll(),
            articles = articleDao.getAll(),
            dailyBriefings = dailyBriefingDao.getAll(),
            aiProviders = aiProviderDao.getAll(),
            tokenUsages = tokenUsageDao.getAll()
        )
        prettyJson.encodeToString(payload)
    }

    suspend fun restoreFromBackupJson(backupJson: String) = withContext(Dispatchers.IO) {
        networkClientProvider.awaitInitialized()
        val payload = json.decodeFromString<FolioBackupPayload>(backupJson)
        database.withTransaction {
            clearAllTables()
            if (payload.categories.isNotEmpty()) categoryDao.insertAllReplace(payload.categories)
            if (payload.feeds.isNotEmpty()) feedDao.insertAllReplace(payload.feeds)
            if (payload.articles.isNotEmpty()) articleDao.insertAllReplace(payload.articles)
            if (payload.dailyBriefings.isNotEmpty()) dailyBriefingDao.insertAllReplace(payload.dailyBriefings)
            if (payload.aiProviders.isNotEmpty()) aiProviderDao.insertAllReplace(payload.aiProviders)
            if (payload.tokenUsages.isNotEmpty()) tokenUsageDao.insertAllReplace(payload.tokenUsages)
        }
        val safeProxy = payload.proxySettings.copy(
            host = payload.proxySettings.host.trim().ifBlank { "127.0.0.1" },
            port = payload.proxySettings.port.coerceIn(1, 65535)
        )
        val restoredPrefs = UserPreferences(
            themeMode = ThemeMode.entries.firstOrNull { it.name == payload.themeMode } ?: ThemeMode.DAYLIGHT_PAPER,
            followSystemDarkMode = payload.followSystemDarkMode,
            darkThemeChoice = ThemeMode.entries.firstOrNull {
                it.name == payload.darkThemeChoice && it != ThemeMode.DAYLIGHT_PAPER
            } ?: ThemeMode.CHARCOAL_DUSK,
            fontSizeSp = payload.fontSizeSp.coerceIn(13.5f, 22.0f),
            proxySettings = safeProxy,
            prompts = PromptConfig(
                classifyPrompt = payload.classifyPrompt,
                translatePrompt = payload.translatePrompt,
                summaryPrompt = payload.summaryPrompt,
                briefingPrompt = payload.briefingPrompt
            ),
            autoRefreshEnabled = payload.autoRefreshEnabled,
            autoRefreshIntervalHours = payload.autoRefreshIntervalHours.coerceIn(1, 24),
            dailyBriefingScheduleEnabled = payload.dailyBriefingScheduleEnabled,
            dailyBriefingHour = payload.dailyBriefingHour.coerceIn(0, 23),
            dailyBriefingMinute = payload.dailyBriefingMinute.coerceIn(0, 59)
        )
        preferencesRepository.restoreFromBackup(restoredPrefs)
        networkClientProvider.applyProxySettings(safeProxy)
        workScheduler.scheduleFeedRefresh(
            enabled = restoredPrefs.autoRefreshEnabled,
            intervalHours = restoredPrefs.autoRefreshIntervalHours
        )
        workScheduler.scheduleDailyBriefing(
            enabled = restoredPrefs.dailyBriefingScheduleEnabled,
            hour = restoredPrefs.dailyBriefingHour,
            minute = restoredPrefs.dailyBriefingMinute
        )
        ensureSeeded()
    }

    suspend fun resetToCleanState() = withContext(Dispatchers.IO) {
        networkClientProvider.awaitInitialized()
        database.withTransaction {
            clearAllTables()
        }
        preferencesRepository.resetAllToCleanDefaults()
        cookieJar.clearAll()
        networkClientProvider.applyProxySettings(ProxySettings())
        networkClientProvider.resetRequestCounters()
        workScheduler.scheduleFeedRefresh(enabled = false, intervalHours = 4)
        workScheduler.scheduleDailyBriefing(enabled = false, hour = 7, minute = 30)
        ensureSeeded()
    }

    private suspend fun clearAllTables() {
        articleDao.deleteAll()
        feedDao.deleteAll()
        categoryDao.deleteAll()
        dailyBriefingDao.deleteAll()
        aiProviderDao.deleteAll()
        tokenUsageDao.deleteAll()
    }

    companion object {
        /**
         * Builds the backup payload with API keys redacted to "" so plaintext secrets are never written
         * to external backup JSON files.
         */
        internal fun buildBackupPayload(
            prefs: UserPreferences,
            categories: List<CategoryEntity>,
            feeds: List<FeedEntity>,
            articles: List<ArticleEntity>,
            dailyBriefings: List<DailyBriefingEntity>,
            aiProviders: List<AiProviderEntity>,
            tokenUsages: List<TokenUsageEntity>
        ): FolioBackupPayload = FolioBackupPayload(
            schemaVersion = 1,
            exportedAt = System.currentTimeMillis(),
            themeMode = prefs.themeMode.name,
            followSystemDarkMode = prefs.followSystemDarkMode,
            darkThemeChoice = prefs.darkThemeChoice.name,
            fontSizeSp = prefs.fontSizeSp,
            proxySettings = prefs.proxySettings,
            autoRefreshEnabled = prefs.autoRefreshEnabled,
            autoRefreshIntervalHours = prefs.autoRefreshIntervalHours,
            dailyBriefingScheduleEnabled = prefs.dailyBriefingScheduleEnabled,
            dailyBriefingHour = prefs.dailyBriefingHour,
            dailyBriefingMinute = prefs.dailyBriefingMinute,
            classifyPrompt = prefs.prompts.classifyPrompt,
            translatePrompt = prefs.prompts.translatePrompt,
            summaryPrompt = prefs.prompts.summaryPrompt,
            briefingPrompt = prefs.prompts.briefingPrompt,
            categories = categories,
            feeds = feeds,
            articles = articles,
            dailyBriefings = dailyBriefings,
            aiProviders = aiProviders.map { it.copy(apiKey = "") },
            tokenUsages = tokenUsages
        )
    }
}
