package com.chessbridge.mobile.engine

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class StockfishJniTest {

    @After
    fun tearDown() {
        StockfishJni.nativeStop()
    }

    @Test
    fun stockfishLoadsAndReturnsBestmoveForStartPos() {
        val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
        val nnueName = "nn-1a298aa575a0.nnue"
        val nnueOut = File(context.filesDir, nnueName)
        if (!nnueOut.exists() || nnueOut.length() == 0L) {
            context.assets.open(nnueName).use { input ->
                nnueOut.outputStream().use { output -> input.copyTo(output) }
            }
        }

        assertTrue("nativeStart failed", StockfishJni.nativeStart(context.filesDir.absolutePath))
        assertTrue(StockfishJni.nativeSendCommand("uci"))

        var gotUciOk = false
        val deadlineUci = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < deadlineUci) {
            val line = StockfishJni.nativeReadLine(200) ?: continue
            if (line == "uciok") {
                gotUciOk = true
                break
            }
        }
        assertTrue("Did not receive uciok", gotUciOk)

        StockfishJni.nativeSendCommand("setoption name EvalFile value ${nnueOut.absolutePath}")
        StockfishJni.nativeSendCommand("isready")
        var gotReady = false
        val deadlineReady = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadlineReady) {
            val line = StockfishJni.nativeReadLine(200) ?: continue
            if (line == "readyok") {
                gotReady = true
                break
            }
        }
        assertTrue("Did not receive readyok", gotReady)

        StockfishJni.nativeSendCommand("position fen rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1")
        StockfishJni.nativeSendCommand("go depth 12")

        var bestmoveLine: String? = null
        val deadlineGo = System.currentTimeMillis() + 15_000
        while (System.currentTimeMillis() < deadlineGo) {
            val line = StockfishJni.nativeReadLine(200) ?: continue
            if (line.startsWith("bestmove ")) {
                bestmoveLine = line
                break
            }
        }
        assertTrue("Expected bestmove, got: $bestmoveLine", bestmoveLine != null && bestmoveLine.startsWith("bestmove "))
    }
}
