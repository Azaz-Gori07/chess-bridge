// Chess Bridge — background service worker (non-module, uses importScripts)
importScripts('lib/chess.min.js');

const INITIAL_BOARD = new Chess().board();

let game = new Chess();
let myColor = null;
let lastFen = game.fen();
let lastSuggestedMove = null;
let lastAnalyzedFen = null;
let offscreenReady = false;
let pendingMoveCallback = null;
let gameGeneration = 0;

function setDetectedColor(color) {
  if (color === myColor) return;
  myColor = color;
  chrome.storage.local.set({ detectedColor: color });
  broadcast({ type: 'COLOR_DETECTED', color });
}

function cancelPendingSearch() {
  pendingMoveCallback = null;
  chrome.runtime.sendMessage({ type: 'STOP_SEARCH' }).catch(() => {});
}

function resetGameState(statusText) {
  gameGeneration++;
  cancelPendingSearch();
  game = new Chess();
  lastFen = game.fen();
  lastSuggestedMove = null;
  lastAnalyzedFen = null;
  setDetectedColor(null);
  broadcast({ type: 'STATUS', text: statusText });
}

// ---------- message router ----------
chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (!msg || typeof msg.type !== 'string') return false;
  switch (msg.type) {
    case 'RESET_GAME':
      resetGameState('Game reset. Waiting for first move...');
      break;

    case 'BOARD_UPDATE':
      handleBoardUpdate(msg.map, msg.flipped);
      break;

    case 'MOVES_FROM_OFFSCREEN':
      if (
        pendingMoveCallback &&
        msg.generation === gameGeneration &&
        msg.fen === game.fen()
      ) {
        const cb = pendingMoveCallback;
        pendingMoveCallback = null;
        cb(msg.bestmove, msg.info);
      }
      break;
  }
  return false;
});

// ---------- core loop ----------
function handleBoardUpdate(map, flipped) {
  if (!map) return;

  // Handle SPA new-game reset when board jumps back to starting position
  if (game.history().length > 0 && boardMatches(INITIAL_BOARD, map)) {
    resetGameState('New game detected. Waiting for first move...');
  }

  // Tier 1: DOM flip detection
  const prevColor = myColor;
  if (flipped === true) {
    setDetectedColor('b');
  } else if (flipped === false) {
    setDetectedColor('w');
  }

  const mv = findMove(game, map);
  if (!mv) {
    // At startpos, handle initial color detection and turn dispatch
    if (game.history().length === 0 && boardMatches(INITIAL_BOARD, map)) {
      if (myColor === null) {
        // Tier 2 fallback: at startpos without flip info, assume White moves first
        setDetectedColor('w');
      }
      if (myColor === 'w' && !game.game_over() && lastAnalyzedFen !== game.fen()) {
        requestEngineMove();
      } else if (myColor === 'b' && (myColor !== prevColor || lastAnalyzedFen === game.fen())) {
        gameGeneration++;
        cancelPendingSearch();
        lastAnalyzedFen = null;
        lastSuggestedMove = null;
        broadcast({ type: 'WAITING', text: 'Waiting for opponent...', fen: game.fen() });
      }
      return;
    }

    // If user manually flipped the board mid-game, re-evaluate active turn
    if (myColor && myColor !== prevColor && !game.game_over()) {
      if (game.turn() === myColor) {
        requestEngineMove();
      } else {
        gameGeneration++;
        cancelPendingSearch();
        lastSuggestedMove = null;
        broadcast({ type: 'WAITING', text: 'Waiting for opponent...', fen: game.fen() });
      }
    }
    return;                     // no change, or mid-animation
  }

  // Tier 2: First-move inference when flipped is undefined or color not yet detected
  if (game.history().length === 0 && (flipped === undefined || myColor === null)) {
    // If White moved first (Black pieces to move next), infer player is Black
    setDetectedColor(mv.color === 'w' ? 'b' : 'w');
  }

  game.move(mv);
  const fen = game.fen();
  if (fen === lastFen) return;
  lastFen = fen;

  console.log('[ChessBridge] Move applied:', mv.san, '-> turn:', game.turn());
  broadcast({ type: 'MOVE_APPLIED', san: mv.san, turn: game.turn(), fen });

  if (game.game_over()) {
    gameGeneration++;
    cancelPendingSearch();
    broadcast({
      type: 'GAME_OVER',
      text: game.in_checkmate() ? 'Checkmate' : 'Draw',
      fen
    });
    return;
  }

  if (game.turn() === myColor) {
    requestEngineMove();
  } else {
    cancelPendingSearch();
    lastSuggestedMove = null;
    broadcast({ type: 'WAITING', text: 'Waiting for opponent...', fen });
  }
}

async function requestEngineMove() {
  const fen = game.fen();
  lastAnalyzedFen = fen;
  const reqGen = ++gameGeneration;
  try {
    await ensureOffscreen();
  } catch (e) {
    broadcast({ type: 'ERROR', text: 'Offscreen init failed: ' + e.message });
    return;
  }
  if (reqGen !== gameGeneration || fen !== game.fen()) return;

  broadcast({ type: 'THINKING', text: 'Stockfish thinking...', fen });
  const start = Date.now();

  pendingMoveCallback = (bestmove, info) => {
    if (reqGen !== gameGeneration || fen !== game.fen()) return;
    const elapsed = Date.now() - start;
    if (!bestmove || bestmove === '(none)') {
      broadcast({ type: 'ERROR', text: 'No legal move' });
      return;
    }
    const from = bestmove.slice(0, 2);
    const to = bestmove.slice(2, 4);
    const promo = bestmove[4] || undefined;

    const temp = new Chess(fen);
    const mv = temp.move(promo ? { from, to, promotion: promo } : { from, to, promotion: 'q' });
    if (!mv) {
      broadcast({ type: 'ERROR', text: 'Illegal engine move: ' + bestmove });
      return;
    }

    lastSuggestedMove = mv.san;
    broadcast({
      type: 'SUGGESTION',
      san: mv.san,
      uci: bestmove,
      from,
      to,
      promo: mv.promotion || '',
      eval: info?.eval ?? null,
      depth: info?.depth ?? null,
      elapsedMs: elapsed
    });
  };

  chrome.runtime.sendMessage({ type: 'GET_MOVE', fen, depth: 16, generation: reqGen }).catch(() => {});
}

// ---------- offscreen ----------
async function ensureOffscreen() {
  if (offscreenReady) {
    const stillThere = await chrome.offscreen.hasDocument().catch(() => false);
    if (stillThere) return;
    offscreenReady = false;
  }
  const existing = await chrome.offscreen.hasDocument().catch(() => false);
  if (existing) { offscreenReady = true; return; }
  await chrome.offscreen.createDocument({
    url: 'offscreen.html',
    reasons: ['WORKERS'],
    justification: 'Run Stockfish WASM engine in a Web Worker'
  });
  offscreenReady = true;
}

// ---------- move detection ----------
function findMove(g, map) {
  const moves = g.moves({ verbose: true });
  for (const m of moves) {
    try {
      const test = new Chess(g.fen());
      test.move(m.san);
      if (boardMatches(test.board(), map)) return m;
    } catch (e) {
      // skip malformed
    }
  }
  return null;
}

function boardMatches(board, map) {
  // board[r][f] where r=0 is rank 8, r=7 is rank 1
  for (let r = 0; r < 8; r++) {
    for (let f = 0; f < 8; f++) {
      const cell = board[r][f];
      const sq = 'abcdefgh'[f] + (8 - r);
      const want = cell ? cell.color + cell.type : null;
      const got = map[sq] || null;
      if (want !== got) return false;
    }
  }
  return true;
}

// ---------- panel broadcast ----------
function broadcast(msg) {
  chrome.runtime.sendMessage(msg).catch(() => {});
  if (msg.type === 'SUGGESTION' || msg.type === 'STATUS' ||
      msg.type === 'WAITING' || msg.type === 'THINKING' ||
      msg.type === 'GAME_OVER') {
    chrome.storage.local.set({ lastPanelState: msg });
  }
}

// Open panel on icon click
chrome.sidePanel?.setPanelBehavior({ openPanelOnActionClick: true }).catch(() => {});
