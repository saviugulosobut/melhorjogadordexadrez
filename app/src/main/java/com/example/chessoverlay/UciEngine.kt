package com.example.chessoverlay

import android.content.Context
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import kotlin.math.abs
import kotlin.math.exp

/** Uma linha de análise do motor (um dos melhores lances). */
data class PvLine(
    val rank: Int,          // 1 = melhor
    val move: String,       // ex.: "e2e4"
    val cp: Int,            // avaliação em centipeões (do ponto de vista de quem joga)
    val mate: Int?,         // != null => mate em N (negativo = você leva mate)
    val depth: Int,
    val pv: List<String>,   // variante principal
    val wdl: Int?           // vitória + empate/2, em ‰ (0..1000), do ponto de vista de quem joga
) {
    /** Chance de vitória estimada (0-100). Usa o WDL do Stockfish; se faltar, o modelo logístico. */
    val winPct: Int
        get() = when {
            mate != null -> if (mate > 0) 100 else 0
            wdl != null -> ((wdl + 5) / 10).coerceIn(0, 100)
            else -> (50 + 50 * (2 / (1 + exp(-0.00368208 * cp)) - 1)).toInt()
        }

    val scoreText: String
        get() = when {
            mate != null -> "#$mate"
            else -> {
                val v = cp / 100.0
                (if (v >= 0) "+" else "-") + String.format("%.2f", abs(v))
            }
        }
}

/**
 * Fala UCI com o Stockfish empacotado como libstockfish.so.
 * A análise é contínua (streaming): os resultados chegam a cada profundidade, o primeiro em
 * poucos milissegundos, e a busca para sozinha quando o melhor lance se estabiliza.
 */
class UciEngine(
    ctx: Context,
    private val cfg: EngineConfig,
    private val threadsNow: () -> Int,
    private val onDead: (String) -> Unit
) {
    private class Job(
        val fen: String,
        val timeLimitMs: Int?,
        val multiPv: Int,
        val onComplete: ((String) -> Unit)?,
        val cb: (List<PvLine>, Int) -> Unit
    ) {
        val group = HashMap<Int, PvLine>()
        var groupDepth = -1
        var lastBest: String? = null
        var stable = 0
        var startMs = 0L
        var baseMs = 0
    }

    private val lock = Any()
    private val wlock = Any()
    private lateinit var proc: Process
    private lateinit var out: BufferedWriter
    private lateinit var inp: BufferedReader

    private var current: Job? = null
    private var pending: Job? = null
    private var searching = false
    private var stopSent = false
    private var closed = false
    private var needNewGame = false
    private var appliedThreads = -1
    private var appliedMultiPv = -1

    init {
        try {
            val bin = File(ctx.applicationInfo.nativeLibraryDir, "libstockfish.so")
            require(bin.exists()) { "libstockfish.so não encontrado (veja o README)" }
            check(cpuHasDotProd()) { "este celular não tem suporte à CPU do motor (dotprod). Veja o README." }

            // tenta rodar com prioridade baixa (nice) para não travar o jogo; se não der, roda normal
            var ok = false
            try {
                ok = handshake(ProcessBuilder("/system/bin/sh", "-c", "exec nice -n 8 '${bin.absolutePath}'"))
            } catch (_: Exception) {}
            if (!ok) {
                killQuiet()
                check(handshake(ProcessBuilder(bin.absolutePath))) { "o motor não respondeu" }
            }

            send("setoption name Hash value ${cfg.hashMb}")
            send("setoption name MultiPV value ${cfg.multiPv}")
            appliedMultiPv = cfg.multiPv
            send("setoption name UCI_ShowWDL value true")
            val t = threadsNow().coerceAtLeast(1)
            appliedThreads = t
            send("setoption name Threads value $t")
            send("isready")
            while (true) {
                val l = inp.readLine() ?: error("motor encerrou")
                if (l.startsWith("readyok")) break
            }
            Thread { readLoop() }.apply { isDaemon = true; name = "uci-reader"; start() }
        } catch (e: Throwable) {
            killQuiet()
            throw e
        }
    }

    private fun cpuHasDotProd(): Boolean {
        return try {
            val txt = File("/proc/cpuinfo").readText()
            val feats = txt.lineSequence().filter { it.startsWith("Features") }.toList()
            if (feats.isEmpty()) true else feats.any { it.contains("asimddp") }
        } catch (_: Exception) { true }
    }

    private fun handshake(pb: ProcessBuilder): Boolean {
        proc = pb.redirectErrorStream(true).start()
        out = proc.outputStream.bufferedWriter()
        inp = proc.inputStream.bufferedReader()
        send("uci")
        var n = 0
        while (n++ < 300) {
            val l = inp.readLine() ?: return false
            if (l.startsWith("uciok")) return true
        }
        return false
    }

    private fun killQuiet() {
        try { proc.destroy() } catch (_: Exception) {}
    }

    private fun send(s: String) {
        synchronized(wlock) { out.write(s); out.write("\n"); out.flush() }
    }

    // ---------- API ----------

    /** Começa a analisar [fen]; cancela a análise anterior. [cb] recebe (linhas, estabilidade do melhor lance). */
    fun analyse(
        fen: String,
        timeLimitMs: Int? = null,
        multiPv: Int = cfg.multiPv,
        onComplete: ((String) -> Unit)? = null,
        cb: (List<PvLine>, Int) -> Unit
    ) {
        require(timeLimitMs == null || timeLimitMs > 0)
        require(multiPv > 0)
        val job = Job(fen, timeLimitMs, multiPv, onComplete, cb)
        var startNow = false
        synchronized(lock) {
            if (closed) return
            if (searching) {
                pending = job
                current = null
                if (!stopSent) { stopSent = true; send("stop") }
            } else {
                startNow = true
            }
        }
        if (startNow) begin(job)
    }

    /** Para a análise em andamento (ex.: não é mais a sua vez). */
    fun stop() {
        synchronized(lock) {
            current = null
            pending = null
            if (searching && !stopSent) { stopSent = true; send("stop") }
        }
    }

    /** Avisa que começou uma partida nova (limpa a tabela de hash). */
    fun newGame() {
        synchronized(lock) { needNewGame = true }
    }

    fun close() {
        synchronized(lock) { closed = true; current = null; pending = null }
        try { send("stop"); send("quit") } catch (_: Exception) {}
        killQuiet()
    }

    // ---------- interno ----------

    private fun begin(job: Job) {
        val t = threadsNow().coerceAtLeast(1)
        val ms = if (t < cfg.threads) cfg.moveMs * 2 / 3 else cfg.moveMs
        synchronized(lock) {
            if (closed) return
            current = job
            searching = true
            stopSent = false
            job.startMs = System.currentTimeMillis()
            job.baseMs = ms
            if (t != appliedThreads) { appliedThreads = t; send("setoption name Threads value $t") }
            if (job.multiPv != appliedMultiPv) {
                appliedMultiPv = job.multiPv
                send("setoption name MultiPV value ${job.multiPv}")
            }
            if (needNewGame) { needNewGame = false; send("ucinewgame") }
            send("position fen ${job.fen}")
            send("go movetime ${job.timeLimitMs ?: ms * 2}")
        }
    }

    private fun readLoop() {
        try {
            while (true) {
                val l = inp.readLine() ?: break
                if (l.startsWith("info ")) onInfo(l)
                else if (l.startsWith("bestmove")) onBestMove(l)
            }
        } catch (_: Exception) {}
        if (!closed) onDead("O motor parou. Toque em Iniciar de novo.")
    }

    private fun onInfo(l: String) {
        val job = synchronized(lock) { current } ?: return
        if (l.contains("lowerbound") || l.contains("upperbound")) return
        val p = parseInfo(l) ?: return
        if (job.groupDepth != -1 && p.depth != job.groupDepth) flush(job, false)
        job.groupDepth = p.depth
        job.group[p.rank] = p
        if (job.group.size >= job.multiPv) flush(job, false)
    }

    private fun onBestMove(line: String) {
        val (job, next) = synchronized(lock) {
            searching = false
            stopSent = false
            val pair = Pair(current, pending)
            pending = null
            pair
        }
        if (job != null) {
            flush(job, true)
            val move = line.split(' ').getOrNull(1)
            if (move != null) job.onComplete?.invoke(move)
        }
        if (next != null) begin(next)
    }

    private fun flush(job: Job, final: Boolean) {
        if (job.group.isEmpty()) return
        val lines = job.group.values.sortedBy { it.rank }
        job.group.clear()
        job.groupDepth = -1
        val top = lines.first()

        if (top.move == job.lastBest) job.stable++ else { job.stable = 0; job.lastBest = top.move }

        // não mostra profundidades muito rasas (lances ruins); o resultado final sempre aparece
        if (top.depth >= 8 || final) job.cb(lines, job.stable)

        if (!final && job.timeLimitMs == null) {
            val elapsed = System.currentTimeMillis() - job.startMs
            val mateFound = top.mate != null && top.mate > 0 && top.depth >= 12
            val settled = top.depth >= cfg.earlyDepth && job.stable >= cfg.earlyStable && elapsed >= cfg.minMs
            // tempo normal esgotado: só para se o melhor lance já está firme; senão pensa mais (até o teto)
            val normalOver = elapsed >= job.baseMs && job.stable >= 2
            if (mateFound || settled || normalOver) {
                synchronized(lock) {
                    if (current === job && searching && !stopSent) { stopSent = true; send("stop") }
                }
            }
        }
    }

    private fun parseInfo(line: String): PvLine? {
        val t = line.split(' ')
        val pvIdx = t.indexOf("pv")
        if (pvIdx < 0 || pvIdx + 1 >= t.size) return null
        var rank = 1; var depth = 0; var cp = 0; var mate: Int? = null; var wdl: Int? = null
        var i = 1
        while (i < pvIdx) {
            when (t[i]) {
                "multipv" -> { rank = t.getOrNull(i + 1)?.toIntOrNull() ?: 1; i++ }
                "depth" -> { depth = t.getOrNull(i + 1)?.toIntOrNull() ?: 0; i++ }
                "score" -> {
                    val kind = t.getOrNull(i + 1)
                    val v = t.getOrNull(i + 2)?.toIntOrNull() ?: 0
                    if (kind == "cp") cp = v else if (kind == "mate") mate = v
                    i += 2
                }
                "wdl" -> {
                    val w = t.getOrNull(i + 1)?.toIntOrNull()
                    val d = t.getOrNull(i + 2)?.toIntOrNull()
                    if (w != null && d != null) wdl = w + d / 2
                    i += 3
                }
            }
            i++
        }
        val pv = t.subList(pvIdx + 1, t.size).filter { it.isNotBlank() }
        if (pv.isEmpty()) return null
        return PvLine(rank, pv.first(), cp, mate, depth, pv, wdl)
    }
}
