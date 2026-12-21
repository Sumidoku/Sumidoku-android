package org.sumidoku.android.core.network.translation

import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

enum class ProviderFormat { OpenAICompatible, OpenAIResponses, Gemini }

/** Legacy global reasoning preference; providers edited with independent thinking settings take priority. */
enum class TranslationReasoningEffort {
    Auto, Low, Medium, High;

    fun openAiEffort(): String? = when (this) {
        Auto -> null
        Low -> "low"
        Medium -> "medium"
        High -> "high"
    }

    fun geminiThinkingBudget(): Int? = when (this) {
        Auto -> null
        Low -> 1024
        Medium -> 8192
        High -> 24576
    }

    fun asThinkingLength(): ThinkingLength = when (this) {
        Auto -> ThinkingLength.AUTO
        Low -> ThinkingLength.LOW
        Medium -> ThinkingLength.MEDIUM
        High -> ThinkingLength.HIGH
    }
}

data class OpenAiProviderConfig(
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    val format: ProviderFormat = ProviderFormat.OpenAICompatible,
    val reasoningEffort: TranslationReasoningEffort = TranslationReasoningEffort.Auto,
    val enableThinking: Boolean? = null,
    val thinkingLength: ThinkingLength = ThinkingLength.AUTO,
    val thinkingCapability: ModelThinkingCapability = ModelThinkingCapability(),
)

class TranslationException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** User-owned endpoints may be local/LAN HTTP services; only HTTP(S) URLs are accepted. */
internal fun normalizeTranslationBaseUrl(baseUrl: String): String {
    val normalized = baseUrl.trim().trimEnd('/')
    val url = normalized.toHttpUrlOrNull()
    require(url != null && (url.scheme == "http" || url.scheme == "https")) {
        "翻译服务地址必须是有效的 HTTP 或 HTTPS URL"
    }
    return normalized
}

/** Independent BYOK client. Sumidoku credentials and mirror interceptors are deliberately absent. */
@Singleton
class TranslationProviderClient @Inject constructor() {
    private val json = Json { ignoreUnknownKeys = true }
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /** Limits simultaneous paid text requests across pages, prefetch, manual retries and fallback retries. */
    private val requestSlots = Semaphore(CLOUD_TRANSLATION_CONCURRENCY)

    suspend fun translate(
        provider: OpenAiProviderConfig,
        segments: List<TranslationSegment>,
        systemPrompt: String,
    ): List<TranslatedSegment> = withContext(Dispatchers.IO) {
        if (segments.isEmpty()) return@withContext emptyList()
        require(provider.apiKey.isNotBlank()) { "请先填写翻译服务 API Key" }
        val capabilityKey = ThinkingProviderKey(provider.baseUrl.trim(), provider.format, provider.model.trim())
        requestSlots.withPermit {
            try {
                executeTranslationOnce(
                    provider, segments, systemPrompt,
                    ThinkingCapabilityRegistry.capability(capabilityKey).rejectedEfforts,
                )
            } catch (retry: RejectedReasoningEffort) {
                if (!ThinkingCapabilityRegistry.recordRejectedEffort(capabilityKey, retry.effort)) {
                    throw TranslationException("翻译服务拒绝了推理强度：${retry.effort}")
                }
                // Retry exactly once with the newly learned value omitted; never repeat the invalid request.
                executeTranslationOnce(
                    provider, segments, systemPrompt,
                    ThinkingCapabilityRegistry.capability(capabilityKey).rejectedEfforts,
                )
            }
        }
    }

    private fun executeTranslationOnce(
        provider: OpenAiProviderConfig,
        segments: List<TranslationSegment>,
        systemPrompt: String,
        rejectedEfforts: Set<String>,
    ): List<TranslatedSegment> {
        val body = TranslationRequestBody.build(provider, systemPrompt, segments, rejectedEfforts)
        val request = Request.Builder()
            .url(translationEndpoint(provider))
            .authorize(provider)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "application/json")
            .post(body.toRequestBody(JSON_MEDIA))
            .build()
        execute(request).use { response ->
            val text = response.body.string()
            if (!response.isSuccessful) {
                if (provider.format == ProviderFormat.OpenAIResponses && response.code == 400) {
                    unsupportedReasoningEffort(text)?.let { throw RejectedReasoningEffort(it) }
                }
                throw TranslationException("HTTP ${response.code}: ${text.take(200)}")
            }
            val content = extractContent(provider.format, text)
                ?: throw TranslationException("响应缺少译文内容")
            return try {
                TranslationResponseParser.parse(content, segments.map { it.id })
            } catch (error: Exception) {
                throw TranslationException(error.message ?: "译文响应格式错误", error)
            }
        }
    }

    suspend fun fetchModels(provider: OpenAiProviderConfig): List<String> = withContext(Dispatchers.IO) {
        require(provider.apiKey.isNotBlank()) { "请先填写翻译服务 API Key" }
        val request = Request.Builder()
            .url(modelsEndpoint(provider))
            .authorize(provider)
            .addHeader("Accept", "application/json")
            .get()
            .build()
        execute(request).use { response ->
            val text = response.body.string()
            if (!response.isSuccessful) throw TranslationException("HTTP ${response.code}: ${text.take(200)}")
            val root = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
                ?: throw TranslationException("响应不是有效的模型列表")
            val arrayName = if (provider.format == ProviderFormat.Gemini) "models" else "data"
            val data = root[arrayName] as? JsonArray
                ?: throw TranslationException("响应缺少 $arrayName 数组")
            return@withContext data.mapNotNull { item ->
                val obj = item as? JsonObject
                val field = if (provider.format == ProviderFormat.Gemini) "name" else "id"
                (obj?.get(field) as? JsonPrimitive)?.content?.trim()?.removePrefix("models/")
            }.filter { it.isNotEmpty() }.distinct().sorted()
        }
    }

    private fun extractContent(format: ProviderFormat, body: String): String? = runCatching {
        when (format) {
            ProviderFormat.OpenAICompatible ->
                json.decodeFromString<ChatResponse>(body).choices.firstOrNull()?.message?.content
            ProviderFormat.OpenAIResponses ->
                json.decodeFromString<ResponsesResponse>(body).output
                    ?.firstOrNull { it.type == "message" }
                    ?.content?.firstOrNull()?.text
            ProviderFormat.Gemini ->
                json.decodeFromString<GeminiResponse>(body).candidates
                    ?.firstOrNull()?.content?.parts?.firstOrNull()?.text
        }
    }.getOrNull()

    private fun translationEndpoint(provider: OpenAiProviderConfig): String = when (provider.format) {
        ProviderFormat.OpenAICompatible -> openAiEndpoint(provider.baseUrl, "chat/completions")
        ProviderFormat.OpenAIResponses -> openAiEndpoint(provider.baseUrl, "responses")
        ProviderFormat.Gemini -> {
            val base = normalizeTranslationBaseUrl(provider.baseUrl)
            val prefix = if (base.endsWith("/v1beta")) base else "$base/v1beta"
            "$prefix/models/${provider.model}:generateContent"
        }
    }

    private fun modelsEndpoint(provider: OpenAiProviderConfig): String = when (provider.format) {
        ProviderFormat.Gemini -> {
            val base = normalizeTranslationBaseUrl(provider.baseUrl)
            val prefix = if (base.endsWith("/v1beta")) base else "$base/v1beta"
            "$prefix/models"
        }
        else -> openAiEndpoint(provider.baseUrl, "models")
    }

    private fun openAiEndpoint(baseUrl: String, operation: String): String {
        val base = normalizeTranslationBaseUrl(baseUrl)
        return when {
            base.endsWith("/$operation") -> base
            base.endsWith("/v1") -> "$base/$operation"
            else -> "$base/v1/$operation"
        }
    }

    private fun Request.Builder.authorize(provider: OpenAiProviderConfig) = apply {
        if (provider.format == ProviderFormat.Gemini) {
            addHeader("x-goog-api-key", provider.apiKey)
        } else {
            addHeader("Authorization", "Bearer ${provider.apiKey}")
        }
    }

    private fun execute(request: Request): okhttp3.Response = try {
        client.newCall(request).execute()
    } catch (error: IOException) {
        throw TranslationException("网络请求失败：${error.message ?: "未知错误"}", error)
    }

    private class RejectedReasoningEffort(val effort: String) : Exception()

    companion object {
        private val JSON_MEDIA = "application/json".toMediaType()
        private const val CLOUD_TRANSLATION_CONCURRENCY = 2
        private val unsupportedEffortPattern = Regex(
            "reasoning(?:[._]|\\s+)effort\\s+value\\s+[\"']([^\"']+)[\"']\\s+is\\s+not\\s+supported",
            RegexOption.IGNORE_CASE,
        )

        internal fun unsupportedReasoningEffort(body: String): String? {
            val message = runCatching {
                val root = Json.parseToJsonElement(body).jsonObject
                root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.content
            }.getOrNull() ?: body
            return unsupportedEffortPattern.find(message)?.groupValues?.get(1)?.lowercase()
        }
    }
}

/** Builds protocol-specific bodies; internal for JVM wire-format and reasoning fallback tests. */
internal object TranslationRequestBody {
    private val json = Json { encodeDefaults = false }

    fun build(
        provider: OpenAiProviderConfig,
        systemPrompt: String,
        segments: List<TranslationSegment>,
        rejectedEfforts: Set<String> = emptySet(),
    ): String {
        val payload = TranslationPrompt.userPayload(segments)
        val legacyGlobal = provider.thinkingLength == ThinkingLength.AUTO &&
            provider.reasoningEffort != TranslationReasoningEffort.Auto && provider.enableThinking == null
        val enableThinking = provider.enableThinking ?: if (legacyGlobal) true else null
        val thinkingLength = if (legacyGlobal) provider.reasoningEffort.asThinkingLength() else provider.thinkingLength
        val capability = provider.thinkingCapability
        val supportedEfforts = capability.efforts.toSet().takeIf { it.isNotEmpty() }
        return when (provider.format) {
            ProviderFormat.OpenAICompatible -> json.encodeToString(
                ChatRequest(
                    model = provider.model,
                    messages = listOf(ChatMessage("system", systemPrompt), ChatMessage("user", payload)),
                    enableThinking = enableThinking.takeIf { capability.reasoning != false },
                    thinkingBudget = if (capability.reasoning != false && enableThinking == true) {
                        thinkingLength.openAiBudgetTokens()
                    } else null,
                    reasoningEffort = if (capability.reasoning != false && enableThinking != false) {
                        thinkingLength.openAiEffort()?.takeIf { supportedEfforts == null || it in supportedEfforts }
                    } else null,
                ),
            )
            ProviderFormat.OpenAIResponses -> {
                val requestedEffort = when {
                    capability.reasoning == false -> null
                    enableThinking == false -> "none"
                    enableThinking == true -> thinkingLength.openAiEffort()
                    else -> null
                }
                val reasoning = requestedEffort?.takeIf {
                    (supportedEfforts == null || it in supportedEfforts) && it !in rejectedEfforts
                }?.let(::ResponsesReasoning)
                json.encodeToString(
                    ResponsesRequest(provider.model, systemPrompt, payload, reasoning),
                )
            }
            ProviderFormat.Gemini -> {
                val thinkingBudget = when {
                    capability.reasoning == false -> null
                    enableThinking == false -> 0
                    enableThinking == true -> thinkingLength.geminiThinkingBudget()
                    else -> null
                }
                json.encodeToString(
                    GeminiRequest(
                        systemInstruction = GeminiContent(listOf(GeminiPart(systemPrompt))),
                        contents = listOf(GeminiContent(listOf(GeminiPart(payload)))),
                        generationConfig = thinkingBudget?.let {
                            GeminiGenerationConfig(GeminiThinkingConfig(it))
                        },
                    ),
                )
            }
        }
    }
}

@Serializable
private data class ChatRequest(
    val model: String,
    val messages: List<ChatMessage>,
    @SerialName("enable_thinking") val enableThinking: Boolean? = null,
    @SerialName("thinking_budget") val thinkingBudget: Int? = null,
    @SerialName("reasoning_effort") val reasoningEffort: String? = null,
)

@Serializable
private data class ChatMessage(val role: String, val content: String)

@Serializable
private data class ChatResponse(val choices: List<ChatChoice> = emptyList())

@Serializable
private data class ChatChoice(val message: ChatMessage)

@Serializable
private data class ResponsesRequest(
    val model: String,
    val instructions: String,
    val input: String,
    val reasoning: ResponsesReasoning? = null,
)

@Serializable
private data class ResponsesReasoning(val effort: String)

@Serializable
private data class ResponsesResponse(val output: List<ResponsesOutput>? = null)

@Serializable
private data class ResponsesOutput(val type: String? = null, val content: List<ResponsesContent>? = null)

@Serializable
private data class ResponsesContent(val text: String? = null)

@Serializable
private data class GeminiRequest(
    val systemInstruction: GeminiContent,
    val contents: List<GeminiContent>,
    val generationConfig: GeminiGenerationConfig? = null,
)

@Serializable
private data class GeminiGenerationConfig(val thinkingConfig: GeminiThinkingConfig? = null)

@Serializable
private data class GeminiThinkingConfig(val thinkingBudget: Int? = null)

@Serializable
private data class GeminiContent(val parts: List<GeminiPart>)

@Serializable
private data class GeminiPart(val text: String)

@Serializable
private data class GeminiResponse(val candidates: List<GeminiCandidate>? = null)

@Serializable
private data class GeminiCandidate(val content: GeminiContent? = null)
