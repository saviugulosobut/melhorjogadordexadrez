const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const vm = require('node:vm');

const kotlin = fs.readFileSync(path.join(__dirname, '../app/src/main/java/com/example/chessoverlay/BrowserActivity.kt'), 'utf8');
const page = kotlin.split('private const val PAGE_JS = """')[1].split('"""')[0];
const initial = 'rnbqkbnr/pppppppp/8/8/8/8/PPPPPPPP/RNBQKBNR w KQkq - 0 1';

function setup() {
  let time = 3000, tick, board, pointerEvents = 0;
  const statuses = [], states = [], moves = [];
  const paint = {setTransform() {}, clearRect() {}};
  const makeBoard = game => ({
    game, isConnected: true, tagName: 'DIV', classList: {contains: () => false},
    getBoundingClientRect: () => ({left: 0, top: 0, width: 400, height: 400}),
    querySelector: () => null, dispatchEvent() { pointerEvents++; }
  });
  board = makeBoard(null);
  const document = {
    querySelectorAll(sel) { return sel.startsWith('wc-chess-board') ? [board] : []; },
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
    tick() { tick(); }, hydrate() { board = makeBoard(game); time += 150; },
    get pointerEvents() { return pointerEvents; }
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
