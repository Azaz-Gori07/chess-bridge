# Chess Bridge

A Chrome MV3 extension that relays Stockfish move suggestions to a side panel
while you play a game manually in the browser.

## Repository layout

- [`browser-extension/`](browser-extension/) — Chrome MV3 extension.
- [`android-app/`](android-app/README.md) — native Android companion
  (Shizuku + Accessibility, no root/injection).

## ⚠️ Important
Do NOT use this on rated online games — it violates TOS on chess.com and
lichess and will get your account banned. Use it only on:
- Bot games (chess.com "Play vs Computer")
- Analysis boards
- Unrated games
- Local test boards

## Install (dev)
1. Dependencies are already included in the `browser-extension/` folder (`lib/chess.min.js`, `stockfish.js`, `stockfish.wasm`), or download them per DEPENDENCIES below.
2. Open `chrome://extensions` → enable **Developer mode**.
3. Click **Load unpacked** → select `browser-extension/`.
4. Open chess.com, start an unrated bot game or analysis board, and click the extension icon to open the side panel.
5. Toggle **White** or **Black** to match the color you're playing.
6. Play each suggested move manually.

## DEPENDENCIES
- `lib/chess.min.js` — chess.js v0.10.3 UMD build (from cdnjs)
- `stockfish.js` + `stockfish.wasm` — Stockfish.js v19.0.1 (`stockfish-19-lite-single.js` + `stockfish-19-lite-single.wasm` from `nmrugg/stockfish.js` releases, renamed to `stockfish.js` and `stockfish.wasm`)

## Troubleshooting
- "No suggestion appears": check the board is scrolled into view; open the service worker DevTools for logs.
- "Offscreen error": reload the extension and ensure `stockfish.js` and `stockfish.wasm` exist in `browser-extension/`.
- "Out of sync": click **Reset**, then start a fresh position or play one move from the starting position.

## Known limitations
- Lichess adapter is a stub (Phase 7+).
- No vision fallback (Phase 8+).
- No LLM explanation (Phase 9+).
