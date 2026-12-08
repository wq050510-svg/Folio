package com.personal.folio.data.ai

import com.personal.folio.data.network.HttpClientSource
import com.personal.folio.data.network.MAX_AI_JSON_RESPONSE_BYTES
import com.personal.folio.data.network.UrlSafetyValidator
import com.personal.folio.data.network.executeCancellable
import com.personal.folio.data.network.readBoundedString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton

@Serializable
data class ChatMessageDto(
    val role: String,
    val content: String
)

@Serializable
data class StreamOptionsDto(
    @SerialName("include_usage") val includeUsage: Boolean = true
)

@Serializable
data class ChatCompletionRequestDto(
    val model: String,
    val messages: List<ChatMessageDto>,
    val temperature: Double = 0.3,
    val stream: Boolean = false,
    @SerialName("stream_options") val streamOptions: StreamOptionsDto? = null
)

data class AiCompletionResult(
    val content: String,
    val promptTokens: Int,
    val completionTokens: Int,
    val modelUsed: String
)

sealed class SseStreamEvent {
    data class Delta(val textChunk: String, val accumulated: String) : SseStreamEvent()
    data class Completed(
        val fullText: String,
        val promptTokens: Int,
        val completionTokens: Int,
        val modelUsed: String
    ) : SseStreamEvent()
}

@Singleton
class OpenAiClient @Inject constructor(
    private val networkClientProvider: HttpClientSource,
    private val json: Json
) {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun buildEndpoint(baseUrl: String, path: String): String {
        UrlSafetyValidator.requireSafeAiBaseUrl(baseUrl)
        val cleanBase = baseUrl.trim().trimEnd('/')
        val cleanPath = path.trimStart('/')
        return "$cleanBase/$cleanPath"
    }

    suspend fun chatCompletion(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double = 0.2,
        clientOverride: OkHttpClient? = null
    ): AiCompletionResult = withContext(Dispatchers.IO) {
        if (clientOverride == null) {
            networkClientProvider.awaitInitialized()
        }
        val client = clientOverride ?: networkClientProvider.getAiClient()
        val url = buildEndpoint(baseUrl, "chat/completions")
        val payload = ChatCompletionRequestDto(
            model = modelId,
            messages = listOf(
                ChatMessageDto("system", systemPrompt),
                ChatMessageDto("user", userPrompt)
            ),
            temperature = temperature,
            stream = false
        )
        val bodyStr = json.encodeToString(payload)
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .header("Content-Type", "application/json")
            .post(bodyStr.toRequestBody(jsonMediaType))
            .build()

        client.executeCancellable(request) { response ->
            val respBody = response.body?.readBoundedString(MAX_AI_JSON_RESPONSE_BYTES).orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("AI 接口错误 (HTTP ${response.code}): ${extractErrorMessage(respBody)}")
            }
            val root = runCatching { json.parseToJsonElement(respBody) as? JsonObject }.getOrNull()
                ?: throw IllegalStateException("AI 响应格式错误：返回内容非有效 JSON 对象")

            val errEl = root["error"]
            if (errEl != null && errEl !is JsonNull) {
                throw IllegalStateException("AI 接口返回错误: ${extractErrorFromElement(errEl) ?: respBody.take(180)}")
            }

            val choices = root["choices"] as? JsonArray
            val firstChoice = choices?.firstOrNull() as? JsonObject
            val messageObj = firstChoice?.get("message") as? JsonObject
            val content = (messageObj?.get("content") as? JsonPrimitive)?.contentOrNull.orEmpty()

            val usageObj = root["usage"] as? JsonObject
            val promptTokens = (usageObj?.get("prompt_tokens") as? JsonPrimitive)?.intOrNull
                ?: estimateTokens(systemPrompt + userPrompt)
            val completionTokens = (usageObj?.get("completion_tokens") as? JsonPrimitive)?.intOrNull
                ?: estimateTokens(content)
            val returnedModel = (root["model"] as? JsonPrimitive)?.contentOrNull ?: modelId

            AiCompletionResult(
                content = content,
                promptTokens = promptTokens,
                completionTokens = completionTokens,
                modelUsed = returnedModel
            )
        }
    }

    fun streamChatCompletion(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double = 0.3,
        clientOverride: OkHttpClient? = null
    ): Flow<SseStreamEvent> = flow {
        if (clientOverride == null) {
            networkClientProvider.awaitInitialized()
        }
        val client = clientOverride ?: networkClientProvider.getAiClient()
        val url = buildEndpoint(baseUrl, "chat/completions")
        val payload = ChatCompletionRequestDto(
            model = modelId,
            messages = listOf(
                ChatMessageDto("system", systemPrompt),
                ChatMessageDto("user", userPrompt)
            ),
            temperature = temperature,
            stream = true,
            streamOptions = StreamOptionsDto(includeUsage = true)
        )
        val bodyStr = json.encodeToString(payload)
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(bodyStr.toRequestBody(jsonMediaType))
            .build()

        client.executeCancellable(request) { response ->
            if (!response.isSuccessful) {
                val errBody = response.body?.readBoundedString(MAX_AI_JSON_RESPONSE_BYTES).orEmpty()
                throw IllegalStateException("AI 流式请求错误 (HTTP ${response.code}): ${extractErrorMessage(errBody)}")
            }
            val contentType = response.header("Content-Type").orEmpty().lowercase()
            val body = response.body ?: throw IllegalStateException("AI 响应流为空")

            // Graceful fallback if an OpenAI-compatible server returns non-SSE JSON despite stream=true
            if (contentType.contains("application/json") && !contentType.contains("event-stream")) {
                val fullJson = body.readBoundedString(MAX_AI_JSON_RESPONSE_BYTES)
                val root = runCatching { json.parseToJsonElement(fullJson) as? JsonObject }.getOrNull()
                    ?: throw IllegalStateException("AI 响应格式错误：返回内容非有效 JSON 对象")
                val errEl = root["error"]
                if (errEl != null && errEl !is JsonNull) {
                    throw IllegalStateException("AI 流式接口错误: ${extractErrorFromElement(errEl) ?: fullJson.take(180)}")
                }
                val text = ((root["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)
                    ?.let { it["message"] as? JsonObject }
                    ?.let { (it["content"] as? JsonPrimitive)?.contentOrNull }
                    .orEmpty()
                if (text.isBlank()) {
                    throw IllegalStateException("AI 未返回有效内容")
                }
                val usage = root["usage"] as? JsonObject
                val pTok = (usage?.get("prompt_tokens") as? JsonPrimitive)?.intOrNull
                    ?: estimateTokens(systemPrompt + userPrompt)
                val cTok = (usage?.get("completion_tokens") as? JsonPrimitive)?.intOrNull
                    ?: estimateTokens(text)
                val resolvedModel = (root["model"] as? JsonPrimitive)?.contentOrNull ?: modelId
                emit(SseStreamEvent.Delta(text, text))
                emit(SseStreamEvent.Completed(text, pTok, cTok, resolvedModel))
                return@executeCancellable
            }

            val source = body.source()
            val accumulated = StringBuilder()
            var promptTokens: Int? = null
            var completionTokens: Int? = null
            var resolvedModel = modelId

            while (!source.exhausted()) {
                currentCoroutineContext().ensureActive()
                val line = source.readUtf8Line() ?: break
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith(":")) continue
                if (!trimmed.startsWith("data:")) continue

                val data = trimmed.removePrefix("data:").trim()
                if (data == "[DONE]") break

                val parsedObj = runCatching { json.parseToJsonElement(data) as? JsonObject }.getOrNull() ?: continue

                val errEl = parsedObj["error"]
                if (errEl != null && errEl !is JsonNull) {
                    throw IllegalStateException("AI 流式接口错误: ${extractErrorFromElement(errEl) ?: data.take(180)}")
                }

                (parsedObj["model"] as? JsonPrimitive)?.contentOrNull?.let { resolvedModel = it }

                (parsedObj["usage"] as? JsonObject)?.let { usage ->
                    (usage["prompt_tokens"] as? JsonPrimitive)?.intOrNull?.let { promptTokens = it }
                    (usage["completion_tokens"] as? JsonPrimitive)?.intOrNull?.let { completionTokens = it }
                }

                val deltaText = ((parsedObj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject)
                    ?.let { it["delta"] as? JsonObject }
                    ?.let { (it["content"] as? JsonPrimitive)?.contentOrNull }

                if (!deltaText.isNullOrEmpty()) {
                    if (accumulated.length + deltaText.length > MAX_AI_JSON_RESPONSE_BYTES) {
                        throw IllegalStateException("AI 流式输出超出最大长度限制")
                    }
                    accumulated.append(deltaText)
                    emit(SseStreamEvent.Delta(deltaText, accumulated.toString()))
                }
            }

            currentCoroutineContext().ensureActive()
            val finalText = accumulated.toString()
            if (finalText.isBlank()) {
                throw IllegalStateException("AI 流式响应未返回有效内容，请检查模型配置或重试")
            }
            emit(
                SseStreamEvent.Completed(
                    fullText = finalText,
                    promptTokens = promptTokens ?: estimateTokens(systemPrompt + userPrompt),
                    completionTokens = completionTokens ?: estimateTokens(finalText),
                    modelUsed = resolvedModel
                )
            )
        }
    }.flowOn(Dispatchers.IO)

    suspend fun listModels(
        baseUrl: String,
        apiKey: String,
        clientOverride: OkHttpClient? = null
    ): List<String> = withContext(Dispatchers.IO) {
        if (clientOverride == null) {
            networkClientProvider.awaitInitialized()
        }
        val client = clientOverride ?: networkClientProvider.getAiClient()
        val url = buildEndpoint(baseUrl, "models")
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .get()
            .build()

        client.executeCancellable(request) { response ->
            val body = response.body?.readBoundedString(MAX_AI_JSON_RESPONSE_BYTES).orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("拉取模型列表失败 (HTTP ${response.code}): ${extractErrorMessage(body)}")
            }
            val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
                ?: return@executeCancellable emptyList()
            val dataArray = root["data"] as? JsonArray ?: return@executeCancellable emptyList()
            dataArray.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull null
                (obj["id"] as? JsonPrimitive)?.contentOrNull?.trim()?.ifBlank { null }
            }.distinct().sorted()
        }
    }

    suspend fun testConnection(
        baseUrl: String,
        apiKey: String,
        modelId: String,
        clientOverride: OkHttpClient? = null
    ): String {
        val result = chatCompletion(
            baseUrl = baseUrl,
            apiKey = apiKey,
            modelId = modelId,
            systemPrompt = "Reply with OK.",
            userPrompt = "Ping",
            temperature = 0.0,
            clientOverride = clientOverride
        )
        return "连接成功 (${result.modelUsed}) · 响应: ${result.content.trim().take(24)}"
    }

    fun estimateTokens(text: String): Int {
        if (text.isBlank()) return 0
        var cjk = 0
        var other = 0
        for (ch in text) {
            if (ch.code in 0x4E00..0x9FFF) cjk++ else other++
        }
        return (cjk + (other / 4) + 1).coerceAtLeast(1)
    }

    private fun extractErrorFromElement(element: JsonElement): String? {
        return when (element) {
            is JsonObject -> {
                (element["message"] as? JsonPrimitive)?.contentOrNull
                    ?: (element["error"] as? JsonPrimitive)?.contentOrNull
                    ?: (element["type"] as? JsonPrimitive)?.contentOrNull
            }
            is JsonPrimitive -> element.contentOrNull
            else -> null
        }?.trim()?.ifBlank { null }
    }

    private fun extractErrorMessage(body: String): String {
        if (body.isBlank()) return "空响应"
        return runCatching {
            val root = json.parseToJsonElement(body) as? JsonObject
            val fromError = root?.get("error")?.let { extractErrorFromElement(it) }
            fromError
                ?: (root?.get("message") as? JsonPrimitive)?.contentOrNull
                ?: body.take(180)
        }.getOrElse { body.take(180) }
    }
}
