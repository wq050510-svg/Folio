package com.personal.folio

import com.personal.folio.data.network.CookiePersistenceBackend
import com.personal.folio.data.network.HttpsUpgradeOnlyRedirectInterceptor
import com.personal.folio.data.network.PersistentWebCookieJar
import com.personal.folio.data.network.UrlSafetyValidator
import com.personal.folio.data.network.executeRssRequestWithFallback
import com.personal.folio.data.network.isLoopbackProxy
import com.personal.folio.data.network.readBoundedBytes
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLPeerUnverifiedException

class SecurityAndNetworkHardeningTest {

    private class InMemoryCookieBackend(var stored: String? = null) : CookiePersistenceBackend {
        override suspend fun readCookiesJson(): String? = stored
        override suspend fun writeCookiesJson(json: String) {
            stored = json
        }
    }

    @Test
    fun urlSafetyValidator_validatesSchemesLoopbackPrivateAndIpAddresses() {
        assertTrue(UrlSafetyValidator.isSafeHttpUrl("https://example.com/feed.xml"))
        assertTrue(UrlSafetyValidator.isSafeHttpUrl("http://localhost:8080/rss"))
        assertFalse(UrlSafetyValidator.isSafeHttpUrl("javascript:alert(1)"))
        assertFalse(UrlSafetyValidator.isSafeHttpUrl("file:///data/data/com.personal.folio/databases"))
        assertFalse(UrlSafetyValidator.isSafeHttpUrl("content://media/external/files/1"))
        assertFalse(UrlSafetyValidator.isSafeHttpUrl("intent://scan/#Intent;end"))
        assertFalse(UrlSafetyValidator.isSafeHttpUrl(""))

        assertTrue(UrlSafetyValidator.isLoopbackHost("127.0.0.1"))
        assertTrue(UrlSafetyValidator.isLoopbackHost("localhost"))
        assertTrue(UrlSafetyValidator.isLoopbackHost("::1"))
        assertTrue(UrlSafetyValidator.isLoopbackHost("[::1]"))
        assertFalse(UrlSafetyValidator.isLoopbackHost("192.168.1.10"))
        assertFalse(UrlSafetyValidator.isLoopbackHost("proxy.corp.example.com"))

        assertTrue(UrlSafetyValidator.isLocalOrPrivateHost("10.0.0.5"))
        assertTrue(UrlSafetyValidator.isLocalOrPrivateHost("192.168.1.100"))
        assertTrue(UrlSafetyValidator.isLocalOrPrivateHost("172.16.0.1"))
        assertTrue(UrlSafetyValidator.isLocalOrPrivateHost("172.31.255.254"))
        assertFalse(UrlSafetyValidator.isLocalOrPrivateHost("172.15.0.1"))
        assertFalse(UrlSafetyValidator.isLocalOrPrivateHost("172.32.0.1"))
        assertFalse(UrlSafetyValidator.isLocalOrPrivateHost("api.deepseek.com"))

        assertTrue(UrlSafetyValidator.isIpAddress("127.0.0.1"))
        assertTrue(UrlSafetyValidator.isIpAddress("2001:db8::1"))
        assertFalse(UrlSafetyValidator.isIpAddress("999.999.1.1"))
        assertFalse(UrlSafetyValidator.isIpAddress("example.com"))

        assertTrue(isLoopbackProxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", 7890))))
        assertTrue(isLoopbackProxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved("::1", 1080))))
        assertFalse(isLoopbackProxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("10.0.0.2", 8080))))
        assertFalse(isLoopbackProxy(Proxy.NO_PROXY))
    }

    @Test
    fun cookieJar_handlesExpiryHostOnlyCrossHostDedupMergeAndCaps() = runTest {
        var now = 1_000_000L
        val backend = InMemoryCookieBackend()
        val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }
        val jar = PersistentWebCookieJar(backend = backend, json = json, clock = { now }, autoLoad = false)

        // 1. importFromCookieHeader uses hostOnlyDomain so cookies do NOT leak to subdomains
        val imported = jar.importFromCookieHeader("https://example.com/article", "sid=abc123; theme=paper")
        assertEquals(2, imported)
        assertEquals(2, jar.loadForRequest("https://example.com/other".toHttpUrl()).size)
        assertEquals(0, jar.loadForRequest("https://sub.example.com/other".toHttpUrl()).size)

        // 2. Cross-host domain cookie rotation & expiry deletion remove stale duplicates
        val domainCookieV1 = Cookie.Builder()
            .name("auth")
            .value("v1")
            .domain("example.com")
            .path("/")
            .expiresAt(now + 60_000L)
            .build()
        jar.saveFromResponse("https://a.example.com/login".toHttpUrl(), listOf(domainCookieV1))
        assertEquals("v1", jar.loadForRequest("https://b.example.com/".toHttpUrl()).first { it.name == "auth" }.value)

        // Rotate from another subdomain -> only ONE auth cookie exists with v2
        val domainCookieV2 = Cookie.Builder()
            .name("auth")
            .value("v2")
            .domain("example.com")
            .path("/")
            .expiresAt(now + 60_000L)
            .build()
        jar.saveFromResponse("https://b.example.com/refresh".toHttpUrl(), listOf(domainCookieV2))
        val afterRotate = jar.loadForRequest("https://a.example.com/".toHttpUrl()).filter { it.name == "auth" }
        assertEquals(1, afterRotate.size)
        assertEquals("v2", afterRotate.single().value)

        // Expire via Set-Cookie with expiresAt <= now -> deleted immediately
        val deleteAuth = Cookie.Builder()
            .name("auth")
            .value("")
            .domain("example.com")
            .path("/")
            .expiresAt(now - 1_000L)
            .build()
        jar.saveFromResponse("https://c.example.com/logout".toHttpUrl(), listOf(deleteAuth))
        assertTrue(jar.loadForRequest("https://a.example.com/".toHttpUrl()).none { it.name == "auth" })

        // 3. Time-based expiry pruning in loadForRequest
        val shortLived = Cookie.Builder()
            .name("temp")
            .value("t1")
            .hostOnlyDomain("news.example.org")
            .path("/")
            .expiresAt(now + 5_000L)
            .build()
        jar.saveFromResponse("https://news.example.org/".toHttpUrl(), listOf(shortLived))
        assertEquals(1, jar.loadForRequest("https://news.example.org/".toHttpUrl()).size)
        now += 10_000L
        assertEquals(0, jar.loadForRequest("https://news.example.org/".toHttpUrl()).size)

        // 4. Persist & reload merges without overwriting newer in-memory cookies + supports legacy records
        jar.persistNow()
        val freshJar = PersistentWebCookieJar(backend = backend, json = json, clock = { now }, autoLoad = false)
        freshJar.importFromCookieHeader("https://example.com/", "sid=newer_in_memory")
        freshJar.loadPersistedCookies()
        val merged = freshJar.loadForRequest("https://example.com/".toHttpUrl()).associate { it.name to it.value }
        assertEquals("newer_in_memory", merged["sid"])
        assertEquals("paper", merged["theme"])

        // 5. Per-host cap (50) is enforced
        val manyCookies = (1..70).map { i ->
            Cookie.Builder()
                .name("c$i")
                .value("v$i")
                .hostOnlyDomain("capped.example.net")
                .path("/")
                .expiresAt(now + 60_000L)
                .build()
        }
        jar.saveFromResponse("https://capped.example.net/".toHttpUrl(), manyCookies)
        assertEquals(
            PersistentWebCookieJar.MAX_COOKIES_PER_HOST,
            jar.loadForRequest("https://capped.example.net/".toHttpUrl()).size
        )
    }

    @Test
    fun executeRssRequestWithFallback_fallsBackOnlyOnLoopbackConnectException() = runTest {
        val targetServer = MockWebServer()
        targetServer.start()
        try {
            // Find an unused local port to guarantee deterministic ConnectException
            val deadPort = ServerSocket(0).use { it.localPort }

            targetServer.enqueue(MockResponse().setResponseCode(200).setBody("direct-ok"))
            val deadLoopbackClient = OkHttpClient.Builder()
                .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", deadPort)))
                .connectTimeout(2, TimeUnit.SECONDS)
                .build()
            val directClient = OkHttpClient.Builder().build()

            // 1. Dead loopback proxy -> ConnectException -> falls back to directClient cleanly
            val request = Request.Builder().url(targetServer.url("/feed.xml")).build()
            val body = executeRssRequestWithFallback(request, deadLoopbackClient, directClient) { resp ->
                resp.body?.string().orEmpty()
            }
            assertEquals("direct-ok", body)

            // 2. Timeout through a live loopback proxy MUST NOT silently bypass the proxy!
            val slowProxy = MockWebServer()
            slowProxy.start()
            try {
                slowProxy.enqueue(
                    MockResponse()
                        .setResponseCode(200)
                        .setBodyDelay(1500, TimeUnit.MILLISECONDS)
                        .setBody("slow")
                )
                val timeoutLoopbackClient = OkHttpClient.Builder()
                    .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("127.0.0.1", slowProxy.port)))
                    .readTimeout(200, TimeUnit.MILLISECONDS)
                    .build()

                var timedOutWithoutBypass = false
                try {
                    executeRssRequestWithFallback(request, timeoutLoopbackClient, directClient) { resp ->
                        resp.body?.string().orEmpty()
                    }
                } catch (_: SocketTimeoutException) {
                    timedOutWithoutBypass = true
                }
                assertTrue("Timeout on proxy must NOT silently bypass to direct", timedOutWithoutBypass)
            } finally {
                slowProxy.shutdown()
            }
        } finally {
            targetServer.shutdown()
        }
    }

    @Test
    fun httpsUpgradeOnlyRedirectInterceptor_blocksHttpsToHttpDowngrade() {
        val client = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(false)
            .addInterceptor(HttpsUpgradeOnlyRedirectInterceptor())
            .addInterceptor { chain ->
                // Simulate an HTTPS server responding with a 302 downgrade redirect to HTTP
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "http://downgraded.example.com/rss.xml")
                    .body("".toResponseBody(null))
                    .build()
            }
            .build()

        var blocked = false
        try {
            client.newCall(Request.Builder().url("https://secure.example.com/rss.xml").build()).execute().close()
        } catch (_: SSLPeerUnverifiedException) {
            blocked = true
        }
        assertTrue("HTTPS->HTTP downgrade redirect must be blocked", blocked)
    }

    @Test
    fun readBoundedBytes_rejectsOversizedBodies() {
        val body = ByteArray(2048) { 0x41 }.toResponseBody(null)
        var threw = false
        try {
            body.readBoundedBytes(1024)
        } catch (_: java.io.IOException) {
            threw = true
        }
        assertTrue("Oversized body exceeding maxBytes must throw IOException", threw)
    }
}
