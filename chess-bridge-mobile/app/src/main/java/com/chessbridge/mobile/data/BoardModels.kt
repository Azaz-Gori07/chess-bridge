package com.chessbridge.mobile.data

enum class BridgeMode(val label: String) {
    NONE("Idle"),
    SHIZUKU_ACCESSIBILITY("Shizuku + Accessibility")
}

enum class ShizukuConnection(val label: String) {
    DISCONNECTED("Disconnected"),
    CONNECTING("Connecting..."),
    CONNECTED("Connected via Shizuku")
}

enum class PlayerColor(val code: String, val label: String) {
    UNKNOWN("?", "Auto-detecting"),
    WHITE("w", "White"),
    BLACK("b", "Black")
}

data class RawBoardSnapshot(
    val pieces: Map<String, String> = emptyMap(),
    val fen: String? = null,
    val orientationWhiteBottom: Boolean? = null,
    val uiTurnHint: PlayerColor? = null,
    val userTappedRecently: Boolean = false,
    val source: BridgeMode = BridgeMode.NONE,
    val timestampMs: Long = System.currentTimeMillis()
)

sealed class BridgeState {
    data object Idle : BridgeState()
    data class WaitingForGame(val mode: BridgeMode, val detail: String) : BridgeState()
    data class Thinking(val fen: String, val playerColor: PlayerColor) : BridgeState()
    data class WaitingForOpponent(val fen: String, val playerColor: PlayerColor) : BridgeState()
    data class Suggestion(
        val san: String,
        val uci: String,
        val from: String,
        val to: String,
        val promotion: String,
        val evalText: String,
        val evalCp: Int?,
        val depth: Int,
        val elapsedMs: Long,
        val playerColor: PlayerColor
    ) : BridgeState()
    data class GameOver(val reason: String, val fen: String) : BridgeState()
    data class Error(val message: String) : BridgeState()
}
