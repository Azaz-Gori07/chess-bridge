package com.chessbridge.mobile.mode.shizuku

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.chessbridge.mobile.data.BoardStateRepository
import com.chessbridge.mobile.extractor.BoardStateExtractor
import com.chessbridge.mobile.extractor.NodeRect
import com.chessbridge.mobile.extractor.UiNodeSnapshot

class ChessAccessibilityService : AccessibilityService() {

    companion object {
        private const val TAG = "ChessBridgeA11y"
        private const val CHESS_PKG = "com.chess"
        private const val MAX_NODES = 600

        @Volatile
        private var instance: ChessAccessibilityService? = null

        /** Stops the service from this process; no root or shell permission required. */
        fun requestDisable() {
            val service = instance ?: return
            BoardStateRepository.appendLog("Stopping ChessAccessibilityService")
            runCatching { service.disableSelf() }
                .onFailure { BoardStateRepository.appendLog("Accessibility stop failed: ${it.message}") }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "AccessibilityService connected")
        BoardStateRepository.setAccessibilityConnected(true)
        BoardStateRepository.appendLog("ChessAccessibilityService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        if (!BoardStateRepository.engineRunning.value) return
        val pkg = event.packageName?.toString()
        if (pkg != null && pkg != CHESS_PKG) return

        when (event.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                BoardStateExtractor.onUserInteraction()
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                val root = rootInActiveWindow ?: return
                val snapshots = ArrayList<UiNodeSnapshot>(128)
                collectNodes(root, snapshots)
                val parsed = BoardStateExtractor.extractFromAccessibilityNodes(snapshots)
                if (parsed.pieces.isNotEmpty()) {
                    Log.i(TAG, "Scraped ${parsed.pieces.size} pieces: ${parsed.pieces.entries.sortedBy { it.key }.take(8)}")
                } else {
                    val sample = snapshots.mapNotNull { it.contentDescription ?: it.text }
                        .filter { it.isNotBlank() }
                        .distinct()
                        .take(10)
                    if (sample.isNotEmpty()) {
                        Log.d(TAG, "Nodes(${snapshots.size}) sample: $sample")
                    }
                }
                BoardStateExtractor.onAccessibilityNodes(snapshots)
            }
        }
    }

    private fun collectNodes(node: AccessibilityNodeInfo, out: MutableList<UiNodeSnapshot>) {
        if (out.size >= MAX_NODES) return
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        out.add(
            UiNodeSnapshot(
                text = node.text?.toString(),
                contentDescription = node.contentDescription?.toString(),
                viewId = node.viewIdResourceName,
                className = node.className?.toString(),
                bounds = NodeRect(bounds.left, bounds.top, bounds.right, bounds.bottom)
            )
        )
        val count = node.childCount
        for (i in 0 until count) {
            if (out.size >= MAX_NODES) break
            val child = node.getChild(i) ?: continue
            collectNodes(child, out)
        }
    }

    override fun onInterrupt() {
        BoardStateRepository.setAccessibilityConnected(false)
        BoardStateRepository.appendLog("ChessAccessibilityService interrupted")
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        BoardStateRepository.setAccessibilityConnected(false)
        super.onDestroy()
    }
}
