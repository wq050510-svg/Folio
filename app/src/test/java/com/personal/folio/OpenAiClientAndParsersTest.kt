package com.personal.folio

import com.personal.folio.data.ai.ArticleSummaryParser
import com.personal.folio.data.ai.ClassificationParser
import com.personal.folio.data.ai.LanguageDetector
import com.personal.folio.data.ai.OpenAiClient
import com.personal.folio.data.ai.SseStreamEvent
import com.personal.folio.data.ai.StreamingParagraphParser
import com.personal.folio.data.network.HttpClientSource
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OpenAiClientAndParsersTest {

    private lateinit var server: MockWebServer
    private lateinit var openAiClient: OpenAiClient

    @Before
    fun setup() {
        server = MockWebServer()
        server.start()
        val okHttp = OkHttpClient()
        val source = object : HttpClientSource {
            override fun getRssClient(): OkHttpClient = okHttp
            override fun getAiClient(): OkHttpClient = okHttp
        }
        openAiClient = OpenAiClient(source, Json { ignoreUnknownKeys = true; isLenient = true })
    }

    @After
    fun teardown() {
        server.shutdown()
    }

    @Test
    fun streamChatCompletion_parsesSseChunksIntoParagraphsAndCapturesUsage() = runTest {
        val ssePayload = buildString {
            appendLine("""data: {"id":"cmpl-1","model":"mock-flash","choices":[{"delta":{"content":"[[P0]] 第一段"}}]}""")
            appendLine()
            appendLine("""data: {"id":"cmpl-1","model":"mock-flash","choices":[{"delta":{"content":"中文译文。\n\n[[P1]] "}}]}""")
            appendLine()
            appendLine("""data: {"id":"cmpl-1","model":"mock-flash","choices":[{"delta":{"content":"第二段深度解析。"}}]}""")
            appendLine()
            appendLine("""data: {"id":"cmpl-1","model":"mock-flash","choices":[],"usage":{"prompt_tokens":120,"completion_tokens":45}}""")
            appendLine()
            appendLine("data: [DONE]")
            appendLine()
        }

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody(ssePayload)
        )

        val events = openAiClient.streamChatCompletion(
            baseUrl = server.url("/v1").toString(),
            apiKey = "test-key",
            modelId = "mock-flash",
            systemPrompt = "Translate",
            userPrompt = "[[P0]] First paragraph\n\n[[P1]] Second paragraph"
        ).toList()

        val deltas = events.filterIsInstance<SseStreamEvent.Delta>()
        assertEquals(3, deltas.size)
        val completed = events.filterIsInstance<SseStreamEvent.Completed>().single()
        assertEquals(120, completed.promptTokens)
        assertEquals(45, completed.completionTokens)

        val paragraphMap = StreamingParagraphParser.parse(completed.fullText, expectedCount = 2)
        assertEquals("第一段中文译文。", paragraphMap[0])
        assertEquals("第二段深度解析。", paragraphMap[1])
    }

    @Test
    fun classificationParser_strictJsonAndGracefulFallback() {
        val categories = listOf("科技与 AI", "前沿科学", "政治与国际", "经济与商业", "人文与社会", "综合媒体", "其他")

        // Strict JSON
        val strict = """{"category": "前沿科学", "reason": "Nature 期刊科学论文"}"""
        assertEquals("前沿科学", ClassificationParser.parseCategoryName(strict, categories))

        // Markdown fenced JSON
        val fenced = "```json\n{\"category\": \"综合媒体\", \"reason\": \"跨多领域综合报道\"}\n```"
        assertEquals("综合媒体", ClassificationParser.parseCategoryName(fenced, categories))

        // Malformed / hallucinated category falls back cleanly to null (orchestrator assigns 未分类)
        assertNull(ClassificationParser.parseCategoryName("not valid json at all", categories))
        assertNull(ClassificationParser.parseCategoryName("""{"category": "不存在的分类"}""", categories))
    }

    @Test
    fun openAiClient_handlesHttpErrorGracefullyAndListsModels() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"data":[{"id":"gemini-3.8-flash"},{"id":"deepseek-flash"}]}""")
        )
        val models = openAiClient.listModels(server.url("/v1").toString(), "test-key")
        assertEquals(listOf("deepseek-flash", "gemini-3.8-flash"), models)

        // Error response throws informative exception
        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":{"message":"Invalid API key"}}""")
        )
        var caughtMessage: String? = null
        try {
            openAiClient.chatCompletion(
                baseUrl = server.url("/v1").toString(),
                apiKey = "bad-key",
                modelId = "mock",
                systemPrompt = "sys",
                userPrompt = "hi"
            )
        } catch (e: Exception) {
            caughtMessage = e.message
        }
        assertTrue(caughtMessage?.contains("401") == true)
        assertTrue(caughtMessage?.contains("Invalid API key") == true)
    }

    @Test
    fun languageDetector_andSummaryParser_behaveAccurately() {
        assertTrue(LanguageDetector.isPrimarilyChinese("深度求索发布新一代推理模型"))
        assertFalse(LanguageDetector.isPrimarilyChinese("European Central Bank Holds Rates Steady Amid Cooling Inflation"))

        val summaryJson = """
            {
              "oneLineTakeaway": "固态电池能量密度突破 500 Wh/kg 并进入中试阶段。",
              "keyPoints": ["硫化物电解质循环寿命达 1200 次", "制造成本较去年下降 35%"],
              "keywords": ["固态电池", "能源存储", "材料科学"]
            }
        """.trimIndent()
        val parsed = ArticleSummaryParser.parse(summaryJson)
        assertEquals("固态电池能量密度突破 500 Wh/kg 并进入中试阶段。", parsed.oneLineTakeaway)
        assertEquals(2, parsed.keyPoints.size)
        assertEquals(3, parsed.keywords.size)
    }
}
