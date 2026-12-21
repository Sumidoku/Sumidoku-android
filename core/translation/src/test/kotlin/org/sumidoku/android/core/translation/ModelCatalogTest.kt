package org.sumidoku.android.core.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.sumidoku.android.core.translation.inference.BuiltInModels

class ModelCatalogTest {
    @Test
    fun `kemolate provides multilingual OCR`() {
        val model = BuiltInModels.kemolateRecognizer
        assertEquals("recognizer", model.role)
        assertEquals(setOf("ja", "zh", "ko", "en"), model.languageCodes.toSet())
        assertEquals(BuiltInModels.KEMOLATE_ID, model.id)
    }

    @Test
    fun `hayai provides a high accuracy multilingual engine`() {
        val model = BuiltInModels.hayaiRecognizer
        assertEquals("recognizer", model.role)
        assertEquals("ocr", model.capability)
        assertEquals(setOf("ja", "zh", "ko", "en"), model.languageCodes.toSet())
        assertEquals(5, model.files.size)
    }

    @Test
    fun `all downloadable artifacts are immutable and verifiable`() {
        val ids = BuiltInModels.all.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        BuiltInModels.all.flatMap { it.files }.forEach { file ->
            assertTrue(file.url.startsWith("https://"))
            assertTrue(file.bytes > 0)
            assertEquals(64, file.sha256.length)
            assertTrue(file.sha256.all { it.isDigit() || it in 'a'..'f' })
        }
    }
}
