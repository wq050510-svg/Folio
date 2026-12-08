package com.personal.folio.data.rss

import com.personal.folio.data.network.HttpClientSource
import com.personal.folio.data.network.MAX_HTML_RESPONSE_BYTES
import com.personal.folio.data.network.UrlSafetyValidator
import com.personal.folio.data.network.readBoundedBytes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.dankito.readability4j.Readability4J
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.parser.Parser
import java.io.ByteArrayInputStream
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
    // Match only real HTML tags or comments/doctype so technical prose like List<String> is preserved.
    private val knownHtmlTagRegex = Regex(
        """<\s*(?:!--|!doctype\b|/?\s*(?:a|abbr|article|aside|audio|b|blockquote|body|br|button|caption|center|cite|code|col|colgroup|dd|del|details|div|dl|dt|em|embed|figcaption|figure|font|footer|form|h[1-6]|head|header|hr|html|i|iframe|img|input|ins|label|li|link|main|mark|meta|nav|noscript|object|ol|p|picture|pre|q|s|script|section|small|source|span|strong|style|sub|summary|sup|svg|table|tbody|td|tfoot|th|thead|time|title|tr|u|ul|video)\b)[^>]*>""",
        RegexOption.IGNORE_CASE
    )
    private val malformedHtmlTagRegex = Regex(
        """<\s*/?\s*(?:img|div|span|p|a|br|hr|script|style|iframe|section|figure|figcaption|svg|input|meta|link|object|embed|source|picture)\b[^>]*>""",
        RegexOption.IGNORE_CASE
    )
    private val hiddenInlineStyleRegex = Regex(
        """(?:display\s*:\s*none|visibility\s*:\s*hidden|font-size\s*:\s*0(?:px|em|rem|%)?(?:\s*;|\s*$)|width\s*:\s*0(?:px)?\s*;\s*height\s*:\s*0(?:px)?)""",
        RegexOption.IGNORE_CASE
    )
    private val htmlEntityRegex = Regex("&(?:#\\d+|#x[0-9a-fA-F]+|[a-zA-Z]{2,8});")
    private val trailingTeaserNoiseRegex = Regex(
        """(\.{2,}|…)?\s*(查看全文|阅读全文|点击查看全文|查看原文|阅读原文|继续阅读|Read more|Continue reading|View full post|Comments)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val teaserTailPhraseRegex = Regex(
        """(查看全文|阅读全文|点击查看全文|继续阅读|Read more|Continue reading)""",
        RegexOption.IGNORE_CASE
    )

    suspend fun fetchAndExtract(
        articleUrl: String,
        clientOverride: OkHttpClient? = null
    ): ExtractedArticleContent = withContext(Dispatchers.IO) {
        val safeUrl = UrlSafetyValidator.requireSafeHttpUrl(articleUrl, "文章链接").toString()
        val request = Request.Builder()
            .url(safeUrl)
            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
            .build()

        networkClientProvider.executeRssRequest(request, clientOverride) { resp ->
            if (!resp.isSuccessful) {
                throw IllegalStateException("全文抓取失败: HTTP ${resp.code}")
            }
            val finalUrl = UrlSafetyValidator.requireSafeHttpUrl(resp.request.url.toString(), "目标页面地址").toString()
            val bytes = resp.body?.readBoundedBytes(MAX_HTML_RESPONSE_BYTES) ?: ByteArray(0)
            if (bytes.isEmpty()) {
                throw IllegalStateException("目标页面内容为空")
            }
            // Detect charset properly (handles UTF-8, GBK, GB18030, GB2312 HTML pages cleanly)
            val headerCharset = resp.body?.contentType()?.charset()?.name()
            val parsedDoc = Jsoup.parse(ByteArrayInputStream(bytes), headerCharset, finalUrl)
            val decodedHtml = parsedDoc.outerHtml()
            extractFromHtml(finalUrl, decodedHtml)
        }
    }

    fun extractFromHtml(url: String, html: String): ExtractedArticleContent {
        val preCleanedHtml = stripHiddenDomNodes(html)
        val readability = Readability4J(url, preCleanedHtml)
        val parsed = readability.parse()
        val cleanedHtml = parsed.content.orEmpty()
        val parsedTitle = parsed.title?.trim()?.ifBlank { null }

        val readabilityParagraphs = stripDuplicateLeadingTitle(
            extractParagraphsFromHtml(if (cleanedHtml.isNotBlank()) cleanedHtml else preCleanedHtml),
            parsedTitle
        )
        val readabilityLen = readabilityParagraphs.sumOf { it.length }

        // Smart semantic fallback for SSR/Chinese sites (sspai, douban, chinanews, etc.) if Readability yields thin text
        val bestParagraphs = if (readabilityLen >= 260) {
            readabilityParagraphs
        } else {
            val semanticCandidate = stripDuplicateLeadingTitle(
                extractFromSemanticContainers(preCleanedHtml),
                parsedTitle
            )
            if (semanticCandidate.sumOf { it.length } > readabilityLen) {
                semanticCandidate
            } else {
                readabilityParagraphs
            }
        }

        val finalParagraphs = if (bestParagraphs.isNotEmpty()) {
            bestParagraphs
        } else {
            parsed.textContent.orEmpty()
                .split(Regex("\\n{2,}"))
                .map { it.trim() }
                .filter { it.isNotBlank() }
        }
        return ExtractedArticleContent(
            title = parsedTitle,
            cleanHtml = cleanedHtml,
            paragraphs = finalParagraphs,
            plainText = finalParagraphs.joinToString("\n\n")
        )
    }

    /**
     * Single source of truth for producing article paragraphs stripped of any duplicate leading title,
     * shared by ArticleDetailViewModel and AiOrchestrator so paragraph indices stay strictly aligned.
     */
    fun extractCleanArticleParagraphs(content: String, articleTitle: String? = null): List<String> {
        val rawParas = extractParagraphs(content)
        return stripDuplicateLeadingTitle(rawParas, articleTitle)
    }

    fun isLikelyTruncatedTeaser(rawContent: String): Boolean {
        if (rawContent.isBlank()) return true
        val paragraphs = extractParagraphs(rawContent)
        val totalChars = paragraphs.sumOf { it.length }
        if (totalChars < 420) return true

        // Check teaser phrases near the tail of raw HTML / plain text (not buried mid-article)
        val rawPlainTail = Jsoup.parse(rawContent).text().trimEnd().takeLast(180)
        if (teaserTailPhraseRegex.containsMatchIn(rawPlainTail) && totalChars < 1200) {
            return true
        }
        if (paragraphs.size <= 2 && totalChars < 700) return true
        val last = paragraphs.lastOrNull().orEmpty().trimEnd()
        if ((last.endsWith("...") || last.endsWith("…")) && totalChars < 900) return true
        return false
    }

    fun extractParagraphs(rawOrFullContent: String): List<String> {
        if (rawOrFullContent.isBlank()) return emptyList()
        val trimmed = rawOrFullContent.trim()

        // Unescape double-encoded HTML fragments like "&lt;p&gt;...&lt;/p&gt;"
        val normalized = if (!knownHtmlTagRegex.containsMatchIn(trimmed) &&
            (trimmed.contains("&lt;", ignoreCase = true) && trimmed.contains("&gt;", ignoreCase = true))
        ) {
            Parser.unescapeEntities(trimmed, false)
        } else {
            trimmed
        }

        val hasHtml = knownHtmlTagRegex.containsMatchIn(normalized)
        return if (hasHtml) {
            extractParagraphsFromHtml(normalized)
        } else {
            val decoded = if (htmlEntityRegex.containsMatchIn(normalized)) {
                Parser.unescapeEntities(normalized, false)
            } else {
                normalized
            }
            decoded
                .replace("\r\n", "\n")
                .split(Regex("\\n{2,}"))
                .map { cleanParagraphText(it.trim()) }
                .filter { it.isNotBlank() }
        }
    }

    private fun removeHiddenElements(doc: Document, stripChrome: Boolean) {
        if (stripChrome) {
            doc.select("script, style, nav, footer, aside, noscript, iframe, form, button, .ad, .advertisement, .cookie-banner").remove()
        }
        doc.select("[hidden], [aria-hidden=true], .wx_img, .wx-img, #wx_img, .articlead").remove()
        doc.select("[style]").forEach { el ->
            if (hiddenInlineStyleRegex.containsMatchIn(el.attr("style"))) {
                el.remove()
            }
        }
    }

    private fun stripHiddenDomNodes(html: String): String {
        val doc = Jsoup.parse(html)
        removeHiddenElements(doc, stripChrome = false)
        return doc.outerHtml()
    }

    private fun extractFromSemanticContainers(html: String): List<String> {
        val doc = Jsoup.parse(html)
        doc.select("header, .comment, .comments, .related").remove()
        removeHiddenElements(doc, stripChrome = true)
        val selectors = listOf(
            ".wangEditor-txt",
            ".article-body",
            ".article-content",
            ".review-content",
            ".left_zw",
            ".post-content",
            ".entry-content",
            "article",
            "main"
        )
        var best: List<String> = emptyList()
        var bestScore = 0
        for (sel in selectors) {
            val el = doc.selectFirst(sel) ?: continue
            val paras = extractParagraphsFromHtml(el.html())
            val score = paras.sumOf { it.length }
            if (score > bestScore) {
                bestScore = score
                best = paras
            }
        }
        return best
    }

    private fun stripDuplicateLeadingTitle(paragraphs: List<String>, title: String?): List<String> {
        if (title.isNullOrBlank() || paragraphs.isEmpty()) return paragraphs
        val coreTitle = title
            .substringBefore(" | ")
            .substringBefore(" - ")
            .substringBefore(" _ ")
            .trim()
        val first = paragraphs.first().removePrefix("## ").trim()
        return if (first.equals(title.trim(), ignoreCase = true) ||
            (coreTitle.length >= 6 && first.equals(coreTitle, ignoreCase = true))
        ) {
            paragraphs.drop(1)
        } else {
            paragraphs
        }
    }

    private fun extractParagraphsFromHtml(html: String): List<String> {
        val doc = Jsoup.parse(html)
        removeHiddenElements(doc, stripChrome = true)

        // Strip standalone "查看全文 / Read more" anchor links often appended by RSS feeds
        doc.select("a").forEach { a ->
            val t = a.text().trim()
            if (t in setOf("查看全文", "阅读全文", "查看原文", "阅读原文", "继续阅读", "Read more", "Continue reading", "Comments")) {
                a.remove()
            }
        }

        val blocks = mutableListOf<String>()
        val elements = doc.body().select("h1, h2, h3, h4, p, blockquote, li, pre")
        if (elements.isNotEmpty()) {
            for (el in elements) {
                val tag = el.tagName().lowercase()
                // Skip nested elements already captured by parent p/blockquote/li/pre
                if (el.parents().any { parent ->
                        parent.tagName().lowercase() in setOf("p", "blockquote", "li", "pre")
                    }
                ) continue

                if (tag == "pre") {
                    val codeText = el.wholeText()
                        .replace("\r\n", "\n")
                        .trim('\n', '\r')
                    if (codeText.isNotBlank() && blocks.lastOrNull() != codeText) {
                        blocks.add(codeText)
                    }
                    continue
                }

                val text = cleanParagraphText(el.text().replace(Regex("\\s+"), " ").trim())
                if (text.length < 2) continue

                val formatted = when (tag) {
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
            // Preserve <br> and block-level <div>/<section>/<article>/<tr> breaks when body omits <p> tags
            doc.select("br").append("\\n")
            doc.select("div, section, article, tr").forEach { blockEl ->
                blockEl.before("\\n")
                blockEl.after("\\n")
            }
            val rawText = doc.body().text().replace("\\n", "\n")
            val split = rawText.split(Regex("\\n+"))
                .map { cleanParagraphText(it.replace(Regex("\\s+"), " ").trim()) }
                .filter { it.isNotBlank() }
            blocks.addAll(split)
        }
        return blocks
    }

    private fun cleanParagraphText(text: String): String {
        val withoutMalformed = malformedHtmlTagRegex.replace(text, " ").replace(Regex("\\s+"), " ").trim()
        if (withoutMalformed.isEmpty()) return ""
        return trailingTeaserNoiseRegex.replace(withoutMalformed, "").trim()
    }
}
