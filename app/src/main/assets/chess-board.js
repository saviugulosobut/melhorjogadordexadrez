(() => {
  'use strict';
  if (window.chessOverlayBoard) return;

  const SELECTOR = 'wc-chess-board, chess-board, #board-single, #board-play-computer, .board';
  const START = 'rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR';
  const COLORS = ['rgba(255,160,0,0.92)', 'rgba(61,139,255,0.72)',
                  'rgba(168,85,247,0.62)', 'rgba(255,59,48,0.82)'];
  const WIDTH = [0.17, 0.12, 0.09, 0.08];

  let cv = null, ctx = null, arrows = [], panel = 0, rect = null, orient = false;
  let candidates = [], nextScan = 0, active = null, previous = null, current = null, revision = 0;
  let pieceCache = null;

  function across(root, selector) {
    const hits = [...root.querySelectorAll(selector)];
    for (const el of root.querySelectorAll('*')) {
      if (el.shadowRoot) hits.push(...across(el.shadowRoot, selector));
    }
    return hits;
  }

  function parent(el) {
    return el.parentElement || el.getRootNode().host || null;
  }

  function boardRect(el) {
    if (!el.isConnected || !el.getClientRects().length || getComputedStyle(el).visibility !== 'visible') return null;
    const { left: x, top: y, width: w, height: h } = el.getBoundingClientRect();
    if (Math.min(w, h) < 80 || Math.abs(w - h) > Math.min(w, h) * 0.05) return null;
    if (x + w <= 0 || y + h <= 0 || x >= innerWidth || y >= innerHeight) return null;
    return { x, y, w, h };
  }

  function boards() {
    const now = performance.now();
    if (now >= nextScan || (active && !active.isConnected)) {
      candidates = across(document, SELECTOR);
      nextScan = now + 800;
    }
    return candidates.map(el => ({ el, area: boardRect(el) })).filter(b => b.area)
      .sort((a, b) => b.area.w * b.area.h - a.area.w * a.area.h);
  }

  function color(value) {
    if (typeof value !== 'string') return null;
    const side = value.toLowerCase();
    if (side === 'w' || side === 'white') return 'w';
    if (side === 'b' || side === 'black') return 'b';
    return null;
  }

  function parseFen(value) {
    if (typeof value !== 'string' || value.length > 120) return null;
    const fields = value.trim().split(/\s+/);
    const [placement, turn, rights, ep, halfmove, fullmove] = fields;
    if (fields.length !== 6 || !/^[wb]$/.test(turn) ||
        !/^(?:-|K?Q?k?q?)$/.test(rights) || !rights ||
        !/^(?:-|[a-h][36])$/.test(ep) || !/^\d{1,9}$/.test(halfmove) ||
        !/^[1-9]\d{0,8}$/.test(fullmove)) return null;
    const rows = placement.split('/');
    if (rows.length !== 8 || rows.some(row => !/^[prnbqkPRNBQK1-8]+$/.test(row) ||
        row.replace(/[1-8]/g, n => '.'.repeat(Number(n))).length !== 8)) return null;
    if ((placement.match(/K/g) || []).length !== 1 || (placement.match(/k/g) || []).length !== 1) return null;
    return { fen: fields.join(' '), placement, turn, source: 'fen' };
  }

  function publishedFen(el, pieces) {
    function accept(val) {
      const pos = parseFen(val);
      return pos && (!pieces || pos.placement === pieces.placement) ? pos : null;
    }
    for (const attr of ['data-fen', 'fen']) {
      const result = accept(el.getAttribute(attr));
      if (result) return result;
    }
    // FEN must belong to this board. A global game can refer to a different board or ply.
    for (const owner of [el, parent(el)]) {
      if (!owner) continue;
      for (const key of [null, 'game', 'board']) {
        try {
          const api = key ? owner[key] : owner;
          if (!api) continue;
          for (const method of ['getFEN', 'getFen']) {
            const result = typeof api[method] === 'function' && accept(api[method]());
            if (result) return result;
          }
        } catch (_) { /* Some components do not expose a readable position while loading. */ }
      }
    }
    return null;
  }

  function compress(grid) {
    const rows = [];
    for (let i = 0; i < 64; i += 8) {
      rows.push(grid.slice(i, i + 8).join('').replace(/\.+/g, run => run.length));
    }
    return rows.join('/');
  }

  function readPieces(el) {
    if (!pieceCache || pieceCache.el !== el || pieceCache.shadow !== el.shadowRoot) {
      if (pieceCache) pieceCache.observer.disconnect();
      const cache = { el, shadow: el.shadowRoot, dirty: true, checkedAt: 0, pieces: null };
      cache.observer = new MutationObserver(() => { cache.dirty = true; });
      const attributes = { attributes: true, attributeFilter: ['class', 'style', 'hidden'] };
      const subtree = { ...attributes, childList: true, subtree: true };
      cache.observer.observe(el, subtree);
      if (cache.shadow) cache.observer.observe(cache.shadow, subtree);
      // Piece visibility can also change when a surrounding container changes.
      for (let p = parent(el); p && p.nodeType === 1; p = parent(p)) {
        cache.observer.observe(p, attributes);
      }
      pieceCache = cache;
    }
    const cache = pieceCache;
    if (cache.observer.takeRecords().length) cache.dirty = true;
    const now = performance.now();
    if (!cache.dirty && now - cache.checkedAt < 1000) return cache.pieces;
    cache.dirty = false;
    cache.checkedAt = now;
    cache.pieces = scanPieces(el);
    return cache.pieces;
  }

  function scanPieces(el) {
    const grid = Array(64).fill('.');
    const list = [...el.querySelectorAll('.piece'), ...(el.shadowRoot?.querySelectorAll('.piece') || [])];
    if (!list.length) return null;
    for (const piece of list) {
      const classes = [...piece.classList];
      // Promotion previews and an animation's drag ghost are not placed board pieces.
      if (classes.includes('ghost') || classes.includes('dragging') && !piece.getClientRects().length) continue;
      const type = classes.find(c => /^[wb][prnbqk]$/.test(c));
      const square = classes.find(c => /^square-[1-8][1-8]$/.test(c));
      if (!type || !square) continue;
      if (!piece.getClientRects().length || getComputedStyle(piece).visibility !== 'visible') continue;
      const i = (8 - Number(square[8])) * 8 + Number(square[7]) - 1;
      if (grid[i] !== '.') return null;
      grid[i] = type[0] === 'w' ? type[1].toUpperCase() : type[1];
    }
    for (const symbols of ['K', 'k']) if (grid.filter(p => p === symbols).length !== 1) return null;
    return { grid, placement: compress(grid) };
  }

  function blackBottom(el) {
    for (const owner of [el, el.shadowRoot?.querySelector('.board'), parent(el)]) {
      if (!owner) continue;
      const side = color(owner.getAttribute('data-orientation') || owner.getAttribute('orientation'));
      if (side) return side === 'b';
      if (owner.classList.contains('flipped') || owner.classList.contains('orientation-black')) return true;
    }
    return false;
  }

  function clockTurn(el, black) {
    for (let p = el, depth = 0; p && depth < 5; p = parent(p), depth++) {
      if ([...p.querySelectorAll(SELECTOR)].some(board => board !== el && !el.contains(board))) break;
      const top = p.querySelector('.clock-top.clock-player-turn');
      const bottom = p.querySelector('.clock-bottom.clock-player-turn');
      if (!!top !== !!bottom) return !!top === black ? 'w' : 'b';
    }
    return null;
  }

  function observedTurn(pieces, previous) {
    if (!previous?.pieces) return null;
    const before = previous.pieces;
    if (before.placement === pieces.placement) return previous.turn;
    // Require a changed destination and a vacated square of the same color.
    const gained = new Set();
    const vacated = new Set();
    const side = piece => piece === piece.toUpperCase() ? 'w' : 'b';
    for (let i = 0; i < 64; i++) {
      if (before.grid[i] === pieces.grid[i]) continue;
      if (pieces.grid[i] !== '.') gained.add(side(pieces.grid[i]));
      else if (before.grid[i] !== '.') vacated.add(side(before.grid[i]));
    }
    const [mover] = gained;
    if (gained.size === 1 && vacated.has(mover) && (!previous.turn || previous.turn === mover)) {
      return mover === 'w' ? 'b' : 'w';
    }
    return null;
  }

  function readPosition(el, black, previous) {
    const pieces = readPieces(el);
    const published = publishedFen(el, pieces);
    if (published) return { ...published, pieces };
    if (!pieces) return { status: 'unsupported' };
    const indicatedTurn = color(el.getAttribute('data-turn')) || clockTurn(el, black);
    if (pieces.placement === START && indicatedTurn !== 'b' &&
        (!previous || previous.pieces?.placement === START && previous.source === 'fen')) {
      return { fen: START + ' w KQkq - 0 1', turn: 'w', source: 'fen', pieces };
    }
    const turn = indicatedTurn || observedTurn(pieces, previous);
    if (!turn) return { status: 'turn', pieces };
    // Placement does not establish a game's history. Do not invent castling or en passant.
    return { fen: pieces.placement + ' ' + turn + ' - - 0 1', turn, source: 'dom', pieces };
  }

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
    // Full-screen high-density canvases are expensive on mobile GPUs.
    const dpr = Math.min(window.devicePixelRatio || 1, 1.5);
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

  function read() {
    const options = boards();
    const oldBoard = active;
    const oldRect = rect;
    const oldOrientation = orient;
    let selected = options[0];
    let result = { status: 'waiting' };
    let black = false;
    for (const option of options) {
      const flipped = blackBottom(option.el);
      const pos = readPosition(option.el, flipped, option.el === oldBoard ? previous : null);
      if (option === options[0] || pos.fen) {
        selected = option;
        result = pos;
        black = flipped;
      }
      if (pos.fen) break;
    }
    active = selected?.el || null;
    if (!active && pieceCache) {
      pieceCache.observer.disconnect();
      pieceCache = null;
    }
    rect = selected?.area || null;
    orient = black;
    if (oldBoard !== active) previous = null;
    if (result.pieces) previous = result;
    const changed = active !== oldBoard || result.fen !== current?.fen || black !== oldOrientation;
    if (changed) {
      revision++;
      arrows = [];
    }
    current = result;
    if (changed || JSON.stringify(oldRect) !== JSON.stringify(rect)) paint();
    return { fen: result.fen, source: result.source, status: result.status, blackBottom: black, revision };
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

  function currentRevision(id) {
    const state = read();
    return state.fen && state.revision === id;
  }

  window.chessOverlayBoard = {
    read,
    draw(id, lines, mode) {
      if (!currentRevision(id)) return;
      ensureCanvas();
      arrows = lines;
      panel = mode;
      paint();
    },
    clear() { arrows = []; paint(); },
    setPanel(mode) { panel = mode; paint(); },
    play(id, move) {
      if (!/^[a-h][1-8][a-h][1-8][qrbn]?$/.test(move) || !currentRevision(id)) return;
      const from = move.slice(0, 2), to = move.slice(2, 4);
      const target = active;
      if (target.game && typeof target.game.move === 'function') {
        try {
          if (target.game.move({ from, to, promotion: move[4] || 'q' })) return;
        } catch (_) { /* Try board input when the game API is unavailable. */ }
      }
      const input = target.shadowRoot?.querySelector('canvas') || target.querySelector('canvas') || target;
      const a = squarePos(from), z = squarePos(to);
      fire(input, 'pointerdown', a[0], a[1]);
      fire(input, 'pointerup', a[0], a[1]);
      setTimeout(() => {
        if (!currentRevision(id)) return;
        fire(input, 'pointerdown', z[0], z[1]);
        fire(input, 'pointerup', z[0], z[1]);
      }, 90);
    }
  };
  window.addEventListener('resize', () => { if (pieceCache) pieceCache.dirty = true; read(); paint(); });
})();
