package com.chessbridge.mobile.ui

import android.app.Application
import android.content.Intent
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.chessbridge.mobile.data.BoardStateRepository
import com.chessbridge.mobile.data.BridgeMode
import com.chessbridge.mobile.data.BridgeState
import com.chessbridge.mobile.engine.StockfishEngine
import com.chessbridge.mobile.extractor.BoardStateExtractor
import com.chessbridge.mobile.mode.shizuku.ChessAccessibilityService
import com.chessbridge.mobile.mode.shizuku.ShizukuController
import com.chessbridge.mobile.overlay.OverlayService
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

sealed class MainUiEvent {
    data object RequestOverlayPermission : MainUiEvent()
    data class OpenIntent(val intent: Intent) : MainUiEvent()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val appCtx = application.applicationContext

    private val _events = MutableSharedFlow<MainUiEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<MainUiEvent> = _events.asSharedFlow()

    val activeMode: StateFlow<BridgeMode> = BoardStateRepository.activeMode
    val bridgeState: StateFlow<BridgeState> = BoardStateRepository.bridgeState
    val playerColor = BoardStateRepository.playerColor
    val statusLog: StateFlow<List<String>> = BoardStateRepository.statusLog
    val accessibilityConnected: StateFlow<Boolean> = BoardStateRepository.accessibilityConnected
    val engineRunning: StateFlow<Boolean> = BoardStateRepository.engineRunning
    val shizukuConnection = BoardStateRepository.shizukuConnection

    val shizukuController: ShizukuController = ShizukuController(
        appContext = appCtx,
        onAccessibilityReady = {
            if (BoardStateRepository.engineRunning.value) startOverlayIfPermitted()
        },
        onNeedAccessibilityFallback = {
            _events.tryEmit(
                MainUiEvent.OpenIntent(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            )
        },
        onBinderDead = {
            if (BoardStateRepository.engineRunning.value) {
                BoardStateRepository.updateState(
                    BridgeState.WaitingForGame(
                        BridgeMode.SHIZUKU_ACCESSIBILITY,
                        "Shizuku disconnected. Accessibility continues if enabled, or restart Shizuku."
                    )
                )
            }
        }
    )

    init {
        shizukuController.register()
    }

    fun onContinueViaShizuku() {
        BoardStateRepository.appendLog("Connecting via Shizuku (non-root)...")
        shizukuController.startMode()
    }

    fun onToggleEngine() {
        if (BoardStateRepository.engineRunning.value) {
            stopEngine()
        } else {
            startEngine()
        }
    }

    private fun startEngine() {
        if (!Settings.canDrawOverlays(appCtx)) {
            BoardStateRepository.appendLog("Overlay permission required before starting the engine")
            _events.tryEmit(MainUiEvent.RequestOverlayPermission)
            return
        }

        BoardStateRepository.setEngineRunning(true)
        BoardStateRepository.appendLog("Engine started")
        startOverlayIfPermitted()
        shizukuController.startMode()

        // Pre-warm Stockfish immediately so the first board update does not pay JNI init cost.
        viewModelScope.launch {
            val ready = StockfishEngine.ensureInitialized(appCtx)
            if (BoardStateRepository.engineRunning.value) {
                BoardStateRepository.appendLog(
                    if (ready) {
                        "Stockfish pre-warmed (depth 14, 500ms cap)"
                    } else {
                        "Stockfish pre-warm failed"
                    }
                )
            }
        }
    }

    private fun stopEngine() {
        BoardStateRepository.setEngineRunning(false)
        BoardStateExtractor.resetTracking()
        ChessAccessibilityService.requestDisable()
        StockfishEngine.release()
        OverlayService.stop(appCtx)
        shizukuController.stop()
        BoardStateRepository.clearAll()
        BoardStateRepository.appendLog("Engine stopped — Stockfish, overlay, and Accessibility halted")
    }

    fun onResetGame() {
        if (BoardStateRepository.engineRunning.value && Settings.canDrawOverlays(appCtx)) {
            appCtx.startService(
                Intent(appCtx, OverlayService::class.java).setAction(OverlayService.ACTION_RESET)
            )
        } else {
            BoardStateRepository.resetGameState()
        }
    }

    private fun startOverlayIfPermitted() {
        if (Settings.canDrawOverlays(appCtx)) {
            OverlayService.start(appCtx)
        } else {
            _events.tryEmit(MainUiEvent.RequestOverlayPermission)
        }
    }

    override fun onCleared() {
        shizukuController.unregister()
        super.onCleared()
    }
}
