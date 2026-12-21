package org.sumidoku.android.core.translation.inference

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.sumidoku.android.core.network.translation.ModelDownloadClient
import org.sumidoku.android.core.translation.ModelDownloadException
import org.sumidoku.android.core.translation.R
import org.sumidoku.android.core.translation.data.TranslationSettingsStore
import org.sumidoku.android.core.translation.model.MangaModelInfo
import org.sumidoku.android.core.translation.model.ModelFile
import org.sumidoku.android.core.translation.model.ModelStatus

/** Verified, rebuildable model storage. Downloads and hashing are streamed to bound memory use. */
@Singleton
class ModelManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloader: ModelDownloadClient,
    private val settings: TranslationSettingsStore,
) {
    private val mutex = Mutex()
    private val cancelledIds = ConcurrentHashMap.newKeySet<String>()
    private val _status = MutableStateFlow<Map<String, ModelStatus>>(emptyMap())
    val status: StateFlow<Map<String, ModelStatus>> = _status.asStateFlow()
    private val _progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val progress: StateFlow<Map<String, Float>> = _progress.asStateFlow()

    private val root: File get() = File(context.noBackupFilesDir, "manga-models").apply { mkdirs() }
    fun modelDir(info: MangaModelInfo): File = File(root, info.id)

    fun verifiedFile(info: MangaModelInfo, file: ModelFile): File? =
        File(modelDir(info), file.fileName).takeIf { it.isFile && it.length() == file.bytes }

    fun verifiedFileNamed(info: MangaModelInfo, fileName: String): File? {
        val declared = info.files.firstOrNull { it.fileName == fileName } ?: return null
        return verifiedFile(info, declared)
    }

    fun isReady(info: MangaModelInfo): Boolean = info.files.all { verifiedFile(info, it) != null }

    fun refreshStatus() {
        val previous = _status.value
        _status.value = BuiltInModels.all.associate { info ->
            info.id to when {
                isReady(info) -> ModelStatus.Ready
                previous[info.id] == ModelStatus.Downloading -> ModelStatus.Downloading
                else -> ModelStatus.NotDownloaded
            }
        }
    }

    /** Enqueue one process-death-safe download per model; KEEP deduplicates repeated taps. */
    fun enqueueDownload(info: MangaModelInfo) {
        cancelledIds.remove(info.id)
        if (isReady(info)) {
            _status.value += info.id to ModelStatus.Ready
            return
        }
        _status.value += info.id to ModelStatus.Downloading
        _progress.value += info.id to 0f
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setInputData(workDataOf(ModelDownloadWorker.KEY_MODEL_ID to info.id))
            .setConstraints(
                Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build(),
            )
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(ModelDownloadWorker.workName(info.id), ExistingWorkPolicy.KEEP, request)
    }

    suspend fun download(info: MangaModelInfo): File = mutex.withLock {
        withContext(Dispatchers.IO) {
            _status.value += info.id to ModelStatus.Downloading
            _progress.value += info.id to 0f
            val directory = modelDir(info).apply { mkdirs() }
            val totalBytes = info.files.sumOf { it.bytes }
            var completedBytes = 0L
            try {
                checkNotCancelled(info)
                info.files.forEach { file ->
                    val target = File(directory, file.fileName)
                    if (verifiedFile(info, file) != null) {
                        completedBytes += file.bytes
                        _progress.value += info.id to (completedBytes.toFloat() / totalBytes)
                        return@forEach
                    }
                    val temporary = File(directory, "${file.fileName}.tmp")
                    if (temporary.exists()) temporary.delete()
                    downloader.download(file.url, temporary) { downloaded, _ ->
                        _progress.value += info.id to
                            ((completedBytes + downloaded).toFloat() / totalBytes).coerceIn(0f, 1f)
                    }
                    checkNotCancelled(info)
                    val actualHash = sha256(temporary)
                    if (temporary.length() != file.bytes || !actualHash.equals(file.sha256, true)) {
                        temporary.delete()
                        throw ModelDownloadException(
                            R.string.manga_translation_error_download_hash, listOf(file.fileName),
                        )
                    }
                    if (target.exists() && !target.delete()) {
                        throw ModelDownloadException(
                            R.string.manga_translation_error_download_save, listOf(file.fileName),
                        )
                    }
                    if (!temporary.renameTo(target)) {
                        throw ModelDownloadException(
                            R.string.manga_translation_error_download_save, listOf(file.fileName),
                        )
                    }
                    completedBytes += file.bytes
                    _progress.value += info.id to (completedBytes.toFloat() / totalBytes)
                }
                checkNotCancelled(info)
                _status.value += info.id to ModelStatus.Ready
                val current = settings.currentPreferences()
                if (info.role == "detector") {
                    settings.setModels(info.id, current.recognizerModelId)
                } else {
                    settings.setModels(current.detectorModelId, info.id)
                }
                directory
            } catch (error: CancellationException) {
                modelDir(info).deleteRecursively()
                _status.value += info.id to ModelStatus.NotDownloaded
                throw error
            } catch (error: Exception) {
                _status.value += info.id to ModelStatus.Failed
                throw error
            }
        }
    }

    fun delete(info: MangaModelInfo) {
        cancelledIds += info.id
        WorkManager.getInstance(context).cancelUniqueWork(ModelDownloadWorker.workName(info.id))
        modelDir(info).deleteRecursively()
        _status.value += info.id to ModelStatus.NotDownloaded
        _progress.value -= info.id
    }

    private fun checkNotCancelled(info: MangaModelInfo) {
        if (info.id in cancelledIds) {
            throw CancellationException(context.getString(R.string.manga_translation_error_download_cancelled))
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
