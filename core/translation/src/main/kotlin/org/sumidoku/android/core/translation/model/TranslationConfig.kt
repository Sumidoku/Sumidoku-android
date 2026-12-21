package org.sumidoku.android.core.translation.model

import kotlinx.serialization.Serializable
import org.sumidoku.android.core.network.translation.ModelThinkingCapability
import org.sumidoku.android.core.network.translation.ProviderFormat
import org.sumidoku.android.core.network.translation.TranslationReasoningEffort

/** One user-owned OpenAI-compatible text translation endpoint. The key is encrypted before storage. */
@Serializable
data class TranslationProvider(
    val id: String,
    val displayName: String,
    val format: ProviderFormat = ProviderFormat.OpenAICompatible,
    val baseUrl: String,
    val apiKey: String,
    val model: String,
    /** Null fields retain the legacy global reasoning preference until this provider is edited. */
    val enableThinking: Boolean? = null,
    val thinkingLength: String? = null,
    val thinkingCapability: ModelThinkingCapability = ModelThinkingCapability(),
)

@Serializable
data class TranslationProfileOverride(
    val providerId: String? = null,
    val sourceLanguage: String? = null,
    val targetLanguage: String? = null,
    val includeMetadata: Boolean? = null,
    val customPrompt: String? = null,
    val reasoningEffort: TranslationReasoningEffort? = null,
)

@Serializable
data class TranslationPreferences(
    val enabled: Boolean = false,
    val autoTranslate: Boolean = false,
    val providerId: String? = null,
    val detectorModelId: String? = null,
    val recognizerModelId: String? = null,
    val sourceLanguage: String = "ja",
    val targetLanguage: String = "zh-CN",
    val includeMetadata: Boolean = false,
    /** Optional extra instructions appended to the built-in prompt; empty keeps the default prompt. */
    val customPrompt: String = "",
    /** Reasoning depth forwarded to reasoning-capable models; Auto sends no reasoning parameter. */
    val reasoningEffort: TranslationReasoningEffort = TranslationReasoningEffort.Auto,
    /** Sparse per-server overrides; absent fields inherit this object's global defaults. */
    val profileOverrides: Map<String, TranslationProfileOverride> = emptyMap(),
)

fun TranslationPreferences.forProfile(profileId: Long?): TranslationPreferences {
    val override = profileId?.let { profileOverrides[it.toString()] } ?: return this
    return copy(
        providerId = override.providerId ?: providerId,
        sourceLanguage = override.sourceLanguage ?: sourceLanguage,
        targetLanguage = override.targetLanguage ?: targetLanguage,
        includeMetadata = override.includeMetadata ?: includeMetadata,
        customPrompt = override.customPrompt ?: customPrompt,
        reasoningEffort = override.reasoningEffort ?: reasoningEffort,
    )
}

@Serializable
data class ModelFile(
    val fileName: String,
    val url: String,
    val sha256: String,
    val bytes: Long,
)

@Serializable
data class MangaModelInfo(
    val id: String,
    val name: String,
    val version: Int,
    val license: String,
    /** "detection" or "ocr". */
    val capability: String,
    /** "detector" or "recognizer". */
    val role: String,
    /** Selects the runtime adapter independently of the model's storage ID. */
    val engine: MangaModelEngine,
    val engineVersion: Int = 1,
    val languageCodes: List<String> = emptyList(),
    val comment: String? = null,
    val files: List<ModelFile>,
)

enum class ModelStatus { NotDownloaded, Downloading, Ready, Failed }
