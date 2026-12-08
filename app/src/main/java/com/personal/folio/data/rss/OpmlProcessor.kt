package com.personal.folio.data.rss

import com.personal.folio.data.local.entity.FeedEntity
import com.personal.folio.data.network.UrlSafetyValidator
import com.personal.folio.domain.model.OpmlFeedItem
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import org.jsoup.parser.Parser
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OpmlProcessor @Inject constructor() {

    private data class OutlineNode(
        val element: Element,
        val currentCategory: String?,
        val depth: Int
    )

    fun parseOpml(opmlXml: String): List<OpmlFeedItem> {
        val doc = Jsoup.parse(opmlXml, "", Parser.xmlParser())
        val body = doc.selectFirst("opml > body") ?: doc.selectFirst("body") ?: return emptyList()
        val items = mutableListOf<OpmlFeedItem>()
        val seen = mutableSetOf<String>()

        val stack = ArrayDeque<OutlineNode>()
        val topChildren = body.children()
        for (i in topChildren.indices.reversed()) {
            stack.addLast(OutlineNode(topChildren[i], currentCategory = null, depth = 1))
        }

        while (stack.isNotEmpty()) {
            val (el, currentCategory, depth) = stack.removeLast()
            if (depth > MAX_OPML_DEPTH) continue
            if (!el.tagName().equals("outline", ignoreCase = true)) continue

            val xmlUrl = el.attrIgnoreCase("xmlUrl")
            val labelTitle = el.attrIgnoreCase("title").ifBlank { el.attrIgnoreCase("text") }

            if (xmlUrl.isNotBlank() && UrlSafetyValidator.isSafeHttpUrl(xmlUrl) && seen.add(xmlUrl)) {
                val rawHtmlUrl = el.attrIgnoreCase("htmlUrl").ifBlank { null }
                val safeHtmlUrl = rawHtmlUrl?.takeIf { UrlSafetyValidator.isSafeHttpUrl(it) }
                items.add(
                    OpmlFeedItem(
                        title = labelTitle.ifBlank { xmlUrl },
                        feedUrl = xmlUrl,
                        siteUrl = safeHtmlUrl,
                        categoryName = currentCategory
                    )
                )
            }

            // Always traverse child outlines (even when xmlUrl is present), bounded by MAX_OPML_DEPTH
            val children = el.children()
            if (children.isNotEmpty() && depth < MAX_OPML_DEPTH) {
                val nextCategory = if (xmlUrl.isBlank()) {
                    labelTitle.ifBlank { currentCategory }
                } else {
                    currentCategory ?: labelTitle.ifBlank { null }
                }
                for (i in children.indices.reversed()) {
                    stack.addLast(OutlineNode(children[i], currentCategory = nextCategory, depth = depth + 1))
                }
            }
        }

        return items
    }

    fun exportOpml(feedsByCategory: Map<String, List<FeedEntity>>): String {
        val dateCreated = DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now())
        val sb = StringBuilder()
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine("""<opml version="2.0">""")
        sb.appendLine("  <head>")
        sb.appendLine("    <title>Folio Subscriptions</title>")
        sb.appendLine("    <dateCreated>${escapeXml(dateCreated)}</dateCreated>")
        sb.appendLine("  </head>")
        sb.appendLine("  <body>")

        for ((categoryName, feeds) in feedsByCategory) {
            if (feeds.isEmpty()) continue
            val escapedCat = escapeXml(categoryName)
            sb.appendLine("""    <outline text="$escapedCat" title="$escapedCat">""")
            for (feed in feeds) {
                val title = escapeXml(feed.title)
                val xmlUrl = escapeXml(feed.feedUrl)
                val htmlAttr = feed.siteUrl?.takeIf { it.isNotBlank() }?.let {
                    """ htmlUrl="${escapeXml(it)}""""
                }.orEmpty()
                sb.appendLine("""      <outline type="rss" text="$title" title="$title" xmlUrl="$xmlUrl"$htmlAttr />""")
            }
            sb.appendLine("    </outline>")
        }

        sb.appendLine("  </body>")
        sb.appendLine("</opml>")
        return sb.toString()
    }

    private fun Element.attrIgnoreCase(name: String): String {
        for (attr in attributes()) {
            if (attr.key.equals(name, ignoreCase = true)) {
                val value = attr.value.trim()
                if (value.isNotEmpty()) return value
            }
        }
        return ""
    }

    private fun escapeXml(raw: String): String =
        raw.replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")

    companion object {
        const val MAX_OPML_DEPTH = 32
    }
}
