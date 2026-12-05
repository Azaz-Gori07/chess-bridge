package com.chessbridge.mobile.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.chessbridge.mobile.data.BridgeState
import com.chessbridge.mobile.data.ShizukuConnection
import com.chessbridge.mobile.databinding.ActivityMainBinding
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val viewModel: MainViewModel by viewModels()

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* optional notification permission */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        requestNotificationPermissionIfNeeded()

        binding.btnShizuku.setOnClickListener { viewModel.onContinueViaShizuku() }
        binding.btnStartStop.setOnClickListener { viewModel.onToggleEngine() }
        binding.btnReset.setOnClickListener { viewModel.onResetGame() }
        binding.btnOverlayPerm.setOnClickListener { openOverlayPermission() }
        binding.btnA11ySettings.setOnClickListener {
            startActivity(viewModel.shizukuController.openAccessibilitySettingsIntent())
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(
                        viewModel.activeMode,
                        viewModel.bridgeState,
                        viewModel.playerColor,
                        viewModel.accessibilityConnected
                    ) { mode, state, color, a11y ->
                        Quad(mode, state, color, a11y)
                    }.collect { (mode, state, color, a11y) ->
                        binding.tvMode.text = "Mode: ${mode.label}"
                        binding.tvStatus.text = when (state) {
                            is BridgeState.Idle ->
                                "Status: Idle — connect via Shizuku, then start the engine"
                            is BridgeState.WaitingForGame -> "Status: ${state.detail}"
                            is BridgeState.Thinking -> "Status: Stockfish thinking (${state.playerColor.label})..."
                            is BridgeState.WaitingForOpponent -> "Status: Waiting for opponent..."
                            is BridgeState.Suggestion ->
                                "Play: ${state.san} (${state.uci}) | ${state.evalText} d${state.depth} (${state.elapsedMs}ms)"
                            is BridgeState.GameOver -> "Game Over: ${state.reason}"
                            is BridgeState.Error -> "Error: ${state.message}"
                        }
                        val overlayOk = Settings.canDrawOverlays(this@MainActivity)
                        binding.tvColor.text =
                            "Color: ${color.label} | A11y: ${if (a11y) "On" else "Off"} | Overlay: ${if (overlayOk) "OK" else "Missing"}"
                    }
                }
                launch {
                    combine(
                        viewModel.engineRunning,
                        viewModel.shizukuConnection
                    ) { running, connection -> running to connection }
                        .collect { (running, connection) ->
                            binding.btnStartStop.text =
                                if (running) "Stop Engine" else "Start Engine"
                            binding.tvConnectionStatus.text = connection.label
                            binding.tvConnectionStatus.setTextColor(connectionColor(connection))
                        }
                }
                launch {
                    viewModel.statusLog.collect { lines ->
                        binding.tvLog.text = if (lines.isEmpty()) "Ready." else lines.asReversed().joinToString("\n")
                    }
                }
                launch {
                    viewModel.events.collect { event ->
                        when (event) {
                            is MainUiEvent.RequestOverlayPermission -> openOverlayPermission()
                            is MainUiEvent.OpenIntent -> startActivity(event.intent)
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val overlayOk = Settings.canDrawOverlays(this)
        val a11yOk = viewModel.shizukuController.isAccessibilityEnabled()
        if (overlayOk && viewModel.engineRunning.value) {
            com.chessbridge.mobile.overlay.OverlayService.start(this)
        }
        binding.tvColor.text =
            "Color: ${viewModel.playerColor.value.label} | A11y: ${if (a11yOk) "On" else "Off"} | Overlay: ${if (overlayOk) "OK" else "Missing"}"
    }

    private fun connectionColor(connection: ShizukuConnection): Int = when (connection) {
        ShizukuConnection.DISCONNECTED -> Color.parseColor("#9AA0AA")
        ShizukuConnection.CONNECTING -> Color.parseColor("#F5B942")
        ShizukuConnection.CONNECTED -> Color.parseColor("#4AD07A")
    }

    private fun openOverlayPermission() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)
}
