package org.sumidoku.android.core.translation

import org.junit.Assert.assertEquals
import org.junit.Test
import org.sumidoku.android.core.translation.inference.ReadingOrder
import org.sumidoku.android.core.translation.model.DetectedRegion
import org.sumidoku.android.core.translation.model.RegionLabel

class ReadingOrderTest {
    private fun region(left: Float, top: Float) = DetectedRegion(
        index = 0, label = RegionLabel.TextBubble,
        left = left, top = top, right = left + 0.1f, bottom = top + 0.1f, score = 0.9f,
    )

    @Test
    fun `reading direction changes column order`() {
        val left = region(0.1f, 0.1f)
        val right = region(0.8f, 0.1f)
        assertEquals(listOf(0.8f, 0.1f), ReadingOrder.order(listOf(left, right), true).map { it.left })
        assertEquals(listOf(0.1f, 0.8f), ReadingOrder.order(listOf(left, right), false).map { it.left })
    }
}
