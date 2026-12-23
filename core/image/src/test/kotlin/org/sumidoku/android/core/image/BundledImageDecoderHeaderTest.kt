package org.sumidoku.android.core.image

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ensures direct-decode callers route exactly the bundled formats away from BitmapFactory. */
class BundledImageDecoderHeaderTest {

    @Test
    fun heifAvifAndJxlAreSupported() {
        assertTrue(BundledImageDecoder.isSupportedHeader(ftyp("avif")))
        assertTrue(BundledImageDecoder.isSupportedHeader(ftyp("heic")))
        assertTrue(BundledImageDecoder.isSupportedHeader(byteArrayOf(0xff.toByte(), 0x0a)))
        assertTrue(BundledImageDecoder.isSupportedHeader(JXL_CONTAINER))
    }

    @Test
    fun platformFormatsRemainOnDefaultDecoders() {
        assertFalse(BundledImageDecoder.isSupportedHeader("RIFF....WEBPVP8 ".toByteArray()))
        assertFalse(BundledImageDecoder.isSupportedHeader(byteArrayOf(0xff.toByte(), 0xd8.toByte())))
        assertFalse(BundledImageDecoder.isSupportedHeader(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)))
        assertFalse(BundledImageDecoder.isSupportedHeader(byteArrayOf()))
    }

    private fun ftyp(major: String): ByteArray {
        val box = ByteArray(16)
        box[3] = 16
        "ftyp".forEachIndexed { index, char -> box[4 + index] = char.code.toByte() }
        major.forEachIndexed { index, char -> box[8 + index] = char.code.toByte() }
        return box
    }

    private companion object {
        val JXL_CONTAINER = byteArrayOf(
            0x00, 0x00, 0x00, 0x0c,
            'J'.code.toByte(), 'X'.code.toByte(), 'L'.code.toByte(), ' '.code.toByte(),
            0x0d, 0x0a, 0x87.toByte(), 0x0a,
        )
    }
}
