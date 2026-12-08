package com.personal.folio

import com.personal.folio.data.network.HttpClientSource
import com.personal.folio.data.rss.FeedDiscoveryService
import com.personal.folio.data.rss.FeedFetchOutcome
import com.personal.folio.data.rss.RssSyncEngine
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.nio.charset.Charset

class RssDiscoveryAndParsingTest {

    private lateinit var server: MockWebServer
    private lateinit var clientSource: HttpClientSource
    private lateinit var discoveryService: FeedDiscoveryService
    private lateinit var rssSyncEngine: RssSyncEngine

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        val okHttp = OkHttpClient()
        clientSource = object : HttpClientSource {
            override fun getRssClient(): OkHttpClient = okHttp
            override fun getAiClient(): OkHttpClient = okHttp
        }
        discoveryService = FeedDiscoveryService(clientSource)
        rssSyncEngine = RssSyncEngine(clientSource)
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    @Test
    fun parseRss20Feed_andSupportConditional304() = runTest {
        val rssXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>The Editorial Dispatch</title>
                <link>https://dispatch.example.org</link>
                <description>Longform science and policy essays</description>
                <item>
                  <title>Solid-State Batteries Reach Commercial Milestone</title>
                  <link>https://dispatch.example.org/batteries</link>
                  <guid>guid-battery-001</guid>
                  <pubDate>Mon, 30 Nov 2026 08:00:00 GMT</pubDate>
                  <description><![CDATA[<p>Researchers unveiled a new ceramic electrolyte.</p>]]></description>
                </item>
                <item>
                  <title>Global Trade Corridors in 2026</title>
                  <link>https://dispatch.example.org/trade</link>
                  <guid>guid-trade-002</guid>
                  <pubDate>Sun, 29 Nov 2026 14:30:00 GMT</pubDate>
                  <description><![CDATA[<p>Maritime supply chains continue restructuring.</p>]]></description>
                </item>
              </channel>
            </rss>
        """.trimIndent()

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
                .addHeader("ETag", "\"etag-v1\"")
                .addHeader("Last-Modified", "Mon, 30 Nov 2026 08:00:00 GMT")
                .setBody(rssXml)
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(304)
                .addHeader("ETag", "\"etag-v1\"")
        )

        val feedUrl = server.url("/rss.xml").toString()
        val firstOutcome = rssSyncEngine.fetchFeed(feedUrl)
        assertTrue(firstOutcome is FeedFetchOutcome.Success)
        val success = firstOutcome as FeedFetchOutcome.Success
        assertEquals("The Editorial Dispatch", success.channel.title)
        assertEquals(2, success.channel.articles.size)
        assertEquals("guid-battery-001", success.channel.articles[0].guid)
        assertEquals("\"etag-v1\"", success.etag)

        // Second request sends ETag & Last-Modified and gets 304 Not Modified
        val secondOutcome = rssSyncEngine.fetchFeed(
            feedUrl = feedUrl,
            etag = success.etag,
            lastModified = success.lastModified
        )
        assertTrue(secondOutcome is FeedFetchOutcome.NotModified)

        server.takeRequest() // first
        val recordedSecond = server.takeRequest()
        assertEquals("\"etag-v1\"", recordedSecond.getHeader("If-None-Match"))
        assertEquals("Mon, 30 Nov 2026 08:00:00 GMT", recordedSecond.getHeader("If-Modified-Since"))
    }

    @Test
    fun parseAtomFeed_extractsEntriesAccurately() = runTest {
        val atomXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Nature Frontiers Atom</title>
              <subtitle>Breakthrough research briefings</subtitle>
              <link href="https://frontiers.example.org/" rel="alternate" />
              <entry>
                <title>Quantum Error Correction Below Threshold</title>
                <link href="https://frontiers.example.org/quantum-qec" rel="alternate" />
                <id>urn:uuid:quantum-101</id>
                <updated>2026-11-30T06:15:00Z</updated>
                <author><name>Dr. Lin</name></author>
                <summary>Surface codes demonstrated exponential error suppression.</summary>
              </entry>
            </feed>
        """.trimIndent()

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/atom+xml")
                .setBody(atomXml)
        )

        val outcome = rssSyncEngine.fetchFeed(server.url("/atom.xml").toString()) as FeedFetchOutcome.Success
        assertEquals("Nature Frontiers Atom", outcome.channel.title)
        assertEquals(1, outcome.channel.articles.size)
        assertEquals("Quantum Error Correction Below Threshold", outcome.channel.articles[0].title)
        assertEquals("https://frontiers.example.org/quantum-qec", outcome.channel.articles[0].url)
    }

    @Test
    fun parseFeedXml_producesDeterministicDistinctFallbackGuids_andRejectsHtml200() = runTest {
        val linklessRss = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0"><channel>
              <title>Linkless Digest</title>
              <item><title>First Brief Without Link</title><description>Alpha</description></item>
              <item><title>Second Brief Without Link</title><description>Beta</description></item>
            </channel></rss>
        """.trimIndent()

        val firstRun = rssSyncEngine.parseFeedXml(linklessRss, "https://digest.example.org/rss")
        val secondRun = rssSyncEngine.parseFeedXml(linklessRss, "https://digest.example.org/rss")

        assertEquals(2, firstRun.articles.size)
        // Distinct items without guid/link must NOT collide on fallbackUrl
        assertNotEquals(firstRun.articles[0].guid, firstRun.articles[1].guid)
        assertNotEquals("https://digest.example.org/rss", firstRun.articles[0].guid)
        // Re-parsing produces identical deterministic GUIDs (no currentTimeMillis in hash)
        assertEquals(firstRun.articles[0].guid, secondRun.articles[0].guid)
        assertEquals(firstRun.articles[1].guid, secondRun.articles[1].guid)

        // HTML-200 error page must throw instead of silently returning 0 articles
        val htmlChallenge = """<!doctype html><html><body><h1>Just a moment...</h1></body></html>"""
        var threw = false
        try {
            rssSyncEngine.parseFeedXml(htmlChallenge, "https://blocked.example.org/rss")
        } catch (_: IllegalStateException) {
            threw = true
        }
        assertTrue("HTML-200 error page must throw an exception", threw)
    }

    @Test
    fun fetchFeed_decodesDeclaredXmlEncodingWhenHttpCharsetMissing() = runTest {
        val gbkXml = """
            <?xml version="1.0" encoding="GBK"?>
            <rss version="2.0"><channel>
              <title>中文编码测试源</title>
              <item>
                <title>汉字解码完全正确</title>
                <link>https://cn.example.org/post/1</link>
                <guid>cn-gbk-1</guid>
                <description>这是一篇使用 GBK 编码发布的中文订阅文章。</description>
              </item>
            </channel></rss>
        """.trimIndent()
        val gbkBytes = gbkXml.toByteArray(Charset.forName("GBK"))

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/xml")
                .setBody(Buffer().write(gbkBytes))
        )

        val outcome = rssSyncEngine.fetchFeed(server.url("/gbk.xml").toString()) as FeedFetchOutcome.Success
        assertEquals("中文编码测试源", outcome.channel.title)
        assertEquals("汉字解码完全正确", outcome.channel.articles.first().title)
    }

    @Test
    fun discoverFeedsFromHomepageHtml_findsAlternateRssAndAtomLinks_andFiltersUnsafeSchemes() = runTest {
        val html = """
            <!doctype html>
            <html>
              <head>
                <title>Global Review Magazine</title>
                <link rel="stylesheet" href="/app.css" />
                <link rel="alternate" type="application/rss+xml" title="Global Review RSS" href="/feeds/main.rss" />
                <link rel="alternate" type="application/atom+xml" title="Global Review Atom" href="/feeds/atom.xml" />
                <link rel="alternate" type="application/rss+xml" title="Bad Scheme" href="javascript:alert(1)" />
              </head>
              <body><h1>Welcome</h1></body>
            </html>
        """.trimIndent()

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/html; charset=utf-8")
                .setBody(html)
        )

        val homepageUrl = server.url("/").toString()
        val discovered = discoveryService.discoverFeeds(homepageUrl)
        assertEquals(2, discovered.size)
        assertEquals("Global Review RSS", discovered[0].title)
        assertTrue(discovered[0].feedUrl.endsWith("/feeds/main.rss"))
        assertEquals("Global Review Atom", discovered[1].title)
        assertTrue(discovered[1].feedUrl.endsWith("/feeds/atom.xml"))

        // Unsafe scheme input must be rejected
        var rejected = false
        try {
            discoveryService.normalizeUrl("file:///etc/passwd")
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test
    fun parseDateToMillis_supportsLocalDateAndDateTimeWithoutTimezone() {
        val dtMillis = rssSyncEngine.parseDateToMillis("2025-06-15 14:30:00")
        val dateOnlyMillis = rssSyncEngine.parseDateToMillis("2025-06-15")
        val slashMillis = rssSyncEngine.parseDateToMillis("2025/06/15 14:30")

        val expectedDate = java.time.LocalDate.of(2025, 6, 15)
            .atStartOfDay(java.time.ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()
        val expectedDateTime = java.time.LocalDateTime.of(2025, 6, 15, 14, 30, 0)
            .atZone(java.time.ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

        assertEquals(expectedDate, dateOnlyMillis)
        assertEquals(expectedDateTime, dtMillis)
        assertEquals(expectedDateTime, slashMillis)
    }
}
