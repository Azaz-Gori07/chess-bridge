package com.chessbridge.mobile.extractor

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.chessbridge.mobile.chess.ShadowGameManager
import com.chessbridge.mobile.data.BoardStateRepository
import com.chessbridge.mobile.data.BridgeMode
import com.chessbridge.mobile.data.BridgeState
import com.chessbridge.mobile.data.PlayerColor
import com.chessbridge.mobile.data.RawBoardSnapshot
import com.chessbridge.mobile.engine.StockfishEngine
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Square
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FullLoopIntegrationTest {

    @After
    fun tearDown() {
        StockfishEngine.release()
        BoardStateRepository.clearAll()
    }

    @Test
    fun fortyPlyGameWithRealStockfishJniZeroSyncLoss() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(StockfishEngine.ensureInitialized(context))

        BoardStateRepository.clearAll()
        BoardStateRepository.setEngineRunning(true)
        val coordinator = GameCoordinator(context)
        val realBoard = Board()

        // Initialize with White at bottom (Tier 1)
        coordinator.processSnapshot(
            RawBoardSnapshot(
                pieces = ShadowGameManager.boardToMap(realBoard),
                orientationWhiteBottom = true,
                source = BridgeMode.SHIZUKU_ACCESSIBILITY
            )
        )
        assertEquals(PlayerColor.WHITE, BoardStateRepository.playerColor.value)

        var plies = 0
        var maxLatencyMs = 0L
        while (plies < 40 && !realBoard.isMated && !realBoard.isDraw) {
            // Wait for Stockfish suggestion on White's turn
            var suggestion: BridgeState.Suggestion? = null
            for (i in 0 until 40) {
                val st = BoardStateRepository.bridgeState.value
                if (st is BridgeState.Suggestion) {
                    suggestion = st
                    break
                }
                delay(100)
            }
            assertTrue("Timed out waiting for suggestion at ply $plies", suggestion != null)
            maxLatencyMs = maxOf(maxLatencyMs, suggestion!!.elapsedMs)
            assertTrue("Stockfish latency >= 800ms: ${suggestion.elapsedMs}", suggestion.elapsedMs < 800L)

            // User plays suggested move
            val from = Square.fromValue(suggestion.from.uppercase())
            val to = Square.fromValue(suggestion.to.uppercase())
            val promo = suggestion.promotion.firstOrNull()
            val wMove = realBoard.legalMoves().first {
                it.from == from && it.to == to &&
                    (promo == null || ShadowGameManager.pieceToToken(it.promotion)?.get(1) == promo)
            }
            realBoard.doMove(wMove)
            plies++
            coordinator.processSnapshot(
                RawBoardSnapshot(
                    pieces = ShadowGameManager.boardToMap(realBoard),
                    orientationWhiteBottom = true,
                    userTappedRecently = true,
                    source = BridgeMode.SHIZUKU_ACCESSIBILITY
                )
            )
            if (realBoard.isMated || realBoard.isDraw) break

            // Opponent plays deterministic legal move
            val bMoves = realBoard.legalMoves()
            realBoard.doMove(bMoves[bMoves.size / 2])
            plies++
            coordinator.processSnapshot(
                RawBoardSnapshot(
                    pieces = ShadowGameManager.boardToMap(realBoard),
                    orientationWhiteBottom = true,
                    userTappedRecently = false,
                    source = BridgeMode.SHIZUKU_ACCESSIBILITY
                )
            )
        }

        assertEquals(realBoard.fen, coordinator.shadowGame.currentFen())
        assertTrue("Expected >= 10 plies played, got $plies", plies >= 10)
        Log.i("FullLoopIntegrationTest", "plies=$plies maxLatency=${maxLatencyMs}ms")
        assertTrue("Expected max latency < 800ms, got ${maxLatencyMs}ms", maxLatencyMs < 800L)
    }
}
