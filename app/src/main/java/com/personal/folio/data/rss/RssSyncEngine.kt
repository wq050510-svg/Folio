package com.personal.folio.data.rss

import com.personal.folio.data.local.entity.ArticleEntity
import com.personal.folio.data.network.HttpClientSource
import com.personal.folio.data.network.MAX_RSS_RESPONSE_BYTES
import com.personal.folio.data.network.UrlSafetyValidator
import com.personal.folio.data.network.decodeXmlBytes
import com.personal.folio.data.network.readBoundedBytes
import com.prof18.rssparser.RssParser
import com.prof18.rssparser.RssParserBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class ParsedFeedArticle(
    val guid: String,
    val title: String,
    val url: String,
    val author: String?,
    val publishedAt: Long,
    val rawContent: String
) {
    fun toEntity(feedId: Long, createdAt: Long = System.currentTimeMillis()): ArticleEntity =
        ArticleEntity(
            feedId = feedId,
            guid = guid,
            title = title,
            url = url,
            author = author,
            publishedAt = publishedAt,
            rawContent = rawContent,
            createdAt = createdAt
        )
}

data class ParsedFeedChannel(
    val title: String,
    val description: String?,
    val siteUrl: String?,
    val iconUrl: String?,
    val articles: List<ParsedFeedArticle>
)

sealed class FeedFetchOutcome {
    data class NotModified(val etag: String?, val lastModified: String?) : FeedFetchOutcome()
    data class Success(
        val channel: ParsedFeedChannel,
        val etag: String?,
        val lastModified: String?
    ) : FeedFetchOutcome()
}

@Singleton
class RssSyncEngine @Inject constructor(
    private val networkClientProvider: HttpClientSource
) {
    private val rssParser: RssParser by lazy {
        RssParserBuilder().build()
    }

    suspend fun fetchFeed(
        feedUrl: String,
        etag: String? = null,
        lastModified: String? = null,
        clientOverride: OkHttpClient? = null
    ): FeedFetchOutcome = withContext(Dispatchers.IO) {
        val safeFeedUrl = UrlSafetyValidator.requireSafeHttpUrl(feedUrl, "订阅源地址").toString()
        val reqBuilder = Request.Builder()
            .url(safeFeedUrl)
            .header("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml;q=0.9, */*;q=0.8")
        if (!etag.isNullOrBlank()) {
            reqBuilder.header("If-None-Match", etag)
        }
        if (!lastModified.isNullOrBlank()) {
            reqBuilder.header("If-Modified-Since", lastModified)
        }

        val builtRequest = reqBuilder.build()
        networkClientProvider.executeRssRequest(builtRequest, clientOverride) { resp ->
            if (resp.code == 304) {
                return@executeRssRequest FeedFetchOutcome.NotModified(
                    etag = resp.header("ETag") ?: etag,
                    lastModified = resp.header("Last-Modified") ?: lastModified
                )
            }
            if (!resp.isSuccessful) {
                throw IllegalStateException("HTTP ${resp.code} ${resp.message}")
            }
            val bytes = resp.body?.readBoundedBytes(MAX_RSS_RESPONSE_BYTES) ?: ByteArray(0)
            val xml = decodeXmlBytes(bytes, resp.body?.contentType()?.charset())
            if (xml.isBlank()) {
                throw IllegalStateException("订阅源返回内容为空")
            }
            val channel = parseFeedXml(xml, safeFeedUrl)
            FeedFetchOutcome.Success(
                channel = channel,
                etag = resp.header("ETag"),
                lastModified = resp.header("Last-Modified")
            )
        }
    }

    suspend fun parseFeedXml(xml: String, fallbackUrl: String): ParsedFeedChannel {
        val primary = runCatching {
            val rssChannel = rssParser.parse(xml)
            val parsedItems = rssChannel.items.mapNotNull { item ->
                val title = item.title?.trim().orEmpty()
                val rawLink = item.link?.trim().orEmpty()
                if (title.isBlank() && rawLink.isBlank()) return@mapNotNull null
                val resolvedLink = sanitizeArticleUrl(rawLink, fallbackUrl)
                val rawBody = when {
                    !item.content.isNullOrBlank() -> item.content!!
                    !item.description.isNullOrBlank() -> item.description!!
                    else -> ""
                }
                val pubMillis = parseDateToMillis(item.pubDate)
                val stableGuid = buildStableGuid(
                    explicitGuid = item.guid,
                    rawLink = rawLink,
                    fallbackUrl = fallbackUrl,
                    title = title,
                    rawDate = item.pubDate
                )
                ParsedFeedArticle(
                    guid = stableGuid,
                    title = title.ifBlank { resolvedLink },
                    url = resolvedLink,
                    author = item.author?.trim()?.ifBlank { null },
                    publishedAt = pubMillis,
                    rawContent = rawBody
                )
            }
            ParsedFeedChannel(
                title = rssChannel.title?.trim()?.ifBlank { null } ?: fallbackUrl,
                description = rssChannel.description?.trim()?.ifBlank { null },
                siteUrl = sanitizeOptionalUrl(rssChannel.link) ?: fallbackUrl,
                iconUrl = sanitizeOptionalUrl(rssChannel.image?.url),
                articles = parsedItems
            )
        }

        if (primary.isSuccess && primary.getOrThrow().articles.isNotEmpty()) {
            return primary.getOrThrow()
        }

        // Fallback parser via Jsoup XML (handles RDF, quirky Atom, malformed XML namespaces, and rejects HTML-200 error pages)
        val jsoupChannel = parseWithJsoupXml(xml, fallbackUrl)
        return if (jsoupChannel.articles.isNotEmpty() || primary.isFailure) {
            jsoupChannel
        } else {
            primary.getOrThrow()
        }
    }

    private fun parseWithJsoupXml(xml: String, fallbackUrl: String): ParsedFeedChannel {
        val doc = Jsoup.parse(xml, "", Parser.xmlParser())
        val hasFeedRoot = doc.selectFirst("feed") != null
        val hasChannelRoot = doc.selectFirst("channel") != null
        val hasRdfItems = doc.selectFirst("rdf\\:RDF, RDF") != null && doc.selectFirst("item") != null
        if (!hasFeedRoot && !hasChannelRoot && !hasRdfItems) {
            throw IllegalStateException("订阅源返回的不是有效的 RSS / Atom 文档")
        }

        val isAtom = hasFeedRoot && !hasChannelRoot

        if (isAtom) {
            val feedTitle = doc.selectFirst("feed > title")?.text()?.trim().orEmpty().ifBlank { fallbackUrl }
            val feedDesc = doc.selectFirst("feed > subtitle")?.text()?.trim()?.ifBlank { null }
            val rawSiteUrl = doc.select("feed > link").firstOrNull {
                val rel = it.attr("rel").lowercase()
                rel.isBlank() || rel == "alternate"
            }?.attr("href")?.trim()?.ifBlank { null }
            val siteUrl = sanitizeOptionalUrl(rawSiteUrl) ?: fallbackUrl
            val iconUrl = sanitizeOptionalUrl(doc.selectFirst("feed > icon, feed > logo")?.text())

            val articles = doc.select("feed > entry").mapNotNull { entry ->
                val title = entry.selectFirst("title")?.text()?.trim().orEmpty()
                val linkEl = entry.select("link").firstOrNull {
                    val rel = it.attr("rel").lowercase()
                    rel.isBlank() || rel == "alternate"
                } ?: entry.selectFirst("link")
                val rawLink = linkEl?.attr("href")?.trim().orEmpty()
                if (title.isBlank() && rawLink.isBlank()) return@mapNotNull null
                val resolvedLink = sanitizeArticleUrl(rawLink, fallbackUrl)

                val idText = entry.selectFirst("id")?.text()?.trim()?.ifBlank { null }
                val author = entry.selectFirst("author > name")?.text()?.trim()?.ifBlank { null }
                val dateStr = entry.selectFirst("published")?.text()
                    ?: entry.selectFirst("updated")?.text()
                val pubMillis = parseDateToMillis(dateStr)
                val rawContent = entry.selectFirst("content")?.text()?.takeIf { it.isNotBlank() }
                    ?: entry.selectFirst("summary")?.text().orEmpty()

                ParsedFeedArticle(
                    guid = buildStableGuid(idText, rawLink, fallbackUrl, title, dateStr),
                    title = title.ifBlank { resolvedLink },
                    url = resolvedLink,
                    author = author,
                    publishedAt = pubMillis,
                    rawContent = rawContent
                )
            }
            return ParsedFeedChannel(feedTitle, feedDesc, siteUrl, iconUrl, articles)
        } else {
            val channelTitle = doc.selectFirst("channel > title")?.text()?.trim().orEmpty().ifBlank { fallbackUrl }
            val channelDesc = doc.selectFirst("channel > description")?.text()?.trim()?.ifBlank { null }
            val siteUrl = sanitizeOptionalUrl(doc.selectFirst("channel > link")?.text()) ?: fallbackUrl
            val iconUrl = sanitizeOptionalUrl(doc.selectFirst("channel > image > url")?.text())

            val articles = doc.select("item").mapNotNull { item ->
                val title = item.selectFirst("title")?.text()?.trim().orEmpty()
                val rawLink = item.selectFirst("link")?.text()?.trim().orEmpty()
                if (title.isBlank() && rawLink.isBlank()) return@mapNotNull null
                val resolvedLink = sanitizeArticleUrl(rawLink, fallbackUrl)

                val guid = item.selectFirst("guid")?.text()?.trim()?.ifBlank { null }
                val author = item.selectFirst("author, dc\\:creator, creator")?.text()?.trim()?.ifBlank { null }
                val dateStr = item.selectFirst("pubDate, dc\\:date, date")?.text()
                val pubMillis = parseDateToMillis(dateStr)
                val contentEncoded = item.selectFirst("content\\:encoded, encoded")?.text()
                val rawContent = contentEncoded?.takeIf { it.isNotBlank() }
                    ?: item.selectFirst("description")?.text().orEmpty()

                ParsedFeedArticle(
                    guid = buildStableGuid(guid, rawLink, fallbackUrl, title, dateStr),
                    title = title.ifBlank { resolvedLink },
                    url = resolvedLink,
                    author = author,
                    publishedAt = pubMillis,
                    rawContent = rawContent
                )
            }
            return ParsedFeedChannel(channelTitle, channelDesc, siteUrl, iconUrl, articles)
        }
    }

    private fun buildStableGuid(
        explicitGuid: String?,
        rawLink: String,
        fallbackUrl: String,
        title: String,
        rawDate: String?
    ): String {
        val trimmedGuid = explicitGuid?.trim()?.ifBlank { null }
        if (trimmedGuid != null) return trimmedGuid
        val trimmedLink = rawLink.trim().ifBlank { null }
        if (trimmedLink != null) return trimmedLink
        // Deterministic fallback hash: NEVER includes System.currentTimeMillis()
        val normalizedDate = rawDate?.trim().orEmpty()
        return sha256("$fallbackUrl|$title|$normalizedDate")
    }

    private fun sanitizeOptionalUrl(raw: String?): String? =
        UrlSafetyValidator.parseHttpUrlOrNull(raw)?.toString()

    private fun sanitizeArticleUrl(rawLink: String, fallbackUrl: String): String =
        UrlSafetyValidator.parseHttpUrlOrNull(rawLink)?.toString()
            ?: UrlSafetyValidator.parseHttpUrlOrNull(fallbackUrl)?.toString()
            ?: fallbackUrl

    fun parseDateToMillis(dateStr: String?): Long {
        if (dateStr.isNullOrBlank()) return System.currentTimeMillis()
        val trimmed = dateStr.trim()
        // Try ISO-8601 Instant
        runCatching { return Instant.parse(trimmed).toEpochMilli() }
        // Try ISO Offset / Zoned
        runCatching { return ZonedDateTime.parse(trimmed, DateTimeFormatter.ISO_DATE_TIME).toInstant().toEpochMilli() }
        // Try RFC 1123 (RSS 2.0 standard)
        runCatching { return ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }

        val zonedPatterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss Z",
            "EEE, d MMM yyyy HH:mm:ss Z",
            "EEE, dd MMM yyyy HH:mm:ss z",
            "EEE, d MMM yyyy HH:mm:ss z",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
            "yyyy-MM-dd HH:mm:ss Z",
            "yyyy-MM-dd HH:mm:ss XXX"
        )
        for (pattern in zonedPatterns) {
            runCatching {
                val fmt = DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)
                return ZonedDateTime.parse(trimmed, fmt).toInstant().toEpochMilli()
            }
        }

        val zone = ZoneId.systemDefault()
        val localDateTimePatterns = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy/MM/dd HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "yyyy/MM/dd HH:mm"
        )
        for (pattern in localDateTimePatterns) {
            runCatching {
                val fmt = DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)
                return LocalDateTime.parse(trimmed, fmt).atZone(zone).toInstant().toEpochMilli()
            }
        }

        val localDatePatterns = listOf("yyyy-MM-dd", "yyyy/MM/dd")
        for (pattern in localDatePatterns) {
            runCatching {
                val fmt = DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH)
                return LocalDate.parse(trimmed, fmt).atStartOfDay(zone).toInstant().toEpochMilli()
            }
        }
        return System.currentTimeMillis()
    }

    private fun sha256(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }
}
