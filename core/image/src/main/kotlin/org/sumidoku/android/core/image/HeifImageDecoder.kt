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
import com.radzivon.bartoshyk.avif.coder.Coder
import com.radzivon.bartoshyk.avif.coder.PreferredColorConfig
import com.radzivon.bartoshyk.avif.coder.ScaleMode
import java.io.File
import kotlinx.coroutines.runInterruptible
import okio.Buffer

/**
 * Shared HEIF/AVIF decoding for Coil and paths that bypass its default decoders.
 *
 * Android only documents baseline AVIF support on Android 12+, and platform results vary for
 * 4:4:4, high-bit-depth AVIF and HEIF/HEIC. The bundled coder provides consistent decoding on
 * every supported API level. Header detection stays pure Kotlin and loads no native library.
 */
object HeifImageDecoder {

    /** Leading bytes enough to cover the ISO BMFF `ftyp` box and its compatible-brand list. */
    const val HEADER_BYTES = 128

    private const val TAG = "Sumidoku/Heif"

    private val BRANDS = arrayOf("avif", "avis", "mif1", "msf1", "heic", "heix", "hevc", "hevx")

    /** Loaded only when a HEIF/AVIF actually needs decoding. */
    private val coder: Coder by lazy { Coder() }

    /** Return whether the major or a compatible brand in the `ftyp` box is HEIF/AVIF. */
    fun isHeifHeader(header: ByteArray, length: Int = header.size): Boolean {
        val end = minOf(length, header.size)
        if (end < 12) return false
        if (header[4] != 'f'.code.toByte() ||
            header[5] != 't'.code.toByte() ||
            header[6] != 'y'.code.toByte() ||
            header[7] != 'p'.code.toByte()
        ) {
            return false
        }
        val boxSize = ((header[0].toInt() and 0xff) shl 24) or
            ((header[1].toInt() and 0xff) shl 16) or
            ((header[2].toInt() and 0xff) shl 8) or
            (header[3].toInt() and 0xff)
        // size == 0 means "to EOF"; size == 1 is the 64-bit extended-size form (not used by ftyp).
        val limit = if (boxSize >= 16) minOf(boxSize, end) else end
        if (hasBrand(header, 8)) return true
        var offset = 16
        while (offset + 4 <= limit) {
            if (hasBrand(header, offset)) return true
            offset += 4
        }
        return false
    }

    private fun hasBrand(header: ByteArray, offset: Int): Boolean {
        if (offset + 4 > header.size) return false
        for (brand in BRANDS) {
            if (header[offset] == brand[0].code.toByte() &&
                header[offset + 1] == brand[1].code.toByte() &&
                header[offset + 2] == brand[2].code.toByte() &&
                header[offset + 3] == brand[3].code.toByte()
            ) {
                return true
            }
        }
        return false
    }

    fun isHeif(bytes: ByteArray): Boolean = isHeifHeader(bytes, minOf(bytes.size, HEADER_BYTES))

    fun isHeif(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(HEADER_BYTES)
            val read = input.read(header)
            read > 0 && isHeifHeader(header, read)
        }
    }.getOrDefault(false)

    /** Dimensions from the HEIF/AVIF header, without decoding pixels; null for malformed data. */
    fun sizeOf(bytes: ByteArray): Pair<Int, Int>? {
        if (!isHeif(bytes)) return null
        return runCatching {
            coder.getSize(bytes)?.let { it.width to it.height }
                ?.takeIf { it.first > 0 && it.second > 0 }
        }.getOrNull()
    }

    fun sizeOf(file: File): Pair<Int, Int>? {
        if (!isHeif(file)) return null
        return runCatching { file.readBytes() }.getOrNull()?.let(::sizeOf)
    }

    /** Decode to fit within [maxWidth] / [maxHeight] (0 = unbounded), preserving aspect ratio. */
    fun decode(
        bytes: ByteArray,
        maxWidth: Int = 0,
        maxHeight: Int = 0,
        preferredColorConfig: PreferredColorConfig = PreferredColorConfig.DEFAULT,
    ): Bitmap? {
        if (!isHeif(bytes)) return null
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
            Log.w(TAG, "HEIF/AVIF decode failed: ${error.message}")
            null
        }
    }

    fun decode(file: File, maxWidth: Int = 0, maxHeight: Int = 0): Bitmap? {
        if (!isHeif(file)) return null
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
        if (!isHeif(bytes)) return null
        if (width <= 0 && height <= 0) return decode(bytes, preferredColorConfig = preferredColorConfig)
        return runCatching {
            coder.decodeSampled(bytes, width, height, preferredColorConfig, scaleMode)
        }.getOrElse { error ->
            Log.w(TAG, "HEIF/AVIF sampled decode failed: ${error.message}")
            null
        }
    }
}

/** Coil decoder for HEIF/AVIF pages, covers and thumbnails. */
class HeifDecoderFactory : Decoder.Factory {
    override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
        // peek() does not consume the shared ImageSource; closing it would close the underlying source.
        val header = runCatching {
            val buffer = Buffer()
            result.source.source().peek().read(buffer, HeifImageDecoder.HEADER_BYTES.toLong())
            buffer.readByteArray()
        }.getOrDefault(byteArrayOf())
        if (!HeifImageDecoder.isHeifHeader(header)) return null
        // Do not close the shared ImageSource here; Coil closes it when the request finishes.
        val bytes = runCatching { result.source.source().readByteArray() }.getOrNull() ?: return null
        return HeifDecoder(bytes, options, preferredColorConfig(options))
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

private class HeifDecoder(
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
            HeifImageDecoder.decode(bytes, preferredColorConfig = colorConfig)
        } else {
            HeifImageDecoder.decodeSampled(bytes, width, height, scaleMode, colorConfig)
        } ?: return@runInterruptible null
        DecodeResult(bitmap.asImage(), isSampled = options.size != Size.ORIGINAL)
    }
}
