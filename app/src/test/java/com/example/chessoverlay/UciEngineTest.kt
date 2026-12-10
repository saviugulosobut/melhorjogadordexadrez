package com.example.chessoverlay

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class UciEngineTest {
    private val config = EngineConfig(1, 32, 1, 30000, 0, 0, 0, 540, earlyStop = false)

    /** A controllable UCI process exercises command order and asynchronous replies. */
    private class FakeEngine : Process() {
        private val commandsIn = PipedInputStream()
        private val commandsOut = PipedOutputStream(commandsIn)
        private val repliesIn = PipedInputStream()
        private val repliesOut = PipedOutputStream(repliesIn)
        private val commands = LinkedBlockingQueue<String>()

        init {
            Thread {
                try {
                    commandsIn.bufferedReader().forEachLine { command ->
                        commands.put(command)
                        when (command) {
                            "uci" -> reply("uciok")
                            "isready" -> reply("readyok")
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }
        }

        @Synchronized fun reply(line: String) {
            repliesOut.write((line + "\n").toByteArray())
            repliesOut.flush()
        }
        fun assertNoCommand(prefix: String) {
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(200)
            while (true) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) return
                val command = commands.poll(remaining, TimeUnit.NANOSECONDS) ?: return
                assertFalse("Unexpected command: $command", command.startsWith(prefix))
            }
        }
        fun await(prefix: String): String {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (true) {
                val remaining = deadline - System.nanoTime()
                check(remaining > 0) { "Timed out waiting for $prefix" }
                val command = commands.poll(remaining, TimeUnit.NANOSECONDS)
                    ?: error("Timed out waiting for $prefix")
                if (command.startsWith(prefix)) return command
            }
        }
        override fun getOutputStream(): OutputStream = commandsOut
        override fun getInputStream(): InputStream = repliesIn
        override fun getErrorStream(): InputStream = ByteArrayInputStream(byteArrayOf())
        override fun waitFor(): Int = 0
        override fun exitValue(): Int = 0
        override fun destroy() {
            runCatching { commandsOut.close() }
            runCatching { repliesOut.close() }
        }
    }

    private fun info(depth: Int, rank: Int, move: String) =
        "info depth $depth multipv $rank score cp 20 pv $move e7e5"

    private data class Result(val lines: List<PvLine>, val final: Boolean)

    @Test fun finalBestmoveIsPublishedEvenAfterStreamingGroupWasFlushed() {
        val fake = FakeEngine()
        val results = LinkedBlockingQueue<Result>()
        val engine = UciEngine(config, { 1 }, { fail(it) }) { fake }
        try {
            engine.analyse("position-a") { lines, _, final -> results.put(Result(lines, final)) }
            assertEquals("position fen position-a", fake.await("position fen"))
            assertEquals("go movetime 60000", fake.await("go "))
            fake.reply(info(8, 1, "e2e4"))
            val streamed = results.poll(5, TimeUnit.SECONDS)
            assertNotNull(streamed)
            assertFalse(streamed!!.final)
            // Even a mate or a stable best move must not terminate deep mode early.
            fake.reply("info depth 20 multipv 1 score mate 3 pv e2e4 e7e5")
            assertNotNull(results.poll(5, TimeUnit.SECONDS))
            fake.assertNoCommand("stop")
            fake.reply("bestmove e2e4")
            val done = results.poll(5, TimeUnit.SECONDS)
            assertNotNull(done)
            assertTrue(done!!.final)
            assertEquals("e2e4", done.lines.first().move)
        } finally {
            engine.close()
        }
    }

    @Test fun repeatedUpdatesAtSameDepthDoNotInflateStability() {
        val fake = FakeEngine()
        val stability = LinkedBlockingQueue<Int>()
        val engine = UciEngine(config, { 1 }, { fail(it) }) { fake }
        try {
            engine.analyse("position-a") { _, value, final -> if (!final) stability.put(value) }
            fake.await("go ")
            fake.reply(info(12, 1, "e2e4"))
            fake.reply(info(12, 1, "e2e4"))
            fake.reply(info(13, 1, "e2e4"))
            assertEquals(0, stability.poll(5, TimeUnit.SECONDS))
            assertEquals(0, stability.poll(5, TimeUnit.SECONDS))
            assertEquals(1, stability.poll(5, TimeUnit.SECONDS))
        } finally {
            engine.close()
        }
    }

    @Test fun replacementCancelsOldSearchAndStartsOnlyLatestRequest() {
        val fake = FakeEngine()
        val old = LinkedBlockingQueue<Result>()
        val newest = LinkedBlockingQueue<Result>()
        val engine = UciEngine(config, { 1 }, { fail(it) }) { fake }
        try {
            engine.analyse("position-a") { lines, _, final -> old.put(Result(lines, final)) }
            fake.await("go ")
            engine.analyse("position-b") { _, _, _ -> fail("Superseded request ran") }
            fake.await("stop")
            engine.analyse("position-c") { lines, _, final -> newest.put(Result(lines, final)) }
            fake.reply(info(12, 1, "e2e4"))
            fake.reply("bestmove e2e4")
            assertEquals("position fen position-c", fake.await("position fen"))
            fake.await("go ")
            fake.reply(info(10, 1, "d2d4"))
            fake.reply("bestmove d2d4")
            assertFalse(newest.poll(5, TimeUnit.SECONDS)!!.final)
            val final = newest.poll(5, TimeUnit.SECONDS)!!
            assertTrue(final.final)
            assertEquals("d2d4", final.lines.first().move)
            assertNull(old.poll())
        } finally {
            engine.close()
        }
    }

    @Test fun incompleteMultipvDoesNotPromoteSecondChoiceAndMismatchIsNotFinal() {
        val fake = FakeEngine()
        val results = LinkedBlockingQueue<Result>()
        val engine = UciEngine(config.copy(multiPv = 2), { 1 }, { fail(it) }) { fake }
        try {
            engine.analyse("position-a") { lines, _, final -> results.put(Result(lines, final)) }
            fake.await("go ")
            fake.reply(info(8, 2, "d2d4"))
            fake.reply(info(9, 1, "e2e4"))
            fake.reply("bestmove d2d4")
            val emitted = results.poll(5, TimeUnit.SECONDS)
            assertNotNull(emitted)
            assertEquals(1, emitted!!.lines.first().rank)
            assertEquals("e2e4", emitted.lines.first().move)
            assertFalse(emitted.final)
            // analyse waits for the lock held while bestmove is processed.
            engine.analyse("position-b") { _, _, _ -> }
            fake.await("position fen position-b")
            assertNull(results.poll())
        } finally {
            engine.close()
        }
    }
}
