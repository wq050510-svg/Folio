package com.personal.folio

import com.personal.folio.data.ai.ArticleSummaryParser
import com.personal.folio.data.ai.ClassificationParser
import com.personal.folio.data.ai.LanguageDetector
import com.personal.folio.data.ai.OpenAiClient
import com.personal.folio.data.ai.SseStreamEvent
import com.personal.folio.data.ai.StreamingParagraphParser
import com.personal.folio.data.ai.TitleBatchParser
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
    fun streamChatCompletion_handlesJsonNullFieldsSafely() = runTest {
        val ssePayload = buildString {
            appendLine("""data: {"id":"cmpl-2","model":"mock-flash","choices":null,"usage":null}""")
            appendLine()
            appendLine("""data: {"id":"cmpl-2","model":"mock-flash","choices":[{"delta":null}]}""")
            appendLine()
            appendLine("""data: {"id":"cmpl-2","model":"mock-flash","choices":[{"delta":{"content":null}}]}""")
            appendLine()
            appendLine("""data: {"id":"cmpl-2","model":"mock-flash","choices":[{"delta":{"content":"[[p 0]] 正常译文"}}],"usage":null}""")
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
            userPrompt = "[[P0]] Hello"
        ).toList()

        val completed = events.filterIsInstance<SseStreamEvent.Completed>().single()
        val parsed = StreamingParagraphParser.parse(completed.fullText, expectedCount = 1)
        assertEquals("正常译文", parsed[0])
    }

    @Test
    fun streamChatCompletion_detectsInBandSseErrorAndRejectsEmptyCompletion() = runTest {
        // 1. In-band SSE error payload throws descriptive error
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody("data: {\"error\":{\"message\":\"Upstream rate limit exceeded\"}}\n\n")
        )
        var inBandError: String? = null
        try {
            openAiClient.streamChatCompletion(
                baseUrl = server.url("/v1").toString(),
                apiKey = "test-key",
                modelId = "mock",
                systemPrompt = "sys",
                userPrompt = "user"
            ).toList()
        } catch (e: Exception) {
            inBandError = e.message
        }
        assertTrue(inBandError?.contains("Upstream rate limit exceeded") == true)

        // 2. Empty SSE completion throws instead of emitting Completed("")
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                .setBody("data: {\"choices\":[{\"delta\":{}}]}\n\ndata: [DONE]\n\n")
        )
        var emptyError: String? = null
        try {
            openAiClient.streamChatCompletion(
                baseUrl = server.url("/v1").toString(),
                apiKey = "test-key",
                modelId = "mock",
                systemPrompt = "sys",
                userPrompt = "user"
            ).toList()
        } catch (e: Exception) {
            emptyError = e.message
        }
        assertTrue(emptyError != null)
    }

    @Test
    fun chatCompletion_handlesNullChoicesAndRejectsPublicCleartextHttp() = runTest {
        // Null choices & usage never throw ClassCastException
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"id":"1","model":"mock-m","choices":null,"usage":null}""")
        )
        val res = openAiClient.chatCompletion(
            baseUrl = server.url("/v1").toString(),
            apiKey = "key",
            modelId = "mock-m",
            systemPrompt = "sys",
            userPrompt = "hi"
        )
        assertEquals("", res.content)
        assertEquals("mock-m", res.modelUsed)

        // Public cleartext HTTP baseUrl must be rejected before making a request
        var rejectedMessage: String? = null
        try {
            openAiClient.buildEndpoint("http://api.openai.com/v1", "chat/completions")
        } catch (e: IllegalArgumentException) {
            rejectedMessage = e.message
        }
        assertTrue(rejectedMessage?.contains("HTTPS") == true)

        // Local & private LAN HTTP endpoints are permitted for local Ollama / vLLM servers
        assertEquals(
            "http://127.0.0.1:11434/v1/chat/completions",
            openAiClient.buildEndpoint("http://127.0.0.1:11434/v1/", "chat/completions")
        )
        assertEquals(
            "http://192.168.1.20:8000/v1/models",
            openAiClient.buildEndpoint("http://192.168.1.20:8000/v1", "models")
        )
    }

    @Test
    fun classificationParser_strictJsonBlankGuardAndGracefulFallback() {
        val categories = listOf("科技与 AI", "前沿科学", "政治与国际", "经济与商业", "人文与社会", "综合媒体", "其他")

        // Strict JSON
        val strict = """{"category": "前沿科学", "reason": "Nature 期刊科学论文"}"""
        assertEquals("前沿科学", ClassificationParser.parseCategoryName(strict, categories))

        // Markdown fenced JSON
        val fenced = "```json\n{\"category\": \"综合媒体\", \"reason\": \"跨多领域综合报道\"}\n```"
        assertEquals("综合媒体", ClassificationParser.parseCategoryName(fenced, categories))

        // Blank category must return null, NEVER match the first category via containment!
        assertNull(ClassificationParser.parseCategoryName("""{"category": ""}""", categories))
        assertNull(ClassificationParser.parseCategoryName("""{"category": "   "}""", categories))
        assertNull(ClassificationParser.parseCategoryName("""{"category": null}""", categories))

        // Malformed / hallucinated category falls back cleanly to null
        assertNull(ClassificationParser.parseCategoryName("not valid json at all", categories))
        assertNull(ClassificationParser.parseCategoryName("""{"category": "不存在的分类"}""", categories))
    }

    @Test
    fun streamingParagraphParser_supportsCaseInsensitiveAndSpacedMarkers() {
        val raw = "[[ p 0 ]] 第一段内容。\n\n[[P1]] 第二段内容。\n\n[[p2]] 第三段内容。"
        val map = StreamingParagraphParser.parse(raw, expectedCount = 3)
        assertEquals(3, map.size)
        assertEquals("第一段内容。", map[0])
        assertEquals("第二段内容。", map[1])
        assertEquals("第三段内容。", map[2])
    }

    @Test
    fun titleBatchParser_parsesArrayItemsAndMapFormatsSafely() {
        val arrJson = """[{"id": 10, "translated": "量子计算进展"}, {"id": "11", "title": "全球能源格局"}, null]"""
        val parsedArr = TitleBatchParser.parse(arrJson)
        assertEquals("量子计算进展", parsedArr[10L])
        assertEquals("全球能源格局", parsedArr[11L])

        val itemsJson = """{"items": [{"id": 20, "translated": "端侧推理加速"}]}"""
        assertEquals("端侧推理加速", TitleBatchParser.parse(itemsJson)[20L])

        val mapJson = """{"30": "深海碳汇观测", "bad": "ignored"}"""
        val parsedMap = TitleBatchParser.parse(mapJson)
        assertEquals(1, parsedMap.size)
        assertEquals("深海碳汇观测", parsedMap[30L])
    }

    @Test
    fun openAiClient_handlesHttpErrorGracefullyAndListsModels() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"data":[{"id":"gemini-2.5-flash"},{"id":"deepseek-chat"}]}""")
        )
        val models = openAiClient.listModels(server.url("/v1").toString(), "test-key")
        assertEquals(listOf("deepseek-chat", "gemini-2.5-flash"), models)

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
    fun languageDetector_distinguishesChineseJapaneseKoreanAndEnglish() {
        assertTrue(LanguageDetector.isPrimarilyChinese("深度求索发布新一代推理模型"))
        assertFalse(LanguageDetector.isPrimarilyChinese("European Central Bank Holds Rates Steady Amid Cooling Inflation"))
        // Japanese containing many Kanji + Hiragana/Katakana must NOT be mistaken for Chinese
        assertFalse(LanguageDetector.isPrimarilyChinese("日本銀行が金融政策決定会合で利上げを決定"))
        assertFalse(LanguageDetector.isPrimarilyChinese("AIモデルとテクノロジーの最新動向"))
        // Korean Hangul (even mixed with Hanja) must NOT be mistaken for Chinese
        assertFalse(LanguageDetector.isPrimarilyChinese("삼성전자 차세대 반도체 공정 발표"))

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
