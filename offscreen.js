// Chess Bridge — offscreen document running Stockfish in a Web Worker.

let engine = null;
let engineReady = false;
let queue = [];
let searching = false;
let pendingCb = null;
let currentInfo = {};

function initEngine() {
  if (engine) return;
  engine = new Worker('stockfish.js');
  engine.onmessage = handleMessage;
  engine.onerror = (e) => console.error('[offscreen] Stockfish error', e);
  engine.postMessage('uci');
}

function handleMessage(e) {
  const msg = typeof e === 'string' ? e : e.data;
  if (typeof msg !== 'string') return;

  if (msg === 'uciok') {
    engineReady = true;
    console.log('[offscreen] Stockfish ready');
    return;
  }

  if (searching && msg.startsWith('info ')) {
    const depthM = msg.match(/\bdepth (\d+)/);
    const cpM = msg.match(/\bscore cp (-?\d+)/);
    const mateM = msg.match(/\bscore mate (-?\d+)/);
    if (depthM) currentInfo.depth = parseInt(depthM[1], 10);
    if (cpM) currentInfo.eval = { type: 'cp', value: parseInt(cpM[1], 10) };
    if (mateM) currentInfo.eval = { type: 'mate', value: parseInt(mateM[1], 10) };
    return;
  }

  if (searching && msg.startsWith('bestmove')) {
    console.log('[offscreen]', msg);
    const bestmove = msg.split(/\s+/)[1];
    const cb = pendingCb;
    const info = currentInfo;
    pendingCb = null;
    currentInfo = {};
    searching = false;
    if (cb) cb(bestmove, info);
    processQueue();
  }
}

function startSearch(fen, depth, cb) {
  searching = true;
  pendingCb = cb;
  currentInfo = {};
  engine.postMessage('position fen ' + fen);
  engine.postMessage('go depth ' + depth);
}

function processQueue() {
  if (searching || queue.length === 0 || !engineReady) return;
  const task = queue.shift();
  startSearch(task.fen, task.depth, (bestmove, info) => {
    chrome.runtime.sendMessage({
      type: 'MOVES_FROM_OFFSCREEN',
      bestmove,
      info
    }).catch(() => {});
  });
}

chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (msg.type !== 'GET_MOVE') return;
  initEngine();
  queue.push({ fen: msg.fen, depth: msg.depth || 16 });
  const waitReady = () => {
    if (engineReady) processQueue();
    else setTimeout(waitReady, 50);
  };
  waitReady();
  return false;   // no async response; result sent via MOVES_FROM_OFFSCREEN
});

// Recover if engine stuck
setInterval(() => {
  if (!engine) return;
  if (searching) {
    engine.postMessage('isready');
  }
}, 15000);

console.log('[offscreen] Loaded');
