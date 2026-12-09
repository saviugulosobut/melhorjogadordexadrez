package com.example.chessoverlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.hypot

/** Seta de um lance sugerido, em coordenadas de tela. */
class Arrow(
    val x1: Float, val y1: Float, val x2: Float, val y2: Float,
    val rank: Int, val label: String
)

class OverlayView(ctx: Context) : View(ctx) {
    private var arrows: List<Arrow> = emptyList()      // ordem: melhor primeiro
    private var drawOrder: List<Arrow> = emptyList()   // ordem: pior primeiro (o melhor fica por cima)
    private var board: BoardRect? = null
    var panelMode = 0   // 0 completo, 1 compacto (só o melhor), 2 sem painel
    val hasArrow get() = arrows.isNotEmpty()
    /** Tem sugestão de lance para você (rank 1-3), não só a previsão do adversário (rank 4)? */
    val hasSuggestion get() = arrows.any { it.rank <= 3 }

    // 1º = laranja (melhor), 2º = azul, 3º = roxo, 4º = vermelho (previsão do adversário)
    private val colors = intArrayOf(0xE6FFA000.toInt(), 0xB33D8BFF.toInt(), 0x99A855F7.toInt(), 0xCCFF3B30.toInt())
    private val widths = floatArrayOf(0.17f, 0.12f, 0.09f, 0.08f)

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        strokeCap = Paint.Cap.ROUND
    }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD9202020.toInt() }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt(); typeface = android.graphics.Typeface.MONOSPACE
    }
    private val hl = Paint().apply { style = Paint.Style.FILL }
    private val path = Path()
    private val panel = RectF()
    private val loc = IntArray(2)

    fun setLines(a: List<Arrow>, rect: BoardRect) {
        arrows = a.sortedBy { it.rank }
        drawOrder = a.sortedByDescending { it.rank }
        board = rect
        invalidate()
    }

    /** Segmentos das setas em "unidades de casa" do tabuleiro (usado para ignorá-las ao detectar mudanças sem esconder a seta). */
    fun segmentsInSquares(): FloatArray? {
        val b = board ?: return null
        val list = arrows
        if (list.isEmpty() || b.size <= 0) return null
        val s = b.size / 8f
        val out = FloatArray(list.size * 4)
        list.forEachIndexed { i, a ->
            out[i * 4] = (a.x1 - b.x) / s
            out[i * 4 + 1] = (a.y1 - b.y) / s
            out[i * 4 + 2] = (a.x2 - b.x) / s
            out[i * 4 + 3] = (a.y2 - b.y) / s
        }
        return out
    }

    fun clear() {
        if (arrows.isEmpty()) return
        arrows = emptyList(); drawOrder = emptyList()
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        if (arrows.isEmpty()) return
        getLocationOnScreen(loc)
        c.translate(-loc[0].toFloat(), -loc[1].toFloat())

        drawHighlight(c)
        for (a in drawOrder) drawArrow(c, a)
        drawPanel(c)
    }

    /** Pinta a casa de origem e a de destino do melhor lance, fica fácil de ver mesmo sem olhar o painel. */
    private fun drawHighlight(c: Canvas) {
        val sq = (board?.size ?: return) / 8f
        val best = arrows.firstOrNull { it.rank == 1 } ?: return
        hl.color = 0x66FFA000
        val h = sq / 2f
        c.drawRect(best.x1 - h, best.y1 - h, best.x1 + h, best.y1 + h, hl)
        hl.color = 0x88FFA000.toInt()
        c.drawRect(best.x2 - h, best.y2 - h, best.x2 + h, best.y2 + h, hl)
    }

    private fun drawArrow(c: Canvas, a: Arrow) {
        val sq = (board?.size ?: return) / 8f
        val dx = a.x2 - a.x1; val dy = a.y2 - a.y1
        val len = hypot(dx, dy)
        if (len < 1f) return
        val ux = dx / len; val uy = dy / len
        val k = (a.rank - 1).coerceIn(0, 3)
        paint.color = colors[k]
        val head = sq * (0.5f - 0.05f * k)

        paint.strokeWidth = sq * widths[k]
        c.drawLine(a.x1, a.y1, a.x2 - ux * head * 0.8f, a.y2 - uy * head * 0.8f, paint)

        val bx = a.x2 - ux * head; val by = a.y2 - uy * head
        val px = -uy * head * 0.5f; val py = ux * head * 0.5f
        path.rewind()
        path.moveTo(a.x2, a.y2); path.lineTo(bx + px, by + py); path.lineTo(bx - px, by - py); path.close()
        c.drawPath(path, paint)
        c.drawCircle(a.x1, a.y1, sq * 0.12f, paint)
    }

    /** Painel com os melhores lances e avaliação, acima (ou abaixo) do tabuleiro. */
    private fun drawPanel(c: Canvas) {
        if (panelMode == 2) return
        val rows = if (panelMode == 1) arrows.filter { it.rank == 1 || it.rank == 4 } else arrows
        if (rows.isEmpty()) return
        val b = board ?: return
        val size = b.size / 22f
        txt.textSize = size
        val lineH = size * 1.5f
        val padding = size * 0.7f
        val h = lineH * rows.size + padding * 2
        var textW = 0f
        for (a in rows) textW = maxOf(textW, txt.measureText(a.label))
        val w = minOf(textW + size * 1.3f + padding * 2, b.size.toFloat())
        val top = if (b.y - h - 4f >= 0f) b.y - h - 4f else (b.y + b.size + 4f)
        panel.set(b.x.toFloat(), top, b.x + w, top + h)
        c.drawRoundRect(panel, size * 0.6f, size * 0.6f, bg)
        rows.forEachIndexed { i, a ->
            val y = top + padding + lineH * (i + 1) - size * 0.4f
            paint.color = colors[(a.rank - 1).coerceIn(0, 3)] or 0xFF000000.toInt()
            c.drawCircle(panel.left + padding + size * 0.4f, y - size * 0.3f, size * 0.35f, paint)
            c.drawText(a.label, panel.left + padding + size * 1.3f, y, txt)
        }
    }
}
