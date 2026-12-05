// Chess Bridge — content script
// Reads board from supported chess sites and posts updates to background.

(() => {
  const ADAPTERS = {
    'www.chess.com': {
      getBoardEl() {
        return document.querySelector('wc-chess-board, chess-board');
      },
      readBoard(el) {
        const map = {};
        const pieces = el.querySelectorAll('.piece, [data-piece]');
        for (const pieceEl of pieces) {
          const rawClass = typeof pieceEl.className === 'string'
            ? pieceEl.className
            : (pieceEl.getAttribute('class') || '');
          const classes = rawClass.split(/\s+/);
          const sqCls = classes.find(c => /^square-\d{2}$/.test(c));
          const pcCls = classes.find(c => /^[wb][pnbrqk]$/i.test(c));
          const dataPiece = pieceEl.getAttribute('data-piece');
          const dataSquare = pieceEl.getAttribute('data-square');

          const piece = pcCls
            ? pcCls.toLowerCase()
            : (dataPiece && /^[wb][pnbrqk]$/i.test(dataPiece) ? dataPiece.toLowerCase() : null);
          if (!piece) continue;

          let sq = null;
          if (sqCls) {
            const raw = sqCls.slice(7);              // "52"
            const fileDigit = parseInt(raw[0], 10);  // 1..8 -> a..h
            const rankDigit = raw[1];                // 1..8
            if (fileDigit >= 1 && fileDigit <= 8 && rankDigit >= '1' && rankDigit <= '8') {
              sq = 'abcdefgh'[fileDigit - 1] + rankDigit;
            }
          } else if (dataSquare) {
            if (/^\d{2}$/.test(dataSquare)) {
              const fileDigit = parseInt(dataSquare[0], 10);
              const rankDigit = dataSquare[1];
              if (fileDigit >= 1 && fileDigit <= 8 && rankDigit >= '1' && rankDigit <= '8') {
                sq = 'abcdefgh'[fileDigit - 1] + rankDigit;
              }
            } else if (/^[a-h][1-8]$/i.test(dataSquare)) {
              sq = dataSquare.toLowerCase();
            }
          }
          if (!sq) continue;
          map[sq] = piece;
        }
        return map;
      },
      getFlipped(el) {
        return el.classList.contains('flipped');
      }
    },
    'lichess.org': {
      // Lichess uses cg-board with absolutely positioned <piece> elements.
      // Positions are computed from element rects relative to board rect.
      // This adapter is a STUB for Phase 7+ — leave unimplemented for MVP.
      getBoardEl() { return document.querySelector('cg-board'); },
      readBoard() { return null; },
      getFlipped() { return false; }
    }
  };

  const host = location.hostname;
  const adapter = ADAPTERS[host];
  if (!adapter) {
    console.log('[ChessBridge] Unsupported host:', host);
    return;
  }

  let lastHash = '';
  let debounceTimer = null;
  let retryTimer = null;
  let currentBoardEl = null;
  let observer = null;

  // Expose for manual testing in DevTools console (Phase 2 verification)
  window.__chessBridgeReadBoard = () => {
    const el = adapter.getBoardEl();
    return el ? adapter.readBoard(el) : null;
  };
  window.__readBoard = window.__chessBridgeReadBoard;

  function boardHash(map, flipped) {
    return (flipped ? 'F|' : 'N|') + Object.keys(map).sort().map(k => k + ':' + map[k]).join(',');
  }

  function attachObserver() {
    const el = adapter.getBoardEl();
    if (!el) return false;
    if (el === currentBoardEl && observer) return true;
    if (observer) observer.disconnect();
    currentBoardEl = el;
    observer = new MutationObserver(scheduleRead);
    observer.observe(el, {
      subtree: true,
      childList: true,
      attributes: true,
      attributeFilter: ['class', 'style', 'data-square']
    });
    return true;
  }

  function scheduleRead() {
    clearTimeout(debounceTimer);
    clearTimeout(retryTimer);
    debounceTimer = setTimeout(readAndSend, 200);
  }

  function readAndSend() {
    clearTimeout(retryTimer);
    const el = adapter.getBoardEl();
    if (!el) { currentBoardEl = null; return; }
    if (!attachObserver()) return;
    const map = adapter.readBoard(el);
    if (!map || Object.keys(map).length === 0) return;
    const flipped = adapter.getFlipped(el);
    const hash = boardHash(map, flipped);
    if (hash === lastHash) return;
    lastHash = hash;
    chrome.runtime.sendMessage({
      type: 'BOARD_UPDATE',
      map,
      flipped,
      site: host
    }).catch(() => {});

    // Follow-up read for multi-piece animations (e.g., castling where King
    // and Rook can settle after the initial 200ms debounce).
    retryTimer = setTimeout(() => {
      const currentEl = adapter.getBoardEl();
      if (!currentEl || currentEl !== el) return;
      const retryMap = adapter.readBoard(currentEl);
      if (!retryMap || Object.keys(retryMap).length === 0) return;
      const retryFlipped = adapter.getFlipped(currentEl);
      const retryHash = boardHash(retryMap, retryFlipped);
      if (retryHash === lastHash) return;
      lastHash = retryHash;
      chrome.runtime.sendMessage({
        type: 'BOARD_UPDATE',
        map: retryMap,
        flipped: retryFlipped,
        site: host
      }).catch(() => {});
    }, 400);
  }

  // SPA re-attach: chess.com swaps the board DOM between games without a
  // page reload, so we must periodically re-check that our observer is on
  // the current board element.
  setInterval(() => {
    const el = adapter.getBoardEl();
    if (el && el !== currentBoardEl) {
      lastHash = '';
      attachObserver();
      scheduleRead();
    }
  }, 1000);

  // Initial kick: attach observer immediately if board already exists, then read
  attachObserver();
  setTimeout(readAndSend, 300);

  console.log('[ChessBridge] Content script attached on', host);
})();
