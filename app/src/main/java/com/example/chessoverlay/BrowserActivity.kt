package com.example.chessoverlay

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Random

class BrowserActivity : Activity() {
    companion object {
        private const val HOME = "https://www.chess.com/play/online"
        private const val BOTS = "https://www.chess.com/play/computer"
        const val EXTRA_OPEN_BOTS = "open_bots"
        private val MOVE = Regex("[a-h][1-8][a-h][1-8][qrbn]?")
        private const val BOARD = "window.chessOverlayBoard"
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var web: WebView
    private lateinit var root: FrameLayout
    private var recoveryUrl: String? = null
    private var lastPageUrl: String? = null
    private var review = false
    private var pageReady = false
    private var pageFailed = false
    @Volatile private var engineRequest = 0
    private var engineStarting = false
    private lateinit var status: TextView
    private lateinit var body: LinearLayout
    private lateinit var toggle: Button
    private var open = false
    private var engine: UciEngine? = null
    private val engineCommands = EngineCommandQueue()
    private lateinit var cfg: EngineConfig

    private data class Position(val revision: Int, val fen: String, val blackBottom: Boolean)

    private val boardScript by lazy { assets.open("chess-board.js").bufferedReader().use { it.readText() } }
    private var page = 0
    private var candidate: Position? = null
    private var stable: Position? = null
    private var analysed: Position? = null
    private var played: Position? = null
    private var destroyed = false
    private var foreground = false
    private var readInFlight = false
    private var interacting = false
    private var readGeneration = 0
    private var engineError: String? = null
    @Volatile private var gen = 0
    private var show = true
    private var auto = false
    private var ourTurn = false
    private var lastPush = ""
    private var lastMoveSig = ""
    private var lastPushAt = 0L
    private val rnd = Random()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cfg = Settings.build(this)
        auto = Settings.auto(this)

        root = FrameLayout(this)
        web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(-1, -1))

        val bar = FrameLayout(this)

        toggle = Button(this).apply {
            text = "▴"
            textSize = 14f
            isAllCaps = false
            minWidth = 0
            minHeight = 0
            background = chipBg(0xCC101010.toInt())
            setTextColor(0xFFE0E0E0.toInt())
            setPadding(dp(14), dp(4), dp(14), dp(4))
            setOnClickListener { open = !open; applyBarState() }
        }
        val tlp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END)
        val mt = dp(10)
        tlp.setMargins(mt, mt, mt, mt)
        bar.addView(toggle, tlp)

        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            background = chipBg(0xCC101010.toInt())
            setPadding(dp(10), dp(2), dp(10), dp(8))
        }
        status = TextView(this).apply {
            textSize = 11f
            setTextColor(0xFFB0B0B0.toInt())
            text = "carregando..."
        }
        body.addView(status)

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun act(label: String, run: (Button) -> Unit) = Button(this).apply {
            text = label
            textSize = 11f
            isAllCaps = false
            minWidth = 0
            minHeight = 0
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(2), dp(6), dp(2), dp(6))
            setOnClickListener { run(this) }
            row.addView(this, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        act(if (show) "Setas: on" else "Setas: off") { b ->
            show = !show
            b.text = if (show) "Setas: on" else "Setas: off"
            if (show) analyseStable() else clearAnalysis()
        }
        act(if (auto) "Auto: on" else "Auto: off") { b ->
            auto = !auto
            Settings.setAuto(this, auto)
            b.text = if (auto) "Auto: on" else "Auto: off"
        }
        act("Painel " + (Settings.panel(this) + 1) + "/" + Settings.PANELS.size) { b ->
            Settings.nextPanel(this)
            b.text = "Painel " + (Settings.panel(this) + 1) + "/" + Settings.PANELS.size
            status.text = "Painel: " + Settings.PANELS[Settings.panel(this)]
            web.evaluateJavascript(
                "$BOARD?.setPanel(${Settings.panel(this)})", null
            )
        }
        act("Recarregar") {
            val url = recoveryUrl
            if (url == null) web.reload()
            else {
                recoveryUrl = null
                web.loadUrl(url)
            }
        }
        body.addView(row)
        val blp = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        val mb = dp(8)
        blp.setMargins(mb, mb, mb, dp(48))
        bar.addView(body, blp)

        root.addView(bar, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        applyBarState()

        setupWeb()
        web.loadUrl(startUrl())
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun chipBg(color: Int) = GradientDrawable().apply {
        cornerRadius = dp(10).toFloat()
        setColor(color)
    }

    private fun applyBarState() {
        body.visibility = if (open) LinearLayout.VISIBLE else LinearLayout.GONE
        toggle.text = if (open) "▾" else "▴"
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun setupWeb() {
        web.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    interacting = true
                    main.removeCallbacks(poll)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    interacting = false
                    main.removeCallbacks(poll)
                    if (foreground) main.post(poll)
                }
            }
            false
        }
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            allowFileAccess = false
            allowContentAccess = false
            userAgentString = userAgentString.replace("; wv", "")
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(v: WebView, url: String, favicon: android.graphics.Bitmap?) {
                if (v !== web || destroyed) return
                page++
                pageReady = false
                pageFailed = false
                invalidateReads()
                updateRoute(url)
                if (!review) status.text = "Carregando a página…"
            }

            override fun onPageFinished(v: WebView, url: String) {
                if (v !== web || destroyed || url != v.url || pageFailed || recoveryUrl != null) return
                updateRoute(url)
                if (!canAnalyse(url)) return
                val currentPage = page
                main.removeCallbacks(poll)
                v.evaluateJavascript(boardScript) {
                    if (destroyed || v !== web || currentPage != page || !canAnalyse(v.url)) return@evaluateJavascript
                    pageReady = true
                    v.evaluateJavascript("$BOARD?.setPanel(${Settings.panel(this@BrowserActivity)})", null)
                    if (foreground) main.post(poll)
                }
            }

            override fun doUpdateVisitedHistory(v: WebView, url: String, isReload: Boolean) {
                if (v !== web || destroyed || recoveryUrl != null) return
                val wasReview = review
                updateRoute(url)
                if (wasReview && !review && canAnalyse(url) && !pageReady) onPageFinished(v, url)
            }

            override fun onReceivedError(v: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (v !== web || destroyed || !request.isForMainFrame) return
                pageReady = false
                pageFailed = true
                invalidateReads()
                releaseEngine()
                status.text = "Não foi possível carregar a página. Toque em Recarregar."
                open = true
                applyBarState()
            }

            override fun onRenderProcessGone(v: WebView, detail: RenderProcessGoneDetail): Boolean {
                // The old WebView cannot be used again, including for JS or reload.
                (v.parent as? ViewGroup)?.removeView(v)
                if (v !== web || destroyed) {
                    v.destroy()
                    return true
                }
                page++
                pageReady = false
                recoveryUrl = lastPageUrl ?: startUrl()
                web = WebView(this@BrowserActivity)
                root.addView(web, 0, FrameLayout.LayoutParams(-1, -1))
                v.destroy()
                setupWeb()
                invalidateReads()
                releaseEngine()
                interacting = false
                status.text = "O navegador foi interrompido. Toque em Recarregar para voltar à mesma página."
                open = true
                applyBarState()
                return true
            }

            override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                val uri = req.url
                if (isChessCom(uri) || (uri.scheme == "https" && uri.host == "lichess.org")) return false
                if (req.isForMainFrame && uri.scheme in setOf("http", "https")) {
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                }
                return true
            }
        }
    }

    private fun startUrl() = if (intent.getBooleanExtra(EXTRA_OPEN_BOTS, false)) BOTS else HOME

    private fun invalidateReads() {
        readGeneration++
        readInFlight = false
        main.removeCallbacks(poll)
        resetBoard()
    }

    private fun updateRoute(url: String) {
        val uri = Uri.parse(url)
        if (isChessCom(uri)) lastPageUrl = url
        val nextReview = isChessCom(uri) && isReviewPath(uri.path)
        if (nextReview == review) return
        review = nextReview
        pageReady = false
        invalidateReads()
        if (review) {
            releaseEngine()
            status.text = "Revisão do Chess.com"
        }
    }

    private fun canAnalyse(url: String?): Boolean {
        val uri = url?.let(Uri::parse) ?: return false
        return isChessCom(uri) && !isReviewPath(uri.path) && recoveryUrl == null
    }

    private fun isChessCom(uri: Uri) =
        uri.scheme == "https" && uri.host in setOf("www.chess.com", "chess.com")

    private val poll = Runnable { readBoard() }

    private fun readBoard() {
        val currentPage = page
        if (destroyed || !foreground || interacting || readInFlight || !pageReady || !canAnalyse(web.url)) return
        val generation = readGeneration
        readInFlight = true
        web.evaluateJavascript("$BOARD?.read()") { value ->
            if (generation != readGeneration) return@evaluateJavascript
            readInFlight = false
            if (destroyed || !foreground || interacting || page != currentPage || !canAnalyse(web.url)) return@evaluateJavascript
            val reading = runCatching { JSONObject(value ?: "") }.getOrNull()
            val fen = reading?.optString("fen").orEmpty()
            val revision = reading?.optInt("revision") ?: 0
            val previous = candidate
            val position = if (fen.isEmpty() || revision <= 0) null
                else Position(revision, fen, reading?.optBoolean("blackBottom") == true)
            if (position != previous) {
                resetBoard()
                candidate = position
            }
            if (position == null) {
                status.text = when (reading?.optString("status")) {
                    "turn" -> "Peças encontradas. Aguardando a vez de jogar…"
                    "unsupported" -> "Tabuleiro encontrado, mas a posição não está disponível na página."
                    else -> "Aguardando um tabuleiro do Chess.com…"
                }
            } else if (position == previous && stable != position) {
                if (Fen.forEngine(fen)) {
                    stable = position
                    status.text = engineError ?: if (reading?.optString("source") == "dom")
                        "Tabuleiro lido pelas peças. Direitos de roque e en passant podem estar indisponíveis."
                    else "Tabuleiro lido."
                    analyseStable()
                } else {
                    status.text = "Aguardando uma posição válida…"
                }
            }
            if (stable != null && position == stable) analyseStable()
            main.postDelayed(poll, 220)
        }
    }

    private fun releaseEngine() {
        engineRequest++
        engineStarting = false
        engineError = null
        val old = engine
        engine = null
        old?.let { engineCommands.submit { it.close() } }
    }

    private fun startEngine() {
        engineStarting = true
        val request = ++engineRequest
        engineCommands.submit {
            if (request != engineRequest) return@submit
            try {
                val e = UciEngine(this, cfg, { Settings.threadsNow(this, cfg) }) { msg ->
                    main.post { if (!destroyed && request == engineRequest) showEngineError(msg) }
                }
                main.post {
                    if (!destroyed && request == engineRequest && engineError == null) {
                        engineStarting = false
                        engine = e
                        analyseStable()
                    } else Thread { e.close() }.start()
                }
            } catch (ex: Exception) {
                main.post {
                    if (!destroyed && request == engineRequest) showEngineError("Motor: " + ex.message)
                }
            }
        }
    }

    private fun showEngineError(msg: String) {
        engineStarting = false
        engineError = msg
        val oldEngine = engine
        engine = null
        clearAnalysis()
        oldEngine?.let { e -> engineCommands.submit { e.close() } }
        status.text = msg
        open = true
        applyBarState()
    }

    private fun analyseStable() {
        val position = stable ?: return
        if (!foreground || !show || !pageReady || !canAnalyse(web.url) || position == analysed) return
        val e = engine
        if (e == null) {
            if (!engineStarting && engineError == null) startEngine()
            return
        }
        analysed = position
        ourTurn = (position.fen.split(' ')[1] == "w") != position.blackBottom
        val g = ++gen
        engineCommands.submit {
            if (g != gen) return@submit
            runCatching {
                e.analyse(position.fen) { lines, stability, final ->
                    main.post { if (!destroyed) onLines(g, position, lines, stability, final) }
                }
            }.onFailure { error ->
                main.post {
                    if (!destroyed && g == gen && engine === e) showEngineError("Motor: " + error.message)
                }
            }
        }
    }

    private fun resetBoard() {
        if (candidate == null && stable == null) return
        candidate = null
        stable = null
        played = null
        clearAnalysis()
    }

    private fun onLines(g: Int, position: Position, lines: List<PvLine>, stab: Int, final: Boolean) {
        if (g != gen || !show) return
        val ok = lines.filter { MOVE.matches(it.move) }
        if (ok.isEmpty()) return
        val best = ok.first()

        val arr = JSONArray()
        if (ourTurn) {
            for (l in ok) {
                val conf = if (l.depth >= 20 && stab >= 4) "alta" else if (stab >= 2) "media" else "baixa"
                val next = l.pv.drop(1).take(2).joinToString(" ")
                val label = l.rank.toString() + ". " + l.move + "  " + l.scoreText + "  " +
                    l.winPct + "%  d" + l.depth +
                    (if (next.isEmpty()) "" else "  " + next) +
                    (if (l.rank == 1) "  [conf. " + conf + "]" else "")
                arr.put(JSONObject().apply {
                    put("f", l.move.substring(0, 2))
                    put("t", l.move.substring(2, 4))
                    put("r", l.rank)
                    put("s", label)
                })
            }
            val reply = best.pv.getOrNull(1)
            if (reply != null && MOVE.matches(reply)) {
                val then = best.pv.getOrNull(2)
                arr.put(JSONObject().apply {
                    put("f", reply.substring(0, 2))
                    put("t", reply.substring(2, 4))
                    put("r", 4)
                    put("s", "Preve: " + reply + (if (then != null) "  (depois " + then + ")" else ""))
                })
            }
        } else {
            val then = best.pv.getOrNull(1)
            arr.put(JSONObject().apply {
                put("f", best.move.substring(0, 2))
                put("t", best.move.substring(2, 4))
                put("r", 4)
                put("s", "Preve: " + best.move + (if (then != null) "  (entao " + then + ")" else ""))
            })
        }

        val sig = arr.toString()
        val now = SystemClock.uptimeMillis()
        val moveSig = ok.joinToString("|") { "${it.rank}:${it.move}" }
        if (moveSig != lastMoveSig || (sig != lastPush && (final || now - lastPushAt >= 1200))) {
            lastPush = sig
            lastMoveSig = moveSig
            lastPushAt = now
            web.evaluateJavascript("$BOARD?.draw(${position.revision},$sig,${Settings.panel(this)})", null)
        }

        if (final && auto && ourTurn && best.rank == 1) maybePlay(position, best.move)
    }

    private fun maybePlay(position: Position, move: String) {
        if (played == position) return
        played = position
        val delay = Settings.autoDelay(this) + rnd.nextInt(400)
        val currentPage = page
        val currentGeneration = gen
        main.postDelayed({
            if (foreground && auto && show && currentPage == page &&
                currentGeneration == gen && stable == position && canAnalyse(web.url)) {
                web.evaluateJavascript("$BOARD?.play(${position.revision},${JSONObject.quote(move)})", null)
            }
        }, delay.toLong())
    }

    private fun clearAnalysis() {
        gen++
        analysed = null
        lastPush = ""
        lastMoveSig = ""
        val currentEngine = engine
        if (currentEngine != null) {
            engineCommands.submit { runCatching { currentEngine.stop() } }
        }
        web.evaluateJavascript("$BOARD?.clear()", null)
    }

    override fun onResume() {
        super.onResume()
        foreground = true
        main.removeCallbacks(poll)
        main.post(poll)
    }

    override fun onPause() {
        foreground = false
        interacting = false
        readGeneration++
        readInFlight = false
        main.removeCallbacks(poll)
        clearAnalysis()
        played = null
        CookieManager.getInstance().flush()
        super.onPause()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        destroyed = true
        engineRequest++
        gen++
        main.removeCallbacks(poll)
        val oldEngine = engine
        engine = null
        engineCommands.finish { oldEngine?.close() }
        web.destroy()
        super.onDestroy()
    }
}
