package com.chessbridge.mobile.extractor

import com.chessbridge.mobile.data.BoardStateRepository
import com.chessbridge.mobile.data.BridgeMode
import com.chessbridge.mobile.data.BridgeState
import com.chessbridge.mobile.data.PlayerColor
import com.chessbridge.mobile.data.RawBoardSnapshot
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.abs

data class NodeRect(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = width <= 0 || height <= 0
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val exactCenterX: Float get() = (left + right) / 2f
    val exactCenterY: Float get() = (top + bottom) / 2f

    fun contains(other: NodeRect): Boolean {
        if (other.isEmpty) return false
        return other.left >= left && other.top >= top &&
            other.right <= right && other.bottom <= bottom
    }

    fun intersects(other: NodeRect): Boolean {
        if (isEmpty || other.isEmpty) return false
        return left < other.right && right > other.left &&
            top < other.bottom && bottom > other.top
    }
}

data class UiNodeSnapshot(
    val text: String?,
    val contentDescription: String?,
    val viewId: String?,
    val className: String?,
    val bounds: NodeRect
)

internal object AccessibilitySnapshotCache {
    /** Replace only the cached nodes inside [changedRegion] with [fresh]. */
    fun mergeRegion(
        cached: List<UiNodeSnapshot>,
        changedRegion: NodeRect,
        fresh: List<UiNodeSnapshot>
    ): List<UiNodeSnapshot> {
        if (changedRegion.isEmpty) return fresh
        return cached.filterNot { changedRegion.contains(it.bounds) } + fresh
    }
}

object BoardStateExtractor {
    private const val DEBOUNCE_MS = 200L
    private const val SETTLE_RETRY_MS = 400L
    private const val TAP_WINDOW_MS = 2500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var debounceJob: Job? = null
    private var settleJob: Job? = null

    @Volatile
    private var lastUserTapMs: Long = 0L

    @Volatile
    private var lastEmittedSignature: String = ""

    @Volatile
    private var pendingSignature: String = ""

    @Volatile
    private var latestSnapshot: RawBoardSnapshot? = null

    var onSnapshotSettled: ((RawBoardSnapshot) -> Unit)? = null

    private val SQUARE_REGEX = Regex("""\b([a-h][1-8])\b""", RegexOption.IGNORE_CASE)
    private val TOKEN_REGEX = Regex("""\b([wb][pnbrqk])\b""", RegexOption.IGNORE_CASE)
    private val SQUARE_CLASS_REGEX = Regex("""square-(\d)(\d)""")

    private val UNICODE_PIECES = mapOf(
        '♙' to "wp", '♘' to "wn", '♗' to "wb", '♖' to "wr", '♕' to "wq", '♔' to "wk",
        '♟' to "bp", '♞' to "bn", '♝' to "bb", '♜' to "br", '♛' to "bq", '♚' to "bk"
    )

    private val WHITE_WORDS = setOf("white", "w", "blanco", "blanca", "blanc", "blanche", "weiss", "weiß", "branco", "branca", "beyaz")
    private val BLACK_WORDS = setOf("black", "b", "negro", "negra", "noir", "noire", "schwarz", "preto", "preta", "siyah")

    private val KIND_WORDS = mapOf(
        "pawn" to 'p', "peon" to 'p', "peón" to 'p', "pion" to 'p', "bauer" to 'p', "peao" to 'p', "peão" to 'p', "piyon" to 'p',
        "knight" to 'n', "caballo" to 'n', "cavalier" to 'n', "springer" to 'n', "cavalo" to 'n', "at" to 'n',
        "bishop" to 'b', "alfil" to 'b', "fou" to 'b', "laufer" to 'b', "läufer" to 'b', "bispo" to 'b', "fil" to 'b',
        "rook" to 'r', "torre" to 'r', "tour" to 'r', "turm" to 'r', "kale" to 'r',
        "queen" to 'q', "dama" to 'q', "reina" to 'q', "dame" to 'q', "rainha" to 'q', "vezir" to 'q',
        "king" to 'k', "rey" to 'k', "roi" to 'k', "konig" to 'k', "könig" to 'k', "rei" to 'k', "sah" to 'k', "şah" to 'k'
    )

    fun onUserInteraction(nowMs: Long = System.currentTimeMillis()) {
        lastUserTapMs = nowMs
    }

    fun isUserTapRecent(nowMs: Long = System.currentTimeMillis()): Boolean {
        return (nowMs - lastUserTapMs) <= TAP_WINDOW_MS
    }

    fun resetTracking() {
        debounceJob?.cancel()
        settleJob?.cancel()
        lastEmittedSignature = ""
        pendingSignature = ""
        latestSnapshot = null
        lastUserTapMs = 0L
    }

    fun onAccessibilityNodes(nodes: List<UiNodeSnapshot>) {
        if (nodes.isEmpty()) return
        val parsed = extractFromAccessibilityNodes(nodes)
        if (parsed.pieces.isEmpty()) return
        val withTap = parsed.copy(
            userTappedRecently = isUserTapRecent(parsed.timestampMs),
            source = BridgeMode.SHIZUKU_ACCESSIBILITY
        )
        scheduleEmit(withTap)
    }

    private fun scheduleEmit(snapshot: RawBoardSnapshot) {
        val sig = snapshotSignature(snapshot)
        latestSnapshot = snapshot
        // Do not starve the 200ms debounce / 400ms settle timers when unrelated UI nodes
        // (such as ticking clocks) emit identical board state repeatedly.
        if (sig == pendingSignature && (debounceJob?.isActive == true || settleJob?.isActive == true)) {
            return
        }
        pendingSignature = sig
        debounceJob?.cancel()
        settleJob?.cancel()
        debounceJob = scope.launch {
            delay(DEBOUNCE_MS)
            val current = latestSnapshot ?: return@launch
            emitIfChanged(current, isSettleCheck = false)

            // 400ms settle check for simultaneous multi-piece animations (e.g., castling)
            settleJob = scope.launch {
                delay(SETTLE_RETRY_MS)
                val settled = latestSnapshot ?: return@launch
                emitIfChanged(settled, isSettleCheck = true)
            }
        }
    }

    private fun emitIfChanged(snapshot: RawBoardSnapshot, isSettleCheck: Boolean) {
        val sig = snapshotSignature(snapshot)
        if (sig == lastEmittedSignature) return
        lastEmittedSignature = sig
        if (isSettleCheck) {
            Log.d("BoardStateExtractor", "400ms settle check emitted settled board (${snapshot.pieces.size} pieces)")
        }
        BoardStateRepository.updateSnapshot(snapshot)
        onSnapshotSettled?.invoke(snapshot) ?: run {
            if (snapshot.pieces.isNotEmpty()) {
                BoardStateRepository.appendLog(
                    "Scraped ${snapshot.pieces.size} pieces (${snapshot.source.label})"
                )
                BoardStateRepository.updateState(
                    BridgeState.WaitingForGame(
                        snapshot.source,
                        "Board detected (${snapshot.pieces.size} pieces)"
                    )
                )
            } else if (snapshot.fen != null) {
                BoardStateRepository.appendLog("Board FEN: ${snapshot.fen}")
            }
        }
    }

    private fun snapshotSignature(snapshot: RawBoardSnapshot): String {
        val pieceSig = snapshot.pieces.entries
            .sortedBy { it.key }
            .joinToString(",") { "${it.key}:${it.value}" }
        return "${snapshot.fen.orEmpty()}|$pieceSig"
    }

    fun extractFromAccessibilityNodes(nodes: List<UiNodeSnapshot>): RawBoardSnapshot {
        val boardBounds = findBoardBounds(nodes)
        var turnHint: PlayerColor? = null
        val explicitEntries = mutableListOf<Triple<String, String, NodeRect>>()
        val boundsOnlyEntries = mutableListOf<Pair<String, NodeRect>>()

        for (node in nodes) {
            val combined = listOfNotNull(node.contentDescription, node.text)
                .joinToString(" ")
                .trim()
            if (combined.isEmpty() && node.viewId.isNullOrEmpty()) continue

            val lower = combined.lowercase(Locale.ROOT)
            if (lower.contains("your turn") || lower.contains("it's your turn") || lower.contains("your move")) {
                turnHint = PlayerColor.UNKNOWN // marker that UI indicates active turn
            }

            val parsedPiece = parsePieceToken(combined, node.viewId)
            val parsedSquare = parseSquare(combined, node.viewId)

            if (parsedPiece != null && parsedSquare != null) {
                explicitEntries += Triple(parsedSquare, parsedPiece, node.bounds)
            } else if (parsedPiece != null && !node.bounds.isEmpty) {
                boundsOnlyEntries += Pair(parsedPiece, node.bounds)
            }
        }

        // Infer board orientation from explicit entries if available
        val inferredWhiteBottom = inferOrientationWhiteBottom(explicitEntries)

        val resultMap = linkedMapOf<String, String>()
        for ((sq, pc, _) in explicitEntries) {
            resultMap[sq] = pc
        }

        if (boundsOnlyEntries.isNotEmpty() && boardBounds != null && !boardBounds.isEmpty) {
            val whiteBottom = inferredWhiteBottom ?: true
            for ((pc, rect) in boundsOnlyEntries) {
                val sq = mapBoundsToSquare(rect, boardBounds, whiteBottom) ?: continue
                resultMap.putIfAbsent(sq, pc)
            }
        }

        return RawBoardSnapshot(
            pieces = resultMap,
            orientationWhiteBottom = inferredWhiteBottom,
            uiTurnHint = turnHint
        )
    }

    fun parsePieceAndSquare(
        rawText: String,
        viewId: String? = null,
        nodeBounds: NodeRect? = null,
        boardBounds: NodeRect? = null,
        whiteBottom: Boolean = true
    ): Pair<String, String>? {
        val piece = parsePieceToken(rawText, viewId) ?: return null
        val sq = parseSquare(rawText, viewId)
            ?: if (nodeBounds != null && boardBounds != null) {
                mapBoundsToSquare(nodeBounds, boardBounds, whiteBottom)
            } else {
                null
            }
        return if (sq != null) sq to piece else null
    }

    fun parsePieceToken(rawText: String, viewId: String? = null): String? {
        for (ch in rawText) {
            UNICODE_PIECES[ch]?.let { return it }
        }

        val tokenMatch = TOKEN_REGEX.find(rawText)
        if (tokenMatch != null) {
            val tok = tokenMatch.groupValues[1].lowercase(Locale.ROOT)
            // Avoid mistaking "b4"/"a1" — TOKEN_REGEX only matches [wb][pnbrqk], never digits
            if (tok.length == 2 && tok[0] in "wb" && tok[1] in "pnbrqk") {
                return tok
            }
        }

        val words = rawText.lowercase(Locale.ROOT)
            .replace(Regex("""[^\p{L}\p{N}\s]"""), " ")
            .split(Regex("""\s+"""))
            .filter { it.isNotBlank() }

        var color: Char? = null
        var kind: Char? = null

        for (w in words) {
            if (color == null && w in WHITE_WORDS) {
                color = 'w'
                continue
            }
            if (color == null && w in BLACK_WORDS && w != "b") {
                color = 'b'
                continue
            }
            if (kind == null) {
                KIND_WORDS[w]?.let { kind = it }
            }
        }

        // Check compact "b" color prefix only if kind was found via full word (e.g. "b pawn e7")
        if (color == null && kind != null && "b" in words) {
            color = 'b'
        }

        if (color != null && kind != null) {
            return "$color$kind"
        }

        if (!viewId.isNullOrBlank()) {
            val idMatch = TOKEN_REGEX.find(viewId)
            if (idMatch != null) return idMatch.groupValues[1].lowercase(Locale.ROOT)
        }
        return null
    }

    fun parseSquare(rawText: String, viewId: String? = null): String? {
        SQUARE_REGEX.find(rawText)?.let {
            return it.groupValues[1].lowercase(Locale.ROOT)
        }
        if (!viewId.isNullOrBlank()) {
            SQUARE_REGEX.find(viewId)?.let {
                return it.groupValues[1].lowercase(Locale.ROOT)
            }
            SQUARE_CLASS_REGEX.find(viewId)?.let { m ->
                val f = m.groupValues[1].toIntOrNull() ?: return@let
                val r = m.groupValues[2].toIntOrNull() ?: return@let
                if (f in 1..8 && r in 1..8) {
                    return "${'a' + (f - 1)}$r"
                }
            }
        }
        return null
    }

    fun mapBoundsToSquare(nodeBounds: NodeRect, boardBounds: NodeRect, whiteBottom: Boolean): String? {
        if (boardBounds.width <= 0 || boardBounds.height <= 0) return null
        val cx = nodeBounds.exactCenterX
        val cy = nodeBounds.exactCenterY
        if (cx < boardBounds.left || cx > boardBounds.right ||
            cy < boardBounds.top || cy > boardBounds.bottom
        ) {
            return null
        }
        val cellW = boardBounds.width / 8f
        val cellH = boardBounds.height / 8f
        val col = ((cx - boardBounds.left) / cellW).toInt().coerceIn(0, 7)
        val row = ((cy - boardBounds.top) / cellH).toInt().coerceIn(0, 7)
        val file = if (whiteBottom) 'a' + col else 'h' - col
        val rank = if (whiteBottom) '8' - row else '1' + row
        return "$file$rank"
    }

    internal fun findBoardBounds(nodes: List<UiNodeSnapshot>): NodeRect? {
        val byId = nodes.firstOrNull { n ->
            val id = n.viewId?.lowercase(Locale.ROOT).orEmpty()
            val cls = n.className?.lowercase(Locale.ROOT).orEmpty()
            (id.contains("board") || cls.contains("chessboard") || cls.contains("boardview")) &&
                n.bounds.width >= 240 &&
                abs(n.bounds.width - n.bounds.height) <= n.bounds.width * 0.15f
        }
        if (byId != null) return byId.bounds

        val squareCandidate = nodes
            .filter { n ->
                val w = n.bounds.width
                val h = n.bounds.height
                w >= 300 && h >= 300 && abs(w - h) <= w * 0.15f
            }
            .maxByOrNull { it.bounds.width * it.bounds.height }
        if (squareCandidate != null) return squareCandidate.bounds

        // Fallback: union bounds of recognized piece/square nodes
        val pieceRects = nodes.filter {
            !it.bounds.isEmpty &&
                (parsePieceToken(listOfNotNull(it.contentDescription, it.text).joinToString(" "), it.viewId) != null)
        }.map { it.bounds }
        if (pieceRects.size >= 4) {
            val union = NodeRect(
                left = pieceRects.minOf { it.left },
                top = pieceRects.minOf { it.top },
                right = pieceRects.maxOf { it.right },
                bottom = pieceRects.maxOf { it.bottom }
            )
            if (union.width >= 200 && union.height >= 200) return union
        }
        return null
    }

    private fun inferOrientationWhiteBottom(entries: List<Triple<String, String, NodeRect>>): Boolean? {
        val whiteRanks = entries.filter { it.second.startsWith("w") && !it.third.isEmpty }
        val blackRanks = entries.filter { it.second.startsWith("b") && !it.third.isEmpty }
        if (whiteRanks.isEmpty() || blackRanks.isEmpty()) return null

        // Compare rank-1/2 vs rank-7/8 average Y position when pieces are present on both halves
        val rank12Y = entries.filter { it.first[1] in '1'..'2' && !it.third.isEmpty }.map { it.third.centerY }
        val rank78Y = entries.filter { it.first[1] in '7'..'8' && !it.third.isEmpty }.map { it.third.centerY }
        if (rank12Y.isNotEmpty() && rank78Y.isNotEmpty()) {
            return rank12Y.average() > rank78Y.average()
        }
        return null
    }
}
