(async () => {
  const api = window.chessOverlayBoard;
  const fixture = document.querySelector('#fixture');
  const start = 'rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR';
  const e4 = 'rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR';
  const initialFen = start + ' w KQkq - 0 1';
  const e4Fen = e4 + ' b KQkq e3 0 1';
  const kings = '4k3/8/8/8/8/8/8/4K3';
  let passes = 0;
  let failures = 0;

  function assert(value, message) {
    if (!value) throw new Error(message);
  }

  function test(name, fn) {
    const item = document.createElement('li');
    try {
      fn();
      item.textContent = 'OK — ' + name;
      passes++;
    } catch (error) {
      item.textContent = 'FALHOU — ' + name + ': ' + error.message;
      failures++;
    }
    document.querySelector('#cases').append(item);
  }

  function pieces(container, placement) {
    while (container.firstChild) container.firstChild.remove();
    placement.split('/').forEach((row, rank) => {
      let file = 1;
      for (const symbol of row) {
        const empty = Number(symbol);
        if (empty) { file += empty; continue; }
        const piece = document.createElement('div');
        const code = (symbol === symbol.toUpperCase() ? 'w' : 'b') + symbol.toLowerCase();
        piece.className = 'piece ' + code + ' square-' + file + (8 - rank);
        file++;
        container.append(piece);
      }
    });
  }

  function board() {
    const el = document.createElement('wc-chess-board');
    fixture.replaceChildren(el);
    return el;
  }

  test('Lê 32 peças e identifica a posição inicial sem API', () => {
    const el = board();
    pieces(el, start);
    const state = api.read();
    assert(state.fen === initialFen && state.blackBottom === false, JSON.stringify(state));
    assert(api.read().revision === state.revision, 'leitura repetida mudou a revisão');
  });

  test('Reaproveita casas estáveis e percebe mudanças imediatamente', () => {
    const el = fixture.firstChild;
    api.read();
    const style = window.getComputedStyle;
    let calls = 0;
    window.getComputedStyle = (...args) => { calls++; return style(...args); };
    try {
      for (let i = 0; i < 10; i++) assert(api.read().fen === initialFen, 'posição mudou');
      assert(calls <= 12, 'leu o estilo das peças repetidamente: ' + calls);
    } finally {
      window.getComputedStyle = style;
    }
    const king = el.querySelector('.wk');
    king.style.display = 'none';
    assert(!api.read().fen, 'rei oculto permaneceu no cache');
    king.style.display = '';
    assert(api.read().fen === initialFen, 'rei reaparecido não foi lido');
  });

  test('Reconhece e2–e4 na leitura das peças e troca a vez', () => {
    const el = fixture.firstChild;
    pieces(el, e4);
    const state = api.read();
    assert(state.fen === e4 + ' b - - 0 1' && state.source === 'dom', JSON.stringify(state));
  });

  test('Preserva os seis campos de FEN, inclusive roque e en passant', () => {
    const el = fixture.firstChild;
    el.game = { getFEN: () => e4Fen };
    assert(api.read().fen === e4Fen, 'FEN da API perdido');
    el.setAttribute('data-fen', initialFen);
    assert(api.read().fen === e4Fen, 'aceitou atributo de outra posição');
  });

  test('A inversão preserva o FEN e invalida a revisão anterior', () => {
    const el = fixture.firstChild;
    const before = api.read();
    el.classList.add('flipped');
    const after = api.read();
    assert(after.blackBottom && before.fen === after.fen && before.revision !== after.revision, JSON.stringify(after));
    api.draw(before.revision, [{ f: 'e2', t: 'e4', r: 1, s: 'e2e4' }], 2);
    assert(!document.querySelector('canvas'), 'desenhou sugestão vencida');
  });

  test('Desenha a sugestão atual e limpa ao remover o tabuleiro', () => {
    const current = api.read();
    api.draw(current.revision, [{ f: 'e2', t: 'e4', r: 1, s: 'e2e4' }], 2);
    const canvas = document.querySelector('canvas');
    const alpha = () => canvas.getContext('2d').getImageData(0, 0, canvas.width, canvas.height)
      .data.some((n, i) => i % 4 === 3 && n > 0);
    assert(alpha(), 'nenhuma seta desenhada');

    const dpr = Object.getOwnPropertyDescriptor(window, 'devicePixelRatio');
    try {
      Object.defineProperty(window, 'devicePixelRatio', { configurable: true, value: 3 });
      api.draw(current.revision, [{ f: 'e2', t: 'e4', r: 1, s: 'e2e4' }], 2);
      assert(canvas.width === Math.round(innerWidth * 1.5), 'canvas usou resolução maior que o limite');
      assert(alpha(), 'seta desapareceu após limitar a resolução');
    } finally {
      if (dpr) Object.defineProperty(window, 'devicePixelRatio', dpr);
      else delete window.devicePixelRatio;
    }
    fixture.replaceChildren();
    assert(api.read().status === 'waiting' && !alpha(), 'manteve seta do tabuleiro antigo');
  });

  {
    const wrapper = document.createElement('article');
    fixture.append(wrapper);
    const root = wrapper.attachShadow({ mode: 'open' });
    root.innerHTML = '<style>.board{display:block;width:240px;height:240px}.piece{display:inline-block}</style><chess-board class="board"></chess-board>';
    const el = root.querySelector('chess-board');
    pieces(el, kings);
    el.setAttribute('data-turn', 'black');
  }

  // The scanner refreshes periodically while waiting for a board.
  await new Promise(resolve => setTimeout(resolve, 850));
  test('Lê a posição e a vez no tabuleiro sob o shadow root', () => {
    assert(api.read().fen === kings + ' b - - 0 1', JSON.stringify(api.read()));
  });

  test('Mantém uma posição desconhecida em espera, sem adivinhar a vez', () => {
    const el = board();
    pieces(el, kings);
    const state = api.read();
    assert(state.status === 'turn' && !state.fen, JSON.stringify(state));
  });

  test('Ignora um FEN quebrado e reconhece um tabuleiro sem leitura', () => {
    const el = fixture.firstChild;
    el.replaceChildren();
    el.game = { getFen: () => '8/8/8/8/8/8/8/8 w - - 0 1' };
    const state = api.read();
    assert(state.status === 'unsupported' && !state.fen, JSON.stringify(state));
  });

  const summary = document.querySelector('#summary');
  summary.textContent = passes + ' passaram; ' + failures + ' falharam.';
  summary.dataset.failures = failures;

  const el = board();
  el.id = 'board-demo';
  let advanced = false;
  function render() {
    el.setAttribute('data-fen', advanced ? e4Fen : initialFen);
    pieces(el, advanced ? e4 : start);
    const flipped = el.classList.contains('flipped');
    function place(node, file, rank) {
      node.style.left = 12.5 * (flipped ? 8 - file : file - 1) + '%';
      node.style.top = 12.5 * (flipped ? rank - 1 : 8 - rank) + '%';
    }
    const glyphs = { wk: '♔', wq: '♕', wr: '♖', wb: '♗', wn: '♘', wp: '♙',
                     bk: '♚', bq: '♛', br: '♜', bb: '♝', bn: '♞', bp: '♟' };
    for (const piece of el.querySelectorAll('.piece')) {
      const [, type, square] = piece.className.split(' ');
      piece.textContent = glyphs[type];
      place(piece, Number(square[7]), Number(square[8]));
    }
    for (let rank = 1; rank <= 8; rank++) {
      for (let file = 1; file <= 8; file++) {
        const tile = document.createElement('div');
        tile.className = (rank + file) % 2 ? 'light' : 'dark';
        place(tile, file, rank);
        el.prepend(tile);
      }
    }
    el.scrollIntoView({ block: 'nearest' });
    const state = api.read();
    api.draw(state.revision, [{ f: advanced ? 'e7' : 'e2', t: advanced ? 'e5' : 'e4', r: 1, s: 'Exemplo de seta' }], 0);
  }

  document.querySelector('#flip').onclick = () => { el.classList.toggle('flipped'); render(); };
  document.querySelector('#move').onclick = () => { advanced = !advanced; render(); };
  render();
})();
