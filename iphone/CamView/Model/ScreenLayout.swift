import CoreGraphics

/// One tile of a layout, in fractions of the video area (0...1).
struct Cell: Equatable {
    let left: CGFloat
    let top: CGFloat
    let width: CGFloat
    let height: CGFloat

    var right: CGFloat { left + width }
    var bottom: CGFloat { top + height }

    func frame(in size: CGSize) -> CGRect {
        CGRect(x: left * size.width, y: top * size.height, width: width * size.width, height: height * size.height)
    }
}

/// A multi-camera arrangement, like the split-screen modes of an NVR. Cells are ordered: cell 0 shows
/// the first camera of the page, cell 1 the second, and so on (big tiles come first).
struct ScreenLayout: Identifiable, Equatable {
    let id: String
    let label: String
    let cells: [Cell]

    var size: Int { cells.count }
}

/// The same layouts as the Android TV app, under the same ids.
enum LayoutCatalog {
    static let single = grid("1", "Single camera", cols: 1, rows: 1)

    static let all: [ScreenLayout] = [
        single,
        grid("1x2", "2 side by side", cols: 2, rows: 1),
        spans("1+2", "1 big + 2 small", cols: 3, rows: 2, big: [Span(col: 0, row: 0, cols: 2, rows: 2)]),
        ScreenLayout(id: "2+1", label: "2 big + 1 small", cells: [
            Cell(left: 0, top: 0, width: 0.5, height: 2.0 / 3),
            Cell(left: 0.5, top: 0, width: 0.5, height: 2.0 / 3),
            Cell(left: 1.0 / 3, top: 2.0 / 3, width: 1.0 / 3, height: 1.0 / 3),
        ]),
        grid("2x2", "4 (2×2)", cols: 2, rows: 2),
        spans("1+5", "1 big + 5 small", cols: 3, rows: 3, big: [Span(col: 0, row: 0, cols: 2, rows: 2)]),
        spans("1+7", "1 big + 7 small", cols: 4, rows: 4, big: [Span(col: 0, row: 0, cols: 3, rows: 3)]),
        grid("2x4", "8 (2 rows × 4)", cols: 4, rows: 2),
        grid("3x3", "9 (3×3)", cols: 3, rows: 3),
        spans("2+8", "2 big + 8 small", cols: 4, rows: 4, big: [Span(col: 0, row: 0, cols: 2, rows: 2), Span(col: 2, row: 0, cols: 2, rows: 2)]),
        spans("1+12", "1 big centre + 12", cols: 4, rows: 4, big: [Span(col: 1, row: 1, cols: 2, rows: 2)]),
        grid("4x4", "16 (4×4)", cols: 4, rows: 4),
    ]

    static let defaultLayout: ScreenLayout = all.first { $0.id == "2x2" }!

    static func byId(_ id: String?) -> ScreenLayout {
        all.first { $0.id == id } ?? defaultLayout
    }

    private struct Span {
        let col: Int, row: Int, cols: Int, rows: Int
    }

    private static func grid(_ id: String, _ label: String, cols: Int, rows: Int) -> ScreenLayout {
        spans(id, label, cols: cols, rows: rows, big: [])
    }

    /// A `cols` x `rows` grid where `big` tiles each merge several cells; every cell not covered by a
    /// big tile becomes a small tile, filled in reading order after the big ones.
    private static func spans(_ id: String, _ label: String, cols: Int, rows: Int, big: [Span]) -> ScreenLayout {
        var covered = Array(repeating: Array(repeating: false, count: cols), count: rows)
        var cells: [Cell] = []
        let c = CGFloat(cols), r = CGFloat(rows)
        for span in big {
            for row in span.row..<(span.row + span.rows) {
                for col in span.col..<(span.col + span.cols) { covered[row][col] = true }
            }
            cells.append(Cell(left: CGFloat(span.col) / c, top: CGFloat(span.row) / r, width: CGFloat(span.cols) / c, height: CGFloat(span.rows) / r))
        }
        for row in 0..<rows {
            for col in 0..<cols where !covered[row][col] {
                cells.append(Cell(left: CGFloat(col) / c, top: CGFloat(row) / r, width: 1 / c, height: 1 / r))
            }
        }
        return ScreenLayout(id: id, label: label, cells: cells)
    }
}

/// Splits an ordered camera list into pages that each fill one layout.
enum Paging {
    static func pageCount(cameraCount: Int, tilesPerPage: Int) -> Int {
        cameraCount <= 0 ? 1 : (cameraCount + tilesPerPage - 1) / tilesPerPage
    }

    static func clampPage(_ page: Int, cameraCount: Int, tilesPerPage: Int) -> Int {
        min(max(page, 0), pageCount(cameraCount: cameraCount, tilesPerPage: tilesPerPage) - 1)
    }

    /// Index of the first camera on `page`.
    static func firstIndex(page: Int, tilesPerPage: Int) -> Int { page * tilesPerPage }
}
