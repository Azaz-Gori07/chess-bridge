package com.chessbridge.mobile.chess

import com.chessbridge.mobile.data.PlayerColor
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShadowGameManagerTest {

    private fun playMapSequence(shadow: ShadowGameManager, movesUci: List<String>): ShadowSyncResult? {
        val ref = Board()
        var last: ShadowSyncResult? = null
        for (uci in movesUci) {
            val from = Square.fromValue(uci.substring(0, 2).uppercase())
            val to = Square.fromValue(uci.substring(2, 4).uppercase())
            val promo = uci.getOrNull(4)
            val m = ref.legalMoves().first {
                it.from == from && it.to == to &&
                    (promo == null || ShadowGameManager.pieceToToken(it.promotion)?.get(1) == promo)
            }
            ref.doMove(m)
            last = shadow.applyBoardMap(ShadowGameManager.boardToMap(ref))
            assertTrue("Expected MoveApplied for $uci, got $last", last is ShadowSyncResult.MoveApplied)
        }
        assertEquals(ref.fen, shadow.currentFen())
        return last
    }

    @Test
    fun syncs12ConsecutiveMovesIncludingCaptureAndKingsideCastling() {
        val shadow = ShadowGameManager()
        val line = listOf(
            "e2e4", "e7e5",
            "g1f3", "b8c6",
            "f1c4", "g8f6",
            "d2d4", "e5d4",
            "e1g1", // O-O
            "f6e4",
            "f1e1", "d7d5"
        )
        val last = playMapSequence(shadow, line) as ShadowSyncResult.MoveApplied
        assertEquals(12, last.plyCount)
        assertEquals(PlayerColor.WHITE, last.nextTurn)
        assertEquals("O-O", shadow.uciToSan("r1bqkb1r/pppp1ppp/2n2n2/4p3/2BPP3/5N2/PPP2PPP/RNBQK2R w KQkq - 2 5", "e1g1"))
    }

    @Test
    fun handlesEnPassantPromotionAndCheckmate() {
        val shadow = ShadowGameManager()
        // En passant: 1. e4 a6 2. e5 d5 3. exd6
        playMapSequence(shadow, listOf("e2e4", "a7a6", "e4e5", "d7d5", "e5d6"))

        // Reset and test promotion: 1. e4 d5 2. exd5 c6 3. dxc6 Nf6 4. cxb7 Nbd7 5. bxa8=Q
        shadow.reset()
        val promoRes = playMapSequence(
            shadow,
            listOf("e2e4", "d7d5", "e4d5", "c7c6", "d5c6", "g8f6", "c6b7", "b8d7", "b7a8q")
        ) as ShadowSyncResult.MoveApplied
        assertTrue(promoRes.san.contains("=Q"))

        // Reset and test underpromotion to Knight (=N): 1. e4 d5 2. exd5 c6 3. dxc6 Nf6 4. cxb7 Nbd7 5. bxa8=N
        shadow.reset()
        val knightPromoRes = playMapSequence(
            shadow,
            listOf("e2e4", "d7d5", "e4d5", "c7c6", "d5c6", "g8f6", "c6b7", "b8d7", "b7a8n")
        ) as ShadowSyncResult.MoveApplied
        assertTrue("Expected =N in ${knightPromoRes.san}", knightPromoRes.san.contains("=N"))

        // Reset and test Scholar's mate: 1. e4 e5 2. Bc4 Nc6 3. Qh5 Nf6 4. Qxf7#
        shadow.reset()
        val mateRes = playMapSequence(
            shadow,
            listOf("e2e4", "e7e5", "f1c4", "b8c6", "d1h5", "g8f6", "h5f7")
        ) as ShadowSyncResult.MoveApplied
        assertTrue(mateRes.isGameOver)
        assertEquals("Checkmate", mateRes.gameOverReason)
    }

    @Test
    fun autoResetsOnReturnToStartPos() {
        val shadow = ShadowGameManager()
        playMapSequence(shadow, listOf("e2e4", "e7e5"))
        val startMap = ShadowGameManager.boardToMap(Board())
        val resetRes = shadow.applyBoardMap(startMap)
        assertTrue(resetRes is ShadowSyncResult.NewGameReset)
        assertEquals(0, shadow.plyCount())
    }
}
