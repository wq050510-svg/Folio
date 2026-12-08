package com.personal.folio.data.network

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.Proxy
import java.nio.charset.Charset
import javax.net.ssl.SSLPeerUnverifiedException

const val MAX_RSS_RESPONSE_BYTES = 5 * 1024 * 1024 // 5 MB
const val MAX_HTML_RESPONSE_BYTES = 5 * 1024 * 1024 // 5 MB
const val MAX_AI_JSON_RESPONSE_BYTES = 2 * 1024 * 1024 // 2 MB

/**
 * Interceptor paired with `.followRedirects(true)` and `.followSslRedirects(false)`:
 * - Same-scheme redirects (HTTP->HTTP, HTTPS->HTTPS) are handled natively by OkHttp.
 * - Cross-scheme HTTP->HTTPS upgrades are safely followed (up to 5 hops).
 * - Cross-scheme HTTPS->HTTP downgrades are explicitly blocked to prevent cleartext leaks.
 */
class HttpsUpgradeOnlyRedirectInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        var currentRequest = chain.request()
        var response = chain.proceed(currentRequest)
        var upgradeCount = 0

        while (response.code in REDIRECT_CODES) {
            val location = response.header("Location")?.trim() ?: return response
            val targetUrl = currentRequest.url.resolve(location) ?: return response

            if (currentRequest.isHttps && !targetUrl.isHttps) {
                response.close()
                throw SSLPeerUnverifiedException("已拦截不安全的 HTTPS→HTTP 降级重定向: ${targetUrl.host}")
            }

            if (!currentRequest.isHttps && targetUrl.isHttps) {
                if (upgradeCount >= MAX_UPGRADE_REDIRECTS) {
                    response.close()
                    throw IOException("重定向次数过多")
                }
                upgradeCount++
                val nextMethod = when (response.code) {
                    307, 308 -> currentRequest.method
                    else -> if (currentRequest.method == "HEAD") "HEAD" else "GET"
                }
                val sameOrigin = currentRequest.url.host.equals(targetUrl.host, ignoreCase = true)
                val nextReqBuilder = currentRequest.newBuilder().url(targetUrl)
                if (nextMethod == "GET" || nextMethod == "HEAD") {
                    nextReqBuilder.method(nextMethod, null)
                    nextReqBuilder.removeHeader("Transfer-Encoding")
                    nextReqBuilder.removeHeader("Content-Length")
                    nextReqBuilder.removeHeader("Content-Type")
                }
                if (!sameOrigin) {
                    nextReqBuilder.removeHeader("Authorization")
                    nextReqBuilder.removeHeader("Cookie")
                }
                response.close()
                currentRequest = nextReqBuilder.build()
                response = chain.proceed(currentRequest)
                continue
            }

            return response
        }
        return response
    }

    companion object {
        private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private const val MAX_UPGRADE_REDIRECTS = 5
    }
}

fun isLoopbackProxy(proxy: Proxy?): Boolean {
    if (proxy == null || proxy == Proxy.NO_PROXY || proxy.type() == Proxy.Type.DIRECT) return false
    val addr = proxy.address() as? InetSocketAddress ?: return false
    return UrlSafetyValidator.isLoopbackHost(addr.hostString)
}

suspend fun <T> OkHttpClient.executeCancellable(
    request: Request,
    block: suspend (Response) -> T
): T {
    currentCoroutineContext().ensureActive()
    val call = newCall(request)
    val handle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
        if (cause != null) {
            call.cancel()
        }
    }
    return try {
        val response = call.execute()
        response.use { resp ->
            currentCoroutineContext().ensureActive()
            block(resp)
        }
    } catch (e: Throwable) {
        if (call.isCanceled()) {
            currentCoroutineContext().ensureActive()
        }
        throw e
    } finally {
        handle?.dispose()
    }
}

/**
 * Executes an RSS/Web request with coroutine cancellation binding.
 * Falls back from proxy to direct connection ONLY when:
 * 1. The primary attempt failed with [ConnectException]
 * 2. The call was NOT canceled
 * 3. A distinct [directClient] is available
 * 4. The primary client's configured proxy host is loopback (127.0.0.1 / ::1 / localhost)
 */
suspend fun <T> executeRssRequestWithFallback(
    request: Request,
    primaryClient: OkHttpClient,
    directClient: OkHttpClient?,
    block: suspend (Response) -> T
): T {
    currentCoroutineContext().ensureActive()
    val primaryCall = primaryClient.newCall(request)
    val primaryHandle = currentCoroutineContext()[Job]?.invokeOnCompletion { cause ->
        if (cause != null) primaryCall.cancel()
    }
    val response = try {
        primaryCall.execute()
    } catch (e: ConnectException) {
        primaryHandle?.dispose()
        val canFallback = !primaryCall.isCanceled() &&
            directClient != null &&
            directClient !== primaryClient &&
            isLoopbackProxy(primaryClient.proxy)
        if (canFallback) {
            return directClient.executeCancellable(request, block)
        }
        if (primaryCall.isCanceled()) {
            currentCoroutineContext().ensureActive()
        }
        throw e
    } catch (e: Throwable) {
        primaryHandle?.dispose()
        if (primaryCall.isCanceled()) {
            currentCoroutineContext().ensureActive()
        }
        throw e
    }

    return try {
        response.use { resp ->
            currentCoroutineContext().ensureActive()
            block(resp)
        }
    } finally {
        primaryHandle?.dispose()
    }
}

fun ResponseBody.readBoundedBytes(maxBytes: Int): ByteArray {
    val declaredLength = contentLength()
    if (declaredLength > maxBytes) {
        throw IOException("响应体过大 (${declaredLength / 1024} KB)，超过上限 ${maxBytes / (1024 * 1024)} MB")
    }
    val source = source()
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var total = 0
    while (true) {
        val read = source.read(buffer)
        if (read == -1) break
        total += read
        if (total > maxBytes) {
            throw IOException("响应体超过上限 ${maxBytes / (1024 * 1024)} MB")
        }
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

fun ResponseBody.readBoundedString(maxBytes: Int): String {
    val bytes = readBoundedBytes(maxBytes)
    val charset = contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
    return String(bytes, charset)
}

private val xmlEncodingAttrRegex = Regex(
    """(<\?xml[^>]*\bencoding\s*=\s*["'])([A-Za-z0-9._-]+)(["'])""",
    RegexOption.IGNORE_CASE
)

fun decodeXmlBytes(bytes: ByteArray, headerCharset: Charset?): String {
    if (bytes.isEmpty()) return ""
    val decoded = when {
        headerCharset != null -> String(bytes, headerCharset)
        bytes.size >= 3 &&
            (bytes[0].toInt() and 0xFF) == 0xEF &&
            (bytes[1].toInt() and 0xFF) == 0xBB &&
            (bytes[2].toInt() and 0xFF) == 0xBF ->
            String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        bytes.size >= 2 &&
            (bytes[0].toInt() and 0xFF) == 0xFE &&
            (bytes[1].toInt() and 0xFF) == 0xFF ->
            String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        bytes.size >= 2 &&
            (bytes[0].toInt() and 0xFF) == 0xFF &&
            (bytes[1].toInt() and 0xFF) == 0xFE ->
            String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        else -> {
            val prologSample = String(bytes, 0, minOf(bytes.size, 256), Charsets.ISO_8859_1)
            val declaredEncoding = xmlEncodingAttrRegex.find(prologSample)?.groupValues?.getOrNull(2)?.trim()
            val resolvedCharset = declaredEncoding?.let { name ->
                runCatching { Charset.forName(name) }.getOrNull()
            } ?: Charsets.UTF_8
            String(bytes, resolvedCharset)
        }
    }
    // Once decoded to a Unicode String, normalize XML prolog encoding to UTF-8 so downstream
    // string-based XML parsers (which re-encode Strings to UTF-8 bytes) do not mis-decode it.
    val prologMatch = xmlEncodingAttrRegex.find(decoded) ?: return decoded
    return decoded.replaceRange(
        prologMatch.range,
        "${prologMatch.groupValues[1]}UTF-8${prologMatch.groupValues[3]}"
    )
}
