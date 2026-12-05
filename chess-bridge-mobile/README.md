# Chess Bridge Mobile

An offline Android companion app (Kotlin, MVVM, Min SDK 30, Target SDK 34) that reads live board positions from the official Chess.com Android app (`com.chess`) through the Android Accessibility API, mirrors the game in a pure-Kotlin shadow engine (`chesslib`), computes best moves locally using embedded native Stockfish via JNI, auto-detects player color, and displays suggestions in a compact top-centered floating overlay for manual play.

## ⚠️ Important Notice
Do **NOT** use this on rated online games — using engine assistance in rated games violates Chess.com Terms of Service and will get your account banned. Use only for:
- Offline / bot games ("Play Bots")
- Unrated practice & analysis boards

## Features
- **100% Offline & Local:** Native Stockfish 19 + NNUE (`libstockfish_jni.so`) via JNI. No OCR, no image recognition, no XML `uiautomator` dumps, no external servers.
- **Single Non-Root Extraction Mode:** Shizuku + Accessibility streaming. The app reads `AccessibilityNodeInfo` updates in memory and normalizes multi-format piece/square labels + `boundsInScreen` coordinates into algebraic squares. It never injects into another app's process or memory, and gracefully falls back to Android Accessibility Settings when Android 12+ blocks programmatic enablement.
- **Incremental Scraping:** The service caches the `AccessibilityNodeInfo` for the board container. Content changes re-traverse only the board subtree when the board changed, or only the changed node's subtree for UI outside the board — never the whole app tree on every tick.
- **Tuned Stockfish:** Searches run at `go depth 14` with a hard `movetime 500ms` cap. The engine is pre-warmed (`uci` → `isready`) on **Start Engine**, so the first board update does not pay JNI/NNUE initialization cost.
- **Connection Status:** The home screen shows **Disconnected**, **Connecting...**, or **Connected via Shizuku**, updated live when the Shizuku binder arrives or dies.
- **Start / Stop Engine Toggle:** One button starts the accessibility listener, overlay, and Stockfish analysis. Pressing it again stops the accessibility service, releases the Stockfish JNI engine and its threads, cancels coroutines, and removes the overlay so nothing is left running in the background.
- **Pure-Kotlin Shadow Engine (`chesslib`):** Legal-move search handles castling (with 200ms debounce + 400ms settle check), en-passant, promotions, checkmate, draws, and automatic new-game resets.
- **Two-Tier Auto-Color Detection:**
  - Tier 1: Board orientation (`whiteAtBottom`) and UI turn banners (`"Your turn"`).
  - Tier 2 (Fallback): Observes the first move out of starting position alongside user tap events (`TYPE_VIEW_CLICKED`) to infer White vs Black automatically.
- **Floating Overlay (`OverlayService`):** Top-centered `210dp x 60dp` semi-transparent card with SAN move, eval bar/score, depth, elapsed ms, drag-to-move, **Lock/Pin** button to prevent accidental drags, and auto-hide when it is not your turn.

## Project Layout
```
chess-bridge-mobile/
├── app/src/main/
│   ├── cpp/                    # Stockfish C++ source, CMakeLists.txt, stockfish_jni.cpp
│   ├── assets/
│   │   └── nn-1a298aa575a0.nnue
│   └── java/com/chessbridge/mobile/
│       ├── ui/                 # MainActivity, MainViewModel
│       ├── data/               # BoardModels, BoardStateRepository
│       ├── chess/              # ShadowGameManager (chesslib legal-move search)
│       ├── engine/             # StockfishJni, StockfishEngine
│       ├── extractor/          # BoardStateExtractor, GameCoordinator
│       ├── mode/shizuku/       # ShizukuController, ShizukuShellService, ChessAccessibilityService
│       └── overlay/            # OverlayService
```

## Build & Install
```bash
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Usage
1. Open **Chess Bridge Mobile** and grant **Display over other apps** (`SYSTEM_ALERT_WINDOW`) when prompted.
2. Tap **Continue via Shizuku (Non-Root)**. The status line changes to **Connecting...** and then **Connected via Shizuku**:
   - Ensure Shizuku is running and authorized, or toggle **Chess Bridge Mobile** on in Android **Accessibility Settings** if prompted.
3. Tap **Start Engine**. The button changes to **Stop Engine**, the accessibility listener starts, and the overlay appears.
4. Open Chess.com (`com.chess`) and start a bot game or analysis board.
5. Play your moves manually based on the top-center overlay suggestion; tap the lock icon on the overlay to pin its position.
6. Tap **Stop Engine** when finished. Stockfish, the overlay, and the Accessibility service are all stopped.
