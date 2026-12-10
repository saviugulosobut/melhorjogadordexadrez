package com.example.chessoverlay

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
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

/** Recebe da pagina o estado do tabuleiro (placement, de quem e a vez, tabuleiro invertido). */
class WebBoardBridge(private val act: BrowserActivity) {

    @JavascriptInterface
    fun board(placement: String, turn: Int, flipped: Boolean) =
        act.postBoard(placement, turn, flipped)

    @JavascriptInterface
    fun status(msg: String) = act.postStatus(msg)
}

/**
 * Navegador interno: abre o chess.com dentro do app e le o tabuleiro pelo DOM.
 * Sem captura de tela, sem sobreposicao, sem calibracao e sem piscar.
 */
class BrowserActivity : Activity() {

    companion object {
        private const val HOME = "https://www.chess.com/play/online"
        private val MOVE = Regex("[a-h][1-8][a-h][1-8][qrbn]?")

        // Aberto ANTES da pagina montar o tabuleiro: forca shadow root "open" e guarda a referencia.
        // O tabuleiro do chess.com e um web component com shadow root fechado, invisivel para querySelectorAll.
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

        // Script injetado na pagina: le o tabuleiro, desenha as setas e joga o lance.
        private const val PAGE_JS = """
(function () {
  if (window.__cheat) return;

  const COLORS = ['rgba(255,160,0,0.92)', 'rgba(61,139,255,0.72)',
                  'rgba(168,85,247,0.62)', 'rgba(255,59,48,0.82)'];
  const WIDTH  = [0.17, 0.12, 0.09, 0.08];

  let boardEl = null, canvas = null, obs = null, ro = null;
  let arrows = [], panel = 0, dragSeen = 0;
  let lastPlacement = '', lastTurn = -9, lastStatusAt = 0, diagAt = 0, timer = 0;

  // ---------- utilidades de DOM (atravessam shadow roots) ----------

  function shadowOf(el) {
    if (!el) return null;
    return el.shadowRoot || el.__shadow || null;
  }

  function findAll(sel, root, out) {
    root = root || document; out = out || [];
    const hits = root.querySelectorAll(sel);
    for (let i = 0; i < hits.length; i++) out.push(hits[i]);
    const own = shadowOf(root);
    if (own) findAll(sel, own, out);
    const all = root.querySelectorAll('*');
    for (let i = 0; i < all.length; i++) {
      const sh = shadowOf(all[i]);
      if (sh) findAll(sel, sh, out);
    }
    return out;
  }

  function up(el) {
    if (!el) return null;
    if (el.parentElement) return el.parentElement;
    const r = el.getRootNode && el.getRootNode();
    return (r && r.host) || null;
  }

  // ---------- localizar o tabuleiro ----------

  function boardish(el) {
    if (!el || !el.isConnected) return false;
    if (el.classList && el.classList.contains('piece')) return false;
    return findAll('.piece, [class*="square-"]', el).length >= 16;
  }

  // sem id/selector fixo: sobe a partir de uma peca/casa ate o container do tabuleiro
  function findBoardGeneric() {
    const anchors = findAll('.piece, [class*="square-"]');
    if (!anchors.length) return null;
    const lim = Math.min(anchors.length, 64);
    for (let i = 0; i < lim; i++) {
      let el = anchors[i];
      for (let d = 0; d < 12 && el; d++) {
        if (findAll('[class*="square-"]', el).length >= 32) return el;
        el = up(el);
      }
    }
    return null;
  }

  function findBoard() {
    if (boardish(boardEl)) return boardEl;
    boardEl = null;
    const known = findAll('wc-chess-board, chess-board, #board-single, #board-play-computer, .board');
    for (let i = 0; i < known.length; i++) {
      if (boardish(known[i])) { boardEl = known[i]; return boardEl; }
    }
    const g = findBoardGeneric();
    if (g) boardEl = g;
    return g;
  }

  function mount(b) {
    const host = shadowOf(b) || b;
    if (canvas && canvas.isConnected && canvas.parentNode === host) return;
    boardEl = b;
    if (getComputedStyle(b).position === 'static') b.style.position = 'relative';
    canvas = document.createElement('canvas');
    canvas.style.cssText =
      'position:absolute;left:0;top:0;width:100%;height:100%;pointer-events:none;z-index:999';
    host.appendChild(canvas);
    if (ro) ro.disconnect();
    ro = new ResizeObserver(function () { paint(); });
    ro.observe(b);
  }

  function pieceList(b) {
    return findAll('.piece', b);
  }

  function isFlipped(b) {
    if (b.matches('.flipped') || (b.closest && b.closest('.flipped'))) return true;
    const a1 = findAll('.square-11', b)[0];
    const h8 = findAll('.square-88', b)[0];
    if (a1 && h8) return a1.getBoundingClientRect().left > h8.getBoundingClientRect().left;
    return false;
  }

  function cellOf(el, br, sqx, sqy) {
    const d = el.getAttribute('data-square');
    if (d) {
      const m = /^([a-h])([1-8])$/.exec(d);
      if (m) return [m[1].charCodeAt(0) - 97, +m[2] - 1];
    }
    const m = /square-(\d)(\d)/.exec(el.getAttribute('class') || '');
    if (m) return [+m[1] - 1, +m[2] - 1];
    const r = el.getBoundingClientRect();
    return [Math.floor((r.left + r.width / 2 - br.left) / sqx),
            Math.floor((r.top + r.height / 2 - br.top) / sqy)];
  }

  function read() {
    const b = findBoard();
    if (!b) return null;
    const pl = pieceList(b);
    let drag = false;
    for (let i = 0; i < pl.length; i++) {
      if ((pl[i].getAttribute('class') || '').indexOf('dragging') >= 0) { drag = true; break; }
    }
    if (drag) {
      if (!dragSeen) dragSeen = Date.now();
      if (Date.now() - dragSeen < 1500) return null;
    } else dragSeen = 0;

    const br = b.getBoundingClientRect();
    const sqx = br.width / 8, sqy = br.height / 8;
    if (!sqx || !sqy) return null;
    const grid = [];
    for (let i = 0; i < 8; i++) grid.push(['.', '.', '.', '.', '.', '.', '.', '.']);
    let n = 0;
    for (let i = 0; i < pl.length; i++) {
      const el = pl[i];
      const t = / (w|b)([pnbrqk]) /.exec(' ' + (el.getAttribute('class') || '') + ' ');
      if (!t) continue;
      const c = cellOf(el, br, sqx, sqy);
      if (c[0] < 0 || c[0] > 7 || c[1] < 0 || c[1] > 7) continue;
      grid[7 - c[1]][c[0]] = t[1] === 'w' ? t[2].toUpperCase() : t[2];
      n++;
    }
    if (n < 2) return null;
    const placement = grid.map(function (row) {
      let out = '', run = 0;
      for (let i = 0; i < 8; i++) {
        if (row[i] === '.') run++;
        else { if (run) { out += run; run = 0; } out += row[i]; }
      }
      if (run) out += run;
      return out;
    }).join('/');
    return { placement: placement, flipped: isFlipped(b) };
  }

  function turn() {
    const bot = document.querySelector('.clock-bottom.clock-player-turn');
    if (bot) return 1;
    const top = document.querySelector('.clock-top.clock-player-turn');
    if (top) return 0;
    const any = document.querySelector('.clock-player-turn');
    if (any) return any.classList.contains('clock-bottom') ? 1 : 0;
    return -1;
  }

  function status(msg) {
    const now = Date.now();
    if (now - lastStatusAt < 3000) return;
    lastStatusAt = now;
    try { Native.status(msg); } catch (e) {}
  }

  function tick() {
    const b = findBoard();
    if (!b) {
      if (Date.now() - diagAt > 2000) {
        diagAt = Date.now();
        status('Sem tabuleiro | hosts=' + findAll('wc-chess-board, chess-board, .board').length +
               ' pieces=' + findAll('.piece').length +
               ' casas=' + findAll('[class*="square-"]').length +
               ' iframes=' + document.querySelectorAll('iframe').length);
      }
      return;
    }
    mount(b);
    if (pieceList(b).length === 0 && Date.now() - diagAt > 2000) {
      diagAt = Date.now();
      status('Achei o tabuleiro mas 0 pecas | shadow=' + (shadowOf(b) ? 1 : 0) +
             ' filhos=' + b.childElementCount + ' tag=' + b.tagName.toLowerCase());
    }
    const r = read();
    if (!r) return;
    const t = turn();
    if (r.placement === lastPlacement && t === lastTurn) return;
    lastPlacement = r.placement; lastTurn = t;
    try { Native.board(r.placement, t, r.flipped); } catch (e) {}
  }

  function schedule() {
    clearTimeout(timer);
    timer = setTimeout(tick, 130);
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
    const b = boardEl;
    if (!b || !canvas) return;
    const cw = b.clientWidth, ch = b.clientHeight;
    if (!cw || !ch) return;
    const dpr = window.devicePixelRatio || 1;
    canvas.width = Math.round(cw * dpr);
    canvas.height = Math.round(ch * dpr);
    const c = canvas.getContext('2d');
    c.setTransform(dpr, 0, 0, dpr, 0, 0);
    c.clearRect(0, 0, cw, ch);
    if (!arrows.length) return;

    const sqx = cw / 8, sqy = ch / 8;
    const sq = Math.min(sqx, sqy);
    const flip = isFlipped(b);
    const pos = function (s) {
      const f = s.charCodeAt(0) - 97, r = +s[1] - 1;
      return flip ? [(7 - f + 0.5) * sqx, (r + 0.5) * sqy]
                  : [(f + 0.5) * sqx, (7 - r + 0.5) * sqy];
    };

    const best = arrows.filter(function (a) { return a.r === 1; })[0];
    if (best) {
      const p = pos(best.f), q = pos(best.t);
      c.fillStyle = 'rgba(255,160,0,0.38)';
      c.fillRect(p[0] - sqx / 2, p[1] - sqy / 2, sqx, sqy);
      c.fillStyle = 'rgba(255,160,0,0.55)';
      c.fillRect(q[0] - sqx / 2, q[1] - sqy / 2, sqx, sqy);
    }

    arrows.slice().sort(function (p, q) { return q.r - p.r; })
      .forEach(function (a) { drawArrow(c, pos(a.f), pos(a.t), a.r, sq); });

    if (panel === 2) return;
    const rows = panel === 1
      ? arrows.filter(function (a) { return a.r === 1 || a.r === 4; })
      : arrows;
    if (!rows.length) return;
    const fs = sq * 0.30;
    c.font = 'bold ' + fs + 'px monospace';
    c.textBaseline = 'middle';
    const h = fs * 1.45;
    let w = 0;
    rows.forEach(function (a) { w = Math.max(w, c.measureText(a.s).width); });
    w = Math.min(w + fs * 1.6, cw - fs);
    const top = sq * 0.12;
    c.fillStyle = 'rgba(20,20,20,0.80)';
    c.fillRect(sq * 0.12, top, w, h * rows.length + fs * 0.5);
    rows.forEach(function (a, i) {
      const y = top + fs * 0.25 + h * (i + 0.5);
      c.fillStyle = COLORS[Math.min(Math.max(a.r - 1, 0), 3)];
      c.beginPath();
      c.arc(sq * 0.12 + fs * 0.55, y, fs * 0.32, 0, 6.2832);
      c.fill();
      c.fillStyle = '#fff';
      c.fillText(a.s, sq * 0.12 + fs * 1.15, y);
    });
  }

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
    play: function (from, to) {
      const b = findBoard();
      if (!b) return false;
      const pick = function (s) {
        const sel = '.square-' + (s.charCodeAt(0) - 96) + s[1];
        return findAll(sel, b)[0];
      };
      const a = pick(from), z = pick(to);
      if (!a || !z) return false;
      [a, z].forEach(function (e) {
        const r = e.getBoundingClientRect();
        const x = r.left + r.width / 2, y = r.top + r.height / 2;
        fire(e, 'pointerover', x, y);
        fire(e, 'pointerdown', x, y);
        fire(e, 'pointerup', x, y);
      });
      return true;
    }
  };

  obs = new MutationObserver(schedule);
  function watch() {
    const b = findBoard();
    obs.disconnect();
    if (!b) {
      obs.observe(document.body, { childList: true, subtree: true });
      setTimeout(watch, 1000);
      return;
    }
    mount(b);
    obs.observe(shadowOf(b) || b,
      { childList: true, subtree: true, attributes: true, attributeFilter: ['class'] });
    schedule();
  }
  watch();
  setInterval(tick, 800);
})();
"""

    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var web: WebView
    private lateinit var status: TextView
    private lateinit var bar: FrameLayout
    private lateinit var body: LinearLayout
    private lateinit var toggle: Button
    private var open = false
    private var engine: UciEngine? = null
    private lateinit var cfg: EngineConfig

    private var candidate: String? = null
    private var stable: String? = null
    private var prevGrid: Array<CharArray>? = null
    private var turnWhite: Boolean? = null
    private val rights = Fen.Rights()
    private var moves = 0
    private var gen = 0
    private var insane = 0
    private var analysedKey: String? = null
    private var playedKey: String? = null
    private var show = true
    private var auto = false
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

        bar = FrameLayout(this)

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
            web.evaluateJavascript("window.__cheat && window.__cheat.setPanel(" + Settings.panel(this) + ")", null)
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
            override fun onPageStarted(v: WebView, url: String, favicon: Bitmap?) {
                super.onPageStarted(v, url, favicon)
                // injeta cedo e insiste por 4 s (idempotente): o tabuleiro e criado depois pelo chess.com
                var n = 0
                val patch = object : Runnable {
                    override fun run() {
                        v.evaluateJavascript(SHADOW_JS, null)
                        if (++n < 80) v.postDelayed(this, 50)
                    }
                }
                v.post(patch)
            }

            override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                val u = req.url.toString()
                if (u.contains("chess.com") || u.contains("lichess.org")) return false
                if (u.startsWith("http")) {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)))
                    return true
                }
                return true
            }

            override fun onPageFinished(v: WebView, url: String) = inject(v)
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

    fun postBoard(placement: String, turn: Int, flipped: Boolean) =
        main.post { onBoard(placement, turn, flipped) }

    fun postStatus(msg: String) = main.post {
        status.text = msg
        if (!open && (msg.contains("parou") || msg.startsWith("Motor"))) {
            open = true
            applyBarState()
        }
    }

    private fun onBoard(placement: String, turn: Int, flipped: Boolean) {
        if (!show) return
        if (placement != candidate) { candidate = placement; return }
        if (placement == stable) return
        analyseNow(placement, turn, flipped)
    }

    private fun analyseNow(placement: String, turn: Int, flipped: Boolean) {
        val grid = Fen.grid(placement) ?: return
        if (!Fen.sane(grid)) { if (++insane >= 3) clearArrows(); return }
        insane = 0
        stable = placement

        val prev = prevGrid
        prevGrid = grid
        if (placement == Fen.START) { rights.reset(); moves = 0 } else moves++
        rights.update(grid)

        val ourWhite = !flipped
        var white = when {
            placement == Fen.START -> true
            turn == 1 -> !flipped
            turn == 0 -> flipped
            else -> Fen.turnAfter(prev, grid, turnWhite) ?: ourWhite
        }
        if (Fen.inCheck(grid, !white)) white = !white
        turnWhite = white

        if (placement == analysedKey) return
        analysedKey = placement
        val fen = Fen.build(grid, white, rights, Fen.epSquare(prev, grid, white), moves / 2 + 1)
        val ourTurn = white == ourWhite
        val g = ++gen
        engine?.analyse(fen) { lines, stab -> onLines(g, lines, stab, ourTurn) }
    }

    private fun onLines(g: Int, lines: List<PvLine>, stab: Int, ourTurn: Boolean) {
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
        main.postDelayed({
            if (auto && show) web.evaluateJavascript(
                "window.__cheat && window.__cheat.play('" + from + "','" + to + "')", null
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
