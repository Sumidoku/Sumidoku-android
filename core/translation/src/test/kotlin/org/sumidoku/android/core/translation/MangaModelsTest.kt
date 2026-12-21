package org.sumidoku.android.core.translation

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.sumidoku.android.core.network.translation.TranslationReasoningEffort
import org.sumidoku.android.core.translation.model.PageTranslationKey
import org.sumidoku.android.core.translation.model.TranslationPreferences
import org.sumidoku.android.core.translation.model.modelSignature
import org.sumidoku.android.core.translation.model.providerSignature

class MangaModelsTest {
    private fun key(
        profileId: Long = 1,
        chapterId: Long = 2,
        pageIndex: Long = 3,
        cacheRevision: String = "4",
        model: String = "models",
        provider: String = "provider",
        rightToLeft: Boolean = true,
    ) = PageTranslationKey(profileId, chapterId, pageIndex, cacheRevision, model, provider, rightToLeft)

    @Test
    fun `cache key contains source and translation identities`() {
        assertEquals(key().cacheKey(), key().cacheKey())
        assertNotEquals(key().cacheKey(), key(profileId = 9).cacheKey())
        assertNotEquals(key().cacheKey(), key(chapterId = 9).cacheKey())
        assertNotEquals(key().cacheKey(), key(pageIndex = 9).cacheKey())
        assertNotEquals(key().cacheKey(), key(cacheRevision = "9").cacheKey())
        assertNotEquals(key().cacheKey(), key(model = "other").cacheKey())
        assertNotEquals(key().cacheKey(), key(provider = "other").cacheKey())
        assertNotEquals(key().cacheKey(), key(rightToLeft = false).cacheKey())
    }

    @Test
    fun `model and language changes invalidate cached results`() {
        assertNotEquals(modelSignature("a", "b"), modelSignature("changed", "b"))
        assertNotEquals(modelSignature("a", "b"), modelSignature("a", "changed"))
        assertNotEquals(modelSignature("a", "b", 1), modelSignature("a", "b", 2))
        assertNotEquals(
            providerSignature("p", "m", "ja", "zh-CN"),
            providerSignature("p", "m", "ja", "zh-TW"),
        )
        assertNotEquals(
            providerSignature("p", "m", "ja", "zh-CN", baseUrl = "https://a.example"),
            providerSignature("p", "m", "ja", "zh-CN", baseUrl = "https://b.example"),
        )
        assertNotEquals(
            providerSignature("p", "m", "ja", "zh-CN", format = "chat"),
            providerSignature("p", "m", "ja", "zh-CN", format = "responses"),
        )
        assertNotEquals(
            providerSignature("p", "m", "ja", "zh-CN", contextSignature = "Title: A"),
            providerSignature("p", "m", "ja", "zh-CN", contextSignature = "Title: B"),
        )
    }

    @Test
    fun `stage five options extend the provider signature only when changed`() {
        val base = providerSignature("p", "m", "ja", "zh-CN")
        assertEquals(
            base,
            providerSignature("p", "m", "ja", "zh-CN", customPrompt = "  ", reasoningEffort = TranslationReasoningEffort.Auto),
        )
        val custom = providerSignature("p", "m", "ja", "zh-CN", customPrompt = "Keep honorifics")
        val trimmed = providerSignature("p", "m", "ja", "zh-CN", customPrompt = "  Keep honorifics  ")
        assertEquals(custom, trimmed)
        assertNotEquals(base, custom)
        assertNotEquals(
            providerSignature("p", "m", "ja", "zh-CN", customPrompt = "A"),
            providerSignature("p", "m", "ja", "zh-CN", customPrompt = "B"),
        )
        val low = providerSignature("p", "m", "ja", "zh-CN", reasoningEffort = TranslationReasoningEffort.Low)
        val high = providerSignature("p", "m", "ja", "zh-CN", reasoningEffort = TranslationReasoningEffort.High)
        assertNotEquals(base, low)
        assertNotEquals(low, high)
    }

    @Test
    fun `legacy preferences json keeps neutral stage five defaults`() {
        val legacy = "{\"enabled\":true,\"autoTranslate\":false,\"providerId\":\"p\"," +
            "\"sourceLanguage\":\"ja\",\"targetLanguage\":\"zh-CN\"}"
        val decoded = Json { ignoreUnknownKeys = true }.decodeFromString<TranslationPreferences>(legacy)
        assertEquals("", decoded.customPrompt)
        assertEquals(TranslationReasoningEffort.Auto, decoded.reasoningEffort)
    }
}
