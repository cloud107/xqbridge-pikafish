package com.local.xqbridge.engine

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.local.xqbridge.chess.ChessMove
import com.local.xqbridge.chess.XiangqiRules
import java.io.File
import java.util.Locale
import kotlin.math.exp

data class EngineSettings(
    val enabled: Boolean = true,
    val multiPv: Int = 3,
    val threads: Int = 4,
    val hashMb: Int = 128,
    val maxDepth: Int = 0, // 0 = infinite
    val arrowMode: Int = 2, // 2 = Multi-arrow, 1 = Best only, 0 = Off
    val aiPlaySide: Int = 0 // 0 = Off (free analysis), 1 = AI plays Red, 2 = AI plays Black
) {
    companion object {
        private const val PREFS = "pikafish_settings"

        fun load(ctx: Context): EngineSettings {
            val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val defaultThreads = (Runtime.getRuntime().availableProcessors() - 2).coerceIn(2, 6)
            return EngineSettings(
                enabled = sp.getBoolean("enabled", true),
                multiPv = sp.getInt("multiPv", 3).coerceIn(1, 5),
                threads = sp.getInt("threads", defaultThreads).coerceIn(1, 8),
                hashMb = sp.getInt("hashMb", 128).coerceIn(16, 512),
                maxDepth = sp.getInt("maxDepth", 0).coerceIn(0, 60),
                arrowMode = sp.getInt("arrowMode", 2).coerceIn(0, 2),
                aiPlaySide = sp.getInt("aiPlaySide", 0).coerceIn(0, 2)
            )
        }

        fun save(ctx: Context, s: EngineSettings) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean("enabled", s.enabled)
                .putInt("multiPv", s.multiPv)
                .putInt("threads", s.threads)
                .putInt("hashMb", s.hashMb)
                .putInt("maxDepth", s.maxDepth)
                .putInt("arrowMode", s.arrowMode)
                .putInt("aiPlaySide", s.aiPlaySide)
                .apply()
        }
    }
}

data class PvLine(
    val rank: Int,
    val depth: Int,
    val cpRed: Int?,
    val mateRed: Int?,
    val firstMove: ChessMove?,
    val secondMove: ChessMove?,
    val movesIccs: List<String>,
    val movesChinese: String
) {
    fun scoreText(): String {
        mateRed?.let { m ->
            return if (m > 0) "红杀M$m" else "黑杀M${-m}"
        }
        val cp = cpRed ?: 0
        return String.format(Locale.US, "%+.2f", cp / 100.0)
    }

    /** Returns Red win probability in [0.04, 0.96] for eval bar rendering. */
    fun redWinFraction(): Float {
        mateRed?.let { m -> return if (m > 0) 0.98f else 0.02f }
        val cp = (cpRed ?: 0).toDouble()
        val p = 1.0 / (1.0 + exp(-cp / 260.0))
        return p.toFloat().coerceIn(0.04f, 0.96f)
    }
}

data class EngineSnapshot(
    val statusText: String,
    val isReady: Boolean,
    val isSearching: Boolean,
    val variant: String,
    val depth: Int,
    val npsKilo: Long,
    val nodesId: Int,
    val pvLines: List<PvLine>,
    val completedBestMove: ChessMove? = null
) {
    fun topLineFor(nodeId: Int): PvLine? {
        if (nodesId != nodeId || nodesId == -1) return null
        return pvLines.firstOrNull { it.rank == 1 && it.firstMove != null }
    }
}

/**
 * Thread-safe, race-free UCI state machine driving `PikafishEngineService`.
 * Guarantees `stop` -> `bestmove` synchronization before switching positions.
 */
class PikafishController(
    private val context: Context,
    private val onSnapshot: (EngineSnapshot) -> Unit
) {
    companion object {
        private const val TAG = "PikafishCtrl"
    }

    data class SearchJob(
        val nodeId: Int,
        val rootFen: String,
        val movesIccs: List<String>,
        val currentBoard: Array<IntArray>,
        val sideToMove: Int,
        val forceAiMoveTimeMs: Int = 0
    )

    data class BatchPosition(
        val nodeId: Int,
        val ply: Int,
        val rootFen: String,
        val movesIccs: List<String>,
        val currentBoard: Array<IntArray>,
        val sideToMove: Int
    )

    data class BatchEval(
        val nodeId: Int,
        val ply: Int,
        val depth: Int,
        val cpRed: Int?,
        val mateRed: Int?,
        val bestMove: ChessMove?,
        val bestMoveChinese: String,
        val isTerminalLoss: Boolean
    )

    private val ctrlThread = HandlerThread("PikafishCtrlThread").apply { start() }
    private val ctrlHandler = Handler(ctrlThread.looper)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var service: IPikafishService? = null
    private var sessionId: Long = 0L
    private var bound = false
    private var destroyed = false

    private var uciReady = false
    private var evalFileConfigured = false
    private var isSearching = false
    private var stopSent = false
    private var optionsDirty = true
    private var clearHashRequested = false
    private var loadedVariant = "初始化中..."

    private var settings = EngineSettings.load(context)
    private var activeJob: SearchJob? = null
    private var pendingJob: SearchJob? = null

    // Batch blunder-scan state (mutated exclusively on ctrlHandler)
    @Volatile
    private var batchRunningFlag = false
    private var batchQueue = ArrayDeque<BatchPosition>()
    private var activeBatchPos: BatchPosition? = null
    private var batchTotal = 0
    private var batchDone = 0
    private var batchMoveTimeMs = 240
    private var batchMultiPvForcedOne = false
    private var ignoreNextBestMove = false
    private var batchOnProgress: ((Int, Int, BatchEval) -> Unit)? = null
    private var batchOnComplete: ((Boolean) -> Unit)? = null

    private val currentPvs = LinkedHashMap<Int, PvLine>()
    private var latestDepth = 0
    private var latestNpsKilo = 0L
    private var lastUiEmitMs = 0L

    private val engineCallback = object : IPikafishCallback.Stub() {
        override fun onLine(line: String?) {
            if (line == null) return
            ctrlHandler.post { handleEngineLine(line) }
        }

        override fun onFinished(error: String?) {
            ctrlHandler.post {
                Log.w(TAG, "Engine session finished: $error")
                uciReady = false
                evalFileConfigured = false
                isSearching = false
                stopSent = false
                abortBatchInternal()
                emitSnapshot(
                    status = if (error.isNullOrBlank()) "引擎已停止" else "引擎重启中: $error",
                    completedBest = null,
                    force = true
                )
            }
        }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            ctrlHandler.post {
                if (destroyed) return@post
                val svc = IPikafishService.Stub.asInterface(binder)
                service = svc
                try {
                    sessionId = svc.start(engineCallback)
                    loadedVariant = runCatching { svc.loadedVariant }.getOrDefault("armv8")
                    if (sessionId == 0L) {
                        emitSnapshot("引擎启动失败", null, true)
                        return@post
                    }
                    emitSnapshot("正在加载 50MB NNUE 神经网络...", null, true)
                    svc.command(sessionId, "uci")
                } catch (t: Throwable) {
                    Log.e(TAG, "onServiceConnected error", t)
                    emitSnapshot("连接引擎异常: ${t.message}", null, true)
                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            ctrlHandler.post {
                service = null
                sessionId = 0L
                uciReady = false
                evalFileConfigured = false
                isSearching = false
                stopSent = false
                abortBatchInternal()
                if (!destroyed) {
                    emitSnapshot("引擎进程已断开，正在重连...", null, true)
                    bindEngineService()
                }
            }
        }
    }

    fun start() {
        ctrlHandler.post { bindEngineService() }
    }

    private fun bindEngineService() {
        if (destroyed) return
        if (bound) {
            runCatching { context.unbindService(connection) }
            bound = false
        }
        val intent = Intent(context, PikafishEngineService::class.java)
        bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    fun getSettings(): EngineSettings = settings

    fun updateSettings(newSettings: EngineSettings, clearHash: Boolean = false) {
        EngineSettings.save(context, newSettings)
        ctrlHandler.post {
            settings = newSettings
            optionsDirty = true
            if (clearHash) clearHashRequested = true

            if (batchRunningFlag) {
                // Keep batch scan running cleanly; new Threads/Hash will take effect on next ply
                return@post
            }

            if (!settings.enabled) {
                if (isSearching && !stopSent) {
                    ignoreNextBestMove = true
                    sendRaw("stop")
                    stopSent = true
                }
                emitSnapshot("引擎已暂停", null, true)
            } else {
                // Re-trigger analysis on active/pending position with updated MultiPV/Threads/Hash
                if (pendingJob == null && activeJob != null) {
                    pendingJob = activeJob
                }
                pumpStateMachine()
            }
        }
    }

    fun isBatchScanning(): Boolean = batchRunningFlag

    fun startBatchScan(
        positions: List<BatchPosition>,
        moveTimeMs: Int,
        onProgress: (done: Int, total: Int, eval: BatchEval) -> Unit,
        onComplete: (cancelled: Boolean) -> Unit
    ) {
        ctrlHandler.post {
            if (destroyed) return@post
            if (positions.isEmpty()) {
                mainHandler.post { if (!destroyed) onComplete(false) }
                return@post
            }
            // Cancel any previous batch cleanly
            if (batchRunningFlag) {
                val prevCb = batchOnComplete
                batchQueue.clear()
                activeBatchPos = null
                mainHandler.post { if (!destroyed) prevCb?.invoke(true) }
            }
            batchRunningFlag = true
            batchQueue = ArrayDeque(positions)
            activeBatchPos = null
            batchTotal = positions.size
            batchDone = 0
            batchMoveTimeMs = moveTimeMs.coerceIn(60, 3000)
            batchOnProgress = onProgress
            batchOnComplete = onComplete
            pendingJob = null

            if (isSearching && !stopSent) {
                ignoreNextBestMove = true
                sendRaw("stop")
                stopSent = true
            }
            pumpStateMachine()
        }
    }

    fun cancelBatchScan() {
        ctrlHandler.post {
            if (!batchRunningFlag) return@post
            val cb = batchOnComplete
            batchRunningFlag = false
            batchQueue.clear()
            activeBatchPos = null
            batchOnProgress = null
            batchOnComplete = null
            if (batchMultiPvForcedOne) {
                optionsDirty = true
                batchMultiPvForcedOne = false
            }
            if (isSearching && !stopSent) {
                ignoreNextBestMove = true
                sendRaw("stop")
                stopSent = true
            }
            mainHandler.post { if (!destroyed) cb?.invoke(true) }
            pumpStateMachine()
        }
    }

    private fun abortBatchInternal() {
        if (!batchRunningFlag) return
        val cb = batchOnComplete
        batchRunningFlag = false
        batchQueue.clear()
        activeBatchPos = null
        batchOnProgress = null
        batchOnComplete = null
        batchMultiPvForcedOne = false
        optionsDirty = true
        mainHandler.post { if (!destroyed) cb?.invoke(true) }
    }

    fun requestAnalysis(job: SearchJob) {
        ctrlHandler.post {
            pendingJob = job
            if (!batchRunningFlag) {
                pumpStateMachine()
            }
        }
    }

    fun stopSearch() {
        ctrlHandler.post {
            pendingJob = null
            if (isSearching && !stopSent) {
                ignoreNextBestMove = true
                sendRaw("stop")
                stopSent = true
            }
        }
    }

    fun destroy() {
        ctrlHandler.post {
            destroyed = true
            runCatching {
                service?.shutdown(sessionId)
            }
            if (bound) {
                runCatching { context.unbindService(connection) }
                bound = false
            }
            ctrlThread.quitSafely()
        }
    }

    private fun sendRaw(cmd: String) {
        val svc = service ?: return
        if (sessionId == 0L) return
        try {
            svc.command(sessionId, cmd)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed sending '$cmd'", t)
        }
    }

    private fun handleEngineLine(line: String) {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return

        if (trimmed == "uciok") {
            loadedVariant = runCatching { service?.loadedVariant ?: "armv8" }.getOrDefault("armv8")
            applyUciOptions()
            sendRaw("isready")
            return
        }

        if (trimmed == "readyok") {
            if (!uciReady) {
                uciReady = true
                emitSnapshot("皮卡鱼就绪 ($loadedVariant)", null, true)
            }
            pumpStateMachine()
            return
        }

        if (trimmed.startsWith("info ") && trimmed.contains(" pv ")) {
            val bPos = activeBatchPos
            if (bPos != null) {
                if (!stopSent && batchRunningFlag) {
                    parseBatchInfoLine(trimmed, bPos)
                }
                return
            }
            // Ignore stale info lines if we already requested stop for a new move
            if (stopSent && (pendingJob != null || batchRunningFlag || ignoreNextBestMove)) return
            parseInfoLine(trimmed)
            return
        }

        if (trimmed.startsWith("bestmove ")) {
            val wasStopSent = stopSent
            val wasIgnored = ignoreNextBestMove
            ignoreNextBestMove = false
            isSearching = false
            stopSent = false

            val bPos = activeBatchPos
            if (bPos != null) {
                activeBatchPos = null
                if (batchRunningFlag && !wasStopSent && !wasIgnored) {
                    val pv1 = currentPvs[1]
                    val parts = trimmed.split(Regex("\\s+"))
                    val fallbackBest = if (parts.size >= 2) XiangqiRules.parseIccs(parts[1]) else null
                    val bestMv = pv1?.firstMove ?: fallbackBest
                    val bestCn = if (bestMv != null) {
                        XiangqiRules.moveToChinese(bPos.currentBoard, bestMv)
                    } else ""
                    val eval = BatchEval(
                        nodeId = bPos.nodeId,
                        ply = bPos.ply,
                        depth = pv1?.depth ?: latestDepth,
                        cpRed = pv1?.cpRed,
                        mateRed = pv1?.mateRed,
                        bestMove = bestMv,
                        bestMoveChinese = bestCn,
                        isTerminalLoss = false
                    )
                    batchDone++
                    val doneSnapshot = batchDone
                    val totalSnapshot = batchTotal
                    val progCb = batchOnProgress
                    mainHandler.post {
                        if (!destroyed) progCb?.invoke(doneSnapshot, totalSnapshot, eval)
                    }
                }
                pumpStateMachine()
                return
            }

            if (batchRunningFlag || wasIgnored) {
                pumpStateMachine()
                return
            }

            val wasStoppingForNext = wasStopSent && pendingJob != null
            var bestMv: ChessMove? = null
            if (!wasStoppingForNext) {
                val parts = trimmed.split(Regex("\\s+"))
                if (parts.size >= 2) {
                    bestMv = XiangqiRules.parseIccs(parts[1])
                }
                emitSnapshot("搜索完成 · 深度 $latestDepth", bestMv, true)
            }
            pumpStateMachine()
        }
    }

    private fun applyUciOptions() {
        if (!evalFileConfigured) {
            val nnueFile = File(context.filesDir, "pikafish/2026-09-06/pikafish.nnue")
            sendRaw("setoption name EvalFile value ${nnueFile.absolutePath}")
            evalFileConfigured = true
        }
        sendRaw("setoption name Threads value ${settings.threads}")
        sendRaw("setoption name Hash value ${settings.hashMb}")
        sendRaw("setoption name MultiPV value ${settings.multiPv}")
        batchMultiPvForcedOne = false
        if (clearHashRequested) {
            sendRaw("setoption name Clear Hash")
            clearHashRequested = false
        }
        optionsDirty = false
    }

    private fun pumpStateMachine() {
        if (destroyed || !uciReady) return

        // Batch blunder-scan takes priority over interactive analysis
        if (batchRunningFlag) {
            if (isSearching) {
                if (activeBatchPos == null && !stopSent) {
                    ignoreNextBestMove = true
                    sendRaw("stop")
                    stopSent = true
                }
                return
            }
            while (batchQueue.isNotEmpty()) {
                val pos = batchQueue.removeFirst()
                val legal = XiangqiRules.generateLegalMoves(pos.currentBoard, pos.sideToMove)
                if (legal.isEmpty()) {
                    batchDone++
                    val eval = BatchEval(
                        nodeId = pos.nodeId,
                        ply = pos.ply,
                        depth = 0,
                        cpRed = null,
                        mateRed = null,
                        bestMove = null,
                        bestMoveChinese = "",
                        isTerminalLoss = true
                    )
                    val d = batchDone
                    val t = batchTotal
                    val progCb = batchOnProgress
                    mainHandler.post { if (!destroyed) progCb?.invoke(d, t, eval) }
                    continue
                }

                if (optionsDirty) {
                    applyUciOptions()
                }
                if (!batchMultiPvForcedOne) {
                    sendRaw("setoption name MultiPV value 1")
                    batchMultiPvForcedOne = true
                }

                activeBatchPos = pos
                activeJob = null
                currentPvs.clear()
                latestDepth = 0
                val posCmd = buildPositionCmd(pos.rootFen, pos.movesIccs)
                sendRaw(posCmd)
                isSearching = true
                stopSent = false
                sendRaw("go movetime $batchMoveTimeMs")
                return
            }

            // Batch queue fully completed!
            val compCb = batchOnComplete
            batchRunningFlag = false
            activeBatchPos = null
            batchOnProgress = null
            batchOnComplete = null
            if (batchMultiPvForcedOne) {
                sendRaw("setoption name MultiPV value ${settings.multiPv}")
                batchMultiPvForcedOne = false
            }
            optionsDirty = true
            mainHandler.post { if (!destroyed) compCb?.invoke(false) }
            // Fall through to pump any pending interactive job
        }

        if (!settings.enabled && pendingJob?.forceAiMoveTimeMs == 0) {
            if (isSearching && !stopSent) {
                sendRaw("stop")
                stopSent = true
            }
            return
        }

        if (isSearching) {
            if (pendingJob != null && !stopSent) {
                sendRaw("stop")
                stopSent = true
            }
            return
        }

        val next = pendingJob ?: return
        pendingJob = null

        // Check if current position has zero legal moves (already checkmated/stalemated)
        val legal = XiangqiRules.generateLegalMoves(next.currentBoard, next.sideToMove)
        if (legal.isEmpty()) {
            activeJob = next
            currentPvs.clear()
            val winnerText = if (next.sideToMove == XiangqiRules.SIDE_RED) "黑胜 (红方绝杀/困毙)" else "红胜 (黑方绝杀/困毙)"
            emitSnapshot(winnerText, null, true)
            return
        }

        if (optionsDirty || batchMultiPvForcedOne) {
            batchMultiPvForcedOne = false
            applyUciOptions()
        }

        activeJob = next
        currentPvs.clear()
        latestDepth = 0
        latestNpsKilo = 0L
        emitSnapshot("分析中 ($loadedVariant)...", null, true)

        sendRaw(buildPositionCmd(next.rootFen, next.movesIccs))

        val goCmd = when {
            next.forceAiMoveTimeMs > 0 -> "go movetime ${next.forceAiMoveTimeMs}"
            settings.maxDepth > 0 -> "go depth ${settings.maxDepth}"
            else -> "go infinite"
        }
        isSearching = true
        stopSent = false
        sendRaw(goCmd)
    }

    private fun buildPositionCmd(rootFen: String, movesIccs: List<String>): String = buildString {
        if (rootFen == XiangqiRules.START_FEN) {
            append("position startpos")
        } else {
            append("position fen ")
            append(rootFen)
        }
        if (movesIccs.isNotEmpty()) {
            append(" moves ")
            append(movesIccs.joinToString(" "))
        }
    }

    private fun parseBatchInfoLine(line: String, pos: BatchPosition) {
        val tokens = line.split(Regex("\\s+"))
        var depth = 0
        var multiPv = 1
        var cpStm: Int? = null
        var mateStm: Int? = null
        var isBound = false
        var pvStartIdx = -1

        var i = 1
        while (i < tokens.size) {
            when (tokens[i]) {
                "depth" -> depth = tokens.getOrNull(++i)?.toIntOrNull() ?: 0
                "multipv" -> multiPv = tokens.getOrNull(++i)?.toIntOrNull() ?: 1
                "score" -> {
                    val kind = tokens.getOrNull(++i)
                    val rawVal = tokens.getOrNull(++i)?.toIntOrNull()
                    if (kind == "cp" && rawVal != null) cpStm = rawVal
                    else if (kind == "mate" && rawVal != null) mateStm = rawVal
                }
                "upperbound", "lowerbound" -> isBound = true
                "pv" -> {
                    pvStartIdx = i + 1
                    break
                }
            }
            i++
        }
        if (multiPv != 1 || pvStartIdx == -1 || pvStartIdx >= tokens.size) return
        // Prefer exact scores over aspiration bounds once we already have a PV
        if (isBound && currentPvs[1] != null) return

        val sign = if (pos.sideToMove == XiangqiRules.SIDE_RED) 1 else -1
        val cpRed = cpStm?.times(sign)
        val mateRed = mateStm?.times(sign)
        val firstMove = XiangqiRules.parseIccs(tokens[pvStartIdx])
        if (depth > latestDepth) latestDepth = depth

        currentPvs[1] = PvLine(
            rank = 1,
            depth = depth,
            cpRed = cpRed,
            mateRed = mateRed,
            firstMove = firstMove,
            secondMove = null,
            movesIccs = listOf(tokens[pvStartIdx]),
            movesChinese = ""
        )
    }

    private fun parseInfoLine(line: String) {
        val job = activeJob ?: return
        val tokens = line.split(Regex("\\s+"))
        var depth = 0
        var multiPv = 1
        var cpStm: Int? = null
        var mateStm: Int? = null
        var nps = 0L
        var pvStartIdx = -1

        var i = 1
        while (i < tokens.size) {
            when (tokens[i]) {
                "depth" -> depth = tokens.getOrNull(++i)?.toIntOrNull() ?: 0
                "multipv" -> multiPv = tokens.getOrNull(++i)?.toIntOrNull() ?: 1
                "nps" -> nps = tokens.getOrNull(++i)?.toLongOrNull() ?: 0L
                "score" -> {
                    val kind = tokens.getOrNull(++i)
                    val rawVal = tokens.getOrNull(++i)?.toIntOrNull()
                    if (kind == "cp" && rawVal != null) cpStm = rawVal
                    else if (kind == "mate" && rawVal != null) mateStm = rawVal
                }
                "upperbound", "lowerbound" -> {
                    // Ignore bound lines if desired, or still allow if depth is early
                }
                "pv" -> {
                    pvStartIdx = i + 1
                    break
                }
            }
            i++
        }

        if (pvStartIdx == -1 || pvStartIdx >= tokens.size) return
        if (multiPv > settings.multiPv) return

        val pvMoves = tokens.subList(pvStartIdx, tokens.size)
        val sign = if (job.sideToMove == XiangqiRules.SIDE_RED) 1 else -1
        val cpRed = cpStm?.times(sign)
        val mateRed = mateStm?.times(sign)

        val firstMove = pvMoves.getOrNull(0)?.let { XiangqiRules.parseIccs(it) }
        val secondMove = pvMoves.getOrNull(1)?.let { XiangqiRules.parseIccs(it) }
        val cnSeq = XiangqiRules.formatPvToChinese(job.currentBoard, pvMoves, maxPlies = 8)

        if (depth > latestDepth) latestDepth = depth
        if (nps > 0) latestNpsKilo = nps / 1000L

        currentPvs[multiPv] = PvLine(
            rank = multiPv,
            depth = depth,
            cpRed = cpRed,
            mateRed = mateRed,
            firstMove = firstMove,
            secondMove = secondMove,
            movesIccs = pvMoves,
            movesChinese = cnSeq
        )

        val now = System.currentTimeMillis()
        if (now - lastUiEmitMs >= 90L || multiPv == settings.multiPv) {
            emitSnapshot("深度 $latestDepth · ${latestNpsKilo}kN/s", null, false)
        }
    }

    private fun emitSnapshot(status: String, completedBest: ChessMove?, force: Boolean) {
        lastUiEmitMs = System.currentTimeMillis()
        val sortedPvs = currentPvs.entries
            .filter { it.key <= settings.multiPv }
            .sortedBy { it.key }
            .map { it.value }
        val snap = EngineSnapshot(
            statusText = status,
            isReady = uciReady,
            isSearching = isSearching,
            variant = loadedVariant,
            depth = latestDepth,
            npsKilo = latestNpsKilo,
            nodesId = activeJob?.nodeId ?: -1,
            pvLines = sortedPvs,
            completedBestMove = completedBest
        )
        mainHandler.post {
            if (!destroyed) onSnapshot(snap)
        }
    }
}
