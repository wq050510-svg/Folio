package com.personal.folio.data.network

import android.webkit.CookieManager
import com.personal.folio.data.preferences.UserPreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class StoredCookieRecord(
    val host: String,
    val name: String,
    val value: String,
    val domain: String,
    val path: String = "/",
    val secure: Boolean = false
)

@Singleton
class PersistentWebCookieJar @Inject constructor(
    private val preferencesRepository: UserPreferencesRepository,
    private val json: Json
) : CookieJar {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()

    init {
        scope.launch { loadPersistedCookies() }
    }

    suspend fun loadPersistedCookies() {
        val raw = runCatching { preferencesRepository.getSyncedCookiesJson() }.getOrNull() ?: return
        if (raw.isBlank()) return
        val records = runCatching { json.decodeFromString<List<StoredCookieRecord>>(raw) }.getOrDefault(emptyList())
        records.groupBy { it.host }.forEach { (host, list) ->
            val cookies = list.mapNotNull { rec ->
                val isIpOrLocal = rec.domain.equals("localhost", ignoreCase = true) ||
                    rec.domain.all { it.isDigit() || it == '.' || it == ':' }
                runCatching {
                    Cookie.Builder()
                        .name(rec.name)
                        .value(rec.value)
                        .apply {
                            if (isIpOrLocal) hostOnlyDomain(rec.domain) else domain(rec.domain)
                            if (rec.secure) secure()
                        }
                        .path(rec.path)
                        .build()
                }.getOrNull()
            }.toMutableList()
            if (cookies.isNotEmpty()) {
                cookieStore[host] = cookies
            }
        }
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val host = url.host
        val existing = cookieStore.getOrPut(host) { mutableListOf() }
        synchronized(existing) {
            cookies.forEach { incoming ->
                existing.removeAll { it.name == incoming.name && it.domain == incoming.domain && it.path == incoming.path }
                existing.add(incoming)
            }
        }
        persistAsync()
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        val matched = mutableListOf<Cookie>()
        cookieStore.forEach { (_, list) ->
            synchronized(list) {
                list.removeAll { it.expiresAt < now }
                list.forEach { cookie ->
                    if (cookie.matches(url)) {
                        matched.add(cookie)
                    }
                }
            }
        }
        return matched
    }

    fun importFromCookieHeader(urlString: String, cookieHeader: String): Int {
        val httpUrl = urlString.toHttpUrlOrNull() ?: return 0
        if (cookieHeader.isBlank()) return 0
        val pairs = cookieHeader.split(";").mapNotNull { segment ->
            val trimmed = segment.trim()
            val eqIdx = trimmed.indexOf('=')
            if (eqIdx <= 0) null else {
                val name = trimmed.substring(0, eqIdx).trim()
                val value = trimmed.substring(eqIdx + 1).trim()
                if (name.isNotEmpty()) name to value else null
            }
        }
        if (pairs.isEmpty()) return 0
        val built = pairs.mapNotNull { (name, value) ->
            val host = httpUrl.host
            val isIpOrLocal = host.equals("localhost", ignoreCase = true) ||
                host.all { it.isDigit() || it == '.' || it == ':' }
            runCatching {
                Cookie.Builder()
                    .name(name)
                    .value(value)
                    .apply {
                        if (isIpOrLocal) hostOnlyDomain(host) else domain(host)
                        if (httpUrl.isHttps) secure()
                    }
                    .path("/")
                    .build()
            }.recoverCatching {
                Cookie.Builder()
                    .name(name)
                    .value(value)
                    .hostOnlyDomain(host)
                    .path("/")
                    .apply { if (httpUrl.isHttps) secure() }
                    .build()
            }.getOrNull()
        }
        if (built.isNotEmpty()) {
            saveFromResponse(httpUrl, built)
        }
        return built.size
    }

    fun syncFromWebViewCookieManager(urlString: String): Int {
        val cookieManager = runCatching { CookieManager.getInstance() }.getOrNull() ?: return 0
        cookieManager.flush()
        val cookieStr = cookieManager.getCookie(urlString).orEmpty()
        return importFromCookieHeader(urlString, cookieStr)
    }

    fun getCookieCountForUrl(urlString: String): Int {
        val httpUrl = urlString.toHttpUrlOrNull() ?: return 0
        return loadForRequest(httpUrl).size
    }

    fun clearAll() {
        cookieStore.clear()
        persistAsync()
    }

    private fun persistAsync() {
        scope.launch {
            val allRecords = mutableListOf<StoredCookieRecord>()
            cookieStore.forEach { (host, list) ->
                synchronized(list) {
                    list.forEach { cookie ->
                        allRecords.add(
                            StoredCookieRecord(
                                host = host,
                                name = cookie.name,
                                value = cookie.value,
                                domain = cookie.domain,
                                path = cookie.path,
                                secure = cookie.secure
                            )
                        )
                    }
                }
            }
            runCatching {
                preferencesRepository.saveSyncedCookiesJson(json.encodeToString(allRecords))
            }
        }
    }
}
