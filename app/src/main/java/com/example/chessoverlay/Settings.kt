package com.example.chessoverlay

import android.content.Context
import android.os.Build
import android.os.PowerManager

/** Parametros que o motor e a captura usam. Montados a partir do modo e do no de linhas escolhidos. */
data class EngineConfig(
    val threads: Int,
    val hashMb: Int,
    val multiPv: Int,
    val moveMs: Int,
    val minMs: Int,
    val earlyDepth: Int,
    val earlyStable: Int,
    val captureWidth: Int,
    val earlyStop: Boolean = true
) {
    /** Limits CPU and hash memory while preserving the selected analysis time and lines. */
    fun smooth(cores: Int): EngineConfig = copy(
        threads = threads.coerceAtMost((cores - 1).coerceIn(1, 2)),
        hashMb = hashMb.coerceAtMost(64)
    )
}

object Settings {
    val MODES = arrayOf("Leve", "Equilibrado", "Maximo", "Profundo")
    val MODE_INFO = arrayOf(
        "menos calor e lag no celular",
        "bom equilibrio (recomendado)",
        "mais tempo de analise (esquenta mais)",
        "analise de ate 60 segundos por posicao; requer tempo no relogio e aquece mais"
    )

    val PANELS = arrayOf("Completo", "Compacto (so o melhor)", "Sem painel (so setas)")

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("cfg", 0)

    fun mode(ctx: Context): Int = prefs(ctx).getInt("mode", 2).coerceIn(0, MODES.lastIndex)
    fun lines(ctx: Context): Int = prefs(ctx).getInt("lines", 1).coerceIn(1, 3)

    fun smooth(ctx: Context): Boolean = prefs(ctx).getBoolean("smooth", true)
    fun setSmooth(ctx: Context, enabled: Boolean) { prefs(ctx).edit().putBoolean("smooth", enabled).apply() }

    /** Apply thermal limits when starting each analysis, in either app mode. */
    fun threadsNow(ctx: Context, cfg: EngineConfig): Int {
        if (Build.VERSION.SDK_INT < 29) return cfg.threads
        return try {
            val thermal = (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus
            when {
                thermal >= PowerManager.THERMAL_STATUS_SEVERE -> 1
                thermal >= PowerManager.THERMAL_STATUS_MODERATE -> cfg.threads.coerceAtMost(2)
                else -> cfg.threads
            }
        } catch (_: Exception) { cfg.threads }
    }

    fun panel(ctx: Context): Int = prefs(ctx).getInt("panel", 0).coerceIn(0, 2)
    fun nextPanel(ctx: Context) { prefs(ctx).edit().putInt("panel", (panel(ctx) + 1) % 3).apply() }

    fun nextMode(ctx: Context) { prefs(ctx).edit().putInt("mode", (mode(ctx) + 1) % MODES.size).apply() }
    fun nextLines(ctx: Context) { prefs(ctx).edit().putInt("lines", lines(ctx) % 3 + 1).apply() }

    // modo navegador: jogar o lance sozinho e com quanto atraso (parece humano)
    fun auto(ctx: Context): Boolean = prefs(ctx).getBoolean("auto", false)
    fun setAuto(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("auto", on).apply() }
    fun autoDelay(ctx: Context): Int = prefs(ctx).getInt("autoDelay", 1200)

    fun build(ctx: Context): EngineConfig {
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val lines = lines(ctx)
        val config = when (mode(ctx)) {
            0 -> EngineConfig(
                threads = 2.coerceAtMost(cores), hashMb = 32, multiPv = lines,
                moveMs = 2500, minMs = 500, earlyDepth = 14, earlyStable = 3, captureWidth = 540
            )
            1 -> EngineConfig(
                threads = (cores / 2).coerceIn(1, 4), hashMb = 64, multiPv = lines,
                moveMs = 5000, minMs = 1200, earlyDepth = 18, earlyStable = 4, captureWidth = 720
            )
            2 -> EngineConfig(
                threads = (cores - 2).coerceIn(1, 5), hashMb = 128, multiPv = lines,
                moveMs = 10000, minMs = 3000, earlyDepth = 26, earlyStable = 8, captureWidth = 1080
            )
            else -> EngineConfig(
                threads = (cores - 2).coerceIn(1, 5), hashMb = 128, multiPv = lines,
                moveMs = 30000, minMs = 0, earlyDepth = 0, earlyStable = 0, captureWidth = 1080,
                earlyStop = false
            )
        }
        return if (smooth(ctx)) config.smooth(cores) else config
    }
}
