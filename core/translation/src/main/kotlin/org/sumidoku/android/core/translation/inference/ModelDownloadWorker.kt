package org.sumidoku.android.core.translation.inference

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/** Process-death-safe continuation for one verified model package. */
class ModelDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val modelId = inputData.getString(KEY_MODEL_ID) ?: return Result.failure()
        val info = BuiltInModels.byId(modelId) ?: return Result.failure()
        val manager = EntryPointAccessors.fromApplication(
            applicationContext,
            ModelDownloadEntryPoint::class.java,
        ).modelManager()
        return try {
            manager.download(info)
            Result.success()
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            if (runAttemptCount < MAX_RETRIES) Result.retry() else Result.failure()
        }
    }

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ModelDownloadEntryPoint {
        fun modelManager(): ModelManager
    }

    companion object {
        const val KEY_MODEL_ID = "modelId"
        const val MAX_RETRIES = 3
        fun workName(modelId: String): String = "manga-model-$modelId"
    }
}
