package com.personal.folio.data.rss

import com.personal.folio.data.network.HttpClientSource
import com.personal.folio.domain.model.DiscoveredFeed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class FeedDiscoveryService @Inject constructor(
    private val networkClientProvider: HttpClientSource
) {
    suspend fun discoverFeeds(
        rawInputUrl: String,
        clientOverride: OkHttpClient? = null
    ): List<DiscoveredFeed> = withContext(Dispatchers.IO) {
        val normalizedUrl = normalizeUrl(rawInputUrl)
        val client = clientOverride ?: networkClientProvider.getRssClient()
        val request = Request.Builder()
            .url(normalizedUrl)
            .header("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml, text/html;q=0.9, */*;q=0.8")
            .build()

        val response = try {
            client.newCall(request).execute()
        } catch (e: java.io.IOException) {
            val direct = if (clientOverride == null && client.proxy != null && client.proxy != java.net.Proxy.NO_PROXY) {
                networkClientProvider.getDirectRssClient()
            } else null
            if (direct != null && direct !== client) {
                direct.newCall(request).execute()
            } else {
                throw e
            }
        }

        response.use { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code}: 无法访问该地址")
            }
            val finalUrl = resp.request.url.toString()
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            val body = resp.body?.string().orEmpty()

            if (looksLikeFeedXml(contentType, body)) {
                val quickTitle = extractQuickXmlTitle(body) ?: finalUrl
                return@withContext listOf(
                    DiscoveredFeed(
                        feedUrl = finalUrl,
                        title = quickTitle,
                        siteUrl = finalUrl
                    )
                )
            }

            val discovered = discoverFromHtml(body, finalUrl)
            if (discovered.isNotEmpty()) {
                return@withContext discovered
            }

            throw IllegalStateException("未在该网页中探测到 RSS / Atom 订阅链接")
        }
    }

    fun discoverFromHtml(html: String, baseUrl: String): List<DiscoveredFeed> {
        val doc = Jsoup.parse(html, baseUrl)
        val pageTitle = doc.title().trim().ifEmpty { baseUrl }
        val results = mutableListOf<DiscoveredFeed>()
        val seenUrls = mutableSetOf<String>()

        val linkElements = doc.select("link[rel~=(?i)\\balternate\\b]")
        for (el in linkElements) {
            val type = el.attr("type").lowercase().trim()
            val isFeedType = type.contains("rss") ||
                type.contains("atom") ||
                type.contains("rdf+xml") ||
                type == "application/xml" ||
                type == "text/xml"
            if (!isFeedType) continue

            val absHref = el.absUrl("href").ifBlank { el.attr("href").trim() }
            if (absHref.isBlank() || !seenUrls.add(absHref)) continue

            val title = el.attr("title").trim().ifEmpty { pageTitle }
            results.add(
                DiscoveredFeed(
                    feedUrl = absHref,
                    title = title,
                    siteUrl = baseUrl
                )
            )
        }
        return results
    }

    fun normalizeUrl(input: String): String {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("请输入有效的网址")
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    private fun looksLikeFeedXml(contentType: String, body: String): Boolean {
        val sample = body.trimStart().take(500).lowercase()
        if (sample.contains("<rss") || sample.contains("<feed") || sample.contains("<rdf:rdf")) {
            return true
        }
        if ((contentType.contains("rss") || contentType.contains("atom")) && !sample.startsWith("<!doctype html")) {
            return true
        }
        return false
    }

    private fun extractQuickXmlTitle(xml: String): String? {
        return runCatching {
            val doc = Jsoup.parse(xml, "", org.jsoup.parser.Parser.xmlParser())
            doc.selectFirst("channel > title, feed > title")?.text()?.trim()?.ifBlank { null }
        }.getOrNull()
    }
}
