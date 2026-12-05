const $status = document.getElementById('status');
const $colorStatus = document.getElementById('colorStatus');
const $suggestion = document.getElementById('suggestion');
const $san = document.querySelector('.move-san');
const $uci = document.querySelector('.move-uci');
const $meta = document.querySelector('.move-meta');
const $log = document.getElementById('log');

function renderColorStatus(color) {
  if (color === 'w') {
    $colorStatus.textContent = 'Detected: White';
  } else if (color === 'b') {
    $colorStatus.textContent = 'Detected: Black';
  } else {
    $colorStatus.textContent = 'Auto-detecting color...';
  }
}

document.getElementById('reset').addEventListener('click', () => {
  chrome.runtime.sendMessage({ type: 'RESET_GAME' }).catch(() => {});
  $log.innerHTML = '';
  hideSuggestion();
  renderColorStatus(null);
  setStatus('Reset. Waiting for next move...');
});

document.getElementById('copy').addEventListener('click', () => {
  const uci = $uci.dataset.uci || '';
  navigator.clipboard.writeText(uci).catch(() => {});
  document.getElementById('copy').textContent = 'Copied!';
  setTimeout(() => (document.getElementById('copy').textContent = 'Copy UCI'), 1200);
});

chrome.runtime.onMessage.addListener((msg) => {
  switch (msg.type) {
    case 'COLOR_DETECTED':
      renderColorStatus(msg.color);
      break;
    case 'MOVE_APPLIED':
      log(`Move: ${msg.san} → turn ${msg.turn === 'w' ? 'White' : 'Black'}`);
      break;
    case 'THINKING':
      setStatus('Stockfish thinking...');
      hideSuggestion();
      break;
    case 'WAITING':
      setStatus('Waiting for opponent...');
      hideSuggestion();
      break;
    case 'SUGGESTION':
      setStatus('Your turn — play this move');
      showSuggestion(msg);
      log(`Suggested: ${msg.san} (${msg.uci})`);
      break;
    case 'GAME_OVER':
      setStatus('Game over: ' + msg.text);
      hideSuggestion();
      log('Game over: ' + msg.text);
      break;
    case 'ERROR':
      setStatus('Error: ' + msg.text);
      log('ERROR: ' + msg.text);
      break;
    case 'STATUS':
      setStatus(msg.text);
      log(msg.text);
      break;
  }
});

function setStatus(text) { $status.textContent = text; }

function showSuggestion(msg) {
  $san.textContent = msg.san;
  $uci.textContent = `UCI: ${msg.uci} (${msg.from} → ${msg.to}${msg.promo ? '=' + msg.promo.toUpperCase() : ''})`;
  $uci.dataset.uci = msg.uci;
  const evalStr = msg.eval
    ? (msg.eval.type === 'cp'
        ? (msg.eval.value / 100).toFixed(2)
        : '#' + msg.eval.value)
    : '?';
  $meta.textContent = `Eval ${evalStr} · depth ${msg.depth ?? '?'} · ${msg.elapsedMs}ms`;
  $suggestion.classList.remove('hidden');
}

function hideSuggestion() { $suggestion.classList.add('hidden'); }

function log(text) {
  const line = document.createElement('div');
  line.className = 'log-line';
  line.textContent = `[${new Date().toLocaleTimeString()}] ${text}`;
  $log.prepend(line);
  while ($log.children.length > 60) $log.removeChild($log.lastChild);
}

// Restore last state on panel open
chrome.storage.local.get(['lastPanelState', 'detectedColor'], (res) => {
  renderColorStatus(res.detectedColor || null);
  const s = res.lastPanelState;
  if (!s) return;
  if (s.type === 'SUGGESTION') {
    setStatus('Your turn — play this move');
    showSuggestion(s);
  } else if (s.type === 'GAME_OVER') {
    setStatus('Game over: ' + s.text);
  } else if (s.text) {
    setStatus(s.text);
  }
});
