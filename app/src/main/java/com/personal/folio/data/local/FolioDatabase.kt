package com.personal.folio.data.local

import androidx.room.Database
import androidx.room.RoomDatabase
import com.personal.folio.data.local.dao.AiProviderDao
import com.personal.folio.data.local.dao.ArticleDao
import com.personal.folio.data.local.dao.CategoryDao
import com.personal.folio.data.local.dao.DailyBriefingDao
import com.personal.folio.data.local.dao.FeedDao
import com.personal.folio.data.local.dao.TokenUsageDao
import com.personal.folio.data.local.entity.AiProviderEntity
import com.personal.folio.data.local.entity.ArticleEntity
import com.personal.folio.data.local.entity.CategoryEntity
import com.personal.folio.data.local.entity.DailyBriefingEntity
import com.personal.folio.data.local.entity.FeedEntity
import com.personal.folio.data.local.entity.TokenUsageEntity
import com.personal.folio.domain.model.PromptDefaults
import com.personal.folio.domain.model.TaskRole

@Database(
    entities = [
        CategoryEntity::class,
        FeedEntity::class,
        ArticleEntity::class,
        DailyBriefingEntity::class,
        AiProviderEntity::class,
        TokenUsageEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class FolioDatabase : RoomDatabase() {
    abstract fun categoryDao(): CategoryDao
    abstract fun feedDao(): FeedDao
    abstract fun articleDao(): ArticleDao
    abstract fun dailyBriefingDao(): DailyBriefingDao
    abstract fun aiProviderDao(): AiProviderDao
    abstract fun tokenUsageDao(): TokenUsageDao

    companion object {
        const val DB_NAME = "folio_database.db"
    }
}

object FolioSeedData {
    fun defaultCategories(): List<CategoryEntity> =
        PromptDefaults.SYSTEM_CATEGORIES.mapIndexed { index, name ->
            CategoryEntity(
                name = name,
                sortOrder = index + 1,
                isSystemDefault = true
            )
        }

    fun defaultAiProviders(): List<AiProviderEntity> = listOf(
        AiProviderEntity(
            name = "Gemini",
            baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai/",
            apiKey = "",
            modelId = "gemini-3.8-flash",
            isDefault = true,
            taskRole = TaskRole.ALL.code
        ),
        AiProviderEntity(
            name = "DeepSeek",
            baseUrl = "https://api.deepseek.com",
            apiKey = "",
            modelId = "deepseek-flash",
            isDefault = false,
            taskRole = TaskRole.ALL.code
        ),
        AiProviderEntity(
            name = "自定义 OpenAI 兼容",
            baseUrl = "https://api.openai.com/v1",
            apiKey = "",
            modelId = "gpt-4o-mini",
            isDefault = false,
            taskRole = TaskRole.ALL.code
        )
    )
}
