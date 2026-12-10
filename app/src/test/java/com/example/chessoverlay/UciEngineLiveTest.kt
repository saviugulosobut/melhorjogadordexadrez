package com.example.chessoverlay

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class UciEngineLiveTest {
    @Test fun realStockfishPublishesStreamingAndFinalMove() {
        val path = System.getenv("STOCKFISH_TEST_BIN")
        assumeTrue("Set STOCKFISH_TEST_BIN to a native Stockfish binary", path != null && File(path).canExecute())
        val cfg = EngineConfig(1, 16, 1, 750, 0, 0, 0, 540, earlyStop = false)
        val results = LinkedBlockingQueue<Pair<List<PvLine>, Boolean>>()
        val errors = LinkedBlockingQueue<String>()
        val engine = UciEngine(cfg, { 1 }, { errors.put(it) }) {
            ProcessBuilder(path).redirectErrorStream(true).start()
        }
        try {
            engine.analyse(Fen.START + " w KQkq - 0 1") { lines, _, final ->
                results.put(lines to final)
            }
            var streamed = false
            var finished: PvLine? = null
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            while (finished == null && System.nanoTime() < deadline) {
                val result = results.poll(1, TimeUnit.SECONDS) ?: continue
                if (result.second) finished = result.first.first()
                else streamed = true
            }
            assertNull("Stockfish exited unexpectedly", errors.poll())
            assertTrue("Expected streaming analysis", streamed)
            assertNotNull("Expected final bestmove", finished)
            assertTrue(Regex("[a-h][1-8][a-h][1-8][qrbn]?").matches(finished!!.move))
        } finally {
            engine.close()
        }
    }
}
