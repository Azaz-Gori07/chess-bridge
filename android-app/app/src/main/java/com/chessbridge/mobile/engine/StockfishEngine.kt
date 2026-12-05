package com.chessbridge.mobile.engine

import android.content.Context
import android.util.Log
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

data class StockfishAnalysis(
    val uci: String,
    val evalText: String,
    val evalCp: Int?,
    val evalMate: Int?,
    val depth: Int,
    val elapsedMs: Long
)

object StockfishEngine {
    private const val TAG = "StockfishEngine"
    private const val NNUE_ASSET = "nn-1a298aa575a0.nnue"
    private const val DEFAULT_DEPTH = 14
    private const val DEFAULT_MOVETIME_MS = 500L
    private const val HARD_STOP_GRACE_MS = 500L

    private val workerExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "StockfishWorker").apply { isDaemon = true }
    }
    private val workerDispatcher = workerExecutor.asCoroutineDispatcher()
    private val mutex = Mutex()
    private val stateLock = Any()
    private val sessionGeneration = AtomicLong(0L)
    private val searchGeneration = AtomicLong(0L)

    @Volatile
    private var initialized = false

    private val DEPTH_REGEX = Regex("""\bdepth\s+(\d+)""")
    private val CP_REGEX = Regex("""\bscore\s+cp\s+(-?\d+)""")
    private val MATE_REGEX = Regex("""\bscore\s+mate\s+(-?\d+)""")

    suspend fun ensureInitialized(context: Context): Boolean = withContext(workerDispatcher) {
        mutex.withLock {
            if (initialized) return@withLock true
            val mySession = sessionGeneration.get()
            val appCtx = context.applicationContext
            val nnueFile = File(appCtx.filesDir, NNUE_ASSET)
            if (!nnueFile.exists() || nnueFile.length() < 1_000_000L) {
                appCtx.assets.open(NNUE_ASSET).use { input ->
                    nnueFile.outputStream().use { output -> input.copyTo(output) }
                }
            }
            if (mySession != sessionGeneration.get()) return@withLock false

            if (!StockfishJni.nativeStart(appCtx.filesDir.absolutePath)) {
                return@withLock false
            }
            if (mySession != sessionGeneration.get()) {
                StockfishJni.nativeStop()
                return@withLock false
            }

            StockfishJni.nativeSendCommand("uci")
            if (!awaitToken("uciok", 10_000L, mySession)) {
                StockfishJni.nativeStop()
                return@withLock false
            }
            StockfishJni.nativeSendCommand("setoption name EvalFile value ${nnueFile.absolutePath}")
            StockfishJni.nativeSendCommand("setoption name Threads value 2")
            StockfishJni.nativeSendCommand("setoption name Hash value 32")
            StockfishJni.nativeSendCommand("isready")
            val ready = awaitToken("readyok", 15_000L, mySession)

            val committed = synchronized(stateLock) {
                if (mySession != sessionGeneration.get()) {
                    false
                } else {
                    initialized = ready
                    true
                }
            }
            if (!committed) return@withLock false
            if (!ready) {
                StockfishJni.nativeStop()
                return@withLock false
            }
            true
        }
    }

    fun cancelActiveSearch() {
        searchGeneration.incrementAndGet()
        if (initialized) {
            StockfishJni.nativeSendCommand("stop")
        }
    }

    suspend fun analyze(
        context: Context,
        fen: String,
        depth: Int = DEFAULT_DEPTH,
        maxMoveTimeMs: Long = DEFAULT_MOVETIME_MS
    ): StockfishAnalysis? {
        if (!ensureInitialized(context)) return null
        val mySearch = searchGeneration.incrementAndGet()
        // Interrupt any active search immediately before acquiring the worker mutex
        StockfishJni.nativeSendCommand("stop")

        return withContext(workerDispatcher) {
            mutex.withLock {
                if (mySearch != searchGeneration.get()) return@withLock null
                drainOutput()

                val start = System.currentTimeMillis()
                StockfishJni.nativeSendCommand("position fen $fen")
                val goCmd = if (maxMoveTimeMs > 0L) {
                    "go depth $depth movetime $maxMoveTimeMs"
                } else {
                    "go depth $depth"
                }
                StockfishJni.nativeSendCommand(goCmd)

                var lastDepth = 0
                var lastCp: Int? = null
                var lastMate: Int? = null
                val deadline = if (maxMoveTimeMs > 0L) {
                    start + maxMoveTimeMs + HARD_STOP_GRACE_MS
                } else {
                    start + 10_000L
                }

                while (System.currentTimeMillis() < deadline) {
                    if (mySearch != searchGeneration.get()) {
                        StockfishJni.nativeSendCommand("stop")
                        drainUntilBestmove(1000L)
                        return@withLock null
                    }

                    val line = StockfishJni.nativeReadLine(100L) ?: continue
                    if (line.startsWith("info ")) {
                        DEPTH_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let {
                            lastDepth = it
                        }
                        CP_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let {
                            lastCp = it
                            lastMate = null
                        }
                        MATE_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull()?.let {
                            lastMate = it
                            lastCp = null
                        }
                    } else if (line.startsWith("bestmove ")) {
                        val uci = line.split(Regex("\\s+")).getOrNull(1).orEmpty()
                        if (uci.isEmpty() || uci == "(none)") return@withLock null
                        val elapsed = System.currentTimeMillis() - start
                        val evalStr = formatEval(lastCp, lastMate)
                        Log.i(TAG, "bestmove=$uci eval=$evalStr depth=$lastDepth elapsed=${elapsed}ms")
                        return@withLock StockfishAnalysis(
                            uci = uci,
                            evalText = evalStr,
                            evalCp = lastCp,
                            evalMate = lastMate,
                            depth = lastDepth,
                            elapsedMs = elapsed
                        )
                    }
                }

                // movetime is a hard cap: never leave a search running past the deadline.
                StockfishJni.nativeSendCommand("stop")
                drainUntilBestmove(HARD_STOP_GRACE_MS)
                null
            }
        }
    }

    fun release() {
        sessionGeneration.incrementAndGet()
        searchGeneration.incrementAndGet()
        synchronized(stateLock) {
            initialized = false
        }
        StockfishJni.nativeStop()
    }

    private fun awaitToken(token: String, timeoutMs: Long, session: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (session != sessionGeneration.get()) return false
            val line = StockfishJni.nativeReadLine(100L) ?: continue
            if (line == token) return true
        }
        return false
    }

    private fun drainOutput() {
        while (StockfishJni.nativeReadLine(0L) != null) {
            // discard stale lines
        }
    }

    private fun drainUntilBestmove(timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val line = StockfishJni.nativeReadLine(50L) ?: continue
            if (line.startsWith("bestmove ")) break
        }
    }

    internal fun formatEval(cp: Int?, mate: Int?): String {
        if (mate != null) {
            return if (mate >= 0) "#$mate" else "-#${-mate}"
        }
        if (cp != null) {
            val pawns = cp / 100.0
            val sign = if (cp > 0) "+" else ""
            return String.format(Locale.US, "%s%.2f", sign, pawns)
        }
        return "?"
    }
}
