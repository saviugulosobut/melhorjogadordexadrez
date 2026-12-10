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
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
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

/** Recebe da pagina o estado do tabuleiro (FEN, de quem e a vez) e desenha as setas. */
class WebBoardBridge(private val act: BrowserActivity) {

    @JavascriptInterface
    fun state(fen: String, playing: String) = act.postState(fen, playing)

    @JavascriptInterface
    fun status(msg: String) = act.postStatus(msg)
}

/**
 * Navegador interno: abre o chess.com dentro do app e le o tabuleiro pela API de jogo da propria pagina.
 * O tabuleiro novo do chess.com e desenhado em canvas (PixiJS), entao nao existe DOM de pecas para ler.
 */
class BrowserActivity : Activity() {

    companion object {
        private const val HOME = "https://www.chess.com/play/online"
        private val MOVE = Regex("[a-h][1-8][a-h][1-8][qrbn]?")

        // Aberto antes da pagina montar o tabuleiro: forca shadow root "open" e guarda a referencia.
        private const val SHADOW_JS = """
(function () {
  if (window.__shadowOpen) return;
  window.__shadowOpen = true;
  var orig = Element.prototype.attachShadow;
  Element.prototype.attachShadow = function (init) {
    var o = init || {};
    if (o.mode === 'closed') {
      var c = {};
      for (var k in o) c[k] = o[k];
      c.mode = 'open';
      init = c;
    }
    var r = orig.call(this, init);
    try { this.__shadow = r; } catch (e) {}
    return r;
  };
})();
"""

        // Script injetado na pagina: le o estado pelo objeto de jogo, desenha as setas e joga o lance.
        private const val PAGE_JS = """
(function () {
  if (window.__cheat) return;

  const COLORS = ['rgba(255,160,0,0.92)', 'rgba(61,139,255,0.72)',
                  'rgba(168,85,247,0.62)', 'rgba(255,59,48,0.82)'];
  const WIDTH  = [0.17, 0.12, 0.09, 0.08];

  let cv = null, ctx = null, arrows = [], panel = 0;
  let rect = null, orient = false, okShown = false;
  let lastFen = '', lastAt = 0, lastStatusAt = 0, diagAt = 0;

  function status(msg) {
    const now = Date.now();
    if (now - lastStatusAt < 2500) return;
    lastStatusAt = now;
    try { Native.status(msg); } catch (e) {}
  }

  function boardEl() {
    const list = document.querySelectorAll('wc-chess-board, chess-board, #board-single, .board');
    for (let i = 0; i < list.length; i++) if (gameOf(list[i])) return list[i];
    return list[0] || null;
  }

  function gameOf(el) {
    if (!el) return null;
    let g = null;
    try { g = el.game || el.__game; } catch (e) {}
    if (!g && el.shadowRoot) {
      const inner = el.shadowRoot.querySelector('wc-chess-board, chess-board');
      if (inner) { try { g = inner.game || inner.__game; } catch (e) {} }
    }
    return (g && typeof g.getFEN === 'function') ? g : null;
  }

  function playingColor(g, el) {
    try { if (g.getPlayingColor) return g.getPlayingColor(); } catch (e) {}
    if (el.classList && el.classList.contains('flipped')) return 'black';
    return 'white';
  }

  // ---------- camada de desenho (canvas fixo, acima de tudo) ----------

  function ensureCanvas() {
    if (cv && cv.isConnected) return;
    cv = document.createElement('canvas');
    cv.style.cssText =
      'position:fixed;left:0;top:0;width:100vw;height:100vh;pointer-events:none;z-index:2147483000';
    document.body.appendChild(cv);
    ctx = cv.getContext('2d');
  }

  function squarePos(s) {
    const f = s.charCodeAt(0) - 97, rk = +s[1] - 1;
    const sqx = rect.w / 8, sqy = rect.h / 8;
    return orient
      ? [rect.x + (7 - f + 0.5) * sqx, rect.y + (rk + 0.5) * sqy]
      : [rect.x + (f + 0.5) * sqx, rect.y + (7 - rk + 0.5) * sqy];
  }

  function drawArrow(c, a, z, rank, sq) {
    const k = Math.min(Math.max(rank - 1, 0), 3);
    const dx = z[0] - a[0], dy = z[1] - a[1];
    const len = Math.hypot(dx, dy);
    if (len < 1) return;
    const ux = dx / len, uy = dy / len;
    const head = sq * (0.5 - 0.05 * k);
    c.strokeStyle = COLORS[k];
    c.fillStyle = COLORS[k];
    c.lineWidth = sq * WIDTH[k];
    c.lineCap = 'round';
    c.beginPath();
    c.moveTo(a[0], a[1]);
    c.lineTo(z[0] - ux * head * 0.8, z[1] - uy * head * 0.8);
    c.stroke();
    const bx = z[0] - ux * head, by = z[1] - uy * head;
    const px = -uy * head * 0.5, py = ux * head * 0.5;
    c.beginPath();
    c.moveTo(z[0], z[1]);
    c.lineTo(bx + px, by + py);
    c.lineTo(bx - px, by - py);
    c.closePath();
    c.fill();
    c.beginPath();
    c.arc(a[0], a[1], sq * 0.12, 0, 6.2832);
    c.fill();
  }

  function paint() {
    if (!ctx) return;
    const w = window.innerWidth, h = window.innerHeight;
    const dpr = window.devicePixelRatio || 1;
    if (cv.width !== Math.round(w * dpr) || cv.height !== Math.round(h * dpr)) {
      cv.width = Math.round(w * dpr);
      cv.height = Math.round(h * dpr);
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, w, h);
    if (!rect || !arrows.length) return;

    const sqx = rect.w / 8, sqy = rect.h / 8;
    const sq = Math.min(sqx, sqy);

    const best = arrows.filter(function (a) { return a.r === 1; })[0];
    if (best) {
      const p = squarePos(best.f), q = squarePos(best.t);
      ctx.fillStyle = 'rgba(255,160,0,0.38)';
      ctx.fillRect(p[0] - sqx / 2, p[1] - sqy / 2, sqx, sqy);
      ctx.fillStyle = 'rgba(255,160,0,0.55)';
      ctx.fillRect(q[0] - sqx / 2, q[1] - sqy / 2, sqx, sqy);
    }

    arrows.slice().sort(function (p, q) { return q.r - p.r; })
      .forEach(function (a) { drawArrow(ctx, squarePos(a.f), squarePos(a.t), a.r, sq); });

    if (panel === 2) return;
    const rows = panel === 1
      ? arrows.filter(function (a) { return a.r === 1 || a.r === 4; })
      : arrows;
    if (!rows.length) return;
    const fs = sq * 0.30;
    ctx.font = 'bold ' + fs + 'px monospace';
    ctx.textBaseline = 'middle';
    const lh = fs * 1.45;
    let tw = 0;
    rows.forEach(function (a) { tw = Math.max(tw, ctx.measureText(a.s).width); });
    const bw = Math.min(tw + fs * 1.6, rect.w - fs);
    const top = (rect.y - lh * rows.length - fs * 0.9 >= 0)
      ? rect.y - lh * rows.length - fs * 0.9
      : rect.y + rect.h + fs * 0.4;
    ctx.fillStyle = 'rgba(20,20,20,0.80)';
    ctx.fillRect(rect.x + fs * 0.2, top, bw, lh * rows.length + fs * 0.5);
    rows.forEach(function (a, i) {
      const y = top + fs * 0.25 + lh * (i + 0.5);
      ctx.fillStyle = COLORS[Math.min(Math.max(a.r - 1, 0), 3)];
      ctx.beginPath();
      ctx.arc(rect.x + fs * 0.2 + fs * 0.55, y, fs * 0.32, 0, 6.2832);
      ctx.fill();
      ctx.fillStyle = '#fff';
      ctx.fillText(a.s, rect.x + fs * 0.2 + fs * 1.15, y);
    });
  }

  // ---------- leitura ----------

  function tick() {
    ensureCanvas();
    const el = boardEl();
    const g = gameOf(el);
    if (!el || !g) {
      if (Date.now() - diagAt > 2000) {
        diagAt = Date.now();
        status(el
          ? 'Achei o tabuleiro mas sem API de jogo | game=' + (el.game ? 1 : 0)
          : 'Sem tabuleiro | hosts=' + document.querySelectorAll('wc-chess-board, chess-board, .board').length +
            ' pieces=' + document.querySelectorAll('.piece').length +
            ' canvas=' + document.querySelectorAll('canvas').length);
      }
      return;
    }
    const r = el.getBoundingClientRect();
    if (!r.width || !r.height) return;
    rect = { x: r.left, y: r.top, w: r.width, h: r.height };
    orient = playingColor(g, el) === 'black';

    let fen = '';
    try { fen = g.getFEN(); } catch (e) {}
    if (!fen) return;
    if (!okShown) { okShown = true; status('API de jogo ok'); }

    if (fen !== lastFen || Date.now() - lastAt > 400) {
      lastFen = fen; lastAt = Date.now();
      try { Native.state(fen, orient ? 'black' : 'white'); } catch (e) {}
    }
    paint();
  }

  // ---------- jogar ----------

  function fire(el, type, x, y) {
    const o = {
      bubbles: true, cancelable: true, clientX: x, clientY: y,
      pointerId: 1, isPrimary: true, button: 0,
      buttons: type.indexOf('down') >= 0 ? 1 : 0, pointerType: 'touch'
    };
    let ev;
    try { ev = new PointerEvent(type, o); } catch (e) { ev = new MouseEvent(type, o); }
    el.dispatchEvent(ev);
  }

  window.__cheat = {
    draw: function (json) {
      try { const o = JSON.parse(json); arrows = o.a || []; panel = o.p || 0; paint(); }
      catch (e) {}
    },
    clear: function () { arrows = []; paint(); },
    setPanel: function (n) { panel = n; paint(); },
    play: function (from, to, promo) {
      const el = boardEl(), g = gameOf(el);
      if (!el || !rect) return false;
      if (g && g.move) {
        try {
          if (g.move({ from: from, to: to, promotion: promo || 'q' })) return true;
        } catch (e) {}
      }
      const target = el.shadowRoot
        ? (el.shadowRoot.querySelector('canvas') || el) : el;
      const a = squarePos(from), z = squarePos(to);
      fire(target, 'pointerdown', a[0], a[1]);
      fire(target, 'pointerup', a[0], a[1]);
      setTimeout(function () {
        fire(target, 'pointerdown', z[0], z[1]);
        fire(target, 'pointerup', z[0], z[1]);
      }, 90);
      return true;
    }
  };

  window.addEventListener('resize', paint);
  window.addEventListener('scroll', paint, true);
  setInterval(tick, 150);
})();
"""

    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var web: WebView
    private lateinit var status: TextView
    private lateinit var body: LinearLayout
    private lateinit var toggle: Button
    private var open = false
    private var engine: UciEngine? = null
    private lateinit var cfg: EngineConfig

    private var candidate: String? = null
    private var stable: String? = null
    private var analysedKey: String? = null
    private var playedKey: String? = null
    private var insane = 0
    private var gen = 0
    private var show = true
    private var auto = false
    private var ourTurn = false
    private var lastPush = ""
    private var lastPushAt = 0L
    private val rnd = Random()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        cfg = Settings.build(this)
        auto = Settings.auto(this)

        val root = FrameLayout(this)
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
            if (!show) clearArrows()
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
                "window.__cheat && window.__cheat.setPanel(" + Settings.panel(this) + ")", null
            )
        }
        act("Recarregar") { web.reload() }
        body.addView(row)
        val blp = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        val mb = dp(8)
        blp.setMargins(mb, mb, mb, dp(48))
        bar.addView(body, blp)

        root.addView(bar, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        applyBarState()

        setupWeb()
        startEngine()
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

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWeb() {
        WebView.setWebContentsDebuggingEnabled(true)
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // sem o token "; wv" o chess.com serve o app web normal em vez de "navegador nao suportado"
            userAgentString = userAgentString.replace("; wv", "")
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        web.addJavascriptInterface(WebBoardBridge(this), "Native")

        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(v: WebView, url: String) = inject(v)

            override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                val u = req.url.toString()
                if (u.contains("chess.com") || u.contains("lichess.org")) return false
                if (u.startsWith("http")) {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                    return true
                }
                return true
            }
        }
        web.loadUrl(HOME)
    }

    private fun inject(v: WebView) {
        v.evaluateJavascript(SHADOW_JS, null)
        v.evaluateJavascript(PAGE_JS, null)
        v.evaluateJavascript(
            "window.__cheat && window.__cheat.setPanel(" + Settings.panel(this) + ")", null
        )
    }

    private fun startEngine() {
        Thread {
            try {
                val e = UciEngine(this, cfg, { cfg.threads }) { m -> postStatus(m) }
                engine = e
            } catch (ex: Exception) {
                postStatus("Motor: " + ex.message)
            }
        }.start()
    }

    // ---------- ponte com a pagina ----------

    fun postState(fen: String, playing: String) = main.post { onState(fen, playing) }

    fun postStatus(msg: String) = main.post {
        status.text = msg
        if (!open && (msg.contains("parou") || msg.startsWith("Motor"))) {
            open = true
            applyBarState()
        }
    }

    private fun onState(fen: String, playing: String) {
        if (!show) return
        if (fen != candidate) { candidate = fen; return }
        if (fen == stable) return
        analyseNow(fen, playing)
    }

    private fun analyseNow(fen: String, playing: String) {
        val parts = fen.split(' ')
        if (parts.size < 2) return
        val grid = Fen.grid(parts[0]) ?: return
        if (!Fen.sane(grid)) { if (++insane >= 3) clearArrows(); return }
        insane = 0
        stable = fen
        if (fen == analysedKey) return
        analysedKey = fen

        val whiteToMove = parts[1] == "w"
        ourTurn = whiteToMove == (playing == "white")
        val g = ++gen
        engine?.analyse(fen) { lines, stab -> onLines(g, lines, stab) }
    }

    private fun onLines(g: Int, lines: List<PvLine>, stab: Int) {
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
        if (sig == lastPush && now - lastPushAt < 1200) return
        lastPush = sig
        lastPushAt = now
        web.evaluateJavascript("window.__cheat && window.__cheat.draw(" + JSONObject.quote(sig) + ")", null)

        if (auto && ourTurn && best.depth >= 14 && stab >= 2) maybePlay(best.move)
    }

    private fun maybePlay(move: String) {
        val key = stable ?: return
        if (playedKey == key) return
        playedKey = key
        val delay = Settings.autoDelay(this) + rnd.nextInt(400)
        val from = move.substring(0, 2)
        val to = move.substring(2, 4)
        val promo = if (move.length > 4) move.substring(4, 5) else "q"
        main.postDelayed({
            if (auto && show) web.evaluateJavascript(
                "window.__cheat && window.__cheat.play('" + from + "','" + to + "','" + promo + "')", null
            )
        }, delay.toLong())
    }

    private fun clearArrows() {
        gen++
        web.evaluateJavascript("window.__cheat && window.__cheat.clear()", null)
    }

    override fun onPause() {
        super.onPause()
        CookieManager.getInstance().flush()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        gen++
        main.removeCallbacksAndMessages(null)
        engine?.let { e -> Thread { e.close() }.start() }
        engine = null
        web.removeJavascriptInterface("Native")
        web.destroy()
        super.onDestroy()
    }
}
