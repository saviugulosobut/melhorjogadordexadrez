package com.example.chessoverlay

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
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
 * Navegador interno. Le o tabuleiro pela API de jogo da pagina e, se ela nao existir,
 * pelos pixels do canvas do tabuleiro (o chess.com desenha o tabuleiro em WebGL/PixiJS).
 */
class BrowserActivity : Activity() {

    companion object {
        private const val HOME = "https://www.chess.com/play/online"
        private const val FAST_SEARCH_MS = 650
        private val MOVE = Regex("[a-h][1-8][a-h][1-8][qrbn]?")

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

        private const val PAGE_JS = """
(function () {
  if (window.__cheat) return;

  const COLORS = ['rgba(255,160,0,0.92)', 'rgba(61,139,255,0.72)',
                  'rgba(168,85,247,0.62)', 'rgba(255,59,48,0.82)'];
  const WIDTH  = [0.17, 0.12, 0.09, 0.08];
  const PROPS  = ['game', '__game', 'board', 'app', '__pixiApp'];

  let cv = null, ctx = null, arrows = [], panel = 0, fast = false;
  let rect = null, orient = false, okShown = false;
  let lastFen = '', lastPlaying = '', lastAt = 0, confirmPending = false;
  let lastStatusAt = 0, diagAt = 0, shotAt = 0;
  let shot = null, cachedEl = null, fallbackEl = null, nextBoardScan = 0;

  function status(msg, force) {
    const now = Date.now();
    if (!force && now - lastStatusAt < 2200) return;
    lastStatusAt = now;
    try { Native.status(msg); } catch (e) {}
  }

  // ---------- DOM, atravessando shadow roots ----------

  function shadowOf(el) {
    if (!el) return null;
    try { return el.shadowRoot || el.__shadow || null; } catch (e) { return null; }
  }

  function findAll(sel, root, out) {
    root = root || document; out = out || [];
    let hits = [];
    try { hits = root.querySelectorAll(sel); } catch (e) {}
    for (let i = 0; i < hits.length; i++) out.push(hits[i]);
    const own = shadowOf(root);
    if (own) findAll(sel, own, out);
    let all = [];
    try { all = root.querySelectorAll('*'); } catch (e) {}
    for (let i = 0; i < all.length; i++) {
      const sh = shadowOf(all[i]);
      if (sh) findAll(sel, sh, out);
    }
    return out;
  }

  function up(el) {
    if (!el) return null;
    return el.parentElement || (el.getRootNode && el.getRootNode().host) || null;
  }

  function boardCanvas(el) {
    if (!el) return null;
    const root = shadowOf(el) || el;
    return (root.querySelector && root.querySelector('canvas')) || null;
  }

  function boardEl() {
    if (cachedEl && cachedEl.isConnected && (gameOf(cachedEl) || boardCanvas(cachedEl))) return cachedEl;
    const now = Date.now();
    if (now < nextBoardScan && (!fallbackEl || fallbackEl.isConnected)) return fallbackEl;
    nextBoardScan = now + 500;
    const list = findAll('wc-chess-board, chess-board, #board-single, #board-play-computer, .board');
    for (let i = 0; i < list.length; i++) {
      if (gameOf(list[i]) || boardCanvas(list[i])) { cachedEl = list[i]; return list[i]; }
    }
    fallbackEl = list[0] || null;
    return fallbackEl;
  }

  // ---------- descoberta da API de jogo ----------

  function apiOf(el) {
    if (!el) return null;
    for (let i = 0; i < PROPS.length; i++) {
      let v = null;
      try { v = el[PROPS[i]]; } catch (e) { continue; }
      if (!v) continue;
      if (typeof v.getFEN === 'function') return v;
      if (v.game && typeof v.game.getFEN === 'function') return v.game;
    }
    return null;
  }

  function gameOf(el) {
    let cur = el;
    for (let d = 0; d < 5 && cur; d++) {
      const g = apiOf(cur);
      if (g) return g;
      cur = up(cur);
    }
    const wins = [window.chesscom, window.chesscom && window.chesscom.game, window.game];
    for (let i = 0; i < wins.length; i++) {
      if (wins[i] && typeof wins[i].getFEN === 'function') return wins[i];
    }
    return null;
  }

  function playingColor(g, el) {
    if (g) { try {
      const readers = [g.getPlayingColor, g.getPlayingAs];
      for (let i = 0; i < readers.length; i++) {
        if (typeof readers[i] !== 'function') continue;
        const color = readers[i].call(g);
        if (color === 1 || color === 'white' || color === 'w') return 'white';
        if (color === 2 || color === 'black' || color === 'b') return 'black';
      }
    } catch (e) {} }
    if (el && el.classList && el.classList.contains('flipped')) return 'black';
    return 'white';
  }

  // ---------- desenho ----------

  function ensureCanvas() {
    if (cv && cv.isConnected) return;
    cv = document.createElement('canvas');
    cv.style.cssText =
      'position:fixed;left:0;top:0;width:100vw;height:100vh;pointer-events:none;z-index:2147483000';
    (document.body || document.documentElement).appendChild(cv);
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

  // ---------- leitura por pixels (reserva, quando nao ha API) ----------

  function classifySquare(c, x0, y0, sqx, sqy) {
    const m = 0.18;
    const ix = Math.round(x0 + sqx * m), iy = Math.round(y0 + sqy * m);
    const iw = Math.max(3, Math.round(sqx * (1 - 2 * m)));
    const ih = Math.max(3, Math.round(sqy * (1 - 2 * m)));
    let d;
    try { d = c.getImageData(ix, iy, iw, ih).data; } catch (e) { return null; }

    let br = 0, bg = 0, bb = 0, bn = 0;
    const cs = [[0, 0], [iw - 1, 0], [0, ih - 1], [iw - 1, ih - 1]];
    for (let k = 0; k < 4; k++) {
      for (let dx = -1; dx <= 1; dx++) for (let dy = -1; dy <= 1; dy++) {
        const X = Math.min(iw - 1, Math.max(0, cs[k][0] + dx));
        const Y = Math.min(ih - 1, Math.max(0, cs[k][1] + dy));
        const i = (Y * iw + X) * 4;
        br += d[i]; bg += d[i + 1]; bb += d[i + 2]; bn++;
      }
    }
    br /= bn; bg /= bn; bb /= bn;
    const bgLum = (br + bg + bb) / 3;

    let ink = 0, bright = 0, dark = 0, topInk = 0;
    let minX = iw, maxX = -1, minY = ih, maxY = -1;
    for (let y = 0; y < ih; y++) {
      for (let x = 0; x < iw; x++) {
        const i = (y * iw + x) * 4;
        const dist = Math.abs(d[i] - br) + Math.abs(d[i + 1] - bg) + Math.abs(d[i + 2] - bb);
        if (dist < 110) continue;
        ink++;
        if ((d[i] + d[i + 1] + d[i + 2]) / 3 > bgLum) bright++; else dark++;
        if (x < minX) minX = x;
        if (x > maxX) maxX = x;
        if (y < minY) minY = y;
        if (y > maxY) maxY = y;
        if (y < ih * 0.15) topInk++;
      }
    }
    const ratio = ink / (iw * ih);
    if (ratio < 0.09) return null;

    const bw = maxX - minX + 1, bh = maxY - minY + 1;
    const wf = bw / iw, hf = bh / ih;
    const fill = ink / Math.max(1, bw * bh);
    const top = topInk / Math.max(1, iw * 0.15);

    let t = 'p';
    if (hf > 0.72 && wf > 0.62 && ratio > 0.30) t = 'q';
    else if (hf > 0.70 && top > 0.35) t = 'k';
    else if (wf > 0.66 && fill > 0.55) t = 'r';
    else if (hf > 0.62 && wf < 0.62) t = 'b';
    else if (hf > 0.55 && fill < 0.55) t = 'n';

    return { t: t, white: bright > dark };
  }

  function readPixels(el) {
    const src = boardCanvas(el);
    if (!src || !src.width || !src.height) return null;
    if (!shot) shot = document.createElement('canvas');
    shot.width = src.width; shot.height = src.height;
    const c = shot.getContext('2d', { willReadFrequently: true });
    if (!c) return null;
    try { c.drawImage(src, 0, 0); } catch (e) { return null; }

    const W = shot.width, H = shot.height;
    let probe;
    try { probe = c.getImageData(0, 0, W, H).data; } catch (e) { return null; }
    let lum = 0, n = 0;
    for (let i = 0; i < probe.length; i += 4 * 211) { lum += probe[i] + probe[i + 1] + probe[i + 2]; n++; }
    if (n === 0 || lum / n < 10) return null;

    const sqx = W / 8, sqy = H / 8;
    const grid = [];
    for (let r = 0; r < 8; r++) grid.push(['.', '.', '.', '.', '.', '.', '.', '.']);
    let occ = 0;
    for (let cr = 0; cr < 8; cr++) {
      for (let cc = 0; cc < 8; cc++) {
        const res = classifySquare(c, cc * sqx, cr * sqy, sqx, sqy);
        if (!res) continue;
        const file = orient ? 7 - cc : cc;
        const row = orient ? 7 - cr : cr;
        grid[row][file] = res.white ? res.t.toUpperCase() : res.t;
        occ++;
      }
    }
    if (occ < 2) return null;

    const placement = grid.map(function (row) {
      let out = '', run = 0;
      for (let i = 0; i < 8; i++) {
        if (row[i] === '.') run++;
        else { if (run) { out += run; run = 0; } out += row[i]; }
      }
      if (run) out += run;
      return out;
    }).join('/');

    let whiteTurn = !orient;
    if (document.querySelector('.clock-top.clock-player-turn')) whiteTurn = orient;
    else if (document.querySelector('.clock-bottom.clock-player-turn')) whiteTurn = !orient;
    return placement + ' ' + (whiteTurn ? 'w' : 'b') + ' - - 0 1';
  }

  // ---------- ciclo ----------

  function tick() {
    ensureCanvas();
    const el = boardEl();
    if (!el) {
      okShown = false;
      if (Date.now() - diagAt > 2000) {
        diagAt = Date.now();
        status('Aguardando o tabuleiro carregar...');
      }
      return;
    }
    const r = el.getBoundingClientRect();
    if (!r.width || !r.height) return;
    const nextRect = { x: r.left, y: r.top, w: r.width, h: r.height };

    const g = gameOf(el);
    const nextOrient = playingColor(g, el) === 'black';
    const geometryChanged = !rect || rect.x !== nextRect.x || rect.y !== nextRect.y ||
      rect.w !== nextRect.w || rect.h !== nextRect.h || orient !== nextOrient;
    rect = nextRect;
    orient = nextOrient;
    if (geometryChanged) paint();

    let fen = '';
    if (g) { try { fen = g.getFEN(); } catch (e) {} }
    if (fen) {
      if (!okShown) { okShown = true; status('Tabuleiro conectado', true); }
    } else if (Date.now() - shotAt > (fast ? 250 : 700)) {
      shotAt = Date.now();
      const px = readPixels(el);
      if (px) { fen = px; if (!okShown) { okShown = true; status('Tabuleiro conectado', true); } }
      else if (Date.now() - diagAt > 2500) {
        okShown = false;
        diagAt = Date.now();
        status('Aguardando o tabuleiro carregar...');
      }
    }
    if (!fen) return;

    const now = Date.now(), playing = orient ? 'black' : 'white';
    const changed = fen !== lastFen || playing !== lastPlaying;
    if (changed || (confirmPending && now - lastAt >= (fast ? 120 : 400)) || now - lastAt >= 1200) {
      if (changed && lastFen && fen !== lastFen && arrows.length) { arrows = []; paint(); }
      lastFen = fen; lastPlaying = playing; lastAt = now; confirmPending = changed;
      try { Native.state(fen, playing); } catch (e) {}
    }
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
    setFast: function (on) { fast = on; },
    refresh: function () { lastFen = ''; lastPlaying = ''; lastAt = 0; confirmPending = false; },
    play: function (from, to, promo, expectedFen) {
      const el = boardEl();
      if (!el || !rect) return false;
      const g = gameOf(el);
      let currentFen = lastFen;
      if (g && g.getFEN) { try { currentFen = g.getFEN(); } catch (e) { return false; } }
      if (currentFen !== expectedFen) return false;
      if (g && g.move) {
        const move = { from: from, to: to, userGenerated: true };
        if (promo) move.promotion = promo;
        try {
          const result = g.move(move);
          if (result && result.type) return result.type === 'Move';
          if (result === true) return true;
          return g.getFEN() !== expectedFen;
        } catch (e) { return false; }
      }
      const target = boardCanvas(el) || el;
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
    private data class LineUpdate(val generation: Int, val lines: List<PvLine>, val stability: Int)
    private val linesLock = Any()
    private var pendingLines: LineUpdate? = null
    private var linesQueued = false
    private lateinit var web: WebView
    private lateinit var status: TextView
    private lateinit var body: LinearLayout
    private lateinit var toggle: Button
    private var open = false
    @Volatile private var engine: UciEngine? = null
    private lateinit var cfg: EngineConfig

    private var candidate: String? = null
    private var stable: String? = null
    private var analysedKey: String? = null
    private var playedKey: String? = null
    private var playGeneration = 0
    private var insane = 0
    private var gen = 0
    private var show = true
    private var auto = false
    private var variation = true
    private var fast = true
    private var ourTurn = false
    private var variedMove: String? = null
    private var lastPush = ""
    private var lastPushAt = 0L
    private val rnd = Random()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Reserva capacidade para a pagina e reduz a memoria ocupada pelo motor no navegador.
        val threadLimit = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 3)
        cfg = Settings.build(this).let { it.copy(threads = it.threads.coerceAtMost(threadLimit), hashMb = it.hashMb.coerceAtMost(64)) }
        auto = Settings.auto(this)
        variation = Settings.variation(this)
        fast = Settings.fast(this)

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

        var row = LinearLayout(this).apply {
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
            playGeneration++
            playedKey = null
            b.text = if (show) "Setas: on" else "Setas: off"
            restartAnalysis()
        }
        act(if (auto) "Auto: on" else "Auto: off") { b ->
            auto = !auto
            playGeneration++
            playedKey = null
            Settings.setAuto(this, auto)
            b.text = if (auto) "Auto: on" else "Auto: off"
            syncFastPolling()
            restartAnalysis()
        }
        act(if (fast) "Rapido: on" else "Rapido: off") { b ->
            fast = !fast
            playGeneration++
            playedKey = null
            Settings.setFast(this, fast)
            b.text = if (fast) "Rapido: on" else "Rapido: off"
            syncFastPolling()
            restartAnalysis()
        }
        body.addView(row)
        row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        act(if (variation) "Variar: on" else "Variar: off") { b ->
            variation = !variation
            playGeneration++
            playedKey = null
            Settings.setVariation(this, variation)
            b.text = if (variation) "Variar: on" else "Variar: off"
            restartAnalysis()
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
        v.evaluateJavascript("window.__cheat && window.__cheat.setFast(${fast && auto})", null)
    }

    private fun syncFastPolling() {
        web.evaluateJavascript("window.__cheat && window.__cheat.setFast(${fast && auto})", null)
    }

    private fun threadsNow(): Int {
        var threads = cfg.threads
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                val thermal = (getSystemService(POWER_SERVICE) as PowerManager).currentThermalStatus
                if (thermal >= PowerManager.THERMAL_STATUS_SEVERE) threads = 1
                else if (thermal >= PowerManager.THERMAL_STATUS_MODERATE) threads = minOf(threads, 2)
            } catch (_: Exception) {}
        }
        return threads
    }

    private fun startEngine() {
        Thread {
            try {
                val e = UciEngine(this, cfg, { threadsNow() }) { m -> postStatus(m) }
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
        if (!open && (msg.contains("parou") || msg.startsWith("Motor") || msg.startsWith("Lance automatico nao"))) {
            open = true
            applyBarState()
        }
    }

    private fun onState(fen: String, playing: String) {
        if (!show && !auto) return
        if (fen != candidate) { candidate = fen; return }
        if (fen == stable) return
        analyseNow(fen, playing)
    }

    private fun analyseNow(fen: String, playing: String) {
        val parts = fen.split(' ')
        if (parts.size < 2) return
        val grid = Fen.grid(parts[0]) ?: return
        if (!Fen.sane(grid)) { if (++insane >= 3) clearArrows(); return }
        val readyEngine = engine ?: return
        insane = 0
        stable = fen
        variedMove = null
        if (fen == analysedKey) return
        analysedKey = fen

        val whiteToMove = parts[1] == "w"
        ourTurn = whiteToMove == (playing == "white")
        val g = ++gen
        val quick = auto && fast
        readyEngine.analyse(
            fen,
            timeLimitMs = if (quick) FAST_SEARCH_MS else null,
            multiPv = when { quick || !ourTurn -> 1; variation -> maxOf(2, cfg.multiPv); else -> cfg.multiPv },
            onComplete = if (quick) { move ->
                main.post {
                    if (g == gen && auto && fast && ourTurn && MOVE.matches(move)) maybePlay(move)
                }
            } else null
        ) { lines, stab -> queueLines(g, lines, stab) }
    }

    private fun queueLines(g: Int, lines: List<PvLine>, stability: Int) {
        synchronized(linesLock) {
            pendingLines = LineUpdate(g, lines, stability)
            if (linesQueued) return
            linesQueued = true
        }
        main.postDelayed({
            val update = synchronized(linesLock) {
                linesQueued = false
                pendingLines.also { pendingLines = null }
            }
            if (update != null) onLines(update.generation, update.lines, update.stability)
        }, 200)
    }

    private fun chooseVariation(lines: List<PvLine>): PvLine {
        val best = lines.first()
        // Nao troca um mate por uma avaliacao em centipeoes.
        if (best.mate != null) return best
        val options = lines.filter { it.mate == null && best.cp - it.cp in 0..60 }
        if (options.isEmpty()) return best
        val weights = options.map { when (it.rank) { 1 -> 5; 2 -> 3; else -> 2 } }
        var pick = rnd.nextInt(weights.sum())
        for (i in options.indices) {
            if (pick < weights[i]) return options[i]
            pick -= weights[i]
        }
        return best
    }

    private fun onLines(g: Int, lines: List<PvLine>, stab: Int) {
        if (g != gen || (!show && !auto)) return
        val ok = lines.filter { MOVE.matches(it.move) }
        if (ok.isEmpty()) return
        val best = ok.first()
        if (variation && !(auto && fast) && variedMove == null && best.depth >= 14 && stab >= 2) {
            variedMove = chooseVariation(ok).move
        }
        val chosen = if (variation) ok.firstOrNull { it.move == variedMove } ?: best else best

        val arr = JSONArray()
        if (ourTurn) {
            val shown = (listOf(chosen) + ok.filter { it.move != chosen.move }).take(Settings.lines(this))
            for ((index, l) in shown.withIndex()) {
                val conf = if (l.depth >= 20 && stab >= 4) "alta" else if (stab >= 2) "media" else "baixa"
                val next = l.pv.drop(1).take(2).joinToString(" ")
                val label = l.rank.toString() + ". " + l.move + "  " + l.scoreText + "  " +
                    l.winPct + "%  d" + l.depth +
                    (if (next.isEmpty()) "" else "  " + next) +
                    (if (l.rank == 1) "  [conf. " + conf + "]" else "")
                arr.put(JSONObject().apply {
                    put("f", l.move.substring(0, 2))
                    put("t", l.move.substring(2, 4))
                    put("r", index + 1)
                    put("s", label)
                })
            }
            val reply = chosen.pv.getOrNull(1)
            if (reply != null && MOVE.matches(reply)) {
                val then = chosen.pv.getOrNull(2)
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

        if (auto && !fast && ourTurn && best.depth >= 14 && stab >= 2 && (!variation || variedMove != null)) {
            maybePlay(chosen.move)
        }

        if (!show) return
        val sig = arr.toString()
        val now = SystemClock.uptimeMillis()
        if (sig == lastPush && now - lastPushAt < 1200) return
        lastPush = sig
        lastPushAt = now
        web.evaluateJavascript("window.__cheat && window.__cheat.draw(" + JSONObject.quote(sig) + ")", null)

    }

    private fun maybePlay(move: String) {
        val key = stable ?: return
        if (playedKey == key) return
        playedKey = key
        val playGen = ++playGeneration
        val delay = if (fast) 0 else if (variation) 2500 + rnd.nextInt(8501) else Settings.autoDelay(this) + rnd.nextInt(400)
        val from = move.substring(0, 2)
        val to = move.substring(2, 4)
        val promo = if (move.length > 4) move.substring(4, 5) else ""
        main.postDelayed({
            if (playGeneration == playGen && auto && ourTurn && stable == key && candidate == key) {
                web.evaluateJavascript(
                    "window.__cheat && window.__cheat.play('" + from + "','" + to + "','" + promo + "'," + JSONObject.quote(key) + ")"
                ) { result ->
                    if (result != "true" && playGeneration == playGen && candidate == key) {
                        postStatus("Lance automatico nao enviado. Jogue manualmente.")
                    }
                }
                main.postDelayed({
                    if (playGeneration == playGen && auto && candidate == key) {
                        postStatus("Lance automatico nao confirmado. Confira o tabuleiro.")
                    }
                }, 1500)
            }
        }, delay.toLong())
    }

    private fun clearArrows() {
        gen++
        web.evaluateJavascript("window.__cheat && window.__cheat.clear()", null)
    }

    private fun restartAnalysis() {
        engine?.stop()
        stable = null
        analysedKey = null
        variedMove = null
        clearArrows()
        web.evaluateJavascript("window.__cheat && window.__cheat.refresh()", null)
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
