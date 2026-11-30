package com.personal.folio.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

@Serializable
@Entity(
    tableName = "categories",
    indices = [Index(value = ["name"], unique = true)]
)
data class CategoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val sortOrder: Int = 0,
    val isSystemDefault: Boolean = false
)

@Serializable
@Entity(
    tableName = "feeds",
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["feedUrl"], unique = true),
        Index(value = ["categoryId"])
    ]
)
data class FeedEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val title: String,
    val feedUrl: String,
    val siteUrl: String? = null,
    val description: String? = null,
    val iconUrl: String? = null,
    val categoryId: Long? = null,
    val etag: String? = null,
    val lastModified: String? = null,
    val autoFetchFullText: Boolean = false,
    val lastSyncedAt: Long = 0L,
    val lastError: String? = null
)

@Serializable
@Entity(
    tableName = "articles",
    foreignKeys = [
        ForeignKey(
            entity = FeedEntity::class,
            parentColumns = ["id"],
            childColumns = ["feedId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["guid"], unique = true),
        Index(value = ["feedId"]),
        Index(value = ["publishedAt"]),
        Index(value = ["isRead"]),
        Index(value = ["isStarred"])
    ]
)
data class ArticleEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val feedId: Long,
    val guid: String,
    val title: String,
    val translatedTitle: String? = null,
    val url: String,
    val author: String? = null,
    val publishedAt: Long = 0L,
    val rawContent: String = "",
    val fullTextContent: String? = null,
    val translatedParagraphsJson: String? = null,
    val aiSummaryJson: String? = null,
    val isRead: Boolean = false,
    val isStarred: Boolean = false,
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(
    tableName = "daily_briefings",
    indices = [Index(value = ["dateString"]), Index(value = ["createdAt"])]
)
data class DailyBriefingEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val dateString: String,
    val timeRangeHours: Int,
    val markdownContent: String,
    val referencedArticleIdsJson: String,
    val modelUsed: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Serializable
@Entity(tableName = "ai_providers")
data class AiProviderEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    val baseUrl: String,
    val apiKey: String = "",
    val modelId: String,
    val isDefault: Boolean = false,
    val taskRole: String = "ALL"
)

@Serializable
@Entity(
    tableName = "token_usage",
    indices = [Index(value = ["dateString"]), Index(value = ["createdAt"])]
)
data class TokenUsageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val dateString: String,
    val providerName: String,
    val modelId: String,
    val taskType: String,
    val promptTokens: Int,
    val completionTokens: Int,
    val createdAt: Long = System.currentTimeMillis()
)
