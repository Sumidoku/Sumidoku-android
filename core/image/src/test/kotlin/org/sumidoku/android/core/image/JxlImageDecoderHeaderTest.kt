package org.sumidoku.android.core.image

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pins both JPEG XL signatures without loading libjxl. */
class JxlImageDecoderHeaderTest {

    @Test
    fun rawCodestreamSignatureIsDetected() {
        assertTrue(JxlImageDecoder.isJxlHeader(byteArrayOf(0xff.toByte(), 0x0a)))
        assertTrue(JxlImageDecoder.isJxlHeader(byteArrayOf(0xff.toByte(), 0x0a, 0, 1, 2)))
    }

    @Test
    fun containerSignatureIsDetected() {
        assertTrue(JxlImageDecoder.isJxlHeader(JXL_CONTAINER))
        assertTrue(JxlImageDecoder.isJxlHeader(JXL_CONTAINER.copyOf(32)))
    }

    @Test
    fun otherImageFormatsAreRejected() {
        assertFalse(JxlImageDecoder.isJxlHeader("RIFF....WEBPVP8 ".toByteArray()))
        assertFalse(JxlImageDecoder.isJxlHeader(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())))
        assertFalse(JxlImageDecoder.isJxlHeader(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47)))
        assertFalse(JxlImageDecoder.isJxlHeader("....ftypavif".toByteArray()))
    }

    @Test
    fun truncatedHeadersAreRejected() {
        assertFalse(JxlImageDecoder.isJxlHeader(byteArrayOf()))
        assertFalse(JxlImageDecoder.isJxlHeader(byteArrayOf(0xff.toByte())))
        assertFalse(JxlImageDecoder.isJxlHeader(JXL_CONTAINER.copyOf(11)))
    }

    private companion object {
        val JXL_CONTAINER = byteArrayOf(
            0x00, 0x00, 0x00, 0x0c,
            'J'.code.toByte(), 'X'.code.toByte(), 'L'.code.toByte(), ' '.code.toByte(),
            0x0d, 0x0a, 0x87.toByte(), 0x0a,
        )
    }
}
