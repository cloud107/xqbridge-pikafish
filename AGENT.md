# AGENT.md — Engineering Guide for `XQBridge` (皮卡鱼复盘)

This file defines the architecture, build/deploy commands, hard invariants, and conventions for AI agents working in this repository (`/Users/cloud/develop/chess`). Read this before making edits; also read [HANDOFF.md](./HANDOFF.md) for current session state and next tasks.

---

## 1. Project Overview

**XQBridge (`com.local.xqbridge`, v2.0.0)** is a standalone, offline-first Android Chinese Chess (Xiangqi) review & analysis workbench built for high user freedom:

1. **One-Tap Tiantian Xiangqi Import (`com.tencent.qqgame.xq`)**
   - Intercepts Tiantian Xiangqi's implicit QQ-share Intent (`mqqapi://share/to_fri?...` and `text/plain`), decodes `QipuId`, authenticates via official Tencent QQ OAuth2 (`client_id=100880170`), and fetches the raw game JSON over WebSocket (`wss://wxlogin.qqchess.qq.com:443`) using JCE/Tars + 16-round QQ TEA-CBC + Zlib.
   - Strictly read-only; never touches or writes to Tiantian Xiangqi's directories.
2. **Embedded Native Pikafish Engine (GPLv3)**
   - Bundles `Pikafish 2026-09-06` (`libpikafish_dotprod.so` + `libpikafish.so`, `arm64-v8a`) and the 48.4 MiB NNUE network (`pikafish-2026-09-06.nnue`).
   - Runs in an isolated service process (`android:process=":pikafish"`) over AIDL so native crashes/OOMs cannot take down the UI process.
3. **High-Freedom Interactive Review Workbench**
   - Custom 9×10 Xiangqi board (`XiangqiBoardView`), live win-probability bar (`EvalBarView`), clickable 1–5 MultiPV candidate lines, multi-color candidate arrows, unlimited variation branching with one-tap `支线·回主线`, AI sparring (`陪练:关 / AI黑 / AI红`), FEN/PGN import & export, Quick Settings `TileService`, and full UCI tuning (`MultiPV`, `Threads`, `Hash`, `MaxDepth`, `ArrowMode`, `Clear Hash`).
4. **Full-Game Blunder / Mistake Scanner (`查漏招`)**
   - Batch-scans every mainline ply (`MultiPV=1` for speed, restores user's `MultiPV` on completion), grades moves (`大漏/漏杀/送杀 ??`, `失误 ?`, `缓手 ?!`), computes Red/Black accuracy %, renders an interactive win-rate chart (`EvalChartView`), highlights bad moves in the move strip, and draws side-by-side **red (`实战??`) vs green (`#1 推荐`)** arrows with a one-tap `试走/改走 最佳招` variation pill.

---

## 2. Build, Test, and Device Deploy Commands

### Toolchain Requirements
- **JDK**: Java 17 (on this macOS host: `/Library/Java/JavaVirtualMachines/zulu-17.jdk/Contents/Home`)
- **Gradle**: Wrapper `8.9` (`./gradlew`), AGP `8.7.3`, Kotlin `2.0.21`
- **Android SDK**: `compileSdk = 34`, `minSdk = 26`, `targetSdk = 34`, ABI `arm64-v8a`
- **`local.properties`** (gitignored): must contain `sdk.dir=/Users/cloud/Library/Android/sdk` (or the host's Android SDK path).

### Common Commands
```bash
# 1. Build Debug APK (~55 MB with embedded Pikafish + NNUE)
export JAVA_HOME=/Library/Java/JavaVirtualMachines/zulu-17.jdk/Contents/Home
./gradlew assembleDebug --no-daemon

# 2. Verify connected Android device (non-root Xiaomi 14 via wireless/USB ADB)
export PATH="/Users/cloud/Library/Android/sdk/platform-tools:$PATH"
adb devices

# 3. Install preserving existing QQ login & cached games (NEVER use `adb uninstall` unless asked!)
adb install -r app/build/outputs/apk/debug/app-debug.apk

# 4. Launch app & inspect live engine logs/processes
adb logcat -c
adb shell am start -W -n com.local.xqbridge/.MainActivity
adb shell "ps -A | grep xqbridge"
adb logcat -d -v time | grep -E "Pikafish|XQBridge|NativeBridge|AndroidRuntime|FATAL" | tail -n 60

# 5. Run standalone Python PGN/coordinate verifier self-test
python3 scripts/xq_to_pgn.py --self-test
```

> **MIUI Note**: On Xiaomi/MIUI devices, `adb install -r` may occasionally wait for a user confirmation prompt on-screen if USB installation prompt is enabled. Use generous timeouts (~45s) and inform the user if it pauses on `Performing Streamed Install`.

---

## 3. Repository & Module Map

### Subsystem A — Tiantian Xiangqi Share Bridge & Protocol (`com.local.xqbridge`)
| File | Responsibility |
| --- | --- |
| `ShareBridgeActivity.kt` | Translucent entry receiving `mqqapi://share/to_fri` (`ACTION_VIEW`) and `text/plain` (`ACTION_SEND`), forwarding to `MainActivity`. |
| `ShareUriParser.kt` | Decodes Base64 query params in `mqqapi://` URIs and extracts `QipuId` from URLs or plain text. |
| `QqAuthActivity.kt` | Embedded WebView for official Tencent QQ OAuth2 (`client_id=100880170` -> `h5login.qqchess.qq.com/auth/auth.html`). |
| `QqAuthStore.kt` | Persists QQ session (`uin`, `sSecKey`, etc.) in `shared_prefs/xqbridge_auth.xml`. |
| `QqChessClient.kt` | WebSocket client (`wss://wxlogin.qqchess.qq.com:443`) implementing `cmd=85001` login and `cmd=85054` Qipu JSON fetch. |
| `JceCodec.kt` | Minimal Tencent JCE/Tars binary encoder/decoder. |
| `TeaCipher.kt` | 16-round QQ TEA-CBC encryption/decryption (used for `sSecKey` and JCE payloads). |
| `XiangqiPgnConverter.kt` | Converts Tiantian `sData` JSON to Chinese/ICCS PGN (mirrors `scripts/xq_to_pgn.py`). |
| `PgnExporter.kt` | Writes `cacheDir/latest_game.pgn`, copies to clipboard, and shares via `FileProvider`. |
| `QuickImportTileService.kt` | Quick Settings tile (`下拉快捷开关`) launching `MainActivity`. |

### Subsystem B — Native Pikafish Engine (`com.local.xqbridge.engine` & `com.zfdang.chess.engine`)
| File | Responsibility |
| --- | --- |
| `java/com/zfdang/chess/engine/NativeBridge.java` | **DO NOT RENAME/MOVE.** Exact JNI bindings (`create`, `command`, `stop`, `run`, `release`) for `libpikafish_dotprod.so` / `libpikafish.so` + `/proc/cpuinfo` `asimddp` auto-detection. |
| `aidl/.../IPikafishService.aidl`, `IPikafishCallback.aidl` | Cross-process AIDL contract between UI process and `:pikafish` process. |
| `engine/PikafishEngineService.kt` | Runs in `:pikafish`, atomically extracts `pikafish-2026-09-06.nnue` to `files/pikafish/2026-09-06/pikafish.nnue`, manages native UCI loop. |
| `engine/PikafishController.kt` | Single-threaded (`HandlerThread`) race-free UCI state machine supporting interactive MultiPV analysis, AI sparring movetime, and full-game batch scan (`startBatchScan` / `cancelBatchScan`). |
| `jniLibs/arm64-v8a/libpikafish*.so` | Prebuilt ARMv8 & ARMv8.2-dotprod Pikafish 2026-09-06 shared libraries (GPLv3). |
| `assets/pikafish/` | `pikafish-2026-09-06.nnue` (48.4 MiB, `noCompress += "nnue"`), `Copying.txt`, `NNUE-License.md`, `UPSTREAM.md`. |

### Subsystem C — Rules, Variation Tree, & Blunder Grading (`com.local.xqbridge.chess`)
| File | Responsibility |
| --- | --- |
| `chess/XiangqiRules.kt` | Full Chinese Chess legal move generator (check, pinned pieces, flying generals), strict FEN parser/validator (`parseFenStrict`), ICCS <-> internal move <-> Chinese vertical notation formatter/parser. |
| `chess/GameSession.kt` | Unlimited `MoveNode` variation tree, Tiantian JSON / FEN / PGN loaders, PGN exporter, mainline & review helpers. |
| `chess/BlunderAnalyzer.kt` | Grades mainline transitions (`NONE`, `INACCURACY ?!`, `MISTAKE ?`, `BLUNDER ??` including `大漏`/`漏杀`/`送杀`) via win-probability drop + centipawn drop + mate swings, plus Red/Black accuracy %. |

### Subsystem D — Interactive UI Workbench (`com.local.xqbridge.ui` & `MainActivity.kt`)
| File | Responsibility |
| --- | --- |
| `MainActivity.kt` | Main workbench activity wiring board, PV lines, variation controls, AI sparring, UCI settings dialog, tools dialog, and full-game blunder scan + diagnostic report dialog. |
| `ui/XiangqiBoardView.kt` | Interactive 9×10 board with legal move dots/capture rings, check halo, last-move highlights, board flip, and layered arrows (Green `#1`, Blue `#2`, Amber `#3+`, Crimson Red `实战??`/`实战?`). |
| `ui/EvalBarView.kt` | Animated horizontal Red/Black win-probability bar with score readout. |
| `ui/EvalChartView.kt` | Interactive full-game win-rate polyline chart with clickable blunder/mistake markers. |
| `res/layout/activity_main.xml` | Single-screen dark-theme workbench layout. |

---

## 4. Hard Invariants & Critical Gotchas

1. **JNI Package Lock (`com.zfdang.chess.engine.NativeBridge`)**
   - Never rename the package, class, or native method signatures in `NativeBridge.java`. The prebuilt `.so` libraries export `Java_com_zfdang_chess_engine_NativeBridge_*`.
   - The callback object passed to `NativeBridge.create(callback)` is looked up dynamically by JNI for `void onLine(String)`. Keep `onLine(line: String)` un-obfuscated if ProGuard/R8 is ever enabled.
2. **Strict FEN Validation Before UCI `position fen`**
   - Upstream C++ Pikafish can `abort()` the `:pikafish` process on malformed FENs (e.g., missing king, illegal king count, invalid rank width). Always validate user/imported FENs with `XiangqiRules.parseFenStrict()` before loading into `GameSession` or sending to Pikafish.
3. **Coordinate Conventions (Verify Carefully When Touching Rules/UI!)**
   - Internal `board[row][col]`: `row = 0` is **Black's back rank (top)**, `row = 9` is **Red's back rank (bottom)**; `col = 0..8` runs left-to-right (Red files `九..一`, Black files `1..9`).
   - Tiantian `movelist` 4-char chunks (`fc, fr, tc, tr`): matches internal `col 0..8`, `row 0..9` (`row 0` = top/Black).
   - UCI / ICCS (`[a-i][0-9][a-i][0-9]`): `col 0..8 -> 'a'..'i'`, **`iccsRank = 9 - row`** (`row 9` = `'0'`, `row 0` = `'9'`).
   - All engine evaluations stored on `MoveNode` (`evalCpRed`, `evalMateRed`) and `PvLine` are normalized to **Red's perspective** (`+` = Red better, `-` = Black better). UCI `info score` arrives from side-to-move perspective and is sign-flipped by `PikafishController`.
4. **UCI State Machine Serialization (`PikafishController.kt`)**
   - All mutable UCI state (`isSearching`, `stopSent`, `ignoreNextBestMove`, `batchRunningFlag`, `batchQueue`, `optionsDirty`, etc.) MUST only be mutated on `ctrlHandler`.
   - Never send `position` or `go` while `isSearching == true`; always send `stop` and wait for `bestmove`.
   - When aborting an active search (in `cancelBatchScan()`, `stopSearch()`, or pausing engine), set `ignoreNextBestMove = true` so the aborted search's `bestmove` never triggers a phantom AI sparring move.
   - During batch scans, `MultiPV` is temporarily forced to `1` and restored to `settings.multiPv` once the scan finishes or is cancelled.
5. **Non-Root Android Constraint**
   - Tiantian Xiangqi (`com.tencent.qqgame.xq`) stores its private databases under `/data/user/0/com.tencent.qqgame.xq/` (inaccessible to non-root ADB/Shizuku). Do not waste time reverting to `/sdcard/Android/data/` scraping—that directory only holds logs and ad caches.
6. **Privacy & Git Hygiene**
   - Never commit `samples/`, `local.properties`, QQ UINs, `openid`, or OAuth session secrets.
   - Keep `app/src/main/assets/pikafish/{Copying.txt,NNUE-License.md,UPSTREAM.md}` alongside the GPLv3 Pikafish binaries and NNUE network.
7. **User UX Preferences**
   - Keep the app **high-freedom** (user can branch at any move, tune UCI params, filter/sort diagnostics, and test ideas against AI sparring).
   - Communicate and author UI copy in concise, natural Chinese.
