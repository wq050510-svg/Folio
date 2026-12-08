package com.personal.folio.data.ai

import com.personal.folio.data.local.dao.AiProviderDao
import com.personal.folio.data.local.dao.ArticleDao
import com.personal.folio.data.local.dao.ArticleWithFeedRow
import com.personal.folio.data.local.dao.CategoryDao
import com.personal.folio.data.local.dao.DailyBriefingDao
import com.personal.folio.data.local.dao.FeedDao
import com.personal.folio.data.local.dao.TokenUsageDao
import com.personal.folio.data.local.entity.AiProviderEntity
import com.personal.folio.data.local.entity.CategoryEntity
import com.personal.folio.data.local.entity.DailyBriefingEntity
import com.personal.folio.data.local.entity.TokenUsageEntity
import com.personal.folio.data.preferences.UserPreferencesRepository
import com.personal.folio.data.rss.FullTextExtractor
import com.personal.folio.domain.model.AiTaskType
import com.personal.folio.domain.model.ArticleSummary
import com.personal.folio.domain.model.BriefingTimeRange
import com.personal.folio.domain.model.PromptDefaults
import com.personal.folio.domain.model.TaskRole
import com.personal.folio.domain.model.TranslatedParagraph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

data class TitleTranslationItem(
    val id: Long,
    val title: String,
    val translatedTitle: String?
)

data class ClassifyAllResult(
    val updatedCount: Int,
    val failedCount: Int = 0
)

sealed class TranslationStreamState {
    data class Loading(val paragraphs: List<TranslatedParagraph>) : TranslationStreamState()
    data class Streaming(val paragraphs: List<TranslatedParagraph>) : TranslationStreamState()
    data class Completed(val paragraphs: List<TranslatedParagraph>, val fromCache: Boolean) : TranslationStreamState()
    data class Error(val message: String) : TranslationStreamState()
}

@Singleton
class AiOrchestrator @Inject constructor(
    private val openAiClient: OpenAiClient,
    private val aiProviderDao: AiProviderDao,
    private val categoryDao: CategoryDao,
    private val feedDao: FeedDao,
    private val articleDao: ArticleDao,
    private val dailyBriefingDao: DailyBriefingDao,
    private val tokenUsageDao: TokenUsageDao,
    private val preferencesRepository: UserPreferencesRepository,
    private val fullTextExtractor: FullTextExtractor,
    private val json: Json
) {
    private val dateFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    suspend fun resolveProviderForTask(taskType: AiTaskType): AiProviderEntity? {
        val providers = aiProviderDao.getAll().filter {
            it.apiKey.isNotBlank() && it.baseUrl.isNotBlank() && it.modelId.isNotBlank()
        }
        if (providers.isEmpty()) return null

        val desiredRole = when (taskType) {
            AiTaskType.CLASSIFY_FEED, AiTaskType.TRANSLATE_TITLES -> TaskRole.LIGHT
            AiTaskType.TRANSLATE_ARTICLE, AiTaskType.SUMMARIZE_ARTICLE, AiTaskType.DAILY_BRIEFING -> TaskRole.DEEP
        }

        // 1. Dedicated provider matching task role
        providers.firstOrNull { TaskRole.fromCode(it.taskRole) == desiredRole }?.let { return it }
        // 2. Default provider
        providers.firstOrNull { it.isDefault }?.let { return it }
        // 3. Any configured provider
        return providers.first()
    }

    /**
     * Classifies a feed using AI. Propagates network/API/cancellation exceptions instead of silently
     * returning uncategorized; returns null only when no provider/candidates exist or the model did not
     * produce a valid category name.
     */
    suspend fun classifyFeedOrNull(
        feedTitle: String,
        feedDescription: String?,
        sampleTitles: List<String>,
        categories: List<CategoryEntity>? = null,
        providerOverride: AiProviderEntity? = null,
        classifyPromptOverride: String? = null
    ): CategoryEntity? {
        val allCategories = categories ?: categoryDao.getAll()
        val provider = providerOverride ?: resolveProviderForTask(AiTaskType.CLASSIFY_FEED) ?: return null
        val candidateNames = allCategories
            .map { it.name }
            .filter { it != PromptDefaults.UNCATEGORIZED }
        if (candidateNames.isEmpty()) return null

        val classifyPrompt = classifyPromptOverride ?: preferencesRepository.getPreferences().prompts.classifyPrompt
        val userPrompt = buildString {
            appendLine("候选分类列表：${candidateNames.joinToString("、")}")
            appendLine("订阅源名称：$feedTitle")
            if (!feedDescription.isNullOrBlank()) {
                appendLine("订阅源简介：${feedDescription.take(240)}")
            }
            if (sampleTitles.isNotEmpty()) {
                appendLine("最新文章标题：")
                sampleTitles.take(5).forEachIndexed { idx, t -> appendLine("${idx + 1}. $t") }
            }
        }

        val result = openAiClient.chatCompletion(
            baseUrl = provider.baseUrl,
            apiKey = provider.apiKey,
            modelId = provider.modelId,
            systemPrompt = classifyPrompt,
            userPrompt = userPrompt,
            temperature = 0.1
        )
        recordUsage(provider, AiTaskType.CLASSIFY_FEED, result.promptTokens, result.completionTokens, result.modelUsed)
        val matchedName = ClassificationParser.parseCategoryName(result.content, candidateNames)
        return allCategories.firstOrNull { it.name == matchedName }
    }

    suspend fun classifyFeed(
        feedTitle: String,
        feedDescription: String?,
        sampleTitles: List<String>
    ): CategoryEntity {
        val categories = categoryDao.getAll()
        val uncategorized = ensureUncategorizedCategory(categories)
        return try {
            classifyFeedOrNull(
                feedTitle = feedTitle,
                feedDescription = feedDescription,
                sampleTitles = sampleTitles,
                categories = categories
            ) ?: uncategorized
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            uncategorized
        }
    }

    suspend fun classifyAllFeedsWithAi(): ClassifyAllResult {
        val provider = resolveProviderForTask(AiTaskType.CLASSIFY_FEED)
            ?: throw IllegalStateException("请先在「设置 → AI 服务商」填写 API Key")
        val categories = categoryDao.getAll()
        val uncategorized = ensureUncategorizedCategory(categories)
        val classifyPrompt = preferencesRepository.getPreferences().prompts.classifyPrompt
        val feeds = feedDao.getAll()
        var updatedCount = 0
        var failedCount = 0
        var consecutiveFailures = 0

        for (feed in feeds) {
            val latestTitles = articleDao.getLatestByFeed(feed.id, 5).map { it.title }
            val matched = try {
                val res = classifyFeedOrNull(
                    feedTitle = feed.title,
                    feedDescription = feed.description,
                    sampleTitles = latestTitles,
                    categories = categories,
                    providerOverride = provider,
                    classifyPromptOverride = classifyPrompt
                )
                consecutiveFailures = 0
                res
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failedCount++
                consecutiveFailures++
                // Abort immediately on auth/config errors or repeated failures without overwriting existing categories
                if (isFatalAiConfigError(e) || (consecutiveFailures >= 3 && updatedCount == 0)) {
                    throw e
                }
                continue
            }

            val targetCategoryId = when {
                matched != null -> matched.id
                feed.categoryId == null -> uncategorized.id
                else -> feed.categoryId
            }
            if (feed.categoryId != targetCategoryId) {
                feedDao.updateCategory(feed.id, targetCategoryId)
                updatedCount++
            }
        }
        return ClassifyAllResult(updatedCount = updatedCount, failedCount = failedCount)
    }

    private suspend fun ensureUncategorizedCategory(existing: List<CategoryEntity>): CategoryEntity {
        existing.firstOrNull { it.name == PromptDefaults.UNCATEGORIZED }?.let { return it }
        val insertedId = categoryDao.insert(
            CategoryEntity(name = PromptDefaults.UNCATEGORIZED, sortOrder = 99, isSystemDefault = true)
        )
        if (insertedId != -1L) {
            categoryDao.getById(insertedId)?.let { return it }
        }
        return categoryDao.getByName(PromptDefaults.UNCATEGORIZED)
            ?: throw IllegalStateException("无法创建或读取默认「未分类」分类")
    }

    private fun isFatalAiConfigError(e: Exception): Boolean {
        if (e is IllegalArgumentException) return true
        val msg = e.message.orEmpty()
        return msg.contains("HTTP 401") || msg.contains("HTTP 403") || msg.contains("HTTP 404")
    }

    suspend fun translateTitleItems(items: List<TitleTranslationItem>): Int {
        val provider = resolveProviderForTask(AiTaskType.TRANSLATE_TITLES)
            ?: throw IllegalStateException("请先在「设置 → AI 服务商」填写 API Key")

        val candidates = items
            .filter { it.translatedTitle.isNullOrBlank() && !LanguageDetector.isPrimarilyChinese(it.title) }
            .take(20)
        if (candidates.isEmpty()) return 0

        val systemPrompt = """你是一位精准克制的新闻标题中文编译。将给定的外文新闻标题翻译为地道、简洁、符合纸媒风格的简体中文标题。
严格仅返回 JSON 数组，不要附带任何说明或代码块。格式：[{"id": 123, "translated": "中文标题"}]"""

        val userPrompt = buildString {
            appendLine("请翻译以下标题：")
            candidates.forEach { article ->
                appendLine("""{"id": ${article.id}, "title": ${json.encodeToString(article.title)}}""")
            }
        }

        val result = openAiClient.chatCompletion(
            baseUrl = provider.baseUrl,
            apiKey = provider.apiKey,
            modelId = provider.modelId,
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
            temperature = 0.2
        )
        recordUsage(provider, AiTaskType.TRANSLATE_TITLES, result.promptTokens, result.completionTokens, result.modelUsed)

        val translatedMap = TitleBatchParser.parse(result.content)
        var saved = 0
        for (candidate in candidates) {
            val translated = translatedMap[candidate.id]?.trim()
            if (!translated.isNullOrBlank()) {
                articleDao.updateTranslatedTitle(candidate.id, translated)
                saved++
            }
        }
        return saved
    }

    fun translateArticleStreaming(
        articleId: Long,
        forceRegenerate: Boolean = false
    ): Flow<TranslationStreamState> = flow {
        val article = articleDao.getById(articleId)
        if (article == null) {
            emit(TranslationStreamState.Error("文章不存在"))
            return@flow
        }

        // Strict cache hit: zero AI requests!
        if (!forceRegenerate && !article.translatedParagraphsJson.isNullOrBlank()) {
            val cached = runCatching {
                json.decodeFromString<List<TranslatedParagraph>>(article.translatedParagraphsJson)
            }.getOrNull()
            if (!cached.isNullOrEmpty()) {
                emit(TranslationStreamState.Completed(cached, fromCache = true))
                return@flow
            }
        }

        val provider = resolveProviderForTask(AiTaskType.TRANSLATE_ARTICLE)
        if (provider == null) {
            emit(TranslationStreamState.Error("请先在「设置 → AI 服务商」填写 API Key"))
            return@flow
        }

        val sourceText = article.fullTextContent?.takeIf { it.isNotBlank() } ?: article.rawContent
        val originalParagraphs = fullTextExtractor.extractCleanArticleParagraphs(sourceText, article.title)
            .ifEmpty { listOf(article.title) }

        val initialList = originalParagraphs.mapIndexed { idx, orig ->
            TranslatedParagraph(index = idx, original = orig, translated = "")
        }
        emit(TranslationStreamState.Loading(initialList))

        val prefs = preferencesRepository.getPreferences()
        val userPrompt = buildString {
            appendLine("文章标题：${article.title}")
            appendLine()
            originalParagraphs.forEachIndexed { idx, para ->
                appendLine("[[P$idx]] $para")
                appendLine()
            }
        }

        try {
            var latestList = initialList
            openAiClient.streamChatCompletion(
                baseUrl = provider.baseUrl,
                apiKey = provider.apiKey,
                modelId = provider.modelId,
                systemPrompt = prefs.prompts.translatePrompt,
                userPrompt = userPrompt,
                temperature = 0.25
            ).collect { event ->
                when (event) {
                    is SseStreamEvent.Delta -> {
                        val parsedMap = StreamingParagraphParser.parse(event.accumulated, originalParagraphs.size)
                        latestList = originalParagraphs.mapIndexed { idx, orig ->
                            TranslatedParagraph(
                                index = idx,
                                original = orig,
                                translated = parsedMap[idx].orEmpty()
                            )
                        }
                        emit(TranslationStreamState.Streaming(latestList))
                    }
                    is SseStreamEvent.Completed -> {
                        if (event.fullText.isBlank()) {
                            emit(TranslationStreamState.Error("翻译返回内容为空，请稍后重试"))
                            return@collect
                        }
                        val finalMap = StreamingParagraphParser.parse(event.fullText, originalParagraphs.size)
                        if (finalMap.isEmpty()) {
                            emit(TranslationStreamState.Error("未能解析出有效译文，请重试"))
                            return@collect
                        }
                        latestList = originalParagraphs.mapIndexed { idx, orig ->
                            TranslatedParagraph(
                                index = idx,
                                original = orig,
                                translated = finalMap[idx]?.ifBlank { orig } ?: orig
                            )
                        }
                        val serialized = json.encodeToString(latestList)
                        articleDao.updateTranslatedParagraphs(articleId, serialized)
                        recordUsage(
                            provider = provider,
                            taskType = AiTaskType.TRANSLATE_ARTICLE,
                            promptTokens = event.promptTokens,
                            completionTokens = event.completionTokens,
                            modelUsed = event.modelUsed
                        )
                        emit(TranslationStreamState.Completed(latestList, fromCache = false))
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(TranslationStreamState.Error(e.message ?: "翻译失败，请检查 AI 服务商配置或网络"))
        }
    }

    suspend fun summarizeArticle(
        articleId: Long,
        forceRegenerate: Boolean = false
    ): Pair<ArticleSummary, Boolean> {
        val article = articleDao.getById(articleId)
            ?: throw IllegalStateException("文章不存在")

        // Strict cache hit: zero AI requests!
        if (!forceRegenerate && !article.aiSummaryJson.isNullOrBlank()) {
            val cached = runCatching {
                json.decodeFromString<ArticleSummary>(article.aiSummaryJson)
            }.getOrNull()
            if (cached != null && cached.oneLineTakeaway.isNotBlank()) {
                return cached to true
            }
        }

        val provider = resolveProviderForTask(AiTaskType.SUMMARIZE_ARTICLE)
            ?: throw IllegalStateException("请先在「设置 → AI 服务商」填写 API Key")

        val sourceText = article.fullTextContent?.takeIf { it.isNotBlank() } ?: article.rawContent
        val cleanText = fullTextExtractor.extractCleanArticleParagraphs(sourceText, article.title)
            .joinToString("\n\n")
            .ifBlank { article.title }
            .take(12000)

        val prefs = preferencesRepository.getPreferences()
        val userPrompt = buildString {
            appendLine("文章标题：${article.title}")
            appendLine("文章正文：")
            appendLine(cleanText)
        }

        val result = openAiClient.chatCompletion(
            baseUrl = provider.baseUrl,
            apiKey = provider.apiKey,
            modelId = provider.modelId,
            systemPrompt = prefs.prompts.summaryPrompt,
            userPrompt = userPrompt,
            temperature = 0.2
        )
        val summary = ArticleSummaryParser.parse(result.content)
        articleDao.updateAiSummary(articleId, json.encodeToString(summary))
        recordUsage(provider, AiTaskType.SUMMARIZE_ARTICLE, result.promptTokens, result.completionTokens, result.modelUsed)
        return summary to false
    }

    suspend fun generateDailyBriefing(timeRange: BriefingTimeRange): DailyBriefingEntity {
        val provider = resolveProviderForTask(AiTaskType.DAILY_BRIEFING)
            ?: throw IllegalStateException("请先在「设置 → AI 服务商」填写 API Key")

        val rows: List<ArticleWithFeedRow> = when (timeRange) {
            BriefingTimeRange.ALL_UNREAD -> articleDao.getUnreadWithFeed(80)
            BriefingTimeRange.LAST_24H, BriefingTimeRange.LAST_48H -> {
                val since = System.currentTimeMillis() - timeRange.hours * 3600_000L
                articleDao.getRecentWithFeed(since, 80)
            }
        }
        if (rows.isEmpty()) {
            throw IllegalStateException("所选时间范围内暂无文章，请先刷新订阅源")
        }

        // Deduplicate by normalized title or URL before sending to LLM
        val deduped = deduplicateArticles(rows).take(60)
        val prefs = preferencesRepository.getPreferences()

        val userPrompt = buildString {
            appendLine("时间范围：${timeRange.label}，共筛选出 ${deduped.size} 篇候选文章。")
            appendLine("请整合生成今日跨领域头版晨报，务必在每条动态后附上 [[article:ID]] 引用标记：")
            appendLine()
            deduped.forEach { row ->
                val snippet = fullTextExtractor.extractCleanArticleParagraphs(
                    row.article.fullTextContent ?: row.article.rawContent,
                    row.article.title
                ).joinToString(" ").take(260)
                appendLine(
                    "[ID=${row.article.id} | 来源=${row.feedTitle} | 原分类=${row.categoryName ?: PromptDefaults.UNCATEGORIZED}] " +
                        "${row.article.title} — $snippet"
                )
            }
        }

        val result = openAiClient.chatCompletion(
            baseUrl = provider.baseUrl,
            apiKey = provider.apiKey,
            modelId = provider.modelId,
            systemPrompt = prefs.prompts.briefingPrompt,
            userPrompt = userPrompt,
            temperature = 0.3
        )
        recordUsage(provider, AiTaskType.DAILY_BRIEFING, result.promptTokens, result.completionTokens, result.modelUsed)

        val refIds = BriefingCitationParser.extractReferencedIds(result.content)
            .ifEmpty { deduped.take(5).map { it.article.id } }

        val entity = DailyBriefingEntity(
            dateString = LocalDate.now().format(dateFormatter),
            timeRangeHours = timeRange.hours,
            markdownContent = result.content.trim(),
            referencedArticleIdsJson = json.encodeToString(refIds),
            modelUsed = result.modelUsed,
            createdAt = System.currentTimeMillis()
        )
        val id = dailyBriefingDao.insert(entity)
        return entity.copy(id = id)
    }

    internal fun deduplicateArticles(rows: List<ArticleWithFeedRow>): List<ArticleWithFeedRow> {
        val seenUrls = mutableSetOf<String>()
        val seenNormalizedTitles = mutableSetOf<String>()
        val result = mutableListOf<ArticleWithFeedRow>()
        for (row in rows) {
            val normUrl = normalizeUrlForDedup(row.article.url)
            val normTitle = row.article.title.lowercase().replace(Regex("[^a-z0-9\\u4e00-\\u9fff]"), "")
            if (seenUrls.add(normUrl) && (normTitle.isBlank() || seenNormalizedTitles.add(normTitle))) {
                result.add(row)
            }
        }
        return result
    }

    private suspend fun recordUsage(
        provider: AiProviderEntity,
        taskType: AiTaskType,
        promptTokens: Int,
        completionTokens: Int,
        modelUsed: String
    ) {
        tokenUsageDao.insert(
            TokenUsageEntity(
                dateString = LocalDate.now().format(dateFormatter),
                providerName = provider.name,
                modelId = modelUsed,
                taskType = taskType.code,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                createdAt = System.currentTimeMillis()
            )
        )
    }

    companion object {
        private val TRACKING_PARAMS = setOf(
            "fbclid", "gclid", "dclid", "msclkid", "spm", "ref",
            "mc_cid", "mc_eid", "igshid", "yclid", "_hsenc", "_hsmi", "si", "share_token"
        )

        internal fun normalizeUrlForDedup(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            val parsed = trimmed.toHttpUrlOrNull()
                ?: return trimmed.lowercase().substringBefore('#')
            val builder = parsed.newBuilder()
                .fragment(null)
                .query(null)
            val keptParams = mutableListOf<Pair<String, String?>>()
            for (i in 0 until parsed.querySize) {
                val name = parsed.queryParameterName(i)
                val lower = name.lowercase()
                if (lower.startsWith("utm_") || lower in TRACKING_PARAMS) continue
                keptParams.add(name to parsed.queryParameterValue(i))
            }
            keptParams.sortedWith(compareBy({ it.first }, { it.second.orEmpty() }))
                .forEach { (k, v) -> builder.addQueryParameter(k, v) }
            return builder.build().toString().lowercase()
        }
    }
}
