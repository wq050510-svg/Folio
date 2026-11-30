package com.personal.folio

import android.content.Context
import android.webkit.CookieManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.personal.folio.data.local.FolioDatabase
import com.personal.folio.data.local.entity.AiProviderEntity
import com.personal.folio.data.network.NetworkClientProvider
import com.personal.folio.data.network.PersistentWebCookieJar
import com.personal.folio.data.preferences.UserPreferencesRepository
import com.personal.folio.data.repository.FolioRepository
import com.personal.folio.domain.model.PromptDefaults
import com.personal.folio.domain.model.ProxyProtocol
import com.personal.folio.domain.model.ProxySettings
import com.personal.folio.domain.model.TaskRole
import com.personal.folio.domain.model.ThemeMode
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetSocketAddress
import java.net.Proxy

@RunWith(AndroidJUnit4::class)
class FolioEndToEndDeviceTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<MainActivity>()

    private lateinit var repository: FolioRepository
    private lateinit var database: FolioDatabase
    private lateinit var networkProvider: NetworkClientProvider
    private lateinit var prefsRepo: UserPreferencesRepository
    private lateinit var cookieJar: PersistentWebCookieJar
    private lateinit var mockServer: MockWebServer

    @Volatile
    private var retranslateCounter = 0

    @Before
    fun setup() {
        val app = ApplicationProvider.getApplicationContext<Context>() as FolioApplication
        repository = app.repository
        database = app.database
        networkProvider = app.networkClientProvider
        prefsRepo = app.preferencesRepository
        cookieJar = app.cookieJar

        runBlocking {
            repository.resetToCleanState()
        }

        mockServer = MockWebServer()
        mockServer.dispatcher = buildMockDispatcher()
        mockServer.start()
    }

    @After
    fun teardown() {
        if (::mockServer.isInitialized) {
            runCatching { mockServer.shutdown() }
        }
        // Case 13 Cleanup: Always leave Folio spotless and ready for real user keys!
        if (::repository.isInitialized) {
            runBlocking {
                repository.resetToCleanState()
            }
        }
    }

    @Test
    fun fullEndToEndVerification_allThirteenScenarios() {
        val baseUrl = mockServer.url("/").toString().trimEnd('/')

        // =========================================================================
        // 1. Cold start & Zero-config usability (no API key, navigate all 4 tabs)
        // =========================================================================
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("nav_BRIEFING").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("今日晨报尚未排版").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_FEED").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("尚无文章入刊").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_SOURCES").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("还没有订阅任何信源").assertIsDisplayed()

        composeRule.onNodeWithTag("nav_SETTINGS").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("纸媒护眼主题与排版").assertIsDisplayed()

        // =========================================================================
        // 2. Theme switching (3 editorial themes) & Font size persistence
        // =========================================================================
        composeRule.onNodeWithTag("theme_CHARCOAL_DUSK").performClick()
        composeRule.waitUntil(5_000) {
            runBlocking { prefsRepo.getPreferences().themeMode == ThemeMode.CHARCOAL_DUSK }
        }

        composeRule.onNodeWithTag("theme_BEDTIME_OLED").performClick()
        composeRule.waitUntil(5_000) {
            runBlocking { prefsRepo.getPreferences().themeMode == ThemeMode.BEDTIME_OLED }
        }

        composeRule.onNodeWithTag("theme_DAYLIGHT_PAPER").performClick()
        composeRule.waitUntil(5_000) {
            runBlocking { prefsRepo.getPreferences().themeMode == ThemeMode.DAYLIGHT_PAPER }
        }

        runBlocking { repository.setFontSizeSp(18.0f) }
        composeRule.waitUntil(5_000) {
            runBlocking { prefsRepo.getPreferences().fontSizeSp == 18.0f }
        }
        composeRule.onNodeWithText("18.0 SP").assertIsDisplayed()

        // =========================================================================
        // 6. Independent Proxy Switches & OkHttpClient dynamic rebuild
        // =========================================================================
        val genBefore = networkProvider.clientGeneration.value
        runBlocking {
            repository.updateProxySettings(
                ProxySettings(
                    protocol = ProxyProtocol.HTTP,
                    host = "127.0.0.1",
                    port = 7897,
                    useProxyForRss = true,
                    useProxyForAi = false
                )
            )
        }
        assertTrue(networkProvider.clientGeneration.value > genBefore)
        assertEquals(Proxy.Type.HTTP, networkProvider.currentRssProxy.type())
        assertEquals(7897, (networkProvider.currentRssProxy.address() as InetSocketAddress).port)
        assertEquals(Proxy.NO_PROXY, networkProvider.currentAiProxy)

        val genMid = networkProvider.clientGeneration.value
        runBlocking {
            repository.updateProxySettings(
                ProxySettings(
                    protocol = ProxyProtocol.SOCKS5,
                    host = "127.0.0.1",
                    port = 10808,
                    useProxyForRss = false,
                    useProxyForAi = true
                )
            )
        }
        assertTrue(networkProvider.clientGeneration.value > genMid)
        assertEquals(Proxy.NO_PROXY, networkProvider.currentRssProxy)
        assertEquals(Proxy.Type.SOCKS, networkProvider.currentAiProxy.type())
        assertEquals(10808, (networkProvider.currentAiProxy.address() as InetSocketAddress).port)

        // Reset proxy OFF so local MockWebServer requests connect directly
        runBlocking {
            repository.updateProxySettings(ProxySettings(useProxyForRss = false, useProxyForAi = false))
        }
        assertEquals(Proxy.NO_PROXY, networkProvider.currentRssProxy)
        assertEquals(Proxy.NO_PROXY, networkProvider.currentAiProxy)

        // =========================================================================
        // 3 & 8(a). Add RSS feed, Homepage Discovery, OPML import/export +
        //           Zero-Key fallback to 未分类
        // =========================================================================
        networkProvider.resetRequestCounters()

        // Add feed without API key -> must gracefully fall back to 未分类 with 0 AI calls!
        val discoveredFromHome = runBlocking { repository.discoverFeeds("$baseUrl/home-science") }
        assertEquals(1, discoveredFromHome.size)
        assertTrue(discoveredFromHome[0].feedUrl.endsWith("/rss/science.xml"))

        val scienceFeedNoKey = runBlocking {
            repository.addFeedByUrl("$baseUrl/home-science", runAutoClassify = true)
        }
        val uncategorizedId = runBlocking { database.categoryDao().getByName(PromptDefaults.UNCATEGORIZED)!!.id }
        assertEquals(uncategorizedId, scienceFeedNoKey.categoryId)
        assertEquals(0, networkProvider.aiRequestCount)

        // Test OPML import + export round-trip
        val opmlSample = """
            <?xml version="1.0" encoding="UTF-8"?>
            <opml version="2.0">
              <head><title>Test Export</title></head>
              <body>
                <outline text="科技与 AI" title="科技与 AI">
                  <outline type="rss" text="Tech Weekly" xmlUrl="$baseUrl/rss/tech.xml" htmlUrl="$baseUrl/tech" />
                </outline>
                <outline text="未分类" title="未分类">
                  <outline type="rss" text="Global Politics" xmlUrl="$baseUrl/rss/politics.xml" htmlUrl="$baseUrl/politics" />
                  <outline type="rss" text="World Economist" xmlUrl="$baseUrl/rss/general.xml" htmlUrl="$baseUrl/general" />
                </outline>
              </body>
            </opml>
        """.trimIndent()
        val importedCount = runBlocking { repository.importOpml(opmlSample) }
        assertEquals(3, importedCount)

        val exportedOpml = runBlocking { repository.exportOpml() }
        assertTrue(exportedOpml.contains("$baseUrl/rss/tech.xml"))
        assertTrue(exportedOpml.contains("$baseUrl/rss/science.xml"))

        // Sync all feeds (0 AI requests!)
        val syncRes = runBlocking { repository.syncAllFeeds() }
        assertTrue(syncRes.newArticles >= 3)
        assertEquals(0, networkProvider.aiRequestCount)

        // =========================================================================
        // 4 & 7. Unread state, filtering, starring, mark read & ZERO auto-AI-spend
        // =========================================================================
        composeRule.onNodeWithTag("nav_FEED").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithText("Quantum Error Correction Breakthrough").fetchSemanticsNodes().isNotEmpty()
        }

        val allArticlesBefore = runBlocking { database.articleDao().getAll() }
        assertTrue(allArticlesBefore.size >= 4)
        val quantumArticle = allArticlesBefore.first { it.title.contains("Quantum Error Correction") }
        val chineseArticle = allArticlesBefore.first { it.title.contains("中国深海探测器") }

        // Star an article via UI and test Starred filter
        composeRule.onNodeWithTag("btn_star_${quantumArticle.id}").performClick()
        composeRule.waitUntil(5_000) {
            runBlocking { database.articleDao().getById(quantumArticle.id)?.isStarred == true }
        }
        composeRule.onNodeWithTag("filter_STARRED").performClick()
        composeRule.onNodeWithText("Quantum Error Correction Breakthrough").assertIsDisplayed()
        composeRule.onNodeWithTag("filter_ALL").performClick()

        // Open article detail -> auto marks read, MUST trigger 0 AI requests!
        composeRule.onNodeWithTag("article_item_${quantumArticle.id}").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("article_detail_title").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitUntil(5_000) {
            runBlocking { database.articleDao().getById(quantumArticle.id)?.isRead == true }
        }
        assertEquals("Zero auto-AI spend violated on opening article!", 0, networkProvider.aiRequestCount)

        // =========================================================================
        // 5. Full-Text Extraction (Readability4J) + WebView fallback & Cookie sync
        // =========================================================================
        composeRule.onNodeWithTag("btn_extract_fulltext").performClick()
        composeRule.waitUntil(10_000) {
            runBlocking {
                database.articleDao().getById(quantumArticle.id)?.fullTextContent
                    ?.contains("superconducting logical qubits") == true
            }
        }
        assertEquals("Full-text extraction must make 0 AI requests!", 0, networkProvider.aiRequestCount)

        // Switch to WebView fallback, inject WebView cookie, and sync to OkHttp CookieJar
        composeRule.onNodeWithTag("btn_webview_mode").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("btn_sync_cookies").fetchSemanticsNodes().isNotEmpty()
        }
        val cookieLatch = java.util.concurrent.CountDownLatch(1)
        composeRule.runOnIdle {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setCookie(quantumArticle.url, "folio_auth=token_e2e_ok; Path=/") {
                cm.flush()
                cookieLatch.countDown()
            }
        }
        assertTrue(cookieLatch.await(5, java.util.concurrent.TimeUnit.SECONDS))
        composeRule.onNodeWithTag("btn_sync_cookies").performClick()
        composeRule.waitUntil(5_000) {
            cookieJar.getCookieCountForUrl(quantumArticle.url) > 0
        }
        // Return back to reading mode
        composeRule.onNodeWithTag("mode_ORIGINAL").performClick()
        composeRule.onNodeWithTag("btn_article_back").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("nav_FEED").fetchSemanticsNodes().isNotEmpty()
        }

        // Test Unread-Only & Mark-All-Read in Feed tab
        composeRule.onNodeWithTag("btn_unread_only").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_mark_all_read").performClick()
        composeRule.waitUntil(5_000) {
            runBlocking { database.articleDao().getAll().none { !it.isRead } }
        }
        // Restore unread state for subsequent briefing/list tests and turn off unreadOnly filter
        composeRule.onNodeWithTag("btn_unread_only").performClick()
        runBlocking {
            database.articleDao().getAll().forEach { database.articleDao().setRead(it.id, false) }
        }

        // =========================================================================
        // 8(b). Configure local Mock AI provider & verify AI Auto-Classification
        // =========================================================================
        runBlocking {
            repository.saveAiProvider(
                AiProviderEntity(
                    name = "Mock Local AI",
                    baseUrl = "$baseUrl/v1",
                    apiKey = "sk-local-test-key",
                    modelId = "folio-mock-v1",
                    isDefault = true,
                    taskRole = TaskRole.ALL.code
                )
            )
        }

        composeRule.onNodeWithTag("nav_SOURCES").performClick()
        composeRule.onNodeWithTag("btn_ai_classify_all").performClick()
        composeRule.waitUntil(15_000) {
            runBlocking {
                val feeds = database.feedDao().getAll()
                val cats = database.categoryDao().getAll().associateBy { it.id }
                val sciCat = cats[feeds.first { it.feedUrl.endsWith("/rss/science.xml") }.categoryId]?.name
                val techCat = cats[feeds.first { it.feedUrl.endsWith("/rss/tech.xml") }.categoryId]?.name
                val polCat = cats[feeds.first { it.feedUrl.endsWith("/rss/politics.xml") }.categoryId]?.name
                val genCat = cats[feeds.first { it.feedUrl.endsWith("/rss/general.xml") }.categoryId]?.name
                sciCat == "前沿科学" && techCat == "科技与 AI" && polCat == "政治与国际" && genCat == "综合媒体"
            }
        }

        // =========================================================================
        // 9. Manual Feed Title Batch Translation ("译" button, skips Chinese)
        // =========================================================================
        composeRule.onNodeWithTag("nav_FEED").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("btn_translate_titles").performClick()
        composeRule.waitUntil(10_000) {
            runBlocking {
                database.articleDao().getById(quantumArticle.id)?.translatedTitle == "量子纠错实现突破性进展"
            }
        }
        // Verify Chinese title was automatically skipped!
        assertEquals(null, runBlocking { database.articleDao().getById(chineseArticle.id)?.translatedTitle })

        // =========================================================================
        // 10. Streaming Bilingual / Chinese-Only Translation, Cache Hit (0 AI calls) & Retranslate
        // =========================================================================
        composeRule.onNodeWithTag("article_item_${quantumArticle.id}").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("mode_BILINGUAL").fetchSemanticsNodes().isNotEmpty()
        }
        val aiCallsBeforeTranslate = networkProvider.aiRequestCount
        composeRule.onNodeWithTag("mode_BILINGUAL").performClick()
        composeRule.waitUntil(10_000) {
            runBlocking {
                database.articleDao().getById(quantumArticle.id)?.translatedParagraphsJson
                    ?.contains("超导逻辑量子比特") == true
            }
        }
        val aiCallsAfterFirstTranslate = networkProvider.aiRequestCount
        assertEquals(aiCallsBeforeTranslate + 1, aiCallsAfterFirstTranslate)

        // Switch to Chinese-only -> instant cache hit, 0 new AI calls
        composeRule.onNodeWithTag("mode_CHINESE_ONLY").performClick()
        composeRule.waitForIdle()
        assertEquals(aiCallsAfterFirstTranslate, networkProvider.aiRequestCount)

        // Exit and re-enter same article -> switch to Bilingual -> STRICT CACHE HIT (0 new AI requests!)
        composeRule.onNodeWithTag("btn_article_back").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("article_item_${quantumArticle.id}").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("article_item_${quantumArticle.id}").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("mode_BILINGUAL").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("mode_BILINGUAL").performClick()
        composeRule.waitForIdle()
        assertEquals("Re-opening cached translation must trigger 0 AI calls!", aiCallsAfterFirstTranslate, networkProvider.aiRequestCount)

        // Tap menu -> Retranslate -> triggers fresh SSE request and updates cached translation
        retranslateCounter = 1
        composeRule.onNodeWithTag("btn_article_menu").performClick()
        composeRule.onNodeWithTag("menu_retranslate").performClick()
        composeRule.waitUntil(10_000) {
            runBlocking {
                database.articleDao().getById(quantumArticle.id)?.translatedParagraphsJson
                    ?.contains("修订译文") == true
            }
        }
        assertEquals(aiCallsAfterFirstTranslate + 1, networkProvider.aiRequestCount)

        // =========================================================================
        // 11. Single-Article AI Summary ("编者按") + Cache Hit
        // =========================================================================
        val aiCallsBeforeSummary = networkProvider.aiRequestCount
        composeRule.onNodeWithTag("btn_generate_summary").performClick()
        composeRule.waitUntil(10_000) {
            composeRule.onAllNodesWithTag("summary_takeaway").fetchSemanticsNodes().isNotEmpty()
        }
        val aiCallsAfterSummary = networkProvider.aiRequestCount
        assertEquals(aiCallsBeforeSummary + 1, aiCallsAfterSummary)
        assertNotNull(runBlocking { database.articleDao().getById(quantumArticle.id)?.aiSummaryJson })

        // Re-open article -> toggle summary card -> strict cache hit (0 AI calls)
        composeRule.onNodeWithTag("btn_article_back").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("article_item_${quantumArticle.id}").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("article_item_${quantumArticle.id}").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("btn_toggle_brief_header").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("btn_toggle_brief_header").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("summary_takeaway").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("Cached summary must trigger 0 AI calls!", aiCallsAfterSummary, networkProvider.aiRequestCount)

        composeRule.onNodeWithTag("btn_article_back").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("nav_BRIEFING").fetchSemanticsNodes().isNotEmpty()
        }

        // =========================================================================
        // 12. Daily AI Briefing, Cross-Domain Grouping, Citation Pill Jump & History
        // =========================================================================
        composeRule.onNodeWithTag("nav_BRIEFING").performClick()
        composeRule.onNodeWithTag("btn_generate_briefing").performClick()
        composeRule.waitUntil(15_000) {
            runBlocking { database.dailyBriefingDao().getAll().isNotEmpty() }
        }
        composeRule.waitForIdle()

        // Scroll to and click the citation pill ("Nature Frontiers ↗") -> jumps straight to Article Detail!
        composeRule.onNodeWithTag("briefing_list")
            .performScrollToNode(hasTestTag("citation_pill_${quantumArticle.id}"))
        composeRule.onNodeWithTag("citation_pill_${quantumArticle.id}").performClick()
        composeRule.waitUntil(5_000) {
            composeRule.onAllNodesWithTag("article_detail_title").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("article_detail_title")
            .assertIsDisplayed()
            .assertTextEquals("Quantum Error Correction Breakthrough")
        composeRule.onNodeWithTag("btn_article_back").performClick()

        // Verify briefing archived in history
        val briefings = runBlocking { database.dailyBriefingDao().getAll() }
        assertTrue(briefings.isNotEmpty())
        composeRule.onNodeWithTag("briefing_list")
            .performScrollToNode(hasTestTag("btn_briefing_history"))
        composeRule.onNodeWithTag("btn_briefing_history").performClick()
        composeRule.onNodeWithText("历史简报归档").assertIsDisplayed()

        // =========================================================================
        // 13. Full Local JSON Backup & Restore Verification
        // =========================================================================
        val backupJson = runBlocking { repository.exportFullBackupJson() }
        assertTrue(backupJson.contains("Quantum Error Correction Breakthrough"))
        assertTrue(backupJson.contains("dailyBriefings"))

        // Wipe database completely and restore from backup JSON
        runBlocking { repository.resetToCleanState() }
        assertEquals(0, runBlocking { database.feedDao().getAll().size })
        assertEquals(0, runBlocking { database.dailyBriefingDao().getAll().size })

        runBlocking { repository.restoreFromBackupJson(backupJson) }
        assertEquals(4, runBlocking { database.feedDao().getAll().size })
        assertTrue(runBlocking { database.articleDao().getAll().any { it.title.contains("Quantum Error Correction") } })
        assertEquals(1, runBlocking { database.dailyBriefingDao().getAll().size })
        assertFalse(runBlocking { database.tokenUsageDao().getAll().isEmpty() })
    }

    private fun buildMockDispatcher(): Dispatcher = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            val base = mockServer.url("/").toString().trimEnd('/')

            return when {
                path == "/home-science" -> MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/html; charset=utf-8")
                    .setBody(
                        """
                        <html><head>
                          <title>Nature Frontiers</title>
                          <link rel="alternate" type="application/rss+xml" title="Nature Frontiers" href="/rss/science.xml" />
                        </head><body>Science Portal</body></html>
                        """.trimIndent()
                    )

                path == "/rss/science.xml" -> MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
                    .addHeader("ETag", "\"sci-etag-1\"")
                    .setBody(
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <rss version="2.0"><channel>
                          <title>Nature Frontiers</title>
                          <link>$base/home-science</link>
                          <description>Peer-reviewed physics, quantum and biology research</description>
                          <item>
                            <title>Quantum Error Correction Breakthrough</title>
                            <link>$base/article/quantum</link>
                            <guid>guid-quantum-1</guid>
                            <pubDate>Mon, 30 Nov 2026 09:00:00 GMT</pubDate>
                            <description><![CDATA[<p>Short RSS teaser for quantum error correction.</p>]]></description>
                          </item>
                          <item>
                            <title>中国深海探测器完成万米科考任务</title>
                            <link>$base/article/deepsea</link>
                            <guid>guid-deepsea-cn-1</guid>
                            <pubDate>Mon, 30 Nov 2026 08:30:00 GMT</pubDate>
                            <description><![CDATA[<p>深海科考团队获取了珍贵的海沟热液样本。</p>]]></description>
                          </item>
                        </channel></rss>
                        """.trimIndent()
                    )

                path == "/rss/tech.xml" -> MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
                    .setBody(
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <rss version="2.0"><channel>
                          <title>Tech Weekly</title>
                          <link>$base/tech</link>
                          <description>Artificial intelligence chips and developer tooling</description>
                          <item>
                            <title>Next-Gen On-Device LLM Compilers Cut Latency in Half</title>
                            <link>$base/article/ai-compiler</link>
                            <guid>guid-tech-1</guid>
                            <pubDate>Mon, 30 Nov 2026 07:00:00 GMT</pubDate>
                            <description><![CDATA[<p>Mobile neural compilers enable faster local inference.</p>]]></description>
                          </item>
                        </channel></rss>
                        """.trimIndent()
                    )

                path == "/rss/politics.xml" -> MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
                    .setBody(
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <rss version="2.0"><channel>
                          <title>Global Politics</title>
                          <link>$base/politics</link>
                          <description>International diplomacy, treaties and geopolitics</description>
                          <item>
                            <title>G20 Envoys Draft Maritime Security Accord</title>
                            <link>$base/article/g20</link>
                            <guid>guid-pol-1</guid>
                            <pubDate>Mon, 30 Nov 2026 06:00:00 GMT</pubDate>
                            <description><![CDATA[<p>Diplomats reached preliminary consensus on trade corridors.</p>]]></description>
                          </item>
                        </channel></rss>
                        """.trimIndent()
                    )

                path == "/rss/general.xml" -> MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
                    .setBody(
                        """
                        <?xml version="1.0" encoding="UTF-8"?>
                        <rss version="2.0"><channel>
                          <title>World Economist</title>
                          <link>$base/general</link>
                          <description>Comprehensive global coverage across politics, business, science, and culture</description>
                          <item>
                            <title>Global Energy Markets and Cultural Shifts in 2026</title>
                            <link>$base/article/global-shift</link>
                            <guid>guid-gen-1</guid>
                            <pubDate>Mon, 30 Nov 2026 05:00:00 GMT</pubDate>
                            <description><![CDATA[<p>A cross-disciplinary review of energy transition and urban culture.</p>]]></description>
                          </item>
                        </channel></rss>
                        """.trimIndent()
                    )

                path == "/article/quantum" -> MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/html; charset=utf-8")
                    .addHeader("Set-Cookie", "folio_session=web_cookie_ok; Path=/")
                    .setBody(
                        """
                        <!doctype html>
                        <html><head><title>Quantum Error Correction Breakthrough</title></head>
                        <body>
                          <nav>Skip navigation subscribe banner</nav>
                          <article>
                            <h1>Quantum Error Correction Breakthrough</h1>
                            <p>Physicists demonstrated superconducting logical qubits operating strictly below the surface code error threshold across one hundred consecutive cycles.</p>
                            <p>The milestone confirms that scaling physical qubit lattices reduces logical noise exponentially rather than compounding decoherence.</p>
                          </article>
                          <footer>Cookie policy noise</footer>
                        </body></html>
                        """.trimIndent()
                    )

                path.startsWith("/v1/models") -> MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/json")
                    .setBody("""{"data":[{"id":"folio-mock-v1"}]}""")

                path.startsWith("/v1/chat/completions") -> handleMockAiCompletion(request.body.readUtf8())

                else -> MockResponse().setResponseCode(404)
            }
        }

        private val mockJson = Json { ignoreUnknownKeys = true; isLenient = true }

        private fun handleMockAiCompletion(rawBody: String): MockResponse {
            val reqObj = runCatching { mockJson.parseToJsonElement(rawBody).jsonObject }.getOrNull()
            val isStream = reqObj?.get("stream")?.jsonPrimitive?.booleanOrNull == true
            val messages = reqObj?.get("messages")?.jsonArray
            val systemPrompt = messages?.getOrNull(0)?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
            val userPrompt = messages?.getOrNull(1)?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()

            // 1. Streaming paragraph translation
            if (isStream) {
                val p0 = if (retranslateCounter > 0) {
                    "【修订译文】物理学家证实超导逻辑量子比特在连续百个周期内稳定低于表面码容错阈值。"
                } else {
                    "物理学家证实超导逻辑量子比特在连续百个周期内运行于表面码容错阈值之下。"
                }
                val p1 = "这一里程碑证明扩大物理量子比特阵列可使逻辑噪声呈指数级衰减。"
                val sse = buildString {
                    appendLine("""data: {"model":"folio-mock-v1","choices":[{"delta":{"content":"[[P0]] $p0\n\n"}}]}""")
                    appendLine()
                    appendLine("""data: {"model":"folio-mock-v1","choices":[{"delta":{"content":"[[P1]] $p1"}}]}""")
                    appendLine()
                    appendLine("""data: {"model":"folio-mock-v1","choices":[],"usage":{"prompt_tokens":95,"completion_tokens":58}}""")
                    appendLine()
                    appendLine("data: [DONE]")
                    appendLine()
                }
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                    .setBody(sse)
            }

            // 2. Feed Auto-Classification
            if (userPrompt.contains("候选分类列表")) {
                val category = when {
                    userPrompt.contains("Nature Frontiers") -> "前沿科学"
                    userPrompt.contains("Tech Weekly") -> "科技与 AI"
                    userPrompt.contains("Global Politics") -> "政治与国际"
                    userPrompt.contains("World Economist") -> "综合媒体"
                    else -> "其他"
                }
                val content = """{"category": "$category", "reason": "匹配领域特征"}"""
                return jsonCompletionResponse(content, 40, 18)
            }

            // 3. Batch Title Translation
            if (userPrompt.contains("请翻译以下标题")) {
                val idRegex = Regex("""\{\s*"id"\s*:\s*(\d+)\s*,\s*"title"\s*:\s*"([^"]+)"\s*\}""")
                val translatedItems = idRegex.findAll(userPrompt).map { match ->
                    val id = match.groupValues[1]
                    val title = match.groupValues[2]
                    val zh = when {
                        title.contains("Quantum Error Correction") -> "量子纠错实现突破性进展"
                        title.contains("On-Device LLM") -> "端侧大模型编译器延迟减半"
                        title.contains("Maritime Security") -> "G20 代表起草海事安全协议"
                        else -> "2026 全球能源市场与文化变迁"
                    }
                    """{"id": $id, "translated": "$zh"}"""
                }.joinToString(",")
                return jsonCompletionResponse("[$translatedItems]", 80, 40)
            }

            // 4. Single-Article Editorial Brief Summary
            if (systemPrompt.contains("编者按")) {
                val summaryJson = """{"oneLineTakeaway":"超导逻辑量子比特首次稳定跨越表面码容错阈值。","keyPoints":["连续百周期错误率持续低于阈值","物理规模扩大实现逻辑噪声指数级抑制","为实用化容错量子计算扫清关键障碍"],"keywords":["量子纠错","超导芯片","前沿物理"]}"""
                return jsonCompletionResponse(summaryJson, 110, 62)
            }

            // 5. Cross-Domain Daily Briefing with [[article:ID]] citations
            if (userPrompt.contains("今日跨领域头版晨报")) {
                val firstId = Regex("""\[ID=(\d+)\s*\|\s*来源=Nature Frontiers""").find(userPrompt)?.groupValues?.get(1) ?: "1"
                val techId = Regex("""\[ID=(\d+)\s*\|\s*来源=Tech Weekly""").find(userPrompt)?.groupValues?.get(1) ?: firstId
                val md = """
                    ## 前沿科学
                    - **量子纠错跨越容错阈值**：超导逻辑量子比特在连续百周期运行中实现了指数级逻辑噪声抑制，标志容错量子计算迈入工程化新阶段。[[article:$firstId]]

                    ## 科技与 AI
                    - **端侧推理编译器提速一倍**：新一代移动端神经网络编译器显著降低本地模型首字延迟。[[article:$techId]]
                """.trimIndent()
                return jsonCompletionResponse(md, 220, 120)
            }

            return jsonCompletionResponse("OK", 10, 2)
        }

        private fun jsonCompletionResponse(content: String, promptTokens: Int, completionTokens: Int): MockResponse {
            val escaped = content
                .replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
            val jsonResp = """
                {
                  "id": "chatcmpl-mock",
                  "model": "folio-mock-v1",
                  "choices": [{"index": 0, "message": {"role": "assistant", "content": "$escaped"}}],
                  "usage": {"prompt_tokens": $promptTokens, "completion_tokens": $completionTokens}
                }
            """.trimIndent()
            return MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody(jsonResp)
        }
    }
}
