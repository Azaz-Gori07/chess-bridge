// Chess Bridge — offscreen document running Stockfish in a Web Worker.

let engine = null;
let engineReady = false;
let queue = [];
let searching = false;
let pendingTask = null;
let currentInfo = {};
let activeGeneration = 0;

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
    const task = pendingTask;
    const info = currentInfo;
    pendingTask = null;
    currentInfo = {};
    searching = false;
    if (task && task.generation === activeGeneration) {
      chrome.runtime.sendMessage({
        type: 'MOVES_FROM_OFFSCREEN',
        bestmove,
        info,
        fen: task.fen,
        generation: task.generation
      }).catch(() => {});
    }
    processQueue();
  }
}

function startSearch(task) {
  searching = true;
  pendingTask = task;
  currentInfo = {};
  engine.postMessage('position fen ' + task.fen);
  engine.postMessage('go depth ' + task.depth);
}

function processQueue() {
  if (searching || queue.length === 0 || !engineReady) return;
  const task = queue.shift();
  if (task.generation !== activeGeneration) {
    processQueue();
    return;
  }
  startSearch(task);
}

chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  if (!msg || typeof msg.type !== 'string') return false;
  if (msg.type === 'STOP_SEARCH') {
    activeGeneration++;
    queue = [];
    pendingTask = null;
    if (engine && searching) {
      engine.postMessage('stop');
    }
    return false;
  }
  if (msg.type !== 'GET_MOVE') return false;
  initEngine();
  if (typeof msg.generation === 'number') {
    activeGeneration = msg.generation;
  }
  queue = queue.filter((t) => t.generation === activeGeneration);
  queue.push({ fen: msg.fen, depth: msg.depth || 16, generation: activeGeneration });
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
