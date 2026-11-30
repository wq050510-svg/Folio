package com.personal.folio.data.rss

import com.personal.folio.data.network.HttpClientSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.dankito.readability4j.Readability4J
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import javax.inject.Inject
import javax.inject.Singleton

data class ExtractedArticleContent(
    val title: String?,
    val cleanHtml: String,
    val paragraphs: List<String>,
    val plainText: String
)

@Singleton
class FullTextExtractor @Inject constructor(
    private val networkClientProvider: HttpClientSource
) {
    suspend fun fetchAndExtract(
        articleUrl: String,
        clientOverride: OkHttpClient? = null
    ): ExtractedArticleContent = withContext(Dispatchers.IO) {
        val client = clientOverride ?: networkClientProvider.getRssClient()
        val request = Request.Builder()
            .url(articleUrl)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .build()

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IllegalStateException("全文抓取失败: HTTP ${response.code}")
            }
            val html = response.body?.string().orEmpty()
            if (html.isBlank()) {
                throw IllegalStateException("目标页面内容为空")
            }
            extractFromHtml(response.request.url.toString(), html)
        }
    }

    fun extractFromHtml(url: String, html: String): ExtractedArticleContent {
        val readability = Readability4J(url, html)
        val parsed = readability.parse()
        val cleanedHtml = parsed.content.orEmpty()
        val rawParagraphs = extractParagraphsFromHtml(
            if (cleanedHtml.isNotBlank()) cleanedHtml else html
        )
        val parsedTitle = parsed.title?.trim()?.ifBlank { null }
        val paragraphs = if (parsedTitle != null &&
            rawParagraphs.firstOrNull()?.removePrefix("## ")?.trim()?.equals(parsedTitle, ignoreCase = true) == true
        ) {
            rawParagraphs.drop(1)
        } else {
            rawParagraphs
        }
        val finalParagraphs = if (paragraphs.isNotEmpty()) {
            paragraphs
        } else {
            parsed.textContent.orEmpty()
                .split(Regex("\\n{2,}"))
                .map { it.trim() }
                .filter { it.isNotBlank() }
        }
        return ExtractedArticleContent(
            title = parsed.title?.trim()?.ifBlank { null },
            cleanHtml = cleanedHtml,
            paragraphs = finalParagraphs,
            plainText = finalParagraphs.joinToString("\n\n")
        )
    }

    fun extractParagraphs(rawOrFullContent: String): List<String> {
        if (rawOrFullContent.isBlank()) return emptyList()
        val looksHtml = rawOrFullContent.contains("<p", ignoreCase = true) ||
            rawOrFullContent.contains("<div", ignoreCase = true) ||
            rawOrFullContent.contains("<br", ignoreCase = true) ||
            rawOrFullContent.contains("<h", ignoreCase = true) ||
            rawOrFullContent.contains("<blockquote", ignoreCase = true)

        return if (looksHtml) {
            extractParagraphsFromHtml(rawOrFullContent)
        } else {
            rawOrFullContent
                .replace("\r\n", "\n")
                .split(Regex("\\n{2,}"))
                .map { it.trim() }
                .filter { it.isNotBlank() }
        }
    }

    private fun extractParagraphsFromHtml(html: String): List<String> {
        val doc = Jsoup.parse(html)
        doc.select("script, style, nav, footer, aside, noscript, iframe, form, button, .ad, .advertisement, .cookie-banner").remove()

        val blocks = mutableListOf<String>()
        val elements = doc.body().select("h1, h2, h3, h4, p, blockquote, li, pre")
        if (elements.isNotEmpty()) {
            for (el in elements) {
                // Skip nested elements already captured by parent p/blockquote/li
                if (el.parents().any { parent ->
                        parent.tagName().lowercase() in setOf("p", "blockquote", "li", "pre")
                    }
                ) continue

                val text = el.text().replace(Regex("\\s+"), " ").trim()
                if (text.length < 2) continue

                val formatted = when (el.tagName().lowercase()) {
                    "h1", "h2", "h3", "h4" -> "## $text"
                    "blockquote" -> "> $text"
                    "li" -> "• $text"
                    else -> text
                }
                if (blocks.lastOrNull() != formatted) {
                    blocks.add(formatted)
                }
            }
        }

        if (blocks.isEmpty()) {
            val fallbackText = doc.body().text().trim()
            if (fallbackText.isNotBlank()) {
                blocks.add(fallbackText)
            }
        }
        return blocks
    }
}
