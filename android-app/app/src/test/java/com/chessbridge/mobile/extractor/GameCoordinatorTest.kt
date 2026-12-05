package com.chessbridge.mobile.extractor

import android.content.Context
import com.chessbridge.mobile.chess.ShadowGameManager
import com.chessbridge.mobile.data.BoardStateRepository
import com.chessbridge.mobile.data.BridgeMode
import com.chessbridge.mobile.data.BridgeState
import com.chessbridge.mobile.data.PlayerColor
import com.chessbridge.mobile.data.RawBoardSnapshot
import com.chessbridge.mobile.engine.StockfishAnalysis
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Square
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GameCoordinatorTest {

    @Before
    fun setUp() {
        BoardStateRepository.clearAll()
        BoardStateRepository.setEngineRunning(true)
    }

    private fun makeBoardAfter(vararg ucis: String): Map<String, String> {
        val b = Board()
        for (uci in ucis) {
            val from = Square.fromValue(uci.substring(0, 2).uppercase())
            val to = Square.fromValue(uci.substring(2, 4).uppercase())
            val m = b.legalMoves().first { it.from == from && it.to == to }
            b.doMove(m)
        }
        return ShadowGameManager.boardToMap(b)
    }

    private fun stubCoordinator(): GameCoordinator {
        return GameCoordinator(
            appContext = null,
            analyzer = { fen ->
                StockfishAnalysis(
                    uci = if (fen.contains(" b ")) "e7e5" else "g1f3",
                    evalText = "+0.25",
                    evalCp = 25,
                    evalMate = null,
                    depth = 16,
                    elapsedMs = 210L
                )
            },
            cancelAnalyzer = {}
        )
    }

    @Test
    fun tier2DetectsBlackWhenFirstMoveOccursWithoutUserTap() {
        val coordinator = stubCoordinator()
        // White plays e2e4 without user tap -> user is Black
        coordinator.processSnapshot(
            RawBoardSnapshot(
                pieces = makeBoardAfter("e2e4"),
                orientationWhiteBottom = null,
                uiTurnHint = null,
                userTappedRecently = false,
                source = BridgeMode.SHIZUKU_ACCESSIBILITY
            )
        )
        assertEquals(PlayerColor.BLACK, BoardStateRepository.playerColor.value)
        Thread.sleep(150)
        val state = BoardStateRepository.bridgeState.value
        assertTrue("Expected Suggestion for Black, got $state", state is BridgeState.Suggestion)
        assertEquals("e7e5", (state as BridgeState.Suggestion).uci)
    }

    @Test
    fun tier2DetectsWhiteWhenFirstMoveOccursWithUserTap() {
        val coordinator = stubCoordinator()
        coordinator.processSnapshot(
            RawBoardSnapshot(
                pieces = makeBoardAfter("e2e4"),
                orientationWhiteBottom = null,
                uiTurnHint = null,
                userTappedRecently = true,
                source = BridgeMode.SHIZUKU_ACCESSIBILITY
            )
        )
        assertEquals(PlayerColor.WHITE, BoardStateRepository.playerColor.value)
        assertTrue(BoardStateRepository.bridgeState.value is BridgeState.WaitingForOpponent)

        // Opponent plays e7e5 -> now White's turn -> Suggestion
        coordinator.processSnapshot(
            RawBoardSnapshot(
                pieces = makeBoardAfter("e2e4", "e7e5"),
                orientationWhiteBottom = null,
                uiTurnHint = null,
                userTappedRecently = false,
                source = BridgeMode.SHIZUKU_ACCESSIBILITY
            )
        )
        Thread.sleep(150)
        val state = BoardStateRepository.bridgeState.value
        assertTrue("Expected Suggestion for White, got $state", state is BridgeState.Suggestion)
        assertEquals("Nf3", (state as BridgeState.Suggestion).san)
    }

    @Test
    fun tier1DetectsColorFromOrientationAndRecoversFromUserDeviation() {
        val coordinator = stubCoordinator()
        // Tier 1: White at bottom -> WHITE
        coordinator.processSnapshot(
            RawBoardSnapshot(
                pieces = ShadowGameManager.boardToMap(Board()),
                orientationWhiteBottom = true,
                source = BridgeMode.SHIZUKU_ACCESSIBILITY
            )
        )
        assertEquals(PlayerColor.WHITE, BoardStateRepository.playerColor.value)

        // User deviates by playing d2d4 instead of suggested move -> no crash, waits for Black
        coordinator.processSnapshot(
            RawBoardSnapshot(
                pieces = makeBoardAfter("d2d4"),
                orientationWhiteBottom = true,
                source = BridgeMode.SHIZUKU_ACCESSIBILITY
            )
        )
        assertTrue(BoardStateRepository.bridgeState.value is BridgeState.WaitingForOpponent)
    }
}
