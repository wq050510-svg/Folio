package com.personal.folio

import com.personal.folio.data.local.entity.FeedEntity
import com.personal.folio.data.network.HttpClientSource
import com.personal.folio.data.rss.FullTextExtractor
import com.personal.folio.data.rss.OpmlProcessor
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadabilityAndOpmlTest {

    private val dummySource = object : HttpClientSource {
        override fun getRssClient(): OkHttpClient = OkHttpClient()
        override fun getAiClient(): OkHttpClient = OkHttpClient()
    }

    private val extractor = FullTextExtractor(dummySource)
    private val opmlProcessor = OpmlProcessor()

    @Test
    fun readability4j_extractsMainArticleAndStripsNoise() {
        val messyHtml = """
            <!doctype html>
            <html>
              <head>
                <title>Deep Ocean Carbon Sinks Explained</title>
                <style>.ad { color: red; }</style>
                <script>console.log('tracking pixel script should be removed');</script>
              </head>
              <body>
                <header>
                  <nav><a href="/home">Home</a> | <a href="/subscribe">Subscribe Now 99% OFF</a></nav>
                </header>
                <div class="advertisement">BUY CRYPTO NOW CLICK HERE</div>
                <article>
                  <h1>Deep Ocean Carbon Sinks Explained</h1>
                  <p>The abyssal ocean absorbs roughly one quarter of annual anthropogenic carbon dioxide emissions, acting as a planetary thermal and chemical buffer across centuries.</p>
                  <p>New autonomous Argo floats deployed across the Southern Ocean revealed unexpectedly strong winter mixing plumes that transport surface carbon two thousand meters downward.</p>
                  <blockquote>Understanding deep circulation is essential to refining twenty-first-century climate projections.</blockquote>
                  <p>Oceanographers emphasize that long-term monitoring arrays must remain funded to detect subtle shifts in overturning velocity.</p>
                </article>
                <footer>
                  <p>Copyright 2026 Noise Footer Inc. Cookie preferences.</p>
                </footer>
              </body>
            </html>
        """.trimIndent()

        val extracted = extractor.extractFromHtml("https://science.example.org/ocean-carbon", messyHtml)
        assertTrue(extracted.paragraphs.size >= 3)
        assertTrue(extracted.plainText.contains("abyssal ocean absorbs roughly one quarter"))
        assertTrue(extracted.plainText.contains("autonomous Argo floats"))
        assertFalse(extracted.plainText.contains("tracking pixel script"))
        assertFalse(extracted.plainText.contains("BUY CRYPTO NOW"))
    }

    @Test
    fun opmlExportAndImport_roundTripPreservesCategoriesAndFeeds() {
        val originalGrouped = linkedMapOf(
            "科技与 AI" to listOf(
                FeedEntity(
                    title = "MIT Technology Review",
                    feedUrl = "https://www.technologyreview.com/feed/",
                    siteUrl = "https://www.technologyreview.com"
                ),
                FeedEntity(
                    title = "Ars Technica & Science",
                    feedUrl = "https://feeds.arstechnica.com/arstechnica/index",
                    siteUrl = "https://arstechnica.com"
                )
            ),
            "前沿科学" to listOf(
                FeedEntity(
                    title = "Nature Briefing",
                    feedUrl = "https://www.nature.com/nature.rss",
                    siteUrl = "https://www.nature.com"
                )
            ),
            "综合媒体" to listOf(
                FeedEntity(
                    title = "The Economist",
                    feedUrl = "https://www.economist.com/rss",
                    siteUrl = "https://www.economist.com"
                )
            )
        )

        val opmlXml = opmlProcessor.exportOpml(originalGrouped)
        assertTrue(opmlXml.contains("<opml version=\"2.0\">"))
        assertTrue(opmlXml.contains("Ars Technica &amp; Science"))

        val reimported = opmlProcessor.parseOpml(opmlXml)
        assertEquals(4, reimported.size)

        val byUrl = reimported.associateBy { it.feedUrl }
        assertEquals("科技与 AI", byUrl["https://www.technologyreview.com/feed/"]?.categoryName)
        assertEquals("Ars Technica & Science", byUrl["https://feeds.arstechnica.com/arstechnica/index"]?.title)
        assertEquals("前沿科学", byUrl["https://www.nature.com/nature.rss"]?.categoryName)
        assertEquals("综合媒体", byUrl["https://www.economist.com/rss"]?.categoryName)
        assertEquals("https://www.economist.com", byUrl["https://www.economist.com/rss"]?.siteUrl)
    }

    @Test
    fun opmlImport_handlesCaseInsensitiveAttrsMixedChildrenUnsafeUrlsAndDeepNesting() {
        val deepOpml = buildString {
            appendLine("""<?xml version="1.0" encoding="UTF-8"?><opml version="2.0"><body>""")
            appendLine("""<outline TEXT="Tech Folder">""")
            appendLine("""  <outline TITLE="Parent Feed" xmlURL="https://example.org/parent.xml" HTMLURL="https://example.org">""")
            appendLine("""    <outline TEXT="Child Feed" xmlUrl="https://example.org/child.xml" htmlUrl="javascript:alert(1)" />""")
            appendLine("""  </outline>""")
            appendLine("""  <outline text="Bad Scheme" xmlUrl="file:///etc/passwd" />""")
            appendLine("""</outline>""")
            // Deeply nested folders (> 32 levels) must not crash with StackOverflowError
            repeat(45) { i -> append("""<outline text="Level $i">""") }
            append("""<outline text="Too Deep" xmlUrl="https://example.org/deep.xml" />""")
            repeat(45) { append("</outline>") }
            appendLine("</body></opml>")
        }

        val items = opmlProcessor.parseOpml(deepOpml)
        assertEquals(2, items.size)
        assertEquals("Parent Feed", items[0].title)
        assertEquals("https://example.org/parent.xml", items[0].feedUrl)
        assertEquals("Tech Folder", items[0].categoryName)
        assertEquals("https://example.org", items[0].siteUrl)

        // Child of an outline that also had xmlUrl is traversed; unsafe htmlUrl is stripped to null
        assertEquals("Child Feed", items[1].title)
        assertEquals("https://example.org/child.xml", items[1].feedUrl)
        assertEquals("Tech Folder", items[1].categoryName)
        assertNull(items[1].siteUrl)
    }

    @Test
    fun extractParagraphs_preservesGenericsPreNewlinesAndDivOnlyBodies() {
        // 1. Generic types like List<String> / Map<Int, Any> are NOT stripped as HTML tags
        val technicalProse = "In Kotlin, List<String> and Map<String, Int> are covariant where declared.\n\nUse Sequence<T> for lazy pipelines."
        val techParas = extractor.extractParagraphs(technicalProse)
        assertEquals(2, techParas.size)
        assertTrue(techParas[0].contains("List<String>"))
        assertTrue(techParas[0].contains("Map<String, Int>"))
        assertTrue(techParas[1].contains("Sequence<T>"))

        // 2. <pre> blocks keep internal newlines intact
        val htmlWithPre = """
            <p>Sample code below:</p>
            <pre>fun greet(name: String) {
    println("Hello, ${'$'}name")
}</pre>
        """.trimIndent()
        val preParas = extractor.extractParagraphs(htmlWithPre)
        assertEquals(2, preParas.size)
        assertTrue(preParas[1].contains("\n"))
        assertTrue(preParas[1].contains("println"))

        // 3. <div>-only HTML body splits into multiple paragraphs
        val divOnlyHtml = "<div>First div paragraph content.</div><div>Second div paragraph content.</div>"
        val divParas = extractor.extractParagraphs(divOnlyHtml)
        assertEquals(2, divParas.size)
        assertEquals("First div paragraph content.", divParas[0])
        assertEquals("Second div paragraph content.", divParas[1])

        // 4. Shared extractCleanArticleParagraphs removes duplicate leading title
        val cleanParas = extractor.extractCleanArticleParagraphs(
            "<h2>Quantum Milestone</h2><p>Body paragraph one.</p>",
            articleTitle = "Quantum Milestone"
        )
        assertEquals(listOf("Body paragraph one."), cleanParas)
    }

    @Test
    fun extractParagraphs_stripsInlineHtmlTagsAndDetectsTeaserAccurately() {
        val sspaiRaw = """Matrix首页推荐Matrix是少数派的写作社区，文章代表作者个人观点 ...<a href="https://sspai.com/post/119669" target="_blank">查看全文</a>"""
        val paras = extractor.extractParagraphs(sspaiRaw)
        assertTrue(paras.isNotEmpty())
        assertFalse(paras.joinToString(" ").contains("<a"))
        assertFalse(paras.joinToString(" ").contains("查看全文"))
        assertTrue(extractor.isLikelyTruncatedTeaser(sspaiRaw))

        val doubanRaw = """<img src="https://img3.doubanio.com/test.jpg"/><a href="https://www.douban.com/people/1/">作者</a>评论: <a href="https://book.douban.com/subject/1/">绿帘</a>"""
        val doubanParas = extractor.extractParagraphs(doubanRaw)
        assertFalse(doubanParas.joinToString(" ").contains("<img"))
        assertFalse(doubanParas.joinToString(" ").contains("<a"))
        assertTrue(extractor.isLikelyTruncatedTeaser(doubanRaw))

        // Long full article mentioning "Read more" early in prose is NOT flagged as truncated teaser
        val longBody = buildString {
            append("<p>Readers often ask how to Read more efficiently when studying longform essays.</p>")
            repeat(6) { idx ->
                append("<p>Section ${idx + 1}: This is a full-length analytical paragraph discussing structural trends in science, engineering, and editorial journalism across global markets without truncation.</p>")
            }
        }
        assertFalse(extractor.isLikelyTruncatedTeaser(longBody))

        val qbitaiHiddenHtml = """
            <html><head><title>黎曼猜想升级版被攻破 | 量子位</title></head>
            <body>
              <div class="wx_img" style="width: 0; height: 0; overflow: hidden; font-size: 0; line-height: 0px;">
                < img id="wx_img" src="https://www.qbitai.com/wp-content/uploads/imgs/qbitai-logo-1.png" width="400" height="400">
              </div>
              <article>
                <h1>黎曼猜想升级版被攻破</h1>
                <p>AI在数学领域再次实现突破，研究团队公开了形式化验证代码与证明细节。</p>
                <p>这项工作验证了大语言模型结合定理证明器在前沿数论问题上的潜力。</p>
              </article>
            </body></html>
        """.trimIndent()
        val extracted = extractor.extractFromHtml("https://www.qbitai.com/2026/11/513642.html", qbitaiHiddenHtml)
        assertFalse(extracted.plainText.contains("wx_img"))
        assertFalse(extracted.plainText.contains("< img"))
        assertTrue(extracted.plainText.contains("AI在数学领域再次实现突破"))
    }
}
