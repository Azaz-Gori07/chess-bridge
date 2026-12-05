package com.chessbridge.mobile.extractor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BoardStateExtractorTest {

    @Test
    fun parsesDiverseContentDescriptionsIntoCanonicalTokens() {
        assertEquals("e2" to "wp", BoardStateExtractor.parsePieceAndSquare("White Pawn on e2"))
        assertEquals("e4" to "wp", BoardStateExtractor.parsePieceAndSquare("e4, wp"))
        assertEquals("g8" to "bn", BoardStateExtractor.parsePieceAndSquare("Black Knight at g8"))
        assertEquals("d1" to "wq", BoardStateExtractor.parsePieceAndSquare("White queen d1"))
        assertEquals("a8" to "br", BoardStateExtractor.parsePieceAndSquare("br a8"))
        assertEquals("e1" to "wk", BoardStateExtractor.parsePieceAndSquare("♔ e1"))
        assertEquals("c7" to "bp", BoardStateExtractor.parsePieceAndSquare("Peón negro c7"))
        assertEquals("f1" to "wb", BoardStateExtractor.parsePieceAndSquare("Alfil blanco f1"))
    }

    @Test
    fun mapsBoundsToSquareForNormalAndFlippedBoards() {
        val board = NodeRect(0, 100, 800, 900) // 100x100 per square
        val topLeft = NodeRect(10, 110, 90, 190)
        assertEquals("a8", BoardStateExtractor.mapBoundsToSquare(topLeft, board, whiteBottom = true))
        assertEquals("h1", BoardStateExtractor.mapBoundsToSquare(topLeft, board, whiteBottom = false))

        val e2Rect = NodeRect(410, 710, 490, 790)
        assertEquals("e2", BoardStateExtractor.mapBoundsToSquare(e2Rect, board, whiteBottom = true))
    }

    @Test
    fun incrementalMergeReplacesOnlyChangedRegion() {
        val clock = UiNodeSnapshot(
            text = "00:12",
            contentDescription = null,
            viewId = "clock",
            className = "android.widget.TextView",
            bounds = NodeRect(0, 0, 200, 50)
        )
        val stalePiece = UiNodeSnapshot(
            text = null,
            contentDescription = "White Pawn on e2",
            viewId = null,
            className = "android.widget.ImageView",
            bounds = NodeRect(400, 700, 500, 800)
        )
        val freshPiece = stalePiece.copy(contentDescription = "White Pawn on e4")

        val merged = AccessibilitySnapshotCache.mergeRegion(
            cached = listOf(clock, stalePiece),
            changedRegion = NodeRect(350, 650, 550, 850),
            fresh = listOf(freshPiece)
        )

        assertEquals(2, merged.size)
        assertTrue(merged.contains(clock))
        assertTrue(merged.contains(freshPiece))
        assertFalse(merged.contains(stalePiece))
    }

    @Test
    fun extracts32PiecesFromAccessibilityNodeTreeWithMixedEncodings() {
        val nodes = mutableListOf<UiNodeSnapshot>()
        val boardRect = NodeRect(0, 200, 800, 1000)
        nodes += UiNodeSnapshot(
            text = null,
            contentDescription = "Chess Board",
            viewId = "com.chess:id/chess_board",
            className = "com.chess.chessboard.BoardView",
            bounds = boardRect
        )
        nodes += UiNodeSnapshot(
            text = "Your turn",
            contentDescription = null,
            viewId = "com.chess:id/turn_banner",
            className = "android.widget.TextView",
            bounds = NodeRect(0, 100, 800, 180)
        )

        val files = "abcdefgh"
        val backRank = listOf('r', 'n', 'b', 'q', 'k', 'b', 'n', 'r')
        for (col in 0..7) {
            val f = files[col]
            nodes += UiNodeSnapshot(
                text = null,
                contentDescription = "Black ${kindName(backRank[col])}",
                viewId = null,
                className = "android.widget.ImageView",
                bounds = cellRect(boardRect, col, 0)
            )
            nodes += UiNodeSnapshot(
                text = null,
                contentDescription = "${f}7, bp",
                viewId = null,
                className = "android.widget.ImageView",
                bounds = cellRect(boardRect, col, 1)
            )
            nodes += UiNodeSnapshot(
                text = null,
                contentDescription = "White Pawn on ${f}2",
                viewId = null,
                className = "android.widget.ImageView",
                bounds = cellRect(boardRect, col, 6)
            )
            nodes += UiNodeSnapshot(
                text = null,
                contentDescription = "White ${kindName(backRank[col])} ${f}1",
                viewId = null,
                className = "android.widget.ImageView",
                bounds = cellRect(boardRect, col, 7)
            )
        }

        val extracted = BoardStateExtractor.extractFromAccessibilityNodes(nodes)
        assertEquals(32, extracted.pieces.size)
        assertEquals("wp", extracted.pieces["e2"])
        assertEquals("bk", extracted.pieces["e8"])
        assertEquals("wq", extracted.pieces["d1"])
        assertEquals(true, extracted.orientationWhiteBottom)
        assertNotNull(extracted.uiTurnHint)
    }

    private fun cellRect(board: NodeRect, col: Int, row: Int): NodeRect {
        val w = board.width / 8
        val h = board.height / 8
        val l = board.left + col * w + 5
        val t = board.top + row * h + 5
        return NodeRect(l, t, l + w - 10, t + h - 10)
    }

    private fun kindName(k: Char): String = when (k) {
        'r' -> "Rook"
        'n' -> "Knight"
        'b' -> "Bishop"
        'q' -> "Queen"
        'k' -> "King"
        else -> "Pawn"
    }
}
