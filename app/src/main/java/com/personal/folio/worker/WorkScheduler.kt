package com.personal.folio.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.personal.folio.data.repository.FolioRepository
import com.personal.folio.domain.model.BriefingTimeRange
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@HiltWorker
class FeedRefreshWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val repository: FolioRepository
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        return runCatching {
            repository.syncAllFeeds()
            Result.success()
        }.getOrElse { Result.retry() }
    }
}

@HiltWorker
class DailyBriefingWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val repository: FolioRepository
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        return runCatching {
            repository.purgeExpiredBriefings()
            repository.syncAllFeeds()
            repository.generateDailyBriefing(BriefingTimeRange.LAST_24H)
            Result.success()
        }.getOrElse { Result.failure() }
    }
}

@Singleton
class WorkScheduler @Inject constructor(
    private val workManager: WorkManager
) {
    fun scheduleFeedRefresh(enabled: Boolean, intervalHours: Int) {
        if (!enabled) {
            workManager.cancelUniqueWork(WORK_FEED_REFRESH)
            return
        }
        val request = PeriodicWorkRequestBuilder<FeedRefreshWorker>(
            intervalHours.coerceAtLeast(1).toLong(),
            TimeUnit.HOURS
        ).build()
        workManager.enqueueUniquePeriodicWork(
            WORK_FEED_REFRESH,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    fun scheduleDailyBriefing(enabled: Boolean, hour: Int, minute: Int) {
        if (!enabled) {
            workManager.cancelUniqueWork(WORK_DAILY_BRIEFING)
            return
        }
        val now = LocalDateTime.now()
        var target = now.with(LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59)))
        if (!target.isAfter(now)) {
            target = target.plusDays(1)
        }
        val initialDelayMinutes = Duration.between(now, target).toMinutes().coerceAtLeast(1)
        val request = PeriodicWorkRequestBuilder<DailyBriefingWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(initialDelayMinutes, TimeUnit.MINUTES)
            .build()
        workManager.enqueueUniquePeriodicWork(
            WORK_DAILY_BRIEFING,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    companion object {
        const val WORK_FEED_REFRESH = "folio_periodic_feed_refresh"
        const val WORK_DAILY_BRIEFING = "folio_periodic_daily_briefing"
    }
}
