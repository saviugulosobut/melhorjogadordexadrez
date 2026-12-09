package com.example.chessoverlay

import android.content.Context
import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.min

data class BoardRect(val x: Int, val y: Int, val size: Int)
class Reading(val grid: Array<CharArray>, val rect: BoardRect)

/**
 * Lê o tabuleiro (chess.com e lichess) a partir de um print.
 * - acha o tabuleiro pelas cores das casas (vários temas) e guarda a posição dele;
 * - nos próximos prints só confere se o tabuleiro continua lá e lê apenas a região dele;
 * - se nada mudou nos pixels do tabuleiro, devolve a leitura anterior sem recalcular;
 * - aprende o formato (silhueta) de cada peça na posição inicial (calibração) e classifica as casas.
 */
class BoardReader(private val ctx: Context) {

    companion object {
        const val N = 16
        private const val TYPES = "PNBRQK"
        private const val BACK = "RNBQKBNR"
        // cada tema: casa clara (r,g,b) seguida da casa escura (r,g,b)
        private val THEMES = arrayOf(
            intArrayOf(238, 238, 210, 118, 150, 86),   // chess.com verde (padrão)
            intArrayOf(237, 214, 176, 184, 135, 98),   // chess.com marrom
            intArrayOf(234, 233, 210, 75, 115, 153),   // chess.com azul
            intArrayOf(240, 217, 181, 181, 136, 99)    // lichess marrom
        )
        private const val BOARD_TOL = 14
        private const val FG_DIST = 40
        private const val OCC_MIN = 0.12f
        private const val LP = 8   // pontos de amostra por lado de cada casa (detecção leve de mudança)
    }

    private class Sq(val fg: FloatArray, val occupied: Boolean, val lum: Float)

    var bottomIsWhite = true
        private set
    private var orientationKnown = false
    private var templates: Array<FloatArray>? = null
    private var lumThreshold = 125f

    private var theme = 0
    private var rect: BoardRect? = null
    private var buf = IntArray(0)          // pixels só da região do tabuleiro (reaproveitado)
    private var lastSig = 0
    private var lastRead: Reading? = null
    private var lightRef: IntArray? = null     // cores amostradas da última leitura completa (sem setas na tela)
    private var lightRect: BoardRect? = null

    init { load() }

    fun isCalibrated() = templates != null

    // ---------- detecção do tabuleiro ----------

    private fun isBoard(c: Int, t: Int): Boolean {
        val th = THEMES[t]
        val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
        val light = abs(r - th[0]) <= BOARD_TOL && abs(g - th[1]) <= BOARD_TOL && abs(b - th[2]) <= BOARD_TOL
        if (light) return true
        return abs(r - th[3]) <= BOARD_TOL && abs(g - th[4]) <= BOARD_TOL && abs(b - th[5]) <= BOARD_TOL
    }

    private fun findBoard(px: IntArray, w: Int, h: Int, t: Int): BoardRect? {
        val rows = IntArray(h)
        for (y in 0 until h) {
            var c = 0; val o = y * w
            for (x in 0 until w) if (isBoard(px[o + x], t)) c++
            rows[y] = c
        }
        val rt = w * 0.3
        val y0 = rows.indexOfFirst { it > rt }
        val y1 = rows.indexOfLast { it > rt }
        if (y0 < 0 || y1 - y0 < w / 3) return null
        val cols = IntArray(w)
        for (y in y0..y1) {
            val o = y * w
            for (x in 0 until w) if (isBoard(px[o + x], t)) cols[x]++
        }
        val ct = (y1 - y0 + 1) * 0.3
        val x0 = cols.indexOfFirst { it > ct }
        val x1 = cols.indexOfLast { it > ct }
        if (x0 < 0) return null
        val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
        if (abs(bw - bh) > min(bw, bh) * 0.04) return null
        return BoardRect(x0, y0, min(bw, bh))
    }

    /** Varredura completa (cara): só roda quando o tabuleiro ainda não foi achado ou saiu do lugar. */
    private fun locateFull(bmp: Bitmap, w: Int, h: Int): BoardRect? {
        if (w <= 0 || h <= 0 || w > bmp.width || h > bmp.height) return null
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        var best: BoardRect? = null
        var bestTheme = 0
        for (t in THEMES.indices) {
            val r = findBoard(px, w, h, t) ?: continue
            if (best == null || r.size > best.size) { best = r; bestTheme = t }
        }
        if (best != null) theme = bestTheme
        return best
    }

    private fun loadRegion(bmp: Bitmap, r: BoardRect): Boolean {
        if (r.size < 64) return false
        if (r.x < 0 || r.y < 0 || r.x + r.size > bmp.width || r.y + r.size > bmp.height) return false
        if (buf.size < r.size * r.size) buf = IntArray(r.size * r.size)
        bmp.getPixels(buf, 0, r.size, r.x, r.y, r.size, r.size)
        return true
    }

    /** O tabuleiro guardado ainda está aí? (confere a cor do cantinho de cada casa) */
    private fun verify(r: BoardRect): Boolean {
        val s = r.size / 8f
        var ok = 0
        for (row in 0..7) for (col in 0..7) {
            val yy = (row * s + s * 0.10f).toInt().coerceIn(0, r.size - 1)
            val xx = (col * s + s * 0.88f).toInt().coerceIn(0, r.size - 1)
            if (isBoard(buf[yy * r.size + xx], theme)) ok++
        }
        return ok >= 44
    }

    /** Devolve a posição do tabuleiro e deixa os pixels dele em [buf]. */
    private fun obtain(bmp: Bitmap, w: Int, h: Int): BoardRect? {
        val cached = rect
        if (cached != null && loadRegion(bmp, cached) && verify(cached)) return cached
        val r = locateFull(bmp, w, h)
        if (r == null) { rect = null; lastRead = null; return null }
        if (!loadRegion(bmp, r)) { rect = null; lastRead = null; return null }
        rect = r
        lastRead = null
        return r
    }

    /** Assinatura barata dos pixels do tabuleiro, para saber se algo mudou. */
    private fun signature(size: Int): Int {
        var hash = 17
        var y = 2
        while (y < size) {
            val o = y * size
            var x = 2
            while (x < size) { hash = hash * 31 + buf[o + x]; x += 5 }
            y += 5
        }
        return hash
    }

    // ---------- detecção leve de mudança (sem esconder as setas) ----------

    private fun sampleLight(r: BoardRect, out: IntArray) {
        val s = r.size / 8f
        var k = 0
        for (row in 0..7) for (col in 0..7) for (j in 0 until LP) for (i in 0 until LP) {
            val x = ((col + (i + 0.5f) / LP) * s).toInt().coerceIn(0, r.size - 1)
            val y = ((row + (j + 0.5f) / LP) * s).toInt().coerceIn(0, r.size - 1)
            out[k++] = buf[y * r.size + x]
        }
    }

    private fun nearAny(segs: FloatArray, u: Float, v: Float): Boolean {
        var i = 0
        while (i + 3 < segs.size) {
            val x1 = segs[i]; val y1 = segs[i + 1]
            val dx = segs[i + 2] - x1; val dy = segs[i + 3] - y1
            val l2 = dx * dx + dy * dy
            var t = if (l2 > 0f) ((u - x1) * dx + (v - y1) * dy) / l2 else 0f
            t = t.coerceIn(0f, 1f)
            val px = x1 + t * dx - u; val py = y1 + t * dy - v
            if (px * px + py * py < 0.55f) return true
            i += 4
        }
        return false
    }

    /**
     * Compara o print atual (COM setas na tela) com a última leitura limpa, ignorando os pontos
     * perto das setas. Devolve true se o tabuleiro parece ter mudado (e aí vale esconder a seta e reler).
     */
    fun changedSince(bmp: Bitmap, segs: FloatArray?): Boolean {
        val r = lightRect ?: return true
        val ref = lightRef ?: return true
        if (rect != r) return true
        if (!loadRegion(bmp, r)) return true
        val s = r.size / 8f
        var diff = 0
        var k = 0
        for (row in 0..7) for (col in 0..7) for (j in 0 until LP) for (i in 0 until LP) {
            val idx = k++
            val u = col + (i + 0.5f) / LP
            val v = row + (j + 0.5f) / LP
            if (segs != null && nearAny(segs, u, v)) continue
            val x = (u * s).toInt().coerceIn(0, r.size - 1)
            val y = (v * s).toInt().coerceIn(0, r.size - 1)
            if (dist(buf[y * r.size + x], ref[idx]) > 36) diff++
        }
        return diff >= 4
    }

    // ---------- análise de uma casa ----------

    private fun pix(size: Int, x: Float, y: Float): Int =
        buf[y.toInt().coerceIn(0, size - 1) * size + x.toInt().coerceIn(0, size - 1)]

    private fun dist(a: Int, b: Int) =
        abs(((a shr 16) and 255) - ((b shr 16) and 255)) +
            abs(((a shr 8) and 255) - ((b shr 8) and 255)) +
            abs((a and 255) - (b and 255))

    private fun lum(c: Int) =
        (((c shr 16) and 255) * 299 + ((c shr 8) and 255) * 587 + (c and 255) * 114) / 1000f

    private fun analyse(size: Int, row: Int, col: Int): Sq {
        val s = size / 8f
        val sx = col * s
        val sy = row * s
        // fundo: canto superior direito (livre das letras/números de coordenadas)
        val bg = pix(size, sx + s * 0.88f, sy + s * 0.10f)
        val fg = FloatArray(N * N)
        var cnt = 0; var lumSum = 0f; var lumN = 0
        for (cy in 0 until N) for (cx in 0 until N) {
            var n = 0
            for (j in 0..2) for (i in 0..2) {
                val c = pix(size, sx + s * (cx + (i + 0.5f) / 3f) / N, sy + s * (cy + (j + 0.5f) / 3f) / N)
                if (dist(c, bg) > FG_DIST) { n++; lumSum += lum(c); lumN++ }
            }
            if (n >= 2) { fg[cy * N + cx] = 1f; cnt++ }
        }
        return Sq(fg, cnt > N * N * OCC_MIN, if (lumN > 0) lumSum / lumN else 0f)
    }

    private fun analyseAll(size: Int) = Array(8) { r -> Array(8) { c -> analyse(size, r, c) } }

    private fun isStartPattern(sq: Array<Array<Sq>>) =
        (0..7).all { r -> (0..7).all { c -> sq[r][c].occupied == (r <= 1 || r >= 6) } }

    private fun lumOrientation(sq: Array<Array<Sq>>): Boolean {
        var top = 0f; var bot = 0f
        for (r in 0..1) for (c in 0..7) top += sq[r][c].lum
        for (r in 6..7) for (c in 0..7) bot += sq[r][c].lum
        return bot > top   // brancas embaixo
    }

    // ---------- calibração ----------

    fun tryCalibrate(bmp: Bitmap, w: Int, h: Int): Boolean {
        rect = null
        val r = obtain(bmp, w, h) ?: return false
        val sq = analyseAll(r.size)
        if (!isStartPattern(sq)) return false
        val bw = lumOrientation(sq)

        val sums = Array(6) { FloatArray(N * N) }
        val counts = IntArray(6)
        for (row in listOf(0, 1, 6, 7)) for (c in 0..7) {
            val type = if (row == 1 || row == 6) 0 else TYPES.indexOf(BACK[if (bw) c else 7 - c])
            for (i in 0 until N * N) sums[type][i] += sq[row][c].fg[i]
            counts[type]++
        }
        val tpl = Array(6) { k -> FloatArray(N * N) { sums[k][it] / counts[k] } }

        val whiteRows = if (bw) 6..7 else 0..1
        val blackRows = if (bw) 0..1 else 6..7
        val wl = whiteRows.flatMap { rr -> (0..7).map { c -> sq[rr][c].lum } }.average()
        val bl = blackRows.flatMap { rr -> (0..7).map { c -> sq[rr][c].lum } }.average()
        if (wl - bl < 40) return false

        templates = tpl
        lumThreshold = ((wl + bl) / 2).toFloat()
        bottomIsWhite = bw
        orientationKnown = true
        lastRead = null
        save()
        return true
    }

    // ---------- leitura ----------

    fun read(bmp: Bitmap, w: Int, h: Int): Reading? {
        val t = templates ?: return null
        val r = obtain(bmp, w, h) ?: return null

        val ref = lightRef ?: IntArray(LP * LP * 64).also { lightRef = it }
        sampleLight(r, ref); lightRect = r

        val sig = signature(r.size)
        val prev = lastRead
        if (prev != null && sig == lastSig && prev.rect == r) return prev   // nada mudou

        val sq = analyseAll(r.size)

        if (isStartPattern(sq)) { bottomIsWhite = lumOrientation(sq); orientationKnown = true }

        val screen = Array(8) { CharArray(8) { '.' } }
        for (row in 0..7) for (c in 0..7) {
            val s = sq[row][c]
            if (!s.occupied) continue
            var best = 0; var bestD = Float.MAX_VALUE
            for (k in 0..5) {
                var d = 0f
                for (i in 0 until N * N) d += abs(s.fg[i] - t[k][i])
                if (d < bestD) { bestD = d; best = k }
            }
            val ch = TYPES[best]
            screen[row][c] = if (s.lum >= lumThreshold) ch else ch.lowercaseChar()
        }

        if (!orientationKnown) {
            var wr = -1; var br = -1
            for (row in 0..7) for (c in 0..7) {
                if (screen[row][c] == 'K') wr = row
                if (screen[row][c] == 'k') br = row
            }
            if (wr >= 0 && br >= 0 && wr != br) { bottomIsWhite = wr > br; orientationKnown = true }
            else return null
        }

        val grid = Array(8) { CharArray(8) }
        for (row in 0..7) for (c in 0..7) {
            val rr = if (bottomIsWhite) row else 7 - row
            val cc = if (bottomIsWhite) c else 7 - c
            grid[rr][cc] = screen[row][c]
        }
        val res = Reading(grid, r)
        lastSig = sig
        lastRead = res
        return res
    }

    // ---------- persistência ----------

    private fun save() {
        val tpl = templates ?: return
        ctx.getSharedPreferences("calib", 0).edit()
            .putString("tpl", tpl.joinToString("|") { it.joinToString(",") })
            .putFloat("thr", lumThreshold)
            .apply()
    }

    private fun load() {
        val p = ctx.getSharedPreferences("calib", 0)
        val s = p.getString("tpl", null) ?: return
        try {
            val t = s.split("|").map { part -> part.split(",").map { it.toFloat() }.toFloatArray() }.toTypedArray()
            if (t.size == 6 && t.all { it.size == N * N }) {
                templates = t
                lumThreshold = p.getFloat("thr", 125f)
            }
        } catch (e: Exception) { templates = null }
    }
}
