package org.sumidoku.android.core.translation

import org.junit.Assert.assertEquals
import org.junit.Test
import org.sumidoku.android.core.network.translation.TranslationReasoningEffort
import org.sumidoku.android.core.translation.model.TranslationPreferences
import org.sumidoku.android.core.translation.model.TranslationProfileOverride
import org.sumidoku.android.core.translation.model.forProfile

class TranslationProfileOverrideTest {
    @Test
    fun `servers without overrides retain global defaults`() {
        val global = TranslationPreferences(providerId = "global", targetLanguage = "zh-CN")
        assertEquals(global, global.forProfile(null))
        assertEquals(global, global.forProfile(42))
    }

    @Test
    fun `sparse overrides only replace their own fields`() {
        val global = TranslationPreferences(
            providerId = "global", sourceLanguage = "ja", targetLanguage = "zh-CN",
            customPrompt = "global prompt", reasoningEffort = TranslationReasoningEffort.Low,
        )
        val overridden = global.copy(
            profileOverrides = mapOf(
                "7" to TranslationProfileOverride(
                    providerId = "server", targetLanguage = "en", includeMetadata = true,
                ),
            ),
        ).forProfile(7)
        assertEquals("server", overridden.providerId)
        assertEquals("ja", overridden.sourceLanguage)
        assertEquals("en", overridden.targetLanguage)
        assertEquals(true, overridden.includeMetadata)
        assertEquals("global prompt", overridden.customPrompt)
        assertEquals(TranslationReasoningEffort.Low, overridden.reasoningEffort)
    }

    @Test
    fun `removing an override restores every global field`() {
        val global = TranslationPreferences(providerId = "global", targetLanguage = "zh-TW")
        val overridden = global.copy(
            profileOverrides = mapOf("7" to TranslationProfileOverride(providerId = "other", targetLanguage = "en")),
        )
        val restored = overridden.copy(profileOverrides = overridden.profileOverrides - "7")
        assertEquals(global, restored.forProfile(7))
    }
}
