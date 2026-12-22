package org.sumidoku.android.core.network.translation

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationRequestBodiesTest {
    private val segments = listOf(TranslationSegment(1, "こんにちは"))

    private fun body(
        format: ProviderFormat,
        effort: TranslationReasoningEffort = TranslationReasoningEffort.Auto,
        prompt: String = "system prompt",
    ): JsonObject {
        val provider = OpenAiProviderConfig(
            baseUrl = "https://api.example.com",
            apiKey = "test-key",
            model = "test-model",
            format = format,
            reasoningEffort = effort,
        )
        return Json.parseToJsonElement(TranslationRequestBody.build(provider, prompt, segments)).jsonObject
    }

    @Test
    fun `chat completions sends reasoning effort only when requested`() {
        assertFalse(body(ProviderFormat.OpenAICompatible).containsKey("reasoning_effort"))
        assertEquals(
            "low",
            body(ProviderFormat.OpenAICompatible, TranslationReasoningEffort.Low)
                .getValue("reasoning_effort").jsonPrimitive.content,
        )
        assertEquals(
            "medium",
            body(ProviderFormat.OpenAICompatible, TranslationReasoningEffort.Medium)
                .getValue("reasoning_effort").jsonPrimitive.content,
        )
        assertEquals(
            "high",
            body(ProviderFormat.OpenAICompatible, TranslationReasoningEffort.High)
                .getValue("reasoning_effort").jsonPrimitive.content,
        )
    }

    @Test
    fun `responses protocol nests reasoning effort`() {
        assertFalse(body(ProviderFormat.OpenAIResponses).containsKey("reasoning"))
        val reasoning = body(ProviderFormat.OpenAIResponses, TranslationReasoningEffort.High)
            .getValue("reasoning").jsonObject
        assertEquals("high", reasoning.getValue("effort").jsonPrimitive.content)
    }

    @Test
    fun `gemini protocol maps effort to thinking budget`() {
        assertFalse(body(ProviderFormat.Gemini).containsKey("generationConfig"))
        fun budget(effort: TranslationReasoningEffort): Int =
            body(ProviderFormat.Gemini, effort)
                .getValue("generationConfig").jsonObject
                .getValue("thinkingConfig").jsonObject
                .getValue("thinkingBudget").jsonPrimitive.int
        assertEquals(1024, budget(TranslationReasoningEffort.Low))
        assertEquals(8192, budget(TranslationReasoningEffort.Medium))
        assertEquals(24576, budget(TranslationReasoningEffort.High))
    }

    @Test
    fun `custom prompt is trimmed and appended without breaking the json contract`() {
        val prompt = TranslationPrompt.systemPrompt(
            "ja", "zh-CN", listOf("Title: A"), customPrompt = "  Keep honorifics  ",
        )
        assertTrue(prompt.contains("Return only a JSON object"))
        assertTrue(prompt.contains("Title: A"))
        assertTrue(prompt.contains("Keep honorifics"))
        assertFalse(prompt.contains("  Keep honorifics  "))
        assertEquals(
            prompt,
            TranslationPrompt.systemPrompt("ja", "zh-CN", listOf("Title: A"), customPrompt = "Keep honorifics"),
        )
    }

    @Test
    fun `blank custom prompt leaves the default prompt untouched`() {
        val default = TranslationPrompt.systemPrompt("ja", "zh-CN")
        assertEquals(default, TranslationPrompt.systemPrompt("ja", "zh-CN", customPrompt = "   \n "))
    }

    @Test
    fun `custom prompt is bounded to the maximum length`() {
        val max = TranslationPrompt.MAX_CUSTOM_PROMPT_LENGTH
        val prompt = TranslationPrompt.systemPrompt("ja", "zh-CN", customPrompt = "x".repeat(max + 50))
        assertTrue(prompt.contains("x".repeat(max)))
        assertFalse(prompt.contains("x".repeat(max + 1)))
    }

    @Test
    fun `local http translation endpoints are accepted`() {
        assertEquals(
            "http://127.0.0.1:11434",
            normalizeTranslationBaseUrl("  http://127.0.0.1:11434/  "),
        )
        assertEquals(
            "http://localhost:8000/v1",
            normalizeTranslationBaseUrl("http://localhost:8000/v1"),
        )
        assertEquals(
            "http://192.168.1.20:8080",
            normalizeTranslationBaseUrl("http://192.168.1.20:8080"),
        )
        assertEquals(
            "https://api.example.com",
            normalizeTranslationBaseUrl("https://api.example.com/"),
        )
    }

    @Test
    fun `unsupported or malformed translation endpoints are rejected`() {
        listOf("", "localhost:8000", "ftp://localhost/resource", "file:///tmp/model").forEach { endpoint ->
            assertTrue(endpoint, runCatching { normalizeTranslationBaseUrl(endpoint) }.isFailure)
        }
    }

    @Test
    fun `three translation requests can overlap without a global concurrency limit`() {
        val simultaneousCalls = CountDownLatch(3)
        val executor = Executors.newFixedThreadPool(3)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            this.executor = executor
            createContext("/v1/chat/completions") { exchange ->
                exchange.requestBody.use { it.readBytes() }
                simultaneousCalls.countDown()
                val overlapped = simultaneousCalls.await(5, TimeUnit.SECONDS)
                val payload = if (overlapped) {
                    """{"choices":[{"message":{"role":"assistant","content":"{\"translations\":[{\"id\":1,\"text\":\"你好\"}]}"}}]}"""
                } else {
                    """{"error":"requests were serialized"}"""
                }
                val bytes = payload.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
                exchange.sendResponseHeaders(if (overlapped) 200 else 503, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        }
        try {
            server.start()
            val client = TranslationProviderClient()
            val provider = OpenAiProviderConfig(
                baseUrl = "http://127.0.0.1:${server.address.port}",
                apiKey = "local-key",
                model = "local-model",
            )
            val results = runBlocking {
                List(3) {
                    async { client.translate(provider, segments, TranslationPrompt.systemPrompt("ja", "zh-CN")) }
                }.awaitAll()
            }
            assertEquals(3, results.size)
            results.forEach { assertEquals(listOf(TranslatedSegment(1, "你好")), it) }
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }
}
