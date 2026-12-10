package com.example.chessoverlay

import java.util.concurrent.Executors

/** Serializes potentially blocking engine I/O without blocking the UI thread. */
internal class EngineCommandQueue {
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "browser-engine-commands").apply { isDaemon = true }
    }

    fun submit(task: () -> Unit) {
        worker.execute(task)
    }

    fun finish(task: () -> Unit) {
        worker.execute(task)
        worker.shutdown()
    }
}
