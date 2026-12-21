package org.sumidoku.android.core.translation.inference

import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.sumidoku.android.core.translation.MangaTranslationException
import org.sumidoku.android.core.translation.R
import org.sumidoku.android.core.translation.data.TranslationSettingsStore
import org.sumidoku.android.core.translation.inference.hayai.OnnxHayaiRecognizer
import org.sumidoku.android.core.translation.model.MangaModelEngine

/** Keeps one native OCR session and releases it if the selected package changes or is removed. */
@Singleton
class RecognizerFactory @Inject constructor(
    private val mangaRecognizer: Provider<TfliteTextRecognizer>,
    private val kemolateRecognizer: Provider<OnnxKemolateRecognizer>,
    private val hayaiRecognizer: Provider<OnnxHayaiRecognizer>,
    private val settings: TranslationSettingsStore,
    private val modelManager: ModelManager,
) {
    private val mutex = Mutex()
    private var activeSignature: String? = null
    private var active: TextRecognizer? = null

    suspend fun forCurrentModel(): TextRecognizer = mutex.withLock {
        val selected = settings.currentPreferences().recognizerModelId
        val model = BuiltInModels.byId(selected ?: BuiltInModels.RECOGNIZER_ID)
            ?.takeIf { it.role == "recognizer" } ?: BuiltInModels.recognizer
        if (!modelManager.isReady(model)) {
            active?.close()
            active = null
            activeSignature = null
            throw MangaTranslationException(R.string.manga_translation_error_recognizer_missing)
        }
        val signature = model.id + ":" + model.engine + ":" + model.engineVersion +
            ":" + model.files.joinToString(",") { it.sha256 }
        active?.takeIf { activeSignature == signature }?.let { return@withLock it }
        active?.close()
        val created = when (model.engine) {
            MangaModelEngine.MangaOcrTransformer -> mangaRecognizer.get()
            MangaModelEngine.KemolateOcr -> kemolateRecognizer.get()
            MangaModelEngine.HayaiOcr -> hayaiRecognizer.get()
            else -> throw MangaTranslationException(
                R.string.manga_translation_error_engine, listOf(model.engine.name),
            )
        }
        return@withLock created.also {
            active = it
            activeSignature = signature
        }
    }
}
