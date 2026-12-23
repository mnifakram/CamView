package com.camviewtv.layout

/** One tile of a layout, in fractions of the screen (0..1). */
data class Cell(val left: Float, val top: Float, val width: Float, val height: Float) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
}

/**
 * A multi-camera arrangement, like the split-screen modes of an NVR. Cells are ordered: cell 0 shows
 * the first camera of the page, cell 1 the second, and so on (big tiles come first).
 */
data class ScreenLayout(val id: String, val label: String, val cells: List<Cell>) {
    val size: Int get() = cells.size
}

object LayoutCatalog {

    val SINGLE = grid("1", "Single camera", 1, 1)

    val ALL: List<ScreenLayout> = listOf(
        SINGLE,
        grid("1x2", "2 side by side", 2, 1),
        spans("1+2", "1 big + 2 small", 3, 2, listOf(Span(0, 0, 2, 2))),
        ScreenLayout(
            "2+1", "2 big + 1 small",
            listOf(
                Cell(0f, 0f, 0.5f, 2f / 3),
                Cell(0.5f, 0f, 0.5f, 2f / 3),
                Cell(1f / 3, 2f / 3, 1f / 3, 1f / 3),
            ),
        ),
        grid("2x2", "4 (2×2)", 2, 2),
        spans("1+5", "1 big + 5 small", 3, 3, listOf(Span(0, 0, 2, 2))),
        spans("1+7", "1 big + 7 small", 4, 4, listOf(Span(0, 0, 3, 3))),
        grid("2x4", "8 (2 rows × 4)", 4, 2),
        grid("3x3", "9 (3×3)", 3, 3),
        spans("2+8", "2 big + 8 small", 4, 4, listOf(Span(0, 0, 2, 2), Span(2, 0, 2, 2))),
        spans("1+12", "1 big centre + 12", 4, 4, listOf(Span(1, 1, 2, 2))),
        grid("4x4", "16 (4×4)", 4, 4),
    )

    val DEFAULT: ScreenLayout = ALL.first { it.id == "2x2" }

    fun byId(id: String?): ScreenLayout = ALL.firstOrNull { it.id == id } ?: DEFAULT

    private data class Span(val col: Int, val row: Int, val cols: Int, val rows: Int)

    private fun grid(id: String, label: String, cols: Int, rows: Int) = spans(id, label, cols, rows, emptyList())

    /**
     * A [cols] x [rows] grid where [bigTiles] each merge several cells; every cell not covered by a
     * big tile becomes a small tile, filled in reading order after the big ones.
     */
    private fun spans(id: String, label: String, cols: Int, rows: Int, bigTiles: List<Span>): ScreenLayout {
        val covered = Array(rows) { BooleanArray(cols) }
        val cells = ArrayList<Cell>()
        for (span in bigTiles) {
            for (r in span.row until span.row + span.rows) for (c in span.col until span.col + span.cols) covered[r][c] = true
            cells += Cell(span.col.toFloat() / cols, span.row.toFloat() / rows, span.cols.toFloat() / cols, span.rows.toFloat() / rows)
        }
        for (r in 0 until rows) for (c in 0 until cols) {
            if (!covered[r][c]) cells += Cell(c.toFloat() / cols, r.toFloat() / rows, 1f / cols, 1f / rows)
        }
        return ScreenLayout(id, label, cells)
    }
}

/** Splits an ordered camera list into pages that each fill one layout. */
object Paging {
    fun pageCount(cameraCount: Int, tilesPerPage: Int): Int =
        if (cameraCount <= 0) 1 else (cameraCount + tilesPerPage - 1) / tilesPerPage

    fun clampPage(page: Int, cameraCount: Int, tilesPerPage: Int): Int =
        page.coerceIn(0, pageCount(cameraCount, tilesPerPage) - 1)

    /** Index of the first camera on [page]. */
    fun firstIndex(page: Int, tilesPerPage: Int): Int = page * tilesPerPage
}
