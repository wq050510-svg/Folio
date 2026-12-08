package com.personal.folio

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.personal.folio.data.local.FolioDatabase
import com.personal.folio.data.network.NetworkClientProvider
import com.personal.folio.data.network.PersistentWebCookieJar
import com.personal.folio.data.preferences.UserPreferencesRepository
import com.personal.folio.data.repository.FolioRepository
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class FolioApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var repository: FolioRepository

    @Inject
    lateinit var database: FolioDatabase

    @Inject
    lateinit var networkClientProvider: NetworkClientProvider

    @Inject
    lateinit var preferencesRepository: UserPreferencesRepository

    @Inject
    lateinit var cookieJar: PersistentWebCookieJar

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e("FolioApplication", "Uncaught startup coroutine exception", throwable)
    }
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        appScope.launch {
            repository.ensureSeeded()
            repository.purgeExpiredBriefings()
        }
    }
}
