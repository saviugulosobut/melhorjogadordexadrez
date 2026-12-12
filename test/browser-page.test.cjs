const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');

const kotlin = fs.readFileSync(path.join(__dirname, '../app/src/main/java/com/example/chessoverlay/BrowserActivity.kt'), 'utf8');
const page = kotlin.split('private const val PAGE_JS = """')[1].split('"""')[0];
const initial = 'rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1';

function setup() {
  let time = 3000, tick, board, pointerEvents = 0, clears = 0, boardSearches = 0;
  const statuses = [], states = [], moves = [];
  const paint = {setTransform() {}, clearRect() { clears++; }};
  const makeBoard = game => ({
    game, isConnected: true, tagName: 'DIV', classList: {contains: () => false},
    getBoundingClientRect: () => ({left: 0, top: 0, width: 400, height: 400}),
    querySelector: () => null, dispatchEvent() { pointerEvents++; }
  });
  board = makeBoard(null);
  const document = {
    querySelectorAll(sel) { if (sel.startsWith('wc-chess-board')) { boardSearches++; return [board]; } return []; },
    querySelector() { return null; },
    createElement() { return {style: {}, getContext: () => paint, isConnected: true}; },
    body: {appendChild() {}}
  };
  const window = {innerWidth: 400, innerHeight: 400, addEventListener() {}};
  vm.runInNewContext(page, {
    window, document, Date: {now: () => time}, Math,
    Native: {state: (fen, color) => states.push({fen, color}), status: s => statuses.push(s)},
    setInterval(fn) { tick = fn; }, setTimeout() {}
  });
  const game = {
    fen: initial, getFEN() { return this.fen; }, getPlayingAs() { return 2; },
    move(input) {
      moves.push(input);
      if (input.from === 'e7') return {type: 'IllegalMove'};
      this.fen = input.from === 'e2'
        ? 'rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1'
        : 'Q7/7k/8/8/8/8/8/7K b - - 0 1';
      return {type: 'Move'};
    }
  };
  return {
    window, game, statuses, states, moves,
    tick() { tick(); }, advance(ms) { time += ms; }, hydrate() { board.isConnected = false; board = makeBoard(game); time += 150; },
    get pointerEvents() { return pointerEvents; }, get clears() { return clears; }, get boardSearches() { return boardSearches; }
  };
}

test('clears the loading message when a board becomes available', () => {
  const f = setup();
  f.tick();
  f.hydrate();
  f.tick();
  assert.deepEqual(f.statuses, ['Aguardando o tabuleiro carregar...', 'Tabuleiro conectado']);
  assert.equal(f.states[0].fen, initial);
  assert.equal(f.states[0].color, 'black');
});

test('does not repaint or repeatedly send an unchanged position in fast mode', () => {
  const f = setup();
  f.hydrate();
  f.window.__cheat.setFast(true);
  f.tick();
  for (let i = 0; i < 8; i++) { f.advance(150); f.tick(); }
  assert.ok(f.states.length >= 2 && f.states.length <= 3, 'unchanged position sent too often');
  assert.ok(f.clears <= 1, 'unchanged board repeatedly repainted');
  const clears = f.clears;
  f.window.__cheat.draw('{"a":[],"p":0}');
  assert.equal(f.clears, clears + 1, 'drawing updates must still repaint');

  f.game.fen = 'rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1';
  f.advance(150); f.tick();
  assert.equal(f.states.at(-1).fen, f.game.fen, 'position change must be sent immediately');
  const sent = f.states.length;
  f.advance(150); f.tick();
  assert.equal(f.states.length, sent + 1, 'new position must be confirmed promptly');
  f.window.__cheat.refresh();
  const beforeRefresh = f.states.length;
  f.advance(150); f.tick();
  f.advance(150); f.tick();
  assert.equal(f.states.length, beforeRefresh + 2, 'refresh must promptly resend and confirm the position');
});

test('limits document scans while the board is loading', () => {
  const f = setup();
  f.tick();
  for (let i = 0; i < 8; i++) { f.advance(150); f.tick(); }
  assert.ok(f.boardSearches <= 3, 'loading triggered too many full document scans');
  f.hydrate();
  f.tick();
  assert.equal(f.statuses.at(-1), 'Tabuleiro conectado', 'a replaced board should be detected immediately');
});

test('normal mode still confirms a position after its original delay', () => {
  const f = setup();
  f.hydrate();
  f.tick();
  f.advance(150); f.tick();
  f.advance(150); f.tick();
  assert.equal(f.states.length, 1);
  f.advance(150); f.tick();
  assert.equal(f.states.length, 2, 'normal mode should confirm after 400ms');
});

test('sends valid moves and rejects stale or illegal positions', () => {
  const f = setup();
  f.hydrate();
  f.tick();
  assert.equal(f.window.__cheat.play('e2', 'e4', '', 'outdated'), false);
  assert.equal(f.window.__cheat.play('e2', 'e4', '', initial), true);
  assert.equal(f.moves[0].userGenerated, true);
  assert.equal('promotion' in f.moves[0], false);
  assert.equal(f.window.__cheat.play('e7', 'e5', '', f.game.fen), false);
  assert.equal(f.pointerEvents, 0);
  f.game.fen = '8/P6k/8/8/8/8/8/7K w - - 0 1';
  assert.equal(f.window.__cheat.play('a7', 'a8', 'q', f.game.fen), true);
  assert.equal(f.moves.at(-1).promotion, 'q');
});
