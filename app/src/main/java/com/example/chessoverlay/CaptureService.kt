package com.example.chessoverlay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

class CaptureService : Service() {
    companion object {
        const val ACTION_STOP = "com.example.chessoverlay.STOP"
        const val ACTION_TOGGLE = "com.example.chessoverlay.TOGGLE"
        private const val CHANNEL = "capture"
        private const val NOTIF_ID = 1
        private const val HIDE_MS = 140L      // tempo com a seta escondida para o print sair limpo
        private const val POLL_IDLE = 250L    // sem seta na tela: não precisa esconder nada, pode ser rápido
        private const val POLL_ARROW = 350L   // com seta na tela: checagem leve (não esconde nada, não pisca)
        private const val POLL_LOST = 1000L   // tabuleiro não está na tela: economiza bateria
        private const val FULL_EVERY = 8000L  // de tempos em tempos faz uma releitura completa por segurança
        private val MOVE = Regex("[a-h][1-8][a-h][1-8][qrbn]?")
    }

    private val main = Handler(Looper.getMainLooper())
    private val vision = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean(false)

    private lateinit var wm: WindowManager
    private lateinit var cfg: EngineConfig
    private var overlay: OverlayView? = null
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var boardReader: BoardReader? = null
    @Volatile private var engine: UciEngine? = null

    @Volatile private var running = false
    @Volatile private var gen = 0
    @Volatile private var missStreak = 0
    private var screenW = 0
    private var screenH = 0
    private var capW = 0
    private var capH = 0
    private var shot: Bitmap? = null
    @Volatile private var lastFull = 0L
    @Volatile private var frameSeq = 0L        // conta quadros novos recebidos da captura
    @Volatile private var paused = false
    @Volatile private var reanalyse = false     // motor reiniciou: refaz a análise da posição atual sem apagar as setas
    private var analysedKey: String? = null     // posição que já está analisada/na tela
    private var insane = 0                      // leituras impossíveis seguidas
    private var engineTries = 0

    // atualização calma do painel/setas (evita ficar piscando a cada profundidade do motor)
    private var uiArrows: List<Arrow> = emptyList()
    private var uiRect: BoardRect? = null
    private var uiGen = 0
    private var uiSig = ""
    private var uiAt = 0L
    private val uiRun = Runnable { applyUi() }

    private var candidate: String? = null
    private var stable: String? = null
    private var stableGrid: Array<CharArray>? = null
    private var turnWhite: Boolean? = null
    private var lastMsg: String? = null
    private val rights = Fen.Rights()
    private var moves = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (intent?.action == ACTION_TOGGLE) { if (running) togglePause(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY

        startAsForeground()

        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        running = true
        cfg = Settings.build(this)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        boardReader = BoardReader(this)
        setupOverlay()
        setupCapture(code, data)

        startEngine()

        main.postDelayed(tick, 800)
        return START_NOT_STICKY
    }

    /** Liga o motor; se ele cair (memória/calor), reinicia sozinho em vez de desconectar tudo. */
    private fun startEngine() {
        Thread {
            try {
                val e = UciEngine(this, cfg, { threadsNow() }, { m -> onEngineDead(m) })
                if (!running) { e.close(); return@Thread }
                engine = e
                reanalyse = true
            } catch (ex: Exception) {
                onEngineDead("Motor: ${ex.message}", 3)
            }
        }.start()
    }

    private fun onEngineDead(m: String, maxTries: Int = 8) {
        val old = engine
        engine = null
        if (old != null) Thread { old.close() }.start()
        if (!running) return
        engineTries++
        if (engineTries <= maxTries) {
            say("Motor reiniciando ($engineTries)…")
            main.postDelayed({ if (running) startEngine() }, 1200)
        } else {
            say(m, true)
            main.postDelayed({ stopSelf() }, 3000)
        }
    }

    private fun notifyReconnect() {
        try {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel("reconnect", "Reconectar", NotificationManager.IMPORTANCE_HIGH))
            val i = Intent(this, MainActivity::class.java)
                .putExtra("autostart", true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val pi = PendingIntent.getActivity(this, 1, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = Notification.Builder(this, "reconnect")
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setContentTitle("Transmissão de tela desconectada")
                .setContentText("Toque para reconectar")
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build()
            nm.notify(2, n)
        } catch (_: Exception) {}
    }

    @Suppress("DEPRECATION")
    private fun buildNotification(): Notification {
        val stop = PendingIntent.getService(
            this, 0, Intent(this, CaptureService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val toggle = PendingIntent.getService(
            this, 2, Intent(this, CaptureService::class.java).setAction(ACTION_TOGGLE), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setContentTitle(if (paused) "Melhor Jogador de Xadrez v5 (pausado)" else "Melhor Jogador de Xadrez v5 ativo")
            .setContentText("Toque para parar")
            .setContentIntent(stop)
            .addAction(android.R.drawable.ic_media_pause, if (paused) "Retomar" else "Pausar", toggle)
            .build()
    }

    private fun startAsForeground() {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Overlay", NotificationManager.IMPORTANCE_LOW))
        try { nm.cancel(2) } catch (_: Exception) {}
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        else startForeground(NOTIF_ID, n)
    }

    /** Pausa: some tudo da tela e o motor descansa; retoma: relê a posição e mostra as setas de novo. */
    private fun togglePause() {
        paused = !paused
        main.post {
            if (paused) {
                gen++
                engine?.stop()
                main.removeCallbacks(uiRun)
                uiSig = ""; uiAt = 0L
                overlay?.clear()
                overlay?.visibility = View.GONE
            } else {
                analysedKey = null
                reanalyse = true
                overlay?.visibility = View.VISIBLE
            }
            try {
                (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, buildNotification())
            } catch (_: Exception) {}
        }
    }

    /** Menos threads quando o celular esquenta, para não travar o jogo. */
    private fun threadsNow(): Int {
        var t = cfg.threads
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                val pm = getSystemService(POWER_SERVICE) as PowerManager
                val s = pm.currentThermalStatus
                if (s >= PowerManager.THERMAL_STATUS_SEVERE) t = 1
                else if (s >= PowerManager.THERMAL_STATUS_MODERATE) t = min(t, 2)
            } catch (_: Exception) {}
        }
        return t
    }

    private fun setupOverlay() {
        val v = OverlayView(this)
        v.panelMode = Settings.panel(this)
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 28)
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        wm.addView(v, lp)
        overlay = v
    }

    private fun setupCapture(code: Int, data: Intent) {
        val mpm = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data)
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                main.post {
                    if (!running) return@post
                    say("A transmissão de tela foi encerrada. Toque na notificação para reconectar.", true)
                    notifyReconnect()
                    stopSelf()
                }
            }
        }, main)
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        screenW = dm.widthPixels; screenH = dm.heightPixels
        // captura em resolução menor: bem menos memória e CPU, e o tabuleiro continua nítido
        capW = min(cfg.captureWidth, screenW)
        capH = (screenH.toLong() * capW / screenW).toInt()
        val ir = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        display = mp.createVirtualDisplay(
            "chess-cap", capW, capH, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, ir.surface, null, main
        )
        reader = ir; projection = mp
    }

    // ---------- laço principal ----------

    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (paused) { main.postDelayed(this, 500); return }
            if (busy.compareAndSet(false, true)) {
                val ov = overlay
                val has = ov != null && ov.hasArrow
                val segs = if (has) ov?.segmentsInSquares() else null
                try {
                    vision.execute {
                        when {
                            !has -> fullCycle(false)          // sem seta: lê direto
                            segs == null -> fullCycle(true)
                            else -> lightCycle(segs)          // com seta: checa sem esconder nada
                        }
                    }
                } catch (e: Exception) {
                    busy.set(false)
                }
            }
            main.postDelayed(this, nextDelay())
        }
    }

    /** Com seta na tela: só olha se o tabuleiro (fora das setas) mudou. Só esconde a seta se mudou. */
    private fun lightCycle(segs: FloatArray) {
        var needFull = true
        try {
            val br = boardReader
            val bmp = grab()
            needFull = br == null || bmp == null || !br.isCalibrated() ||
                candidate != stable || reanalyse ||
                SystemClock.uptimeMillis() - lastFull > FULL_EVERY ||
                br.changedSince(bmp, segs)
        } catch (e: Exception) {
            needFull = true
        }
        if (needFull) fullCycle(true) else busy.set(false)
    }

    /** Leitura completa; com [hide] esconde a seta por um instante para o print sair limpo. */
    private fun fullCycle(hide: Boolean) {
        var restored = !hide
        try {
            var bmp: Bitmap?
            var fresh = true
            if (hide) {
                val before = frameSeq
                main.post { overlay?.visibility = View.INVISIBLE }
                Thread.sleep(HIDE_MS)
                bmp = grab()
                // espera chegar um quadro NOVO (sem a seta); se não vier, não lê um print velho
                var tries = 0
                while (frameSeq == before && tries++ < 12) { Thread.sleep(30); bmp = grab() }
                fresh = frameSeq != before
                restored = true
                main.post { if (!paused) overlay?.visibility = View.VISIBLE }
            } else {
                bmp = grab()
            }
            if (fresh) {
                lastFull = SystemClock.uptimeMillis()
                if (bmp != null) process(bmp)
            }
        } catch (e: Exception) {
            // ignora e tenta de novo no próximo ciclo
        } finally {
            if (!restored) main.post { if (!paused) overlay?.visibility = View.VISIBLE }
            busy.set(false)
        }
    }

    private fun nextDelay(): Long {
        if (missStreak >= 4) return POLL_LOST
        val ov = overlay ?: return POLL_IDLE
        return if (ov.hasArrow) POLL_ARROW else POLL_IDLE
    }

    /** Pega o quadro mais novo. Reaproveita o mesmo Bitmap; se não veio quadro novo, usa o último. */
    private fun grab(): Bitmap? {
        val img = try { reader?.acquireLatestImage() } catch (e: Exception) { null }
        if (img != null) {
            try {
                val p = img.planes[0]
                val rowPad = p.rowStride - p.pixelStride * img.width
                val w = img.width + rowPad / p.pixelStride
                val h = img.height
                val b = shot?.takeIf { it.width == w && it.height == h }
                    ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { shot = it }
                b.copyPixelsFromBuffer(p.buffer)
                frameSeq++
            } catch (e: Exception) {
                // quadro inválido: usa o anterior
            } finally { img.close() }
        }
        return shot
    }

    private fun process(bmp: Bitmap) {
        if (paused) return
        val br = boardReader ?: return

        if (!br.isCalibrated()) {
            if (br.tryCalibrate(bmp, capW, capH)) { missStreak = 0; say("Calibrado! Pode jogar.") }
            else { missStreak++; say("Abra uma partida NOVA (posição inicial) para calibrar.") }
            return
        }

        val rd = br.read(bmp, capW, capH)
        if (rd == null) { missStreak++; if (missStreak >= 8) clearArrow(); return }   // falha passageira: mantém a seta
        missStreak = 0

        val key = Fen.placement(rd.grid)
        if (key != candidate) { candidate = key; return }   // espera a posição estabilizar
        if (key == stable && !reanalyse) return             // nada mudou

        val eng = engine ?: return
        val prev = stableGrid
        stable = key

        // leitura impossível: ignora e MANTÉM as setas (só apaga se isso persistir)
        if (!Fen.sane(rd.grid)) { if (++insane >= 4) stopAnalysis(); return }
        insane = 0
        val repeat = key == analysedKey
        if (repeat && !reanalyse) { stableGrid = rd.grid; return }   // mesma posição já analisada: não refaz nem apaga
        reanalyse = false
        stableGrid = rd.grid

        // nova partida: restaura direitos de roque, contador de lances e limpa o hash do motor
        if (key == Fen.START) { rights.reset(); moves = 0; turnWhite = true; eng.newGame() } else if (!repeat) moves++
        rights.update(rd.grid)

        val userWhite = br.bottomIsWhite
        // de quem é a vez: pelo que mudou no tabuleiro (aguenta 2 lances de uma vez)
        var white = if (key == Fen.START) true else (Fen.turnAfter(prev, rd.grid, turnWhite) ?: userWhite)
        // quem NÃO joga não pode estar em xeque; se estiver, a vez é do outro lado
        if (Fen.inCheck(rd.grid, !white)) white = !white
        if (Fen.inCheck(rd.grid, !white)) { if (++insane >= 4) stopAnalysis(); return }   // os dois em xeque = leitura errada
        turnWhite = white
        val ourTurn = white == userWhite

        val fen = Fen.build(rd.grid, white, rights, Fen.epSquare(prev, rd.grid, white), moves / 2 + 1)
        val myGen = ++gen
        analysedKey = key
        if (!repeat) clearArrow()   // posição nova: tira a sugestão velha (se o motor só reiniciou, mantém)
        val rs = screenRect(rd.rect)

        // Análise contínua. Na SUA vez: setas dos melhores lances + previsão da resposta do adversário.
        // Na vez DELE: previsão do lance que ele deve jogar (e o motor já "esquenta" o hash para a sua resposta).
        eng.analyse(fen) { lines, stab, _ ->
            if (myGen != gen) return@analyse
            val ok = lines.filter { MOVE.matches(it.move) }
            if (ok.isEmpty()) return@analyse
            val best = ok.first()
            val arrows = ArrayList<Arrow>()
            if (ourTurn) {
                for (l in ok) {
                    val (x1, y1) = center(l.move.substring(0, 2), rs, userWhite)
                    val (x2, y2) = center(l.move.substring(2, 4), rs, userWhite)
                    val next = l.pv.drop(1).take(2).joinToString(" ")
                    val conf = if (l.depth >= 20 && stab >= 4) "alta" else if (stab >= 2) "média" else "baixa"
                    val label = "${l.rank}. ${l.move.padEnd(5)} ${l.scoreText.padStart(6)} " +
                        "${l.winPct.toString().padStart(3)}%  d${l.depth}" +
                        (if (next.isNotEmpty()) "  $next" else "") +
                        (if (l.rank == 1) "  [conf. $conf]" else "")
                    arrows.add(Arrow(x1, y1, x2, y2, l.rank, label))
                }
                val reply = best.pv.getOrNull(1)
                if (reply != null && MOVE.matches(reply)) {
                    arrows.add(predArrow(reply, best.pv.getOrNull(2), "depois", rs, userWhite))
                }
            } else {
                arrows.add(predArrow(best.move, best.pv.getOrNull(1), "então", rs, userWhite))
            }
            main.post { showLines(myGen, arrows, rs) }
        }
    }

    /** Seta vermelha: lance que o adversário deve jogar (e, entre parênteses, a sua resposta). */
    private fun predArrow(mv: String, then: String?, word: String, rs: BoardRect, userWhite: Boolean): Arrow {
        val (x1, y1) = center(mv.substring(0, 2), rs, userWhite)
        val (x2, y2) = center(mv.substring(2, 4), rs, userWhite)
        val label = "Prevê: $mv" + (if (then != null) "  ($word $then)" else "")
        return Arrow(x1, y1, x2, y2, 4, label)
    }

    private fun stopAnalysis() {
        gen++
        engine?.stop()
        clearArrow()
    }

    /** Converte o retângulo do tabuleiro da captura reduzida para pixels reais da tela. */
    private fun screenRect(r: BoardRect): BoardRect {
        val fx = screenW.toFloat() / capW
        val fy = screenH.toFloat() / capH
        return BoardRect((r.x * fx).toInt(), (r.y * fy).toInt(), (r.size * fx).toInt())
    }

    private fun center(sq: String, r: BoardRect, bottomWhite: Boolean): Pair<Float, Float> {
        val file = sq[0] - 'a'; val rank = sq[1] - '1'
        val col = if (bottomWhite) file else 7 - file
        val row = if (bottomWhite) 7 - rank else rank
        val s = r.size / 8f
        return Pair(r.x + (col + 0.5f) * s, r.y + (row + 0.5f) * s)
    }

    private fun clearArrow() {
        main.post {
            main.removeCallbacks(uiRun)
            uiSig = ""; uiAt = 0L
            overlay?.clear()
        }
    }

    private fun sigOf(a: List<Arrow>) =
        a.joinToString("|") { "${it.rank}:${it.x1.toInt()},${it.y1.toInt()}>${it.x2.toInt()},${it.y2.toInt()}" }

    /** Roda na thread principal. Lance novo aparece rápido; só o texto (profundidade, %) muda devagar. */
    private fun showLines(g: Int, arrows: List<Arrow>, rs: BoardRect) {
        if (g != gen) return
        uiArrows = arrows; uiRect = rs; uiGen = g
        val ov = overlay ?: return
        val gap = if (sigOf(arrows) != uiSig) 700L else 1800L
        val wait = uiAt + gap - SystemClock.uptimeMillis()
        main.removeCallbacks(uiRun)
        if (!ov.hasArrow || wait <= 0) applyUi() else main.postDelayed(uiRun, wait)
    }

    private fun applyUi() {
        if (uiGen != gen) return
        val r = uiRect ?: return
        overlay?.setLines(uiArrows, r)
        uiSig = sigOf(uiArrows)
        uiAt = SystemClock.uptimeMillis()
    }

    private fun say(msg: String, long: Boolean = false) {
        if (msg == lastMsg) return
        lastMsg = msg
        main.post { Toast.makeText(this, msg, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show() }
    }

    override fun onDestroy() {
        running = false
        gen++
        main.removeCallbacksAndMessages(null)
        overlay?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        display?.release()
        reader?.close()
        projection?.stop()
        val e = engine
        Thread { e?.close() }.start()
        vision.shutdown()
        super.onDestroy()
    }
}
