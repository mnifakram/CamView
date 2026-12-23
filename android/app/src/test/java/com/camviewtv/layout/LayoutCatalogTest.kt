package com.camviewtv.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutCatalogTest {

    private val eps = 1e-4f

    @Test
    fun idsAreUnique() {
        assertEquals(LayoutCatalog.ALL.size, LayoutCatalog.ALL.map { it.id }.toSet().size)
    }

    @Test
    fun expectedTileCounts() {
        val counts = LayoutCatalog.ALL.associate { it.id to it.size }
        assertEquals(
            mapOf("1" to 1, "1x2" to 2, "1+2" to 3, "2+1" to 3, "2x2" to 4, "1+5" to 6, "1+7" to 8, "2x4" to 8,
                "3x3" to 9, "2+8" to 10, "1+12" to 13, "4x4" to 16),
            counts,
        )
    }

    @Test
    fun cellsStayOnScreenAndNeverOverlap() {
        for (layout in LayoutCatalog.ALL) {
            for (cell in layout.cells) {
                assertTrue(layout.id, cell.left >= -eps && cell.top >= -eps && cell.right <= 1 + eps && cell.bottom <= 1 + eps)
                assertTrue(layout.id, cell.width > 0 && cell.height > 0)
            }
            for (i in layout.cells.indices) for (j in i + 1 until layout.cells.size) {
                val a = layout.cells[i]
                val b = layout.cells[j]
                val overlap = a.left < b.right - eps && b.left < a.right - eps && a.top < b.bottom - eps && b.top < a.bottom - eps
                assertTrue("${layout.id}: cells $i and $j overlap", !overlap)
            }
        }
    }

    @Test
    fun gridLayoutsCoverTheWholeScreen() {
        for (layout in LayoutCatalog.ALL.filter { it.id != "2+1" }) {
            val area = layout.cells.sumOf { (it.width * it.height).toDouble() }
            assertEquals(layout.id, 1.0, area, 1e-4)
        }
    }

    @Test
    fun bigTilesComeFirst() {
        val layout = LayoutCatalog.byId("1+7")
        assertEquals(0.75f, layout.cells[0].width, eps)
        assertEquals(0.25f, layout.cells[1].width, eps)
    }

    @Test
    fun unknownIdFallsBackToDefault() {
        assertEquals(LayoutCatalog.DEFAULT, LayoutCatalog.byId("nope"))
    }

    @Test
    fun paging() {
        assertEquals(1, Paging.pageCount(0, 4))
        assertEquals(1, Paging.pageCount(4, 4))
        assertEquals(3, Paging.pageCount(9, 4))
        assertEquals(2, Paging.clampPage(7, 9, 4))
        assertEquals(0, Paging.clampPage(-1, 9, 4))
        assertEquals(8, Paging.firstIndex(2, 4))
    }
}
