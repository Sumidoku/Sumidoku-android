package org.sumidoku.android.core.image

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pins ISO BMFF `ftyp` sniffing without loading the native decoder. */
class HeifImageDecoderHeaderTest {

    @Test
    fun majorAvifAndHeifBrandsAreDetected() {
        for (brand in arrayOf("avif", "avis", "mif1", "msf1", "heic", "heix", "hevc", "hevx")) {
            assertTrue("major brand $brand", HeifImageDecoder.isHeifHeader(ftyp(brand, emptyArray())))
        }
    }

    @Test
    fun compatibleAvifAndHeifBrandsAreDetected() {
        assertTrue(HeifImageDecoder.isHeifHeader(ftyp("mif1", arrayOf("mif1", "miaf", "avif"))))
        assertTrue(HeifImageDecoder.isHeifHeader(ftyp("mif1", arrayOf("avis"))))
        assertTrue(HeifImageDecoder.isHeifHeader(ftyp("mif1", arrayOf("mif1", "heic", "mif1"))))
        assertTrue(HeifImageDecoder.isHeifHeader(ftyp("isom", arrayOf("isom", "heix"))))
    }

    @Test
    fun nonHeifBrandsAreRejected() {
        assertFalse(HeifImageDecoder.isHeifHeader(ftyp("jpeg", emptyArray())))
        assertFalse(HeifImageDecoder.isHeifHeader(ftyp("isom", arrayOf("isom", "mp42", "avc1"))))
    }

    @Test
    fun brandsOutsideTheFtypBoxAreIgnored() {
        val header = ftyp("isom", arrayOf("isom", "mp42")).copyOf(64)
        "heic".forEachIndexed { index, char -> header[32 + index] = char.code.toByte() }
        assertFalse(HeifImageDecoder.isHeifHeader(header))
    }

    @Test
    fun sizeZeroFtypExtendsToEndOfHeader() {
        val header = ftyp("isom", arrayOf("isom", "mp42")).copyOf(40)
        header[0] = 0
        header[1] = 0
        header[2] = 0
        header[3] = 0
        "avif".forEachIndexed { index, char -> header[32 + index] = char.code.toByte() }
        assertTrue(HeifImageDecoder.isHeifHeader(header))
    }

    @Test
    fun nonIsoBmffHeadersAndShortInputsAreRejected() {
        assertFalse(HeifImageDecoder.isHeifHeader(byteArrayOf()))
        assertFalse(HeifImageDecoder.isHeifHeader("RIFF....WEBPVP8 ".toByteArray()))
        assertFalse(HeifImageDecoder.isHeifHeader("RIFF....WEBPheic".toByteArray()))
        assertFalse(HeifImageDecoder.isHeifHeader(ftyp("heic", emptyArray()).copyOf(11)))
        assertFalse(HeifImageDecoder.isHeif(byteArrayOf(0, 0, 0, 20, 'f'.code.toByte(), 't'.code.toByte())))
    }

    private fun ftyp(major: String, compatible: Array<String>): ByteArray {
        val size = 16 + compatible.size * 4
        val box = ByteArray(size)
        box[0] = (size ushr 24).toByte()
        box[1] = (size ushr 16).toByte()
        box[2] = (size ushr 8).toByte()
        box[3] = size.toByte()
        "ftyp".forEachIndexed { index, char -> box[4 + index] = char.code.toByte() }
        major.forEachIndexed { index, char -> box[8 + index] = char.code.toByte() }
        compatible.forEachIndexed { index, brand ->
            brand.forEachIndexed { charIndex, char ->
                box[16 + index * 4 + charIndex] = char.code.toByte()
            }
        }
        return box
    }
}
