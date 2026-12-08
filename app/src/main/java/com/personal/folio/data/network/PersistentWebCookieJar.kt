package com.personal.folio.data.network

import android.util.Log
import android.webkit.CookieManager
import com.personal.folio.data.preferences.UserPreferencesRepository
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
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
    val secure: Boolean = false,
    val hostOnly: Boolean = true,
    val expiresAt: Long = Long.MAX_VALUE,
    val httpOnly: Boolean = false
)

internal interface CookiePersistenceBackend {
    suspend fun readCookiesJson(): String?
    suspend fun writeCookiesJson(json: String)
}

private class PreferencesCookieBackend(
    private val preferencesRepository: UserPreferencesRepository
) : CookiePersistenceBackend {
    override suspend fun readCookiesJson(): String? = preferencesRepository.getSyncedCookiesJson()
    override suspend fun writeCookiesJson(json: String) = preferencesRepository.saveSyncedCookiesJson(json)
}

@Singleton
class PersistentWebCookieJar internal constructor(
    private val backend: CookiePersistenceBackend,
    private val json: Json,
    private val clock: () -> Long = { System.currentTimeMillis() },
    autoLoad: Boolean = true
) : CookieJar {

    @Inject
    constructor(
        preferencesRepository: UserPreferencesRepository,
        json: Json
    ) : this(
        backend = PreferencesCookieBackend(preferencesRepository),
        json = json,
        clock = { System.currentTimeMillis() },
        autoLoad = true
    )

    private data class CookieKey(
        val domain: String,
        val path: String,
        val name: String
    )

    private data class StoredEntry(
        val cookie: Cookie,
        val updatedAt: Long
    )

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.e("PersistentWebCookieJar", "Cookie persistence error", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val persistMutex = Mutex()
    private val cookieStore = ConcurrentHashMap<CookieKey, StoredEntry>()

    @Volatile
    private var hasLoadedFromDisk = false

    init {
        if (autoLoad) {
            scope.launch { loadPersistedCookies() }
        }
    }

    suspend fun loadPersistedCookies() {
        persistMutex.withLock {
            loadPersistedCookiesLocked()
        }
    }

    private suspend fun loadPersistedCookiesLocked() {
        val raw = runCatching { backend.readCookiesJson() }.getOrNull()
        hasLoadedFromDisk = true
        if (raw.isNullOrBlank()) return
        val now = clock()
        val records = runCatching { json.decodeFromString<List<StoredCookieRecord>>(raw) }
            .getOrDefault(emptyList())
        for (rec in records) {
            if (rec.name.isBlank() || rec.domain.isBlank()) continue
            if (rec.expiresAt <= now) continue
            val forceHostOnly = rec.hostOnly ||
                UrlSafetyValidator.isLoopbackHost(rec.domain) ||
                UrlSafetyValidator.isIpAddress(rec.domain)
            val cookie = runCatching {
                Cookie.Builder()
                    .name(rec.name)
                    .value(rec.value)
                    .apply {
                        if (forceHostOnly) hostOnlyDomain(rec.domain) else domain(rec.domain)
                        if (rec.secure) secure()
                        if (rec.httpOnly) httpOnly()
                    }
                    .path(rec.path.ifBlank { "/" })
                    .expiresAt(rec.expiresAt)
                    .build()
            }.getOrNull() ?: continue

            val key = CookieKey(
                domain = cookie.domain.lowercase(),
                path = cookie.path,
                name = cookie.name
            )
            // Merge rather than overwrite: in-memory saves that happened before initial load win.
            cookieStore.putIfAbsent(key, StoredEntry(cookie, now))
        }
        enforceCapsLocked(now)
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (cookies.isEmpty()) return
        val now = clock()
        var mutated = false
        for (incoming in cookies) {
            val key = CookieKey(
                domain = incoming.domain.lowercase(),
                path = incoming.path,
                name = incoming.name
            )
            if (incoming.expiresAt <= now) {
                if (cookieStore.remove(key) != null) {
                    mutated = true
                }
            } else {
                cookieStore[key] = StoredEntry(incoming, now)
                mutated = true
            }
        }
        if (mutated) {
            enforceCapsLocked(now)
            persistAsync()
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = clock()
        val matched = mutableListOf<Cookie>()
        var pruned = false
        val iterator = cookieStore.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val cookie = entry.value.cookie
            if (cookie.expiresAt <= now) {
                iterator.remove()
                pruned = true
            } else if (cookie.matches(url)) {
                matched.add(cookie)
            }
        }
        if (pruned) {
            persistAsync()
        }
        return matched
    }

    fun importFromCookieHeader(urlString: String, cookieHeader: String): Int {
        val httpUrl = UrlSafetyValidator.parseHttpUrlOrNull(urlString) ?: return 0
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
        val host = httpUrl.host
        val built = pairs.mapNotNull { (name, value) ->
            runCatching {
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
        if (!UrlSafetyValidator.isSafeHttpUrl(urlString)) return 0
        val cookieManager = runCatching { CookieManager.getInstance() }.getOrNull() ?: return 0
        cookieManager.flush()
        val cookieStr = cookieManager.getCookie(urlString).orEmpty()
        return importFromCookieHeader(urlString, cookieStr)
    }

    fun getCookieCountForUrl(urlString: String): Int {
        val httpUrl = UrlSafetyValidator.parseHttpUrlOrNull(urlString) ?: return 0
        return loadForRequest(httpUrl).size
    }

    fun clearAll() {
        hasLoadedFromDisk = true
        cookieStore.clear()
        persistAsync()
    }

    internal suspend fun persistNow() {
        persistMutex.withLock {
            if (!hasLoadedFromDisk) {
                loadPersistedCookiesLocked()
            }
            val now = clock()
            val allRecords = cookieStore.values
                .asSequence()
                .map { it.cookie }
                .filter { it.expiresAt > now }
                .map { cookie ->
                    StoredCookieRecord(
                        host = cookie.domain,
                        name = cookie.name,
                        value = cookie.value,
                        domain = cookie.domain,
                        path = cookie.path,
                        secure = cookie.secure,
                        hostOnly = cookie.hostOnly,
                        expiresAt = cookie.expiresAt,
                        httpOnly = cookie.httpOnly
                    )
                }
                .toList()
            runCatching {
                backend.writeCookiesJson(json.encodeToString(allRecords))
            }
        }
    }

    private fun enforceCapsLocked(now: Long) {
        // 1. Prune expired
        val iter = cookieStore.entries.iterator()
        while (iter.hasNext()) {
            if (iter.next().value.cookie.expiresAt <= now) {
                iter.remove()
            }
        }

        // 2. Enforce per-domain cap
        val byDomain = cookieStore.entries.groupBy { it.key.domain }
        for ((_, entries) in byDomain) {
            if (entries.size > MAX_COOKIES_PER_HOST) {
                val excess = entries.size - MAX_COOKIES_PER_HOST
                entries.sortedBy { it.value.updatedAt }
                    .take(excess)
                    .forEach { cookieStore.remove(it.key) }
            }
        }

        // 3. Enforce global cap
        if (cookieStore.size > MAX_TOTAL_COOKIES) {
            val excess = cookieStore.size - MAX_TOTAL_COOKIES
            cookieStore.entries
                .sortedBy { it.value.updatedAt }
                .take(excess)
                .forEach { cookieStore.remove(it.key) }
        }
    }

    private fun persistAsync() {
        scope.launch {
            persistNow()
        }
    }

    companion object {
        const val MAX_COOKIES_PER_HOST = 50
        const val MAX_TOTAL_COOKIES = 500
    }
}
