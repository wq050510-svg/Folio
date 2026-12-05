package com.personal.folio.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.personal.folio.data.local.entity.AiProviderEntity
import com.personal.folio.data.local.entity.ArticleEntity
import com.personal.folio.data.local.entity.CategoryEntity
import com.personal.folio.data.local.entity.DailyBriefingEntity
import com.personal.folio.data.local.entity.FeedEntity
import com.personal.folio.data.local.entity.TokenUsageEntity
import kotlinx.coroutines.flow.Flow

data class ArticleWithFeedRow(
    @Embedded val article: ArticleEntity,
    val feedTitle: String,
    val feedSiteUrl: String?,
    val feedAutoFetchFullText: Boolean,
    val categoryId: Long?,
    val categoryName: String?
)

data class FeedArticleRow(
    val id: Long,
    val feedId: Long,
    val title: String,
    val translatedTitle: String?,
    val url: String,
    val publishedAt: Long,
    val isRead: Boolean,
    val isStarred: Boolean,
    val feedTitle: String,
    val categoryId: Long?,
    val categoryName: String?
)

data class FeedWithUnreadCountRow(
    @Embedded val feed: FeedEntity,
    val unreadCount: Int,
    val categoryName: String?
)

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories ORDER BY sortOrder ASC, id ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY sortOrder ASC, id ASC")
    suspend fun getAll(): List<CategoryEntity>

    @Query("SELECT * FROM categories WHERE name = :name LIMIT 1")
    suspend fun getByName(name: String): CategoryEntity?

    @Query("SELECT * FROM categories WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): CategoryEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(category: CategoryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllReplace(categories: List<CategoryEntity>)

    @Update
    suspend fun update(category: CategoryEntity)

    @Delete
    suspend fun delete(category: CategoryEntity)

    @Query("DELETE FROM categories")
    suspend fun deleteAll()
}

@Dao
interface FeedDao {
    @Query("""
        SELECT f.*,
            (SELECT COUNT(*) FROM articles a WHERE a.feedId = f.id AND a.isRead = 0) AS unreadCount,
            c.name AS categoryName
        FROM feeds f
        LEFT JOIN categories c ON f.categoryId = c.id
        ORDER BY c.sortOrder ASC, f.title COLLATE NOCASE ASC
    """)
    fun observeFeedsWithUnreadCount(): Flow<List<FeedWithUnreadCountRow>>

    @Query("SELECT * FROM feeds ORDER BY title COLLATE NOCASE ASC")
    suspend fun getAll(): List<FeedEntity>

    @Query("SELECT * FROM feeds WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): FeedEntity?

    @Query("SELECT * FROM feeds WHERE feedUrl = :feedUrl LIMIT 1")
    suspend fun getByUrl(feedUrl: String): FeedEntity?

    @Query("SELECT * FROM feeds WHERE categoryId = :categoryId")
    suspend fun getByCategory(categoryId: Long): List<FeedEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(feed: FeedEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllReplace(feeds: List<FeedEntity>)

    @Update
    suspend fun update(feed: FeedEntity)

    @Query("UPDATE feeds SET categoryId = :categoryId WHERE id = :feedId")
    suspend fun updateCategory(feedId: Long, categoryId: Long?)

    @Query("UPDATE feeds SET autoFetchFullText = :enabled WHERE id = :feedId")
    suspend fun updateAutoFetchFullText(feedId: Long, enabled: Boolean)

    @Query("UPDATE feeds SET etag = :etag, lastModified = :lastModified, lastSyncedAt = :syncedAt, lastError = NULL WHERE id = :feedId")
    suspend fun updateSyncSuccess(feedId: Long, etag: String?, lastModified: String?, syncedAt: Long)

    @Query("UPDATE feeds SET lastError = :error, lastSyncedAt = :syncedAt WHERE id = :feedId")
    suspend fun updateSyncError(feedId: Long, error: String, syncedAt: Long)

    @Delete
    suspend fun delete(feed: FeedEntity)

    @Query("DELETE FROM feeds WHERE id = :feedId")
    suspend fun deleteById(feedId: Long)

    @Query("DELETE FROM feeds")
    suspend fun deleteAll()
}

@Dao
interface ArticleDao {
    @Query("""
        SELECT a.*,
            f.title AS feedTitle,
            f.siteUrl AS feedSiteUrl,
            f.autoFetchFullText AS feedAutoFetchFullText,
            f.categoryId AS categoryId,
            c.name AS categoryName
        FROM articles a
        INNER JOIN feeds f ON a.feedId = f.id
        LEFT JOIN categories c ON f.categoryId = c.id
        ORDER BY a.publishedAt DESC, a.createdAt DESC
    """)
    fun observeAllWithFeed(): Flow<List<ArticleWithFeedRow>>

    @Query("""
        SELECT a.id AS id,
            a.feedId AS feedId,
            a.title AS title,
            a.translatedTitle AS translatedTitle,
            a.url AS url,
            a.publishedAt AS publishedAt,
            a.isRead AS isRead,
            a.isStarred AS isStarred,
            f.title AS feedTitle,
            f.categoryId AS categoryId,
            c.name AS categoryName
        FROM articles a
        INNER JOIN feeds f ON a.feedId = f.id
        LEFT JOIN categories c ON f.categoryId = c.id
        ORDER BY a.publishedAt DESC, a.createdAt DESC
    """)
    fun observeFeedArticles(): Flow<List<FeedArticleRow>>

    @Query("""
        SELECT a.*,
            f.title AS feedTitle,
            f.siteUrl AS feedSiteUrl,
            f.autoFetchFullText AS feedAutoFetchFullText,
            f.categoryId AS categoryId,
            c.name AS categoryName
        FROM articles a
        INNER JOIN feeds f ON a.feedId = f.id
        LEFT JOIN categories c ON f.categoryId = c.id
        WHERE a.id = :articleId
        LIMIT 1
    """)
    fun observeArticleWithFeed(articleId: Long): Flow<ArticleWithFeedRow?>

    @Query("""
        SELECT a.*,
            f.title AS feedTitle,
            f.siteUrl AS feedSiteUrl,
            f.autoFetchFullText AS feedAutoFetchFullText,
            f.categoryId AS categoryId,
            c.name AS categoryName
        FROM articles a
        INNER JOIN feeds f ON a.feedId = f.id
        LEFT JOIN categories c ON f.categoryId = c.id
        WHERE a.id = :articleId
        LIMIT 1
    """)
    suspend fun getArticleWithFeed(articleId: Long): ArticleWithFeedRow?

    @Query("""
        SELECT a.*,
            f.title AS feedTitle,
            f.siteUrl AS feedSiteUrl,
            f.autoFetchFullText AS feedAutoFetchFullText,
            f.categoryId AS categoryId,
            c.name AS categoryName
        FROM articles a
        INNER JOIN feeds f ON a.feedId = f.id
        LEFT JOIN categories c ON f.categoryId = c.id
        WHERE a.id IN (:ids)
    """)
    suspend fun getArticlesWithFeedByIds(ids: List<Long>): List<ArticleWithFeedRow>

    @Query("""
        SELECT a.*,
            f.title AS feedTitle,
            f.siteUrl AS feedSiteUrl,
            f.autoFetchFullText AS feedAutoFetchFullText,
            f.categoryId AS categoryId,
            c.name AS categoryName
        FROM articles a
        INNER JOIN feeds f ON a.feedId = f.id
        LEFT JOIN categories c ON f.categoryId = c.id
        WHERE a.publishedAt >= :sinceMillis OR a.createdAt >= :sinceMillis
        ORDER BY a.publishedAt DESC
        LIMIT :limit
    """)
    suspend fun getRecentWithFeed(sinceMillis: Long, limit: Int = 80): List<ArticleWithFeedRow>

    @Query("""
        SELECT a.*,
            f.title AS feedTitle,
            f.siteUrl AS feedSiteUrl,
            f.autoFetchFullText AS feedAutoFetchFullText,
            f.categoryId AS categoryId,
            c.name AS categoryName
        FROM articles a
        INNER JOIN feeds f ON a.feedId = f.id
        LEFT JOIN categories c ON f.categoryId = c.id
        WHERE a.isRead = 0
        ORDER BY a.publishedAt DESC
        LIMIT :limit
    """)
    suspend fun getUnreadWithFeed(limit: Int = 80): List<ArticleWithFeedRow>

    @Query("SELECT * FROM articles ORDER BY publishedAt DESC")
    suspend fun getAll(): List<ArticleEntity>

    @Query("SELECT * FROM articles WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): ArticleEntity?

    @Query("SELECT * FROM articles WHERE feedId = :feedId ORDER BY publishedAt DESC LIMIT :limit")
    suspend fun getLatestByFeed(feedId: Long, limit: Int = 5): List<ArticleEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnore(articles: List<ArticleEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllReplace(articles: List<ArticleEntity>)

    @Query("UPDATE articles SET isRead = :isRead WHERE id = :articleId")
    suspend fun setRead(articleId: Long, isRead: Boolean)

    @Query("UPDATE articles SET isStarred = :isStarred WHERE id = :articleId")
    suspend fun setStarred(articleId: Long, isStarred: Boolean)

    @Query("SELECT id FROM articles WHERE isRead = 0")
    suspend fun getAllUnreadIds(): List<Long>

    @Query("SELECT id FROM articles WHERE feedId IN (SELECT id FROM feeds WHERE categoryId = :categoryId) AND isRead = 0")
    suspend fun getCategoryUnreadIds(categoryId: Long): List<Long>

    @Query("SELECT id FROM articles WHERE feedId = :feedId AND isRead = 0")
    suspend fun getFeedUnreadIds(feedId: Long): List<Long>

    @Query("SELECT id FROM articles WHERE isStarred = 1 AND isRead = 0")
    suspend fun getStarredUnreadIds(): List<Long>

    @Query("UPDATE articles SET isRead = :isRead WHERE id IN (:articleIds)")
    suspend fun setReadForIds(articleIds: List<Long>, isRead: Boolean)

    @Query("UPDATE articles SET isRead = 1 WHERE isRead = 0")
    suspend fun markAllRead()

    @Query("UPDATE articles SET isRead = 1 WHERE feedId IN (SELECT id FROM feeds WHERE categoryId = :categoryId) AND isRead = 0")
    suspend fun markCategoryRead(categoryId: Long)

    @Query("UPDATE articles SET isRead = 1 WHERE feedId = :feedId AND isRead = 0")
    suspend fun markFeedRead(feedId: Long)

    @Query("UPDATE articles SET isRead = 1 WHERE isStarred = 1 AND isRead = 0")
    suspend fun markStarredRead()

    @Query("UPDATE articles SET translatedTitle = :translatedTitle WHERE id = :articleId")
    suspend fun updateTranslatedTitle(articleId: Long, translatedTitle: String)

    @Query("UPDATE articles SET fullTextContent = :fullText WHERE id = :articleId")
    suspend fun updateFullText(articleId: Long, fullText: String)

    @Query("UPDATE articles SET translatedParagraphsJson = :json WHERE id = :articleId")
    suspend fun updateTranslatedParagraphs(articleId: Long, json: String?)

    @Query("UPDATE articles SET aiSummaryJson = :json WHERE id = :articleId")
    suspend fun updateAiSummary(articleId: Long, json: String?)

    @Query("DELETE FROM articles")
    suspend fun deleteAll()
}

@Dao
interface DailyBriefingDao {
    @Query("SELECT * FROM daily_briefings ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<DailyBriefingEntity>>

    @Query("SELECT * FROM daily_briefings ORDER BY createdAt DESC LIMIT 1")
    fun observeLatest(): Flow<DailyBriefingEntity?>

    @Query("SELECT * FROM daily_briefings ORDER BY createdAt DESC")
    suspend fun getAll(): List<DailyBriefingEntity>

    @Query("SELECT * FROM daily_briefings WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): DailyBriefingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(briefing: DailyBriefingEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllReplace(briefings: List<DailyBriefingEntity>)

    @Query("DELETE FROM daily_briefings WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM daily_briefings WHERE dateString < :todayDateString")
    suspend fun deleteBeforeDate(todayDateString: String): Int

    @Query("DELETE FROM daily_briefings")
    suspend fun deleteAll()
}

@Dao
interface AiProviderDao {
    @Query("SELECT * FROM ai_providers ORDER BY isDefault DESC, id ASC")
    fun observeAll(): Flow<List<AiProviderEntity>>

    @Query("SELECT * FROM ai_providers ORDER BY isDefault DESC, id ASC")
    suspend fun getAll(): List<AiProviderEntity>

    @Query("SELECT * FROM ai_providers WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): AiProviderEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(provider: AiProviderEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllReplace(providers: List<AiProviderEntity>)

    @Update
    suspend fun update(provider: AiProviderEntity)

    @Query("UPDATE ai_providers SET isDefault = 0")
    suspend fun clearDefault()

    @Query("UPDATE ai_providers SET isDefault = 1 WHERE id = :id")
    suspend fun setDefault(id: Long)

    @Delete
    suspend fun delete(provider: AiProviderEntity)

    @Query("DELETE FROM ai_providers")
    suspend fun deleteAll()
}

@Dao
interface TokenUsageDao {
    @Query("SELECT * FROM token_usage ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<TokenUsageEntity>>

    @Query("SELECT * FROM token_usage ORDER BY createdAt DESC")
    suspend fun getAll(): List<TokenUsageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(usage: TokenUsageEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAllReplace(usages: List<TokenUsageEntity>)

    @Query("DELETE FROM token_usage")
    suspend fun deleteAll()
}
