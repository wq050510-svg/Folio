package com.personal.folio.data.network

import android.util.Log
import com.personal.folio.data.preferences.UserPreferencesRepository
import com.personal.folio.domain.model.ProxySettings
import com.personal.folio.domain.model.TrafficChannel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

interface HttpClientSource {
    fun getRssClient(): OkHttpClient
    fun getAiClient(): OkHttpClient
    fun getDirectRssClient(): OkHttpClient = getRssClient()
    suspend fun awaitInitialized() {}

    suspend fun <T> executeRssRequest(
        request: Request,
        clientOverride: OkHttpClient? = null,
        block: suspend (Response) -> T
    ): T {
        if (clientOverride == null) {
            awaitInitialized()
        }
        val primary = clientOverride ?: getRssClient()
        val direct = if (clientOverride == null) getDirectRssClient() else null
        return executeRssRequestWithFallback(
            request = request,
            primaryClient = primary,
            directClient = direct,
            block = block
        )
    }
}

@Singleton
class NetworkClientProvider @Inject constructor(
    private val proxyRouteResolver: ProxyRouteResolver,
    private val cookieJar: PersistentWebCookieJar,
    preferencesRepository: UserPreferencesRepository
) : HttpClientSource {

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e("NetworkClientProvider", "Error collecting proxy settings", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val initialized = CompletableDeferred<Unit>()

    private val _aiRequestCount = AtomicInteger(0)
    val aiRequestCount: Int get() = _aiRequestCount.get()

    private val _rssRequestCount = AtomicInteger(0)
    val rssRequestCount: Int get() = _rssRequestCount.get()

    private val _clientGeneration = MutableStateFlow(1)
    val clientGeneration: StateFlow<Int> = _clientGeneration.asStateFlow()

    // Single shared OkHttpClient base so Dispatcher & ConnectionPool are shared across all derived clients.
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    private val rssUserAgentAndCountInterceptor = Interceptor { chain ->
        _rssRequestCount.incrementAndGet()
        val req = chain.request().newBuilder()
            .header(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 13; FolioReader/1.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
            )
            .build()
        chain.proceed(req)
    }

    private val httpsUpgradeOnlyInterceptor = HttpsUpgradeOnlyRedirectInterceptor()

    private val aiCountInterceptor = Interceptor { chain ->
        _aiRequestCount.incrementAndGet()
        chain.proceed(chain.request())
    }

    @Volatile
    private var hasAppliedInitialSettings = false

    @Volatile
    private var currentSettings: ProxySettings = ProxySettings()

    @Volatile
    private var _rssProxy: Proxy = Proxy.NO_PROXY
    val currentRssProxy: Proxy get() = _rssProxy

    @Volatile
    private var _aiProxy: Proxy = Proxy.NO_PROXY
    val currentAiProxy: Proxy get() = _aiProxy

    private val directRssClientInstance: OkHttpClient = buildRssClient(Proxy.NO_PROXY)

    @Volatile
    private var rssClientInstance: OkHttpClient = directRssClientInstance

    @Volatile
    private var aiClientInstance: OkHttpClient = buildAiClient(Proxy.NO_PROXY)

    init {
        scope.launch {
            try {
                preferencesRepository.preferencesFlow
                    .map { it.proxySettings }
                    .distinctUntilChanged()
                    .collect { settings ->
                        applyProxySettings(settings)
                    }
            } finally {
                initialized.complete(Unit)
            }
        }
    }

    override suspend fun awaitInitialized() {
        initialized.await()
    }

    @Synchronized
    fun applyProxySettings(settings: ProxySettings) {
        val isDuplicate = hasAppliedInitialSettings && settings == currentSettings
        if (isDuplicate) {
            initialized.complete(Unit)
            return
        }
        val previousRssProxy = _rssProxy
        val previousAiProxy = _aiProxy
        val settingsChanged = settings != currentSettings

        hasAppliedInitialSettings = true
        currentSettings = settings

        val newRssProxy = proxyRouteResolver.resolveProxy(settings, TrafficChannel.RSS_WEB)
        val newAiProxy = proxyRouteResolver.resolveProxy(settings, TrafficChannel.AI_API)
        _rssProxy = newRssProxy
        _aiProxy = newAiProxy

        if (newRssProxy != previousRssProxy) {
            rssClientInstance = if (newRssProxy == Proxy.NO_PROXY) {
                directRssClientInstance
            } else {
                buildRssClient(newRssProxy)
            }
        }
        if (newAiProxy != previousAiProxy) {
            aiClientInstance = buildAiClient(newAiProxy)
        }
        if (settingsChanged) {
            _clientGeneration.value += 1
        }
        initialized.complete(Unit)
    }

    override fun getRssClient(): OkHttpClient = rssClientInstance

    override fun getDirectRssClient(): OkHttpClient = directRssClientInstance

    override fun getAiClient(): OkHttpClient = aiClientInstance

    fun resetRequestCounters() {
        _aiRequestCount.set(0)
        _rssRequestCount.set(0)
    }

    private fun buildRssClient(proxy: Proxy): OkHttpClient =
        baseClient.newBuilder()
            .proxy(proxy)
            .cookieJar(cookieJar)
            .addInterceptor(rssUserAgentAndCountInterceptor)
            .addInterceptor(httpsUpgradeOnlyInterceptor)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()

    private fun buildAiClient(proxy: Proxy): OkHttpClient =
        baseClient.newBuilder()
            .proxy(proxy)
            .addInterceptor(aiCountInterceptor)
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .build()
}
