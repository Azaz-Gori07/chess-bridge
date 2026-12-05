package com.chessbridge.mobile.mode.shizuku

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.chessbridge.mobile.data.BoardStateRepository
import com.chessbridge.mobile.extractor.AccessibilitySnapshotCache
import com.chessbridge.mobile.extractor.BoardStateExtractor
import com.chessbridge.mobile.extractor.NodeRect
import com.chessbridge.mobile.extractor.UiNodeSnapshot
import java.util.Locale
import kotlin.math.abs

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

    // Cached tree data: content changes re-read only the board container or the changed subtree.
    private var cachedSnapshots: List<UiNodeSnapshot> = emptyList()
    private var cachedBoardNode: AccessibilityNodeInfo? = null
    private var cachedBoardBounds: NodeRect? = null

    private data class CandidateNode(
        val node: AccessibilityNodeInfo,
        val snapshot: UiNodeSnapshot
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        resetCache()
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
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                handleContentChanged(event)
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                scanFullTree()
            }
        }
    }

    private fun handleContentChanged(event: AccessibilityEvent) {
        val boardBounds = cachedBoardBounds
        if (cachedSnapshots.isEmpty() || boardBounds == null) {
            scanFullTree()
            return
        }

        val source = event.source
        val sourceBounds = source?.let { nodeBounds(it) }
        if (sourceBounds == null || sourceBounds.isEmpty) {
            scanBoardContainer()
        } else if (boardBounds.intersects(sourceBounds)) {
            scanBoardContainer()
        } else {
            scanSubtree(source, sourceBounds)
        }
    }

    private fun scanFullTree() {
        val root = rootInActiveWindow ?: return
        val snapshots = ArrayList<UiNodeSnapshot>(128)
        val candidates = ArrayList<CandidateNode>(8)
        collectNodes(root, snapshots, candidates)
        cachedSnapshots = snapshots
        cachedBoardBounds = BoardStateExtractor.findBoardBounds(snapshots)
        cachedBoardNode = pickBoardNode(candidates, cachedBoardBounds)
        processSnapshots(snapshots)
    }

    private fun scanBoardContainer() {
        val boardNode = cachedBoardNode
        val boardBounds = cachedBoardBounds
        if (boardNode == null || boardBounds == null || !boardNode.refresh()) {
            scanFullTree()
            return
        }

        // The board can move after a rotation or layout change; fall back to a full scan.
        if (nodeBounds(boardNode) != boardBounds) {
            scanFullTree()
            return
        }

        val fresh = ArrayList<UiNodeSnapshot>(128)
        collectNodes(boardNode, fresh, null)
        cachedSnapshots = AccessibilitySnapshotCache.mergeRegion(cachedSnapshots, boardBounds, fresh)
        processSnapshots(cachedSnapshots)
    }

    private fun scanSubtree(source: AccessibilityNodeInfo, region: NodeRect) {
        val fresh = ArrayList<UiNodeSnapshot>(32)
        collectNodes(source, fresh, null)
        cachedSnapshots = AccessibilitySnapshotCache.mergeRegion(cachedSnapshots, region, fresh)
        processSnapshots(cachedSnapshots)
    }

    private fun processSnapshots(snapshots: List<UiNodeSnapshot>) {
        val parsed = BoardStateExtractor.extractFromAccessibilityNodes(snapshots)
        if (parsed.pieces.isNotEmpty()) {
            Log.d(TAG, "Scraped ${parsed.pieces.size} pieces from ${snapshots.size} cached nodes")
        } else if (Log.isLoggable(TAG, Log.DEBUG)) {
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

    private fun collectNodes(
        node: AccessibilityNodeInfo,
        out: MutableList<UiNodeSnapshot>,
        candidates: MutableList<CandidateNode>?
    ) {
        if (out.size >= MAX_NODES) return
        val snapshot = snapshotOf(node)
        out.add(snapshot)
        if (candidates != null && isBoardCandidate(snapshot)) {
            candidates.add(CandidateNode(node, snapshot))
        }
        val count = node.childCount
        for (i in 0 until count) {
            if (out.size >= MAX_NODES) break
            val child = node.getChild(i) ?: continue
            collectNodes(child, out, candidates)
        }
    }

    private fun snapshotOf(node: AccessibilityNodeInfo): UiNodeSnapshot {
        val bounds = nodeBounds(node)
        return UiNodeSnapshot(
            text = node.text?.toString(),
            contentDescription = node.contentDescription?.toString(),
            viewId = node.viewIdResourceName,
            className = node.className?.toString(),
            bounds = bounds
        )
    }

    private fun nodeBounds(node: AccessibilityNodeInfo): NodeRect {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        return NodeRect(rect.left, rect.top, rect.right, rect.bottom)
    }

    private fun isBoardCandidate(snapshot: UiNodeSnapshot): Boolean {
        val w = snapshot.bounds.width
        val h = snapshot.bounds.height
        if (w <= 0 || h <= 0) return false
        val square = abs(w - h) <= w * 0.15f
        if (!square) return false
        return w >= 300 || (w >= 240 && isNamedBoard(snapshot))
    }

    private fun isNamedBoard(snapshot: UiNodeSnapshot): Boolean {
        val id = snapshot.viewId?.lowercase(Locale.ROOT).orEmpty()
        val cls = snapshot.className?.lowercase(Locale.ROOT).orEmpty()
        return id.contains("board") || cls.contains("chessboard") || cls.contains("boardview")
    }

    private fun pickBoardNode(
        candidates: List<CandidateNode>,
        boardBounds: NodeRect?
    ): AccessibilityNodeInfo? {
        if (boardBounds == null || boardBounds.isEmpty) return null
        val exact = candidates.filter { it.snapshot.bounds == boardBounds }
        if (exact.isNotEmpty()) {
            return (exact.firstOrNull { isNamedBoard(it.snapshot) } ?: exact.first()).node
        }
        return candidates
            .filter { boardBounds.contains(it.snapshot.bounds) }
            .minByOrNull { it.snapshot.bounds.width.toLong() * it.snapshot.bounds.height }
            ?.node
    }

    private fun resetCache() {
        cachedSnapshots = emptyList()
        cachedBoardNode = null
        cachedBoardBounds = null
    }

    override fun onInterrupt() {
        BoardStateRepository.setAccessibilityConnected(false)
        BoardStateRepository.appendLog("ChessAccessibilityService interrupted")
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        resetCache()
        BoardStateRepository.setAccessibilityConnected(false)
        super.onDestroy()
    }
}
