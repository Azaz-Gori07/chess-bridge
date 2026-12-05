package com.chessbridge.mobile.chess

import com.chessbridge.mobile.data.PlayerColor
import com.github.bhlangonijr.chesslib.Board
import com.github.bhlangonijr.chesslib.Piece
import com.github.bhlangonijr.chesslib.PieceType
import com.github.bhlangonijr.chesslib.Side
import com.github.bhlangonijr.chesslib.Square
import com.github.bhlangonijr.chesslib.move.Move
import com.github.bhlangonijr.chesslib.move.MoveList

sealed class ShadowSyncResult {
    data object NoChange : ShadowSyncResult()
    data object NoMatch : ShadowSyncResult()
    data class NewGameReset(val fen: String) : ShadowSyncResult()
    data class MoveApplied(
        val san: String,
        val uci: String,
        val fen: String,
        val nextTurn: PlayerColor,
        val plyCount: Int,
        val isGameOver: Boolean,
        val gameOverReason: String?
    ) : ShadowSyncResult()
    data class PositionLoaded(
        val fen: String,
        val nextTurn: PlayerColor,
        val isGameOver: Boolean,
        val gameOverReason: String?
    ) : ShadowSyncResult()
}

class ShadowGameManager {
    private var board = Board()
    private val moveHistory = mutableListOf<Move>()
    private val initialBoardMap = boardToMap(Board())

    @Synchronized
    fun reset() {
        board = Board()
        moveHistory.clear()
    }

    @Synchronized
    fun currentFen(): String = board.fen

    @Synchronized
    fun currentTurn(): PlayerColor = when (board.sideToMove) {
        Side.WHITE -> PlayerColor.WHITE
        Side.BLACK -> PlayerColor.BLACK
        else -> PlayerColor.UNKNOWN
    }

    @Synchronized
    fun plyCount(): Int = moveHistory.size

    @Synchronized
    fun isAtStartPos(): Boolean = boardMatches(board, initialBoardMap)

    @Synchronized
    fun applyBoardMap(map: Map<String, String>): ShadowSyncResult {
        if (map.isEmpty()) return ShadowSyncResult.NoMatch
        if (boardMatches(board, map)) return ShadowSyncResult.NoChange

        val legalMoves = board.legalMoves()
        for (move in legalMoves) {
            val clone = board.clone()
            clone.doMove(move)
            if (boardMatches(clone, map)) {
                val san = computeSan(board, move)
                board.doMove(move)
                moveHistory.add(move)
                val over = isGameOver(board)
                return ShadowSyncResult.MoveApplied(
                    san = san,
                    uci = move.toString().lowercase(),
                    fen = board.fen,
                    nextTurn = currentTurn(),
                    plyCount = moveHistory.size,
                    isGameOver = over,
                    gameOverReason = gameOverReason(board)
                )
            }
        }

        if (moveHistory.isNotEmpty() && map == initialBoardMap) {
            reset()
            return ShadowSyncResult.NewGameReset(board.fen)
        }

        return ShadowSyncResult.NoMatch
    }

    @Synchronized
    fun applyFen(rawFen: String): ShadowSyncResult {
        val normalized = normalizeFen(rawFen) ?: return ShadowSyncResult.NoMatch
        val currentPlacement = board.fen.substringBefore(' ')
        val targetPlacement = normalized.substringBefore(' ')
        if (currentPlacement == targetPlacement && board.fen.split(' ').take(2) == normalized.split(' ').take(2)) {
            return ShadowSyncResult.NoChange
        }

        // First try matching via legal move from current position
        val targetBoard = Board()
        targetBoard.loadFromFen(normalized)
        val targetMap = boardToMap(targetBoard)
        val legalMatch = applyBoardMap(targetMap)
        if (legalMatch is ShadowSyncResult.MoveApplied || legalMatch is ShadowSyncResult.NewGameReset) {
            return legalMatch
        }

        // Direct FEN sync for mid-game attach or puzzle setup
        board = targetBoard
        moveHistory.clear()
        return ShadowSyncResult.PositionLoaded(
            fen = board.fen,
            nextTurn = currentTurn(),
            isGameOver = isGameOver(board),
            gameOverReason = gameOverReason(board)
        )
    }

    fun uciToSan(fen: String, uci: String): String? {
        if (uci.length < 4) return null
        return try {
            val temp = Board()
            temp.loadFromFen(fen)
            val fromSq = Square.fromValue(uci.substring(0, 2).uppercase())
            val toSq = Square.fromValue(uci.substring(2, 4).uppercase())
            val promoChar = uci.getOrNull(4)?.lowercaseChar()
            val match = temp.legalMoves().firstOrNull { m ->
                m.from == fromSq && m.to == toSq &&
                    (promoChar == null || pieceTypeChar(m.promotion.pieceType) == promoChar)
            } ?: return null
            computeSan(temp, match)
        } catch (_: Throwable) {
            null
        }
    }

    private fun computeSan(beforeBoard: Board, move: Move): String {
        val list = MoveList(beforeBoard.fen)
        list.add(move)
        return list.toSanArray().firstOrNull() ?: move.toString()
    }

    private fun isGameOver(b: Board): Boolean {
        return b.isMated || b.isStaleMate || b.isInsufficientMaterial || b.isRepetition || b.halfMoveCounter >= 100
    }

    private fun gameOverReason(b: Board): String? = when {
        b.isMated -> "Checkmate"
        b.isStaleMate -> "Stalemate"
        b.isInsufficientMaterial -> "Draw (insufficient material)"
        b.isRepetition -> "Draw (repetition)"
        b.halfMoveCounter >= 100 -> "Draw (50-move rule)"
        else -> null
    }

    private fun normalizeFen(raw: String): String? {
        val parts = raw.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (parts.isEmpty()) return null
        return when {
            parts.size >= 6 -> parts.take(6).joinToString(" ")
            parts.size == 4 -> (parts + listOf("0", "1")).joinToString(" ")
            parts.size == 2 -> (parts + listOf("-", "-", "0", "1")).joinToString(" ")
            parts.size == 1 -> "${parts[0]} w KQkq - 0 1"
            else -> null
        }
    }

    companion object {
        fun boardMatches(b: Board, map: Map<String, String>): Boolean {
            for (sq in Square.entries) {
                if (sq == Square.NONE) continue
                val key = sq.value().lowercase()
                val piece = b.getPiece(sq)
                val want = pieceToToken(piece)
                val got = map[key]
                if (want != got) return false
            }
            return true
        }

        fun boardToMap(b: Board): Map<String, String> {
            val out = linkedMapOf<String, String>()
            for (sq in Square.entries) {
                if (sq == Square.NONE) continue
                val tok = pieceToToken(b.getPiece(sq))
                if (tok != null) out[sq.value().lowercase()] = tok
            }
            return out
        }

        fun pieceToToken(piece: Piece): String? {
            if (piece == Piece.NONE) return null
            val c = when (piece.pieceSide) {
                Side.WHITE -> 'w'
                Side.BLACK -> 'b'
                else -> return null
            }
            val t = pieceTypeChar(piece.pieceType) ?: return null
            return "$c$t"
        }

        private fun pieceTypeChar(type: PieceType?): Char? = when (type) {
            PieceType.PAWN -> 'p'
            PieceType.KNIGHT -> 'n'
            PieceType.BISHOP -> 'b'
            PieceType.ROOK -> 'r'
            PieceType.QUEEN -> 'q'
            PieceType.KING -> 'k'
            else -> null
        }
    }
}
