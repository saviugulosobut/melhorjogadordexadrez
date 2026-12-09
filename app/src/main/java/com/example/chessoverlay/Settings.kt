package com.example.chessoverlay

import android.content.Context

/** Parâmetros que o motor e a captura usam. Montados a partir do modo e do nº de linhas escolhidos. */
data class EngineConfig(
    val threads: Int,
    val hashMb: Int,
    val multiPv: Int,
    val moveMs: Int,        // tempo máximo de análise por posição
    val minMs: Int,         // tempo mínimo antes de poder parar cedo
    val earlyDepth: Int,    // profundidade mínima para parar cedo
    val earlyStable: Int,   // nº de profundidades seguidas com o mesmo melhor lance para parar cedo
    val captureWidth: Int   // largura da captura de tela (menor = menos lag)
)

object Settings {
    val MODES = arrayOf("Leve", "Equilibrado", "Máximo")
    val MODE_INFO = arrayOf(
        "menos calor e lag no celular",
        "bom equilíbrio (recomendado)",
        "força total para vencer bots (esquenta mais)"
    )

    val PANELS = arrayOf("Completo", "Compacto (só o melhor)", "Sem painel (só setas)")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("cfg", 0)

    fun mode(ctx: Context): Int = prefs(ctx).getInt("mode", 2).coerceIn(0, 2)
    fun lines(ctx: Context): Int = prefs(ctx).getInt("lines", 1).coerceIn(1, 3)

    fun panel(ctx: Context): Int = prefs(ctx).getInt("panel", 0).coerceIn(0, 2)
    fun nextPanel(ctx: Context) { prefs(ctx).edit().putInt("panel", (panel(ctx) + 1) % 3).apply() }

    fun nextMode(ctx: Context) { prefs(ctx).edit().putInt("mode", (mode(ctx) + 1) % 3).apply() }
    fun nextLines(ctx: Context) { prefs(ctx).edit().putInt("lines", lines(ctx) % 3 + 1).apply() }

    fun build(ctx: Context): EngineConfig {
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val lines = lines(ctx)
        return when (mode(ctx)) {
            0 -> EngineConfig(
                threads = 2.coerceAtMost(cores), hashMb = 32, multiPv = lines,
                moveMs = 2500, minMs = 500, earlyDepth = 14, earlyStable = 3, captureWidth = 540
            )
            1 -> EngineConfig(
                threads = (cores / 2).coerceIn(2, 4), hashMb = 64, multiPv = lines,
                moveMs = 5000, minMs = 1200, earlyDepth = 18, earlyStable = 4, captureWidth = 720
            )
            else -> EngineConfig(
                threads = (cores - 2).coerceIn(2, 5), hashMb = 128, multiPv = lines,
                moveMs = 10000, minMs = 3000, earlyDepth = 26, earlyStable = 8, captureWidth = 1080
            )
        }
    }
}
