package com.chessbridge.mobile.engine

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StockfishEngineTest {

    @After
    fun tearDown() {
        StockfishEngine.release()
    }

    @Test
    fun analyzesPositionsUnder800MsWithDepth14And500MsCap() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(StockfishEngine.ensureInitialized(context))

        val positions = listOf(
            "rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1",
            "r1bqkb1r/pppp1ppp/2n2n2/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 4 4",
            "r3k2r/p1ppqpb1/bn2pnp1/3PN3/1p2P3/2N2Q1p/PPPBBPPP/R3K2R w KQkq - 0 1"
        )

        var maxElapsedMs = 0L
        for (fen in positions) {
            val result = StockfishEngine.analyze(context = context, fen = fen)
            assertNotNull("Expected non-null StockfishAnalysis", result)
            assertTrue("Expected UCI move length >= 4, got ${result!!.uci}", result.uci.length >= 4)
            assertTrue("Expected depth >= 10, got ${result.depth}", result.depth >= 10)
            maxElapsedMs = maxOf(maxElapsedMs, result.elapsedMs)
            Log.i(
                "StockfishEngineTest",
                "latency=${result.elapsedMs}ms depth=${result.depth} move=${result.uci}"
            )
        }

        Log.i("StockfishEngineTest", "maxLatency=${maxElapsedMs}ms")
        assertTrue("Expected max elapsedMs < 800ms, got ${maxElapsedMs}ms", maxElapsedMs < 800L)
    }
}
