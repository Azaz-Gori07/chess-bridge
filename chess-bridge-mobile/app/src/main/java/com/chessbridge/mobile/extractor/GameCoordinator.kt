package com.chessbridge.mobile.extractor

import android.content.Context
import android.util.Log
import com.chessbridge.mobile.chess.ShadowGameManager
import com.chessbridge.mobile.chess.ShadowSyncResult
import com.chessbridge.mobile.data.BoardStateRepository
import com.chessbridge.mobile.data.BridgeState
import com.chessbridge.mobile.data.PlayerColor
import com.chessbridge.mobile.data.RawBoardSnapshot
import com.chessbridge.mobile.engine.StockfishAnalysis
import com.chessbridge.mobile.engine.StockfishEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class GameCoordinator(
    private val appContext: Context?,
    private val analyzer: suspend (String) -> StockfishAnalysis? = { fen ->
        val ctx = appContext ?: error("Context required for StockfishEngine")
        StockfishEngine.analyze(ctx, fen)
    },
    private val cancelAnalyzer: () -> Unit = { StockfishEngine.cancelActiveSearch() }
) {
    companion object {
        private const val TAG = "GameCoordinator"
    }

    val shadowGame = ShadowGameManager()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var analysisJob: Job? = null

    fun attach() {
        BoardStateExtractor.onSnapshotSettled = { snapshot ->
            processSnapshot(snapshot)
        }
    }

    fun detach() {
        if (BoardStateExtractor.onSnapshotSettled != null) {
            BoardStateExtractor.onSnapshotSettled = null
        }
        analysisJob?.cancel()
        cancelAnalyzer()
    }

    fun reset() {
        analysisJob?.cancel()
        cancelAnalyzer()
        shadowGame.reset()
        BoardStateExtractor.resetTracking()
        BoardStateRepository.resetGameState()
    }

    @Synchronized
    fun processSnapshot(snapshot: RawBoardSnapshot) {
        val syncResult = if (!snapshot.fen.isNullOrBlank()) {
            shadowGame.applyFen(snapshot.fen)
        } else {
            shadowGame.applyBoardMap(snapshot.pieces)
        }

        when (syncResult) {
            is ShadowSyncResult.NoChange -> {
                maybeAnalyzeIfColorNewlyKnown(snapshot)
                return
            }
            is ShadowSyncResult.NoMatch -> {
                maybeAnalyzeIfColorNewlyKnown(snapshot)
                return
            }
            is ShadowSyncResult.NewGameReset -> {
                analysisJob?.cancel()
                cancelAnalyzer()
                BoardStateRepository.setPlayerColor(PlayerColor.UNKNOWN)
                BoardStateRepository.appendLog("New game detected (startpos)")
                val tier1Color = detectTier1Color(snapshot, nextTurn = PlayerColor.WHITE)
                if (tier1Color != PlayerColor.UNKNOWN) {
                    BoardStateRepository.setPlayerColor(tier1Color)
                }
                if (tier1Color == PlayerColor.WHITE) {
                    requestSuggestion(syncResult.fen, PlayerColor.WHITE)
                } else {
                    BoardStateRepository.updateState(
                        BridgeState.WaitingForGame(snapshot.source, "New game ready")
                    )
                }
                return
            }
            is ShadowSyncResult.MoveApplied -> {
                Log.i(TAG, "Move applied: ${syncResult.san} -> turn=${syncResult.nextTurn}")
                BoardStateRepository.appendLog("Move: ${syncResult.san} → ${syncResult.nextTurn.label}")

                if (syncResult.isGameOver) {
                    analysisJob?.cancel()
                    cancelAnalyzer()
                    BoardStateRepository.updateState(
                        BridgeState.GameOver(syncResult.gameOverReason ?: "Game Over", syncResult.fen)
                    )
                    return
                }

                val playerColor = resolvePlayerColor(
                    snapshot = snapshot,
                    nextTurn = syncResult.nextTurn,
                    plyCount = syncResult.plyCount
                )
                dispatchForTurn(syncResult.fen, syncResult.nextTurn, playerColor)
            }
            is ShadowSyncResult.PositionLoaded -> {
                BoardStateRepository.appendLog("Position synced (${syncResult.nextTurn.label} to move)")
                if (syncResult.isGameOver) {
                    analysisJob?.cancel()
                    cancelAnalyzer()
                    BoardStateRepository.updateState(
                        BridgeState.GameOver(syncResult.gameOverReason ?: "Game Over", syncResult.fen)
                    )
                    return
                }
                val playerColor = resolvePlayerColor(
                    snapshot = snapshot,
                    nextTurn = syncResult.nextTurn,
                    plyCount = 0
                )
                dispatchForTurn(syncResult.fen, syncResult.nextTurn, playerColor)
            }
        }
    }

    private fun maybeAnalyzeIfColorNewlyKnown(snapshot: RawBoardSnapshot) {
        val current = BoardStateRepository.playerColor.value
        val nextTurn = shadowGame.currentTurn()
        if (current == PlayerColor.UNKNOWN) {
            val tier1 = detectTier1Color(snapshot, nextTurn)
            if (tier1 != PlayerColor.UNKNOWN) {
                BoardStateRepository.setPlayerColor(tier1)
                if (tier1 == nextTurn) {
                    requestSuggestion(shadowGame.currentFen(), tier1)
                }
            }
        }
    }

    private fun resolvePlayerColor(
        snapshot: RawBoardSnapshot,
        nextTurn: PlayerColor,
        plyCount: Int
    ): PlayerColor {
        val cached = BoardStateRepository.playerColor.value
        if (cached != PlayerColor.UNKNOWN) return cached

        // Tier 1: Explicit UI turn banner or board orientation (bottom rank pieces)
        val tier1 = detectTier1Color(snapshot, nextTurn)
        if (tier1 != PlayerColor.UNKNOWN) {
            BoardStateRepository.setPlayerColor(tier1)
            return tier1
        }

        // Tier 2 Fallback: Observe first move out of startpos alongside user tap signal.
        // If White moved (plyCount == 1, nextTurn == BLACK) without a user tap -> user is BLACK.
        // If user tapped to play the first move -> user is WHITE.
        if (plyCount == 1 && nextTurn == PlayerColor.BLACK) {
            val inferred = if (snapshot.userTappedRecently) PlayerColor.WHITE else PlayerColor.BLACK
            BoardStateRepository.setPlayerColor(inferred)
            BoardStateRepository.appendLog(
                "Tier-2 color fallback: tap=${snapshot.userTappedRecently} -> ${inferred.label}"
            )
            return inferred
        }

        return PlayerColor.UNKNOWN
    }

    private fun detectTier1Color(snapshot: RawBoardSnapshot, nextTurn: PlayerColor): PlayerColor {
        snapshot.orientationWhiteBottom?.let { whiteAtBottom ->
            return if (whiteAtBottom) PlayerColor.WHITE else PlayerColor.BLACK
        }
        if (snapshot.uiTurnHint != null && nextTurn != PlayerColor.UNKNOWN) {
            return nextTurn
        }
        return PlayerColor.UNKNOWN
    }

    private fun dispatchForTurn(fen: String, nextTurn: PlayerColor, playerColor: PlayerColor) {
        if (playerColor == PlayerColor.UNKNOWN) {
            BoardStateRepository.updateState(
                BridgeState.WaitingForOpponent(fen, playerColor)
            )
            return
        }
        if (nextTurn == playerColor) {
            requestSuggestion(fen, playerColor)
        } else {
            analysisJob?.cancel()
            cancelAnalyzer()
            BoardStateRepository.updateState(
                BridgeState.WaitingForOpponent(fen, playerColor)
            )
        }
    }

    private fun requestSuggestion(fen: String, playerColor: PlayerColor) {
        // Stop can race with an in-flight snapshot; never restart Stockfish after shutdown.
        if (!BoardStateRepository.engineRunning.value) return
        analysisJob?.cancel()
        cancelAnalyzer()
        BoardStateRepository.updateState(BridgeState.Thinking(fen, playerColor))

        analysisJob = scope.launch {
            val analysis = analyzer(fen) ?: return@launch
            if (shadowGame.currentFen() != fen) {
                Log.d(TAG, "Discarding stale Stockfish result for $fen")
                return@launch
            }
            val san = shadowGame.uciToSan(fen, analysis.uci) ?: analysis.uci
            val from = analysis.uci.take(2)
            val to = analysis.uci.drop(2).take(2)
            val promo = analysis.uci.drop(4)

            BoardStateRepository.appendLog(
                "Suggest: $san (${analysis.uci}) ${analysis.evalText} d${analysis.depth} ${analysis.elapsedMs}ms"
            )
            BoardStateRepository.updateState(
                BridgeState.Suggestion(
                    san = san,
                    uci = analysis.uci,
                    from = from,
                    to = to,
                    promotion = promo,
                    evalText = analysis.evalText,
                    evalCp = analysis.evalCp,
                    depth = analysis.depth,
                    elapsedMs = analysis.elapsedMs,
                    playerColor = playerColor
                )
            )
        }
    }
}
