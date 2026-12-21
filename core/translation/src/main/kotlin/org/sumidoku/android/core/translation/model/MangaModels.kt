package org.sumidoku.android.core.translation.model

import kotlinx.serialization.Serializable
import org.sumidoku.android.core.network.translation.TranslationReasoningEffort

/** Portions adapted from KMReader Android, Copyright (c) 2026 kmworks, MIT License. */

enum class RegionLabel(val raw: Int) {
    Bubble(0),
    TextBubble(1),
    TextFree(2);

    companion object {
        fun fromRaw(raw: Int): RegionLabel? = entries.firstOrNull { it.raw == raw }
    }
}

/** A text box in original-page coordinates. Upscaling and display cropping do not change it. */
@Serializable
data class DetectedRegion(
    val index: Int,
    val label: RegionLabel,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val score: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
}

enum class TextOrientation { Horizontal, Vertical }

@Serializable
data class OcrBlock(
    val id: Int,
    val text: String,
    val orientation: TextOrientation,
    val region: DetectedRegion,
    val confidence: Float = 1f,
)

@Serializable
data class TranslatedBlock(val id: Int, val text: String)

@Serializable
data class PageTranslation(
    val blocks: List<OcrBlock>,
    val translations: List<TranslatedBlock>,
    val sourceLanguage: String,
    val targetLanguage: String,
    val modelSignature: String,
    val providerSignature: String,
    val createdAtMs: Long,
)

/**
 * Stable identity of a translated page. Display-only operations (Fit, double-page layout, wide-page
 * splitting and waifu2x) are deliberately absent: inference always uses the complete source page.
 */
data class PageTranslationKey(
    val profileId: Long,
    val chapterId: Long,
    val pageIndex: Long,
    val cacheRevision: String,
    val modelSignature: String,
    val providerSignature: String,
    val rightToLeft: Boolean = true,
) {
    fun cacheKey(): String = listOf(
        profileId.toString(), chapterId.toString(), pageIndex.toString(), cacheRevision,
        modelSignature, providerSignature, if (rightToLeft) "rtl" else "ltr",
    ).joinToString("|")
}

/** Changing either model or the inference implementation starts a fresh cache generation. */
fun modelSignature(
    detectorSha256: String,
    recognizerSha256: String,
    runtimeVersion: Int = 1,
): String {
    val base = listOf(detectorSha256, recognizerSha256, "sumidoku-android-1").joinToString(":")
    // Version 1 preserves existing cache rows; a future inference-code bump starts a fresh generation.
    return if (runtimeVersion <= 1) base else "$base:runtime-$runtimeVersion"
}

fun providerSignature(
    providerId: String,
    model: String,
    sourceLanguage: String,
    targetLanguage: String,
    baseUrl: String = "",
    format: String = "",
    contextSignature: String = "",
    customPrompt: String = "",
    reasoningEffort: TranslationReasoningEffort = TranslationReasoningEffort.Auto,
    thinkingSignature: String = "",
): String = buildList {
    addAll(listOf(providerId, model, baseUrl, format, sourceLanguage, targetLanguage, contextSignature, "prompt-1"))
    // New stage-five options only extend the signature when they differ from the defaults,
    // so pages cached with the default prompt and automatic reasoning stay reusable.
    customPrompt.trim().takeIf { it.isNotEmpty() }?.let { add("custom:$it") }
    if (reasoningEffort != TranslationReasoningEffort.Auto) add("effort:${reasoningEffort.name}")
    if (thinkingSignature.isNotBlank()) add("thinking:$thinkingSignature")
}.joinToString("|")
