package com.example.chessoverlay

import org.junit.Assert.*
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class EngineCommandQueueTest {
    @Test fun blockedEngineDoesNotBlockCallerAndCommandsRemainOrdered() {
        val queue = EngineCommandQueue()
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val events = Collections.synchronizedList(mutableListOf<String>())
        try {
            queue.submit {
                started.countDown()
                release.await(5, TimeUnit.SECONDS)
                events.add("analysis")
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            queue.submit { events.add("stop") }
            queue.submit { events.add("next") }
            queue.finish { events.add("close"); finished.countDown() }
            assertFalse("Commands ran before the engine unblocked", finished.await(100, TimeUnit.MILLISECONDS))
        } finally {
            release.countDown()
        }
        assertTrue(finished.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("analysis", "stop", "next", "close"), events)
    }
}
