package org.sumidoku.android.core.translation.inference

import android.graphics.Bitmap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.sumidoku.android.core.translation.MangaTranslationException
import org.sumidoku.android.core.translation.R
import org.sumidoku.android.core.translation.data.TranslationSettingsStore
import org.sumidoku.android.core.translation.model.DetectedRegion
import org.sumidoku.android.core.translation.model.MangaModelEngine

interface TextDetector : AutoCloseable {
    suspend fun detect(bitmap: Bitmap, baseThreshold: Float = 0.35f): List<DetectedRegion>
}

@Singleton
class DetectorFactory @Inject constructor(
    private val settings: TranslationSettingsStore,
    private val modelManager: ModelManager,
) {
    private val mutex = Mutex()
    private var activeSignature: String? = null
    private var active: TextDetector? = null

    suspend fun forCurrentModel(): TextDetector = mutex.withLock {
        val selected = settings.currentPreferences().detectorModelId
        val model = BuiltInModels.byId(selected ?: BuiltInModels.DETECTOR_ID)?.takeIf { it.role == "detector" }
            ?: BuiltInModels.detector
        val file = modelManager.verifiedFile(model, model.files.first())
        if (file == null) {
            active?.close()
            active = null
            activeSignature = null
            throw MangaTranslationException(R.string.manga_translation_error_detector_missing)
        }
        val signature = model.id + ":" + model.engine + ":" + model.engineVersion +
            ":" + model.files.joinToString(",") { it.sha256 }
        active?.takeIf { activeSignature == signature }?.let { return@withLock it }
        active?.close()
        val created = when (model.engine) {
            MangaModelEngine.RtDetrV2 -> OnnxTextDetector(file.absolutePath)
            MangaModelEngine.KoharuRfDetrSeg -> OnnxKoharuDetector(file.absolutePath)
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
