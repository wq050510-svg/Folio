package com.personal.folio.data.network

import com.personal.folio.data.preferences.UserPreferencesRepository
import com.personal.folio.domain.model.ProxySettings
import com.personal.folio.domain.model.TrafficChannel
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
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

interface HttpClientSource {
    fun getRssClient(): OkHttpClient
    fun getAiClient(): OkHttpClient
    fun getDirectRssClient(): OkHttpClient = getRssClient()
}

@Singleton
class NetworkClientProvider @Inject constructor(
    private val proxyRouteResolver: ProxyRouteResolver,
    private val cookieJar: PersistentWebCookieJar,
    preferencesRepository: UserPreferencesRepository
) : HttpClientSource {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _aiRequestCount = AtomicInteger(0)
    val aiRequestCount: Int get() = _aiRequestCount.get()

    private val _rssRequestCount = AtomicInteger(0)
    val rssRequestCount: Int get() = _rssRequestCount.get()

    private val _clientGeneration = MutableStateFlow(1)
    val clientGeneration: StateFlow<Int> = _clientGeneration.asStateFlow()

    @Volatile
    private var currentSettings: ProxySettings = ProxySettings()

    @Volatile
    private var _rssProxy: Proxy = Proxy.NO_PROXY
    val currentRssProxy: Proxy get() = _rssProxy

    @Volatile
    private var _aiProxy: Proxy = Proxy.NO_PROXY
    val currentAiProxy: Proxy get() = _aiProxy

    @Volatile
    private var rssClientInstance: OkHttpClient = buildRssClient(Proxy.NO_PROXY)

    @Volatile
    private var directRssClientInstance: OkHttpClient = buildRssClient(Proxy.NO_PROXY)

    @Volatile
    private var aiClientInstance: OkHttpClient = buildAiClient(Proxy.NO_PROXY)

    init {
        scope.launch {
            preferencesRepository.preferencesFlow
                .map { it.proxySettings }
                .distinctUntilChanged()
                .collect { settings ->
                    applyProxySettings(settings)
                }
        }
    }

    @Synchronized
    fun applyProxySettings(settings: ProxySettings) {
        currentSettings = settings
        val newRssProxy = proxyRouteResolver.resolveProxy(settings, TrafficChannel.RSS_WEB)
        val newAiProxy = proxyRouteResolver.resolveProxy(settings, TrafficChannel.AI_API)
        _rssProxy = newRssProxy
        _aiProxy = newAiProxy
        rssClientInstance = buildRssClient(newRssProxy)
        aiClientInstance = buildAiClient(newAiProxy)
        _clientGeneration.value += 1
    }

    override fun getRssClient(): OkHttpClient = rssClientInstance

    override fun getDirectRssClient(): OkHttpClient = directRssClientInstance

    override fun getAiClient(): OkHttpClient = aiClientInstance

    fun resetRequestCounters() {
        _aiRequestCount.set(0)
        _rssRequestCount.set(0)
    }

    private fun buildRssClient(proxy: Proxy): OkHttpClient {
        val countInterceptor = Interceptor { chain ->
            _rssRequestCount.incrementAndGet()
            val req = chain.request().newBuilder()
                .header(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 13; FolioReader/1.0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
                )
                .build()
            chain.proceed(req)
        }
        return OkHttpClient.Builder()
            .proxy(proxy)
            .cookieJar(cookieJar)
            .addInterceptor(countInterceptor)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    private fun buildAiClient(proxy: Proxy): OkHttpClient {
        val countInterceptor = Interceptor { chain ->
            _aiRequestCount.incrementAndGet()
            chain.proceed(chain.request())
        }
        return OkHttpClient.Builder()
            .proxy(proxy)
            .addInterceptor(countInterceptor)
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
