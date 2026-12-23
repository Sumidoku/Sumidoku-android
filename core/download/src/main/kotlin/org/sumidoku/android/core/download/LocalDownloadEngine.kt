package org.sumidoku.android.core.download

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Request
import org.sumidoku.android.core.common.SafeCoroutineHandler
import org.sumidoku.android.core.model.ServerProfile
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

private val SUPPORTED_DOWNLOAD_PAGE_EXTENSIONS = setOf(
    "jpg", "jpeg", "png", "webp", "gif", "avif", "heic", "heif", "jxl",
)

/** Whether a CBZ entry is an image the reader can decode, including bundled-codec formats. */
internal fun isSupportedDownloadPageEntry(name: String): Boolean {
    val extension = name.substringAfterLast('/').substringAfterLast('.', "").lowercase()
    return extension in SUPPORTED_DOWNLOAD_PAGE_EXTENSIONS
}

/** Local offline download engine — design §6 Tier B.
 *  Pulls each queued chapter's CBZ from GET /chapter/{id}/file with the
 *  profile's bearer token into app-private storage and tracks rows in
 *  Room, so the reader can serve pages from disk when offline. Chapters
 *  are processed strictly one at a time (mirrors the server's
 *  serial-per-source rule at the coarsest granularity); page-level
 *  concurrency is unnecessary because the server hands us the whole
 *  archive in one stream. */
@Singleton
class LocalDownloadEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: LocalDownloadDatabase,
    private val reachability: org.sumidoku.android.core.network.ServerReachability,
) {

    private val dao get() = database.localDownloadDao()
    // Processing a queued chapter touches the network and the file system; a
    // failure here must end up in the log, not take the process down with it.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + SafeCoroutineHandler)
    private val pumpMutex = Mutex()
    private var pumpJob: Job? = null

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active

    fun observeAll() = dao.observeAll()
    fun observeForManga(mangaId: Long) = dao.observeForManga(mangaId)

    suspend fun init() {
        dao.requeueInterrupted()
    }

    /** Requeue interrupted rows and pump until the queue drains —
     *  the WorkManager continuation path (design §14 M3). */
    suspend fun runUntilIdle(profile: ServerProfile) {
        dao.requeueInterrupted()
        pumpMutex.withLock {
            if (pumpJob?.isActive != true) {
                pumpJob = scope.launch { runQueue(profile) }
            }
            pumpJob?.join()
        }
    }

    /** Bytes occupied by finished local downloads, plus the free space
     *  on the downloads volume — storage management (design §14 M3). */
    data class StorageInfo(val usedBytes: Long, val freeBytes: Long)

    suspend fun storageInfo(): StorageInfo {
        val stat = android.os.StatFs(context.filesDir.absolutePath)
        return StorageInfo(usedBytes = dao.totalBytes(), freeBytes = stat.availableBytes)
    }

    /** Remove every local download: files, extracted pages and rows. */
    suspend fun clearAll() {
        File(context.filesDir, "downloads").deleteRecursively()
        dao.deleteAll()
    }

    suspend fun enqueue(profile: ServerProfile, chapterId: Long, mangaId: Long, mangaTitle: String, chapterLabel: String) {
        val existing = dao.get(chapterId)
        if (existing != null && existing.status != "error") {
            pump(profile)
            return
        }
        dao.upsert(
            LocalDownloadEntity(
                chapterId = chapterId,
                mangaId = mangaId,
                mangaTitle = mangaTitle,
                chapterLabel = chapterLabel,
                path = "",
                bytes = 0L,
                status = "queued",
                createdAt = existing?.createdAt ?: System.currentTimeMillis(),
            ),
        )
        pump(profile)
        scheduleWork()
    }

    /** Schedule the WorkManager continuation so queued chapters keep
     *  downloading after process death (design §14 M3). */
    fun scheduleWork() {
        val work = androidx.work.OneTimeWorkRequestBuilder<LocalDownloadWorker>()
            .setConstraints(
                androidx.work.Constraints.Builder()
                    .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                    .build(),
            )
            .build()
        androidx.work.WorkManager.getInstance(context)
            .enqueueUniqueWork("sumidoku-local-downloads", androidx.work.ExistingWorkPolicy.REPLACE, work)
    }

    suspend fun remove(chapterId: Long) {
        val row = dao.get(chapterId) ?: return
        if (row.path.isNotEmpty()) runCatching { File(row.path).delete() }
        val row2 = dao.get(chapterId)
        if (row2 != null) {
            val dir = File(context.filesDir, "downloads/${row2.mangaId}/$chapterId")
            if (dir.exists()) dir.deleteRecursively()
        }
        dao.delete(chapterId)
    }

    /** Extracted page files for offline reading, in archive order;
     *  null when the chapter has no finished local copy. */
    suspend fun localPages(chapterId: Long): List<File>? {
        val row = dao.get(chapterId) ?: return null
        if (row.status != "done") return null
        val dir = File(context.filesDir, "downloads/${row.mangaId}/$chapterId")
        val files = dir.listFiles()?.sortedBy { it.name } ?: return null
        return files.ifEmpty { null }
    }

    /** Extract the CBZ pages next to the archive so the reader can
     *  serve them as plain files without a zip decoder. */
    private fun extractPages(cbz: File, outDir: File) {
        if (outDir.exists()) outDir.deleteRecursively()
        outDir.mkdirs()
        java.util.zip.ZipFile(cbz).use { zip ->
            val entries = zip.entries().asSequence()
                .filter { !it.isDirectory }
                .filter { entry -> isSupportedDownloadPageEntry(entry.name) }
                .sortedBy { it.name }
                .toList()
            entries.forEachIndexed { index, entry ->
                val out = File(outDir, "%04d_%s".format(index, entry.name.substringAfterLast('/')))
                zip.getInputStream(entry).use { input ->
                    out.outputStream().use { output -> input.copyTo(output) }
                }
            }
        }
    }

    suspend fun retry(profile: ServerProfile, chapterId: Long) {
        dao.updateState(chapterId, "queued", null, 0L, "")
        pump(profile)
        scheduleWork()
    }

    /** Kick the serial pump; re-entrant and idempotent. */
    fun pump(profile: ServerProfile) {
        scope.launch {
            pumpMutex.withLock {
                if (pumpJob?.isActive == true) return@withLock
                pumpJob = launch { runQueue(profile) }
            }
        }
    }

    private suspend fun runQueue(profile: ServerProfile) {
        while (true) {
            val next = dao.nextQueued() ?: break
            _active.value = true
            downloadOne(profile, next)
        }
        _active.value = false
    }

    private suspend fun downloadOne(profile: ServerProfile, row: LocalDownloadEntity) {
        val client = org.sumidoku.android.core.network.SumidokuClientFactory(reachability)
        val targetDir = File(context.filesDir, "downloads/${row.mangaId}")
        targetDir.mkdirs()
        val target = File(targetDir, "${row.chapterId}.cbz")
        val tmp = File(targetDir, "${row.chapterId}.cbz.tmp")
        dao.updateState(row.chapterId, "downloading", null, 0L, tmp.absolutePath)
        try {
            val url = "${profile.baseUrl.trimEnd('/')}/api/v1/chapter/${row.chapterId}/file"
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer ${profile.apiKey}")
                .build()
            client.okHttp(profile).newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw java.io.IOException("HTTP ${response.code}")
                val body = response.body ?: throw java.io.IOException("empty body")
                // Storage management (design §14 M3): refuse to start a
                // download that would not fit, before writing anything.
                val needed = body.contentLength()
                if (needed > 0) {
                    val stat = android.os.StatFs(targetDir.absolutePath)
                    if (stat.availableBytes < needed + (16L shl 20)) {
                        throw java.io.IOException(
                            context.getString(R.string.download_insufficient_storage, needed / 1048576),
                        )
                    }
                }
                body.byteStream().use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                }
            }
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) throw java.io.IOException("rename failed")
            extractPages(target, File(targetDir, "${row.chapterId}"))
            dao.updateState(row.chapterId, "done", null, target.length(), target.absolutePath)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            tmp.delete()
            dao.updateState(row.chapterId, "error", e.message ?: e.toString(), 0L, "")
        }
    }
}
