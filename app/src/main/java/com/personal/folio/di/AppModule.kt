package com.personal.folio.di

import android.content.Context
import androidx.room.Room
import androidx.work.WorkManager
import com.personal.folio.data.local.FolioDatabase
import com.personal.folio.data.local.dao.AiProviderDao
import com.personal.folio.data.local.dao.ArticleDao
import com.personal.folio.data.local.dao.CategoryDao
import com.personal.folio.data.local.dao.DailyBriefingDao
import com.personal.folio.data.local.dao.FeedDao
import com.personal.folio.data.local.dao.TokenUsageDao
import com.personal.folio.data.network.HttpClientSource
import com.personal.folio.data.network.NetworkClientProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.serialization.json.Json
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        prettyPrint = false
    }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): FolioDatabase =
        Room.databaseBuilder(
            context,
            FolioDatabase::class.java,
            FolioDatabase.DB_NAME
        ).fallbackToDestructiveMigration().build()

    @Provides
    fun provideCategoryDao(db: FolioDatabase): CategoryDao = db.categoryDao()

    @Provides
    fun provideFeedDao(db: FolioDatabase): FeedDao = db.feedDao()

    @Provides
    fun provideArticleDao(db: FolioDatabase): ArticleDao = db.articleDao()

    @Provides
    fun provideDailyBriefingDao(db: FolioDatabase): DailyBriefingDao = db.dailyBriefingDao()

    @Provides
    fun provideAiProviderDao(db: FolioDatabase): AiProviderDao = db.aiProviderDao()

    @Provides
    fun provideTokenUsageDao(db: FolioDatabase): TokenUsageDao = db.tokenUsageDao()

    @Provides
    @Singleton
    fun provideWorkManager(@ApplicationContext context: Context): WorkManager =
        WorkManager.getInstance(context)

    @Provides
    @Singleton
    fun provideHttpClientSource(provider: NetworkClientProvider): HttpClientSource = provider
}
