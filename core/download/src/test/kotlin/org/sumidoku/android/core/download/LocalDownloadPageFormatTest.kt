package org.sumidoku.android.core.download

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalDownloadPageFormatTest {

    @Test
    fun platformAndBundledImageExtensionsAreAccepted() {
        val names = listOf(
            "001.jpg",
            "002.JPEG",
            "003.png",
            "004.webp",
            "005.gif",
            "006.avif",
            "007.heic",
            "008.HEIF",
            "009.jxl",
            "folder/010.JXL",
        )
        for (name in names) {
            assertTrue(name, isSupportedDownloadPageEntry(name))
        }
    }

    @Test
    fun metadataAndNonImageEntriesAreRejected() {
        for (name in listOf("ComicInfo.xml", "001.jpg.xml", "README", "chapter.txt", "folder/")) {
            assertFalse(name, isSupportedDownloadPageEntry(name))
        }
    }
}
