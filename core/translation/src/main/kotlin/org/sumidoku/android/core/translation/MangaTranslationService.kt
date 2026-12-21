package org.sumidoku.android.core.translation

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.sumidoku.android.core.network.translation.OpenAiProviderConfig
import org.sumidoku.android.core.network.translation.TranslationPrompt
import org.sumidoku.android.core.network.translation.TranslationReasoningEffort
import org.sumidoku.android.core.network.translation.ThinkingLength
import org.sumidoku.android.core.network.translation.TranslationProviderClient
import org.sumidoku.android.core.network.translation.TranslationSegment
import org.sumidoku.android.core.translation.data.TranslationSettingsStore
import org.sumidoku.android.core.translation.data.TranslationStore
import org.sumidoku.android.core.translation.inference.BuiltInModels
import org.sumidoku.android.core.translation.inference.DetectorFactory
import org.sumidoku.android.core.translation.inference.ReadingOrder
import org.sumidoku.android.core.translation.inference.RecognizerFactory
import org.sumidoku.android.core.translation.model.PageTranslation
import org.sumidoku.android.core.translation.model.PageTranslationKey
import org.sumidoku.android.core.translation.model.TranslatedBlock
import org.sumidoku.android.core.translation.model.modelSignature
import org.sumidoku.android.core.translation.model.providerSignature

sealed interface TranslationState {
    data object Idle : TranslationState
    data object Loading : TranslationState
    data class Ready(val translation: PageTranslation) : TranslationState
    data class Error(val reason: String) : TranslationState
}

/** Coordinates one complete source page: cache -> local detect/OCR -> text-only BYOK -> cache. */
@Singleton
class MangaTranslationService @Inject constructor(
    private val cache: TranslationStore,
    private val settings: TranslationSettingsStore,
    private val providerClient: TranslationProviderClient,
    private val detectorFactory: DetectorFactory,
    private val recognizerFactory: RecognizerFactory,
    @ApplicationContext private val context: Context,
) {
    private val inferenceMutex = Mutex()
    /** Serializes cache commit and invalidation with generation bumps for the same page key. */
    private val cacheMutex = Mutex()
    private val generations = ConcurrentHashMap<String, Long>()

    suspend fun keyForPage(
        profileId: Long,
        chapterId: Long,
        pageIndex: Long,
        cacheRevision: String,
        sourceLanguage: String,
        targetLanguage: String,
        rightToLeft: Boolean,
        metadataLines: List<String> = emptyList(),
    ): PageTranslationKey {
        val provider = settings.currentProvider(profileId)
        val preferences = settings.currentPreferences(profileId)
        val detector = BuiltInModels.byId(preferences.detectorModelId ?: BuiltInModels.DETECTOR_ID)
            ?.takeIf { it.role == "detector" } ?: BuiltInModels.detector
        val recognizer = BuiltInModels.byId(preferences.recognizerModelId ?: BuiltInModels.RECOGNIZER_ID)
            ?.takeIf { it.role == "recognizer" } ?: BuiltInModels.recognizer
        return PageTranslationKey(
            profileId = profileId,
            chapterId = chapterId,
            pageIndex = pageIndex,
            cacheRevision = cacheRevision,
            modelSignature = modelSignature(
                detector.files.joinToString(",") { it.sha256 },
                recognizer.files.joinToString(",") { it.sha256 },
                runtimeVersion = maxOf(detector.engineVersion, recognizer.engineVersion),
            ),
            providerSignature = providerSignature(
                provider?.id ?: "none", provider?.model ?: "none", sourceLanguage, targetLanguage,
                baseUrl = provider?.baseUrl ?: "none",
                format = provider?.format?.name ?: "none",
                contextSignature = metadataLines.joinToString("\n"),
                customPrompt = preferences.customPrompt,
                reasoningEffort = if (provider?.thinkingLength == null) {
                    preferences.reasoningEffort
                } else TranslationReasoningEffort.Auto,
                thinkingSignature = provider?.takeIf { it.thinkingLength != null }?.let {
                    listOf(
                        it.enableThinking.toString(), it.thinkingLength.orEmpty(),
                        it.thinkingCapability.reasoning.toString(),
                        it.thinkingCapability.efforts.joinToString(","),
                    ).joinToString(":")
                }.orEmpty(),
            ),
            rightToLeft = rightToLeft,
        )
    }

    suspend fun ensure(
        key: PageTranslationKey,
        sourceLanguage: String,
        targetLanguage: String,
        rightToLeft: Boolean,
        metadataLines: List<String> = emptyList(),
        loadBitmap: suspend () -> Bitmap,
    ): TranslationState = withContext(Dispatchers.IO) {
        val cacheKey = key.cacheKey()
        val currentKey = keyForPage(
            key.profileId, key.chapterId, key.pageIndex, key.cacheRevision,
            sourceLanguage, targetLanguage, rightToLeft, metadataLines,
        )
        if (currentKey.cacheKey() != cacheKey) {
            return@withContext TranslationState.Error(context.getString(R.string.manga_translation_error_config_changed))
        }
        val (generation, cached) = cacheMutex.withLock {
            val next = (generations[cacheKey] ?: 0L) + 1L
            generations[cacheKey] = next
            next to cache.get(key)
        }
        if (cached != null) {
            Log.i(TAG, "page ${key.pageIndex}: cache hit (${cached.blocks.size} blocks)")
            return@withContext TranslationState.Ready(cached)
        }
        try {
            val preferences = settings.currentPreferences(key.profileId)
            val provider = settings.currentProvider(key.profileId)
                ?: throw MangaTranslationException(R.string.manga_translation_no_provider)
            val blocks = inferenceMutex.withLock {
                val bitmap = loadBitmap()
                val regions = detectorFactory.forCurrentModel().detect(bitmap)
                val ordered = ReadingOrder.order(regions, rightToLeft)
                recognizerFactory.forCurrentModel().recognizePage(bitmap, ordered)
            }
            val translated = if (blocks.isEmpty()) {
                Log.i(TAG, "page ${key.pageIndex}: no text regions recognized")
                emptyList()
            } else {
                Log.i(TAG, "page ${key.pageIndex}: translating ${blocks.size} blocks with ${provider.model}")
                providerClient.translate(
                    OpenAiProviderConfig(
                        baseUrl = provider.baseUrl,
                        apiKey = provider.apiKey,
                        model = provider.model,
                        format = provider.format,
                        reasoningEffort = if (provider?.thinkingLength == null) {
                    preferences.reasoningEffort
                } else TranslationReasoningEffort.Auto,
                        enableThinking = provider.enableThinking,
                        thinkingLength = ThinkingLength.fromPref(provider.thinkingLength),
                        thinkingCapability = provider.thinkingCapability,
                    ),
                    blocks.map { TranslationSegment(it.id, it.text) },
                    TranslationPrompt.systemPrompt(
                        sourceLanguage,
                        targetLanguage,
                        metadataLines,
                        customPrompt = preferences.customPrompt,
                    ),
                ).map { TranslatedBlock(it.id, it.text) }
            }
            val latestKey = keyForPage(
                key.profileId, key.chapterId, key.pageIndex, key.cacheRevision,
                sourceLanguage, targetLanguage, rightToLeft, metadataLines,
            )
            if (latestKey.cacheKey() != cacheKey) {
                return@withContext TranslationState.Error(context.getString(R.string.manga_translation_error_config_changed))
            }
            val result = PageTranslation(
                blocks = blocks,
                translations = translated,
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
                modelSignature = key.modelSignature,
                providerSignature = key.providerSignature,
                createdAtMs = System.currentTimeMillis(),
            )
            // A retranslation may have invalidated this key while the request was in flight:
            // its generation bump makes this result stale, so it must not repopulate the cache.
            val stillCurrent = cacheMutex.withLock {
                if (generations[cacheKey] == generation) {
                    cache.put(key, result)
                    true
                } else {
                    false
                }
            }
            if (stillCurrent) {
                TranslationState.Ready(result)
            } else {
                TranslationState.Error(context.getString(R.string.manga_translation_error_stale))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val reason = context.localizedFailureMessage(error, R.string.manga_translation_error_translate_failed)
            Log.e(TAG, "page ${key.pageIndex} translation failed: $reason", error)
            TranslationState.Error(reason)
        }
    }

    suspend fun invalidate(key: PageTranslationKey) {
        val cacheKey = key.cacheKey()
        cacheMutex.withLock {
            generations[cacheKey] = (generations[cacheKey] ?: 0L) + 1L
            cache.delete(key)
        }
    }

    private companion object {
        const val TAG = "Sumidoku/Translate"
    }
}
