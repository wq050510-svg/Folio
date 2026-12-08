package com.personal.folio.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.personal.folio.data.repository.FolioRepository
import com.personal.folio.domain.model.BriefingTimeRange
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.CancellationException
import java.time.Duration
import java.time.LocalTime
import java.time.ZonedDateTime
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
        return try {
            repository.ensureNetworkReady()
            repository.syncAllFeeds()
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.retry()
        }
    }
}

@HiltWorker
class DailyBriefingWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted workerParams: WorkerParameters,
    private val repository: FolioRepository
) : CoroutineWorker(appContext, workerParams) {
    override suspend fun doWork(): Result {
        return try {
            repository.ensureNetworkReady()
            repository.syncAllFeeds()
            val created = repository.generateDailyBriefing(BriefingTimeRange.LAST_24H)
            // Only purge previous days' briefings after the new briefing succeeds
            repository.purgeExpiredBriefings(created.dateString)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Result.failure()
        }
    }
}

@Singleton
class WorkScheduler @Inject constructor(
    private val workManager: WorkManager
) {
    private val connectedNetworkConstraints: Constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()

    fun scheduleFeedRefresh(enabled: Boolean, intervalHours: Int) {
        if (!enabled) {
            workManager.cancelUniqueWork(WORK_FEED_REFRESH)
            return
        }
        val request = PeriodicWorkRequestBuilder<FeedRefreshWorker>(
            intervalHours.coerceIn(1, 24).toLong(),
            TimeUnit.HOURS
        )
            .setConstraints(connectedNetworkConstraints)
            .build()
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
        val now = ZonedDateTime.now()
        var target = now.with(LocalTime.of(hour.coerceIn(0, 23), minute.coerceIn(0, 59)))
        if (!target.isAfter(now)) {
            target = target.plusDays(1)
        }
        val initialDelayMinutes = Duration.between(now, target).toMinutes().coerceAtLeast(1)
        val request = PeriodicWorkRequestBuilder<DailyBriefingWorker>(24, TimeUnit.HOURS)
            .setInitialDelay(initialDelayMinutes, TimeUnit.MINUTES)
            .setConstraints(connectedNetworkConstraints)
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
