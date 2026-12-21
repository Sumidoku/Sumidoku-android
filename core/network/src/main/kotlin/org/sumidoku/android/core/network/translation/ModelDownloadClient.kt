package org.sumidoku.android.core.network.translation

import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.OkHttpClient
import okhttp3.Request

/** Streaming downloader for public model artifacts; no application credentials are attached. */
@Singleton
class ModelDownloadClient @Inject constructor() {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun download(url: String, target: File, onProgress: (downloaded: Long, total: Long) -> Unit) {
        require(url.startsWith("https://")) { "模型下载必须使用 HTTPS" }
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("下载失败 HTTP ${response.code}")
            val body = response.body
            val total = body.contentLength()
            var downloaded = 0L
            body.byteStream().use { input ->
                target.outputStream().buffered().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        onProgress(downloaded, total)
                    }
                }
            }
        }
    }
}
