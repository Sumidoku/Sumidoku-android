package org.sumidoku.android.core.image

import android.graphics.Bitmap
import java.io.File

/**
 * Single routing entry for formats Android cannot decode reliably: HEIF/AVIF and JPEG XL.
 *
 * Coil requests use [HeifDecoderFactory] and [JxlDecoderFactory]. Direct decoding callers, notably
 * waifu2x enhancement, use this object so every bypass path supports exactly the same formats.
 */
object BundledImageDecoder {

    // HEIF's 128-byte ftyp window also covers JXL's 12-byte signature.
    const val HEADER_BYTES = HeifImageDecoder.HEADER_BYTES

    fun isSupportedHeader(header: ByteArray, length: Int = header.size): Boolean =
        HeifImageDecoder.isHeifHeader(header, length) || JxlImageDecoder.isJxlHeader(header, length)

    fun isSupported(bytes: ByteArray): Boolean =
        HeifImageDecoder.isHeif(bytes) || JxlImageDecoder.isJxl(bytes)

    fun isSupported(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val header = ByteArray(HEADER_BYTES)
            val read = input.read(header)
            read > 0 && isSupportedHeader(header, read)
        }
    }.getOrDefault(false)

    /** Dimensions without decoding pixels; null for unsupported or malformed input. */
    fun sizeOf(bytes: ByteArray): Pair<Int, Int>? = when {
        HeifImageDecoder.isHeif(bytes) -> HeifImageDecoder.sizeOf(bytes)
        JxlImageDecoder.isJxl(bytes) -> JxlImageDecoder.sizeOf(bytes)
        else -> null
    }

    fun sizeOf(file: File): Pair<Int, Int>? {
        if (!isSupported(file)) return null
        return runCatching { file.readBytes() }.getOrNull()?.let(::sizeOf)
    }

    /** Decode to fit within [maxWidth] / [maxHeight] (0 = unbounded), preserving aspect ratio. */
    fun decode(bytes: ByteArray, maxWidth: Int = 0, maxHeight: Int = 0): Bitmap? = when {
        HeifImageDecoder.isHeif(bytes) -> HeifImageDecoder.decode(bytes, maxWidth, maxHeight)
        JxlImageDecoder.isJxl(bytes) -> JxlImageDecoder.decode(bytes, maxWidth, maxHeight)
        else -> null
    }

    fun decode(file: File, maxWidth: Int = 0, maxHeight: Int = 0): Bitmap? {
        if (!isSupported(file)) return null
        return runCatching { file.readBytes() }.getOrNull()?.let { decode(it, maxWidth, maxHeight) }
    }
}
