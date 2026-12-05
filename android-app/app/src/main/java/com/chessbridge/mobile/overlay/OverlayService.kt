package com.chessbridge.mobile.overlay

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.chessbridge.mobile.R
import com.chessbridge.mobile.data.BoardStateRepository
import com.chessbridge.mobile.data.BridgeState
import com.chessbridge.mobile.extractor.GameCoordinator
import com.chessbridge.mobile.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs

class OverlayService : Service() {

    companion object {
        const val ACTION_START = "com.chessbridge.mobile.action.START_OVERLAY"
        const val ACTION_STOP = "com.chessbridge.mobile.action.STOP_OVERLAY"
        const val ACTION_RESET = "com.chessbridge.mobile.action.RESET_GAME"
        private const val CHANNEL_ID = "chess_bridge_overlay"
        private const val NOTIFICATION_ID = 1001

        fun start(context: Context) {
            val intent = Intent(context, OverlayService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayService::class.java))
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var gameCoordinator: GameCoordinator? = null
    private var windowManager: WindowManager? = null
    private var overlayView: View? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private var tvSan: TextView? = null
    private var tvEval: TextView? = null
    private var tvMeta: TextView? = null
    private var evalBar: ProgressBar? = null
    private var btnLock: ImageButton? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Chess Bridge active"))
        BoardStateRepository.appendLog("OverlayService started")
        gameCoordinator = GameCoordinator(applicationContext).also { it.attach() }
        attachOverlayIfPermitted()
        observeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESET -> {
                gameCoordinator?.reset() ?: BoardStateRepository.resetGameState()
            }
            else -> {
                if (overlayView == null) attachOverlayIfPermitted()
            }
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        clampOverlayPosition()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        gameCoordinator?.detach()
        gameCoordinator = null
        // The engine outlives this service; MainViewModel releases it only on Stop Engine.
        detachOverlay()
        BoardStateRepository.appendLog("OverlayService stopped")
        super.onDestroy()
    }

    private fun observeState() {
        serviceScope.launch {
            combine(
                BoardStateRepository.bridgeState,
                BoardStateRepository.overlayLocked
            ) { state, locked -> state to locked }
                .collect { (state, locked) ->
                    renderOverlay(state, locked)
                }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun attachOverlayIfPermitted() {
        if (overlayView != null || !Settings.canDrawOverlays(this)) return
        val wm = getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        windowManager = wm

        val view = LayoutInflater.from(this).inflate(R.layout.overlay_suggestion, null)
        val density = resources.displayMetrics.density
        val widthPx = (210 * density).toInt()
        val heightPx = (60 * density).toInt()
        val topMarginPx = (28 * density).toInt()

        val params = WindowManager.LayoutParams(
            widthPx,
            heightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = 0
            y = topMarginPx
        }

        tvSan = view.findViewById(R.id.tvOverlaySan)
        tvEval = view.findViewById(R.id.tvOverlayEval)
        tvMeta = view.findViewById(R.id.tvOverlayMeta)
        evalBar = view.findViewById(R.id.evalBar)
        btnLock = view.findViewById(R.id.btnOverlayLock)

        btnLock?.setOnClickListener {
            val nowLocked = BoardStateRepository.toggleOverlayLocked()
            BoardStateRepository.appendLog(if (nowLocked) "Overlay locked" else "Overlay unlocked")
        }

        var startX = 0
        var startY = 0
        var touchStartX = 0f
        var touchStartY = 0f

        view.setOnTouchListener { _, event ->
            if (BoardStateRepository.overlayLocked.value) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchStartX).toInt()
                    val dy = (event.rawY - touchStartY).toInt()
                    if (abs(dx) > 2 || abs(dy) > 2) {
                        params.x = startX + dx
                        params.y = startY + dy
                        clampOverlayPosition()
                    }
                    true
                }
                else -> false
            }
        }

        view.visibility = View.GONE
        wm.addView(view, params)
        overlayView = view
        layoutParams = params
    }

    private fun renderOverlay(state: BridgeState, locked: Boolean) {
        val view = overlayView ?: run {
            attachOverlayIfPermitted()
            overlayView ?: return
        }

        btnLock?.setColorFilter(if (locked) Color.parseColor("#F5B942") else Color.parseColor("#9AA0AA"))

        when (state) {
            is BridgeState.Suggestion -> {
                view.visibility = View.VISIBLE
                tvSan?.text = state.san
                tvSan?.setTextColor(Color.parseColor("#4AD07A"))
                tvEval?.text = state.evalText
                val promoSuffix = if (state.promotion.isNotEmpty()) "=${state.promotion.uppercase()}" else ""
                tvMeta?.text = "${state.from}→${state.to}$promoSuffix · d${state.depth} · ${state.elapsedMs}ms"
                val progress = computeEvalProgress(state.evalCp, state.evalText)
                evalBar?.progress = progress
            }
            is BridgeState.Thinking -> {
                view.visibility = View.VISIBLE
                tvSan?.text = "..."
                tvSan?.setTextColor(Color.parseColor("#5AA8FF"))
                tvEval?.text = state.playerColor.label
                tvMeta?.text = "Stockfish thinking..."
            }
            is BridgeState.GameOver -> {
                view.visibility = View.VISIBLE
                tvSan?.text = "End"
                tvSan?.setTextColor(Color.parseColor("#F5B942"))
                tvEval?.text = ""
                tvMeta?.text = state.reason
            }
            is BridgeState.Error -> {
                view.visibility = View.VISIBLE
                tvSan?.text = "Err"
                tvSan?.setTextColor(Color.parseColor("#FF6B6B"))
                tvEval?.text = ""
                tvMeta?.text = state.message
            }
            is BridgeState.Idle,
            is BridgeState.WaitingForGame,
            is BridgeState.WaitingForOpponent -> {
                // Auto-hide when not the user's turn or no active suggestion
                view.visibility = View.GONE
            }
        }
    }

    internal fun computeEvalProgress(evalCp: Int?, evalText: String): Int {
        if (evalText.startsWith("#")) return 100
        if (evalText.startsWith("-#")) return 0
        val cp = evalCp ?: return 50
        return (50 + (cp / 20)).coerceIn(5, 95)
    }

    private fun clampOverlayPosition() {
        val wm = windowManager ?: return
        val view = overlayView ?: return
        val params = layoutParams ?: return
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay?.getMetrics(dm)
        val screenW = dm.widthPixels.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val screenH = dm.heightPixels.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels

        val maxHalfX = ((screenW - params.width) / 2).coerceAtLeast(0)
        val maxY = (screenH - params.height).coerceAtLeast(0)
        params.x = params.x.coerceIn(-maxHalfX, maxHalfX)
        params.y = params.y.coerceIn(0, maxY)
        try {
            wm.updateViewLayout(view, params)
        } catch (_: Throwable) {
        }
    }

    private fun detachOverlay() {
        val view = overlayView ?: return
        try {
            windowManager?.removeViewImmediate(view)
        } catch (_: Throwable) {
        }
        overlayView = null
        layoutParams = null
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Chess Bridge Service",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Keeps the Chess Bridge floating suggestion overlay active"
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(content: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setContentTitle("Chess Bridge Mobile")
            .setContentText(content)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }
}
