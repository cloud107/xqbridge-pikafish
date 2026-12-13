# HANDOFF.md — Session Handoff (2026-12-14)

> Read [AGENT.md](./AGENT.md) first for architecture, build commands, and hard invariants. This file captures the exact current state as of `2026-12-14 02:26 +08:00` so the next agent can pick up immediately with zero lost context.

---

## 1. Current Status Summary

The project has evolved from a simple PGN bridge into a **complete v2.0.0 All-in-One Android Pikafish Review Workbench (`com.local.xqbridge`)**, compiled and installed on the user's connected Xiaomi 14 (`23127PN0CC`, Snapdragon 8 Gen 3 `houji`, non-root).

### Completed & Verified on Real Device
- **Tiantian Xiangqi One-Tap Import**:
  - Intercepting `分享 -> QQ -> 皮卡鱼复盘（一键导谱）` (`mqqapi://share/to_fri`) verified end-to-end on device.
  - Official QQ OAuth2 (`client_id=100880170`) completed by user; credentials are persisted on-device in `/data/data/com.local.xqbridge/shared_prefs/xqbridge_auth.xml` (preserved across `adb install -r`).
  - WebSocket JCE/TEA/Zlib fetch (`wss://wxlogin.qqchess.qq.com:443`, `cmd=85001` + `cmd=85054`) verified on real 29-round game (`哈哈哈 vs Memory`, cached on device at `cache/last_qipu_data.json`).
  - Standalone Python verifier `scripts/xq_to_pgn.py --self-test` passes.
- **Bundled Native Pikafish 2026-09-06 Engine**:
  - `libpikafish_dotprod.so` (`armv8.2-dotprod`) auto-selected on Snapdragon 8 Gen 3; 48.4 MiB `pikafish-2026-09-06.nnue` extracted cleanly to `files/pikafish/2026-09-06/pikafish.nnue`.
  - Runs in isolated `:pikafish` service process (`com.local.xqbridge:pikafish`), verified crash-free via `adb logcat`.
- **Interactive Workbench (Verified Live via `uiautomator dump`)**:
  - Interactive 9×10 board (`XiangqiBoardView`), live win-rate bar (`EvalBarView`), clickable 1–5 MultiPV candidate lines, multi-color board arrows (Green `#1`, Blue `#2`, Amber `#3+`), unlimited variation branching + `支线·回主线`, AI sparring (`陪练:关 / AI黑 / AI红`), FEN/PGN import/export, and UCI parameter tuning (`MultiPV`, `Threads`, `Hash`, `MaxDepth`, `ArrowMode`, `Clear Hash`).
  - User already tested UCI settings on device (`shared_prefs/pikafish_settings.xml`: `threads=6`, `hashMb=128`, `multiPv=3`, `maxDepth=16`, `arrowMode=2`).
- **Full-Game Blunder / Mistake Scanner (`查漏招`) — Just Built & Installed**:
  - Implemented `BlunderAnalyzer.kt`, `EvalChartView.kt`, `PikafishController.startBatchScan()` / `cancelBatchScan()`, red `实战??`/`实战?` comparison arrow in `XiangqiBoardView.kt`, inline scan progress strip + `试走/改走 最佳招` pill in `activity_main.xml`, and interactive diagnostic report dialog in `MainActivity.kt`.
  - `./gradlew assembleDebug --no-daemon` succeeded cleanly (`BUILD SUCCESSFUL in 14s`).
  - `adb install -r` succeeded (`Success`), cold start + `:pikafish` process verified crash-free via `adb logcat`.
  - **Pending live user test**: The phone screen locked right before automated UI interaction, so the user has not yet tapped `查漏招` on their 29-round game.

---

## 2. Most Recent User Context & Immediate Next Feature

Right before requesting `AGENT.md`, `HANDOFF.md`, and GitHub upload, the user raised a key UX/learning question:

> **User**: *"有一个问题,就是有的时候软件告诉我我这里走了一个漏招,应该走另外一个地方,但是我看不懂为什么,怎么办"*

We explained two tips using the current app (tapping `#1` repeatedly to walk out the refutation, and using `陪练` to test counter-ideas against Pikafish), and proposed building a **100% offline "为什么是漏招？" Plain-Chinese Tactical Explainer + Animated Playback** directly into the app:

### Proposed Design for Next Feature (If User Wants to Proceed)
1. **Dual-Line Tactical Diff (`TacticalExplainer.kt`, pure offline)**
   - At any blunder/mistake node (`parent -> blunderNode`), inspect the 4–6 ply PV continuation after:
     - **Actual Line (惩罚线)**: `blunderNode` + opponent's best refutation PV (4–6 plies)
     - **Best Line (正招线)**: `parent` + engine's best move PV (4–6 plies)
   - Compare board states & move events across both lines using `XiangqiRules` to generate concise, concrete Chinese explanations:
     - **Checkmate / Missed Mate**: `走完后被对手 N 步连将绝杀` / `漏掉 N 步必杀，改为正招可直接连将获胜`
     - **Material Swing by Piece Type**: Diff piece counts (`车/马/炮/士/相/兵`) at end of both lines (e.g., `实战 3 步后净亏 1 马 1 兵；改走「车二进八」可保住子力并反吃黑炮`)
     - **Tactical Motifs Detected on Refutation Line**: Checks (`将军`), captures of undefended pieces (`白吃无根子`), royal fork / discovered check (`抽将得子`), or pure positional loss (`双方子力相等，但实战导致大子受阻/失先手`).
2. **One-Tap Animated Playback on Board (`MainActivity.kt`)**
   - Add two compact buttons when inspecting a blunder (and inside each blunder card in the report dialog):
     - **`▶ 看怎么亏的` (Refutation Playback)**: Plays the blunder move, then steps through opponent's punishment PV on the board (~900ms/ply) with live caption per step (e.g., `第2步：黑方 炮5进4（将军！）`).
     - **`▶ 看正招好处` (Best-Line Playback)**: Plays the recommended move + continuation PV on the board.
   - Any tap on the board or `暂停` immediately stops playback right at that branch node so the user can freely test *"那我走这步挡住不行吗？"* against AI sparring!
3. **(Optional) Pluggable LLM Coach**
   - Optionally allow an OpenAI/Gemini-compatible API endpoint + key in settings to send FEN + actual move + best move + dual PVs for natural-language grandmaster commentary, keeping 100% offline rule-based explanation as the default.

---

## 3. Suggested Backlog (Priority Order)

1. **[P0] Verify `查漏招` with user on real games & tune thresholds** in `BlunderAnalyzer.kt` if any move feels over- or under-flagged.
2. **[P1] Build offline "为什么臭？" Tactical Explainer + Refutation/Best-Line Animated Playback** (see Section 2 above).
3. **[P2] Add JVM unit tests (`app/src/test/`)** covering `XiangqiRules` (check/flying general/Chinese notation/FEN validation), `BlunderAnalyzer` (blunder/missed-mate/horizon-mate filtering), `TeaCipher`, `JceCodec`, and `ShareUriParser`.
4. **[P3] Local Game History & Polish**:
   - Save multiple imported Tiantian games in a local history list (instead of overwriting `cache/last_qipu_data.json`).
   - Add subtle piece-move / capture / check sound effects (toggleable).
   - Optional opening book (`.bin` / Polyglot or BH book) and board theme customization.

---

## 4. Local-Only Files (Present on This Host, Gitignored)

Do **not** commit these files to Git:
- `./local.properties` — contains `sdk.dir=/Users/cloud/Library/Android/sdk`.
- `./samples/` — contains local debug captures (`last_share_dump.json`, `last_qipu_data.json`, `80596147921.pgn`, `last_http_probe.txt`) with real QQ UINs/OpenID; useful locally for offline testing of `scripts/xq_to_pgn.py` and parsers.
- `./app/build/`, `./.gradle/`, `./.kotlin/` — Gradle/Kotlin build artifacts.

---

## 5. Quick Start Checklist for the Next Agent

1. Read `AGENT.md` (especially Section 4: Hard Invariants).
2. Check `git status` and `git log -n 5` to confirm clean working tree.
3. Confirm connected device with `adb devices` before installing (`adb install -r` only — never uninstall, to preserve user's QQ login in `xqbridge_auth.xml`).
4. Ask the user (or check their latest prompt) whether to start on the **offline "为什么臭？" explanation + animated playback** feature or test/tune `查漏招` first.
