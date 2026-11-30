package com.personal.folio.data.rss

import com.personal.folio.data.local.entity.FeedEntity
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

    fun parseOpml(opmlXml: String): List<OpmlFeedItem> {
        val doc = Jsoup.parse(opmlXml, "", Parser.xmlParser())
        val body = doc.selectFirst("opml > body") ?: doc.selectFirst("body") ?: return emptyList()
        val items = mutableListOf<OpmlFeedItem>()
        val seen = mutableSetOf<String>()

        fun traverse(container: Element, currentCategory: String?) {
            for (child in container.children()) {
                if (!child.tagName().equals("outline", ignoreCase = true)) continue
                val xmlUrl = child.attr("xmlUrl").trim().ifBlank { child.attr("xmlurl").trim() }
                if (xmlUrl.isNotBlank()) {
                    if (seen.add(xmlUrl)) {
                        val title = child.attr("title").trim()
                            .ifBlank { child.attr("text").trim() }
                            .ifBlank { xmlUrl }
                        val htmlUrl = child.attr("htmlUrl").trim()
                            .ifBlank { child.attr("htmlurl").trim() }
                            .ifBlank { null }
                        items.add(
                            OpmlFeedItem(
                                title = title,
                                feedUrl = xmlUrl,
                                siteUrl = htmlUrl,
                                categoryName = currentCategory
                            )
                        )
                    }
                } else {
                    val folderName = child.attr("title").trim()
                        .ifBlank { child.attr("text").trim() }
                        .ifBlank { currentCategory }
                    traverse(child, folderName)
                }
            }
        }

        traverse(body, null)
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

    private fun escapeXml(raw: String): String =
        raw.replace("&", "&amp;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
}
