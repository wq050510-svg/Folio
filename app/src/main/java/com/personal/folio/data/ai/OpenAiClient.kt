package com.personal.folio.data.ai

import com.personal.folio.data.network.HttpClientSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

        client.newCall(request).execute().use { response ->
            val respBody = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("AI 接口错误 (HTTP ${response.code}): ${extractErrorMessage(respBody)}")
            }
            val root = json.parseToJsonElement(respBody).jsonObject
            val choices = root["choices"]?.jsonArray
            val content = choices?.firstOrNull()?.jsonObject
                ?.get("message")?.jsonObject
                ?.get("content")?.jsonPrimitive?.contentOrNull
                .orEmpty()
            val usageObj = root["usage"]?.jsonObject
            val promptTokens = usageObj?.get("prompt_tokens")?.jsonPrimitive?.intOrNull
                ?: estimateTokens(systemPrompt + userPrompt)
            val completionTokens = usageObj?.get("completion_tokens")?.jsonPrimitive?.intOrNull
                ?: estimateTokens(content)
            val returnedModel = root["model"]?.jsonPrimitive?.contentOrNull ?: modelId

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

        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                val errBody = response.body?.string().orEmpty()
                throw IllegalStateException("AI 流式请求错误 (HTTP ${response.code}): ${extractErrorMessage(errBody)}")
            }
            val contentType = response.header("Content-Type").orEmpty().lowercase()
            val source = response.body?.source() ?: throw IllegalStateException("AI 响应流为空")

            // Graceful fallback if an OpenAI-compatible server returns non-SSE JSON despite stream=true
            if (contentType.contains("application/json") && !contentType.contains("event-stream")) {
                val fullJson = source.readUtf8()
                val root = json.parseToJsonElement(fullJson).jsonObject
                val text = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("message")?.jsonObject
                    ?.get("content")?.jsonPrimitive?.contentOrNull.orEmpty()
                val usage = root["usage"]?.jsonObject
                val pTok = usage?.get("prompt_tokens")?.jsonPrimitive?.intOrNull
                    ?: estimateTokens(systemPrompt + userPrompt)
                val cTok = usage?.get("completion_tokens")?.jsonPrimitive?.intOrNull
                    ?: estimateTokens(text)
                emit(SseStreamEvent.Delta(text, text))
                emit(SseStreamEvent.Completed(text, pTok, cTok, modelId))
                return@use
            }

            val accumulated = StringBuilder()
            var promptTokens: Int? = null
            var completionTokens: Int? = null
            var resolvedModel = modelId

            while (!source.exhausted()) {
                val line = source.readUtf8Line() ?: break
                val trimmed = line.trim()
                if (trimmed.isEmpty() || trimmed.startsWith(":")) continue
                if (!trimmed.startsWith("data:")) continue

                val data = trimmed.removePrefix("data:").trim()
                if (data == "[DONE]") break

                val parsedObj = runCatching { json.parseToJsonElement(data).jsonObject }.getOrNull() ?: continue
                parsedObj["model"]?.jsonPrimitive?.contentOrNull?.let { resolvedModel = it }

                parsedObj["usage"]?.takeIf { it is JsonObject }?.jsonObject?.let { usage ->
                    usage["prompt_tokens"]?.jsonPrimitive?.intOrNull?.let { promptTokens = it }
                    usage["completion_tokens"]?.jsonPrimitive?.intOrNull?.let { completionTokens = it }
                }

                val deltaText = parsedObj["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("delta")?.jsonObject
                    ?.get("content")?.jsonPrimitive?.contentOrNull

                if (!deltaText.isNullOrEmpty()) {
                    accumulated.append(deltaText)
                    emit(SseStreamEvent.Delta(deltaText, accumulated.toString()))
                }
            }

            val finalText = accumulated.toString()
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
        val client = clientOverride ?: networkClientProvider.getAiClient()
        val url = buildEndpoint(baseUrl, "models")
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${apiKey.trim()}")
            .get()
            .build()

        client.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("拉取模型列表失败 (HTTP ${response.code}): ${extractErrorMessage(body)}")
            }
            val root = json.parseToJsonElement(body).jsonObject
            val dataArray = root["data"]?.jsonArray ?: return@withContext emptyList()
            dataArray.mapNotNull { el ->
                el.jsonObject["id"]?.jsonPrimitive?.contentOrNull?.trim()?.ifBlank { null }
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

    private fun extractErrorMessage(body: String): String {
        if (body.isBlank()) return "空响应"
        return runCatching {
            val root = json.parseToJsonElement(body).jsonObject
            root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                ?: root["message"]?.jsonPrimitive?.contentOrNull
                ?: body.take(180)
        }.getOrElse { body.take(180) }
    }
}
