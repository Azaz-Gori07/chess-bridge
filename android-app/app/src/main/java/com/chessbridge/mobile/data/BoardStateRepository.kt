package com.chessbridge.mobile.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object BoardStateRepository {
    private const val MAX_LOGS = 80
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _activeMode = MutableStateFlow(BridgeMode.NONE)
    val activeMode: StateFlow<BridgeMode> = _activeMode.asStateFlow()

    private val _playerColor = MutableStateFlow(PlayerColor.UNKNOWN)
    val playerColor: StateFlow<PlayerColor> = _playerColor.asStateFlow()

    private val _bridgeState = MutableStateFlow<BridgeState>(BridgeState.Idle)
    val bridgeState: StateFlow<BridgeState> = _bridgeState.asStateFlow()

    private val _statusLog = MutableStateFlow<List<String>>(emptyList())
    val statusLog: StateFlow<List<String>> = _statusLog.asStateFlow()

    private val _overlayLocked = MutableStateFlow(false)
    val overlayLocked: StateFlow<Boolean> = _overlayLocked.asStateFlow()

    private val _lastSnapshot = MutableStateFlow<RawBoardSnapshot?>(null)
    val lastSnapshot: StateFlow<RawBoardSnapshot?> = _lastSnapshot.asStateFlow()

    private val _accessibilityConnected = MutableStateFlow(false)
    val accessibilityConnected: StateFlow<Boolean> = _accessibilityConnected.asStateFlow()

    private val _engineRunning = MutableStateFlow(false)
    val engineRunning: StateFlow<Boolean> = _engineRunning.asStateFlow()

    private val _shizukuConnection = MutableStateFlow(ShizukuConnection.DISCONNECTED)
    val shizukuConnection: StateFlow<ShizukuConnection> = _shizukuConnection.asStateFlow()

    fun setMode(mode: BridgeMode) {
        _activeMode.value = mode
    }

    fun setPlayerColor(color: PlayerColor) {
        if (_playerColor.value != color) {
            _playerColor.value = color
            if (color != PlayerColor.UNKNOWN) {
                appendLog("Detected player color: ${color.label}")
            }
        }
    }

    fun updateState(state: BridgeState) {
        _bridgeState.value = state
    }

    fun updateSnapshot(snapshot: RawBoardSnapshot) {
        _lastSnapshot.value = snapshot
    }

    fun setAccessibilityConnected(connected: Boolean) {
        _accessibilityConnected.value = connected
    }

    fun setEngineRunning(running: Boolean) {
        _engineRunning.value = running
    }

    fun setShizukuConnection(state: ShizukuConnection) {
        _shizukuConnection.value = state
    }

    fun toggleOverlayLocked(): Boolean {
        val next = !_overlayLocked.value
        _overlayLocked.value = next
        return next
    }

    fun appendLog(message: String) {
        val ts = timeFormat.format(Date())
        val entry = "[$ts] $message"
        val updated = (_statusLog.value + entry).takeLast(MAX_LOGS)
        _statusLog.value = updated
    }

    fun resetGameState() {
        _playerColor.value = PlayerColor.UNKNOWN
        val mode = _activeMode.value
        _bridgeState.value = if (mode == BridgeMode.NONE) {
            BridgeState.Idle
        } else {
            BridgeState.WaitingForGame(mode, "Shadow game reset. Open a Chess.com game...")
        }
        appendLog("Game state reset")
    }

    fun clearAll() {
        _activeMode.value = BridgeMode.NONE
        _playerColor.value = PlayerColor.UNKNOWN
        _bridgeState.value = BridgeState.Idle
        _lastSnapshot.value = null
        _engineRunning.value = false
        _accessibilityConnected.value = false
    }
}
