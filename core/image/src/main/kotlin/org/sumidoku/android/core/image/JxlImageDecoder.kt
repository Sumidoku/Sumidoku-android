package org.sumidoku.android.core.image

import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.bitmapConfig
import coil3.size.Dimension
import coil3.size.Scale
import coil3.size.Size
import com.awxkee.jxlcoder.JxlCoder
import com.awxkee.jxlcoder.PreferredColorConfig
import com.awxkee.jxlcoder.ScaleMode
import java.io.File
import kotlinx.coroutines.runInterruptible
import okio.Buffer

/** JPEG XL decoding through bundled libjxl; Android has no platform JXL decoder. */
object JxlImageDecoder {

    /** Leading bytes enough to tell a bare codestream from the ISO BMFF `JXL ` container. */
    const val HEADER_BYTES = 12

    private const val TAG = "Sumidoku/Jxl"
    private val CODESTREAM_MAGIC = byteArrayOf(0xff.toByte(), 0x0a)
    private val CONTAINER_MAGIC = byteArrayOf(
        0x00, 0x00, 0x00, 0x0c,
        'J'.code.toByte(), 'X'.code.toByte(), 'L'.code.toByte(), ' '.code.toByte(),
        0x0d, 0x0a, 0x87.toByte(), 0x0a,
    )

    /** Loaded only when a JXL actually needs decoding. */
    private val coder: JxlCoder by lazy { JxlCoder }

    /** Recognize both a bare JXL codestream (`FF 0A`) and an ISO BMFF `JXL ` container. */
    fun isJxlHeader(header: ByteArray, length: Int = header.size): Boolean {
        val end = minOf(length, header.size)
        if (end >= CODESTREAM_MAGIC.size &&
            header[0] == CODESTREAM_MAGIC[0] &&
            header[1] == CODESTREAM_MAGIC[1]
        ) {
            return true
        }
        if (end < CONTAINER_MAGIC.size) return false
        for (i in CONTAINER_MAGIC.indices) {
            if (header[i] != CONTAINER_MAGIC[i]) return false
        }
        return true
    }

    fun isJxl(bytes: ByteArray): Boolean = isJxlHeader(bytes, minOf(bytes.size, HEADER_BYTES))

    fun isJxl(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(HEADER_BYTES)
            val read = input.read(header)
            read > 0 && isJxlHeader(header, read)
        }
    }.getOrDefault(false)

    /** Dimensions from the JXL header, without decoding pixels; null for malformed data. */
    fun sizeOf(bytes: ByteArray): Pair<Int, Int>? {
        if (!isJxl(bytes)) return null
        return runCatching {
            coder.getSize(bytes)?.let { it.width to it.height }
                ?.takeIf { it.first > 0 && it.second > 0 }
        }.getOrNull()
    }

    fun sizeOf(file: File): Pair<Int, Int>? {
        if (!isJxl(file)) return null
        return runCatching { file.readBytes() }.getOrNull()?.let(::sizeOf)
    }

    /** Decode to fit within [maxWidth] / [maxHeight] (0 = unbounded), preserving aspect ratio. */
    fun decode(
        bytes: ByteArray,
        maxWidth: Int = 0,
        maxHeight: Int = 0,
        preferredColorConfig: PreferredColorConfig = PreferredColorConfig.DEFAULT,
    ): Bitmap? {
        if (!isJxl(bytes)) return null
        return runCatching {
            val (width, height) = sizeOf(bytes) ?: return@runCatching null
            val scale = minOf(
                1f,
                if (maxWidth > 0) maxWidth.toFloat() / width else Float.MAX_VALUE,
                if (maxHeight > 0) maxHeight.toFloat() / height else Float.MAX_VALUE,
            )
            if (scale >= 1f) {
                coder.decode(bytes, preferredColorConfig)
            } else {
                val targetWidth = (width * scale).toInt().coerceAtLeast(1)
                val targetHeight = (height * scale).toInt().coerceAtLeast(1)
                coder.decodeSampled(
                    bytes,
                    targetWidth,
                    targetHeight,
                    preferredColorConfig,
                    ScaleMode.FIT,
                )
            }
        }.getOrElse { error ->
            Log.w(TAG, "JXL decode failed: ${error.message}")
            null
        }
    }

    fun decode(file: File, maxWidth: Int = 0, maxHeight: Int = 0): Bitmap? {
        if (!isJxl(file)) return null
        return runCatching { file.readBytes() }.getOrNull()?.let { decode(it, maxWidth, maxHeight) }
    }

    /** Coil's sampled decode, honoring [scaleMode] (FIT/FILL) and [preferredColorConfig]. */
    fun decodeSampled(
        bytes: ByteArray,
        width: Int,
        height: Int,
        scaleMode: ScaleMode = ScaleMode.FIT,
        preferredColorConfig: PreferredColorConfig = PreferredColorConfig.DEFAULT,
    ): Bitmap? {
        if (!isJxl(bytes)) return null
        if (width <= 0 && height <= 0) return decode(bytes, preferredColorConfig = preferredColorConfig)
        return runCatching {
            coder.decodeSampled(bytes, width, height, preferredColorConfig, scaleMode)
        }.getOrElse { error ->
            Log.w(TAG, "JXL sampled decode failed: ${error.message}")
            null
        }
    }
}

/** Coil decoder for JPEG XL pages, covers and thumbnails. */
class JxlDecoderFactory : Decoder.Factory {
    override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
        val header = runCatching {
            val buffer = Buffer()
            result.source.source().peek().read(buffer, JxlImageDecoder.HEADER_BYTES.toLong())
            buffer.readByteArray()
        }.getOrDefault(byteArrayOf())
        if (!JxlImageDecoder.isJxlHeader(header)) return null
        val bytes = runCatching { result.source.source().readByteArray() }.getOrNull() ?: return null
        return JxlDecoder(bytes, options, preferredColorConfig(options))
    }

    private fun preferredColorConfig(options: Options): PreferredColorConfig = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            options.bitmapConfig == Bitmap.Config.HARDWARE -> PreferredColorConfig.HARDWARE
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            options.bitmapConfig == Bitmap.Config.RGBA_F16 -> PreferredColorConfig.RGBA_F16
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            options.bitmapConfig == Bitmap.Config.RGBA_1010102 -> PreferredColorConfig.RGBA_1010102
        else -> PreferredColorConfig.DEFAULT
    }
}

private class JxlDecoder(
    private val bytes: ByteArray,
    private val options: Options,
    private val colorConfig: PreferredColorConfig,
) : Decoder {
    override suspend fun decode(): DecodeResult? = runInterruptible {
        val width = (options.size.width as? Dimension.Pixels)?.px?.takeIf { it > 0 } ?: 0
        val height = (options.size.height as? Dimension.Pixels)?.px?.takeIf { it > 0 } ?: 0
        val scaleMode = when (options.scale) {
            Scale.FILL -> ScaleMode.FILL
            Scale.FIT -> ScaleMode.FIT
        }
        val bitmap = if (options.size == Size.ORIGINAL) {
            JxlImageDecoder.decode(bytes, preferredColorConfig = colorConfig)
        } else {
            JxlImageDecoder.decodeSampled(bytes, width, height, scaleMode, colorConfig)
        } ?: return@runInterruptible null
        DecodeResult(bitmap.asImage(), isSampled = options.size != Size.ORIGINAL)
    }
}
