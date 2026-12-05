package com.chessbridge.mobile.engine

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
    fun analyzesMidgamePositionUnder1500Ms() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertTrue(StockfishEngine.ensureInitialized(context))

        // Warm-up + measured run
        val result = StockfishEngine.analyze(
            context = context,
            fen = "r1bqkb1r/pppp1ppp/2n2n2/4p3/2B1P3/5N2/PPPP1PPP/RNBQK2R w KQkq - 4 4",
            depth = 16,
            maxMoveTimeMs = 1100L
        )
        assertNotNull("Expected non-null StockfishAnalysis", result)
        assertTrue("Expected UCI move length >= 4, got ${result!!.uci}", result.uci.length >= 4)
        assertTrue("Expected elapsedMs < 1500ms, got ${result.elapsedMs}", result.elapsedMs < 1500L)
        assertTrue("Expected depth >= 10, got ${result.depth}", result.depth >= 10)
    }
}
