package org.sumidoku.android.core.network.translation

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThinkingRequestTest {
    private val segments = listOf(TranslationSegment(1, "test"))

    private fun body(
        format: ProviderFormat,
        enable: Boolean?,
        length: ThinkingLength,
        capability: ModelThinkingCapability = ModelThinkingCapability(),
        rejected: Set<String> = emptySet(),
    ): JsonObject = Json.parseToJsonElement(
        TranslationRequestBody.build(
            OpenAiProviderConfig(
                "https://api.example.com", "key", "model", format,
                enableThinking = enable, thinkingLength = length, thinkingCapability = capability,
            ),
            "system", segments, rejected,
        ),
    ).jsonObject

    @Test
    fun `independent provider settings can disable thinking on every protocol`() {
        val chat = body(ProviderFormat.OpenAICompatible, false, ThinkingLength.AUTO)
        assertFalse(chat.getValue("enable_thinking").jsonPrimitive.boolean)
        assertFalse(chat.containsKey("reasoning_effort"))
        assertEquals(
            "none",
            body(ProviderFormat.OpenAIResponses, false, ThinkingLength.AUTO)
                .getValue("reasoning").jsonObject.getValue("effort").jsonPrimitive.content,
        )
        assertEquals(
            0,
            body(ProviderFormat.Gemini, false, ThinkingLength.AUTO)
                .getValue("generationConfig").jsonObject.getValue("thinkingConfig").jsonObject
                .getValue("thinkingBudget").jsonPrimitive.int,
        )
    }

    @Test
    fun `extended tiers and directory capabilities are honoured`() {
        val capability = ModelThinkingCapability(reasoning = true, efforts = listOf("high", "max"))
        assertEquals(
            "max",
            body(ProviderFormat.OpenAIResponses, true, ThinkingLength.MAX, capability)
                .getValue("reasoning").jsonObject.getValue("effort").jsonPrimitive.content,
        )
        val filtered = body(ProviderFormat.OpenAIResponses, true, ThinkingLength.XHIGH, capability)
        assertFalse(filtered.containsKey("reasoning"))
        assertTrue(
            ThinkingCapability.supportedLengths(ProviderFormat.OpenAIResponses, capability)
                .contains(ThinkingLength.MAX),
        )
    }

    @Test
    fun `a rejected responses effort is omitted on the fallback request`() {
        val original = body(ProviderFormat.OpenAIResponses, false, ThinkingLength.AUTO)
        assertEquals("none", original.getValue("reasoning").jsonObject.getValue("effort").jsonPrimitive.content)
        val fallback = body(
            ProviderFormat.OpenAIResponses, false, ThinkingLength.AUTO, rejected = setOf("none"),
        )
        assertFalse(fallback.containsKey("reasoning"))
        assertTrue(ThinkingCapability.alwaysThinks(
            ProviderFormat.OpenAIResponses, ModelThinkingCapability(), setOf("none"),
        ))
    }

    @Test
    fun `provider rejection envelope reveals the unsupported effort`() {
        val body = """{"error":{"message":"reasoning effort value 'none' is not supported for this model"}}"""
        assertEquals("none", TranslationProviderClient.unsupportedReasoningEffort(body))
    }
}
