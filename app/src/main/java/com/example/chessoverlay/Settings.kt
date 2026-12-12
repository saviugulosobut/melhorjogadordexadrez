package com.example.chessoverlay

import android.content.Context

/** Parametros que o motor e a captura usam. Montados a partir do modo e do no de linhas escolhidos. */
data class EngineConfig(
    val threads: Int,
    val hashMb: Int,
    val multiPv: Int,
    val moveMs: Int,
    val minMs: Int,
    val earlyDepth: Int,
    val earlyStable: Int,
    val captureWidth: Int
)

object Settings {
    val MODES = arrayOf("Leve", "Equilibrado", "Maximo")
    val MODE_INFO = arrayOf(
        "menos calor e lag no celular",
        "bom equilibrio (recomendado)",
        "forca total para vencer bots (esquenta mais)"
    )

    val PANELS = arrayOf("Completo", "Compacto (so o melhor)", "Sem painel (so setas)")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("cfg", 0)

    fun mode(ctx: Context): Int = prefs(ctx).getInt("mode", 2).coerceIn(0, 2)
    fun lines(ctx: Context): Int = prefs(ctx).getInt("lines", 1).coerceIn(1, 3)

    fun panel(ctx: Context): Int = prefs(ctx).getInt("panel", 0).coerceIn(0, 2)
    fun nextPanel(ctx: Context) { prefs(ctx).edit().putInt("panel", (panel(ctx) + 1) % 3).apply() }

    fun nextMode(ctx: Context) { prefs(ctx).edit().putInt("mode", (mode(ctx) + 1) % 3).apply() }
    fun nextLines(ctx: Context) { prefs(ctx).edit().putInt("lines", lines(ctx) % 3 + 1).apply() }

    // modo navegador: jogar o lance sozinho e com quanto atraso (parece humano)
    fun auto(ctx: Context): Boolean = prefs(ctx).getBoolean("auto", false)
    fun setAuto(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("auto", on).apply() }
    fun autoDelay(ctx: Context): Int = prefs(ctx).getInt("autoDelay", 1200)
    fun variation(ctx: Context): Boolean = prefs(ctx).getBoolean("variation", true)
    fun setVariation(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("variation", on).apply() }
    fun fast(ctx: Context): Boolean = prefs(ctx).getBoolean("fast", true)
    fun setFast(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("fast", on).apply() }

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
