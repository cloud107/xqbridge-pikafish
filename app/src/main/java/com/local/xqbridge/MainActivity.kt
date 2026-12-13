package com.local.xqbridge

import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.local.xqbridge.chess.BlunderAnalyzer
import com.local.xqbridge.chess.GameReviewReport
import com.local.xqbridge.chess.GameSession
import com.local.xqbridge.chess.MoveGrade
import com.local.xqbridge.chess.MoveNode
import com.local.xqbridge.chess.MoveReview
import com.local.xqbridge.chess.XiangqiRules
import com.local.xqbridge.engine.EngineSettings
import com.local.xqbridge.engine.EngineSnapshot
import com.local.xqbridge.engine.PikafishController
import com.local.xqbridge.engine.PvLine
import com.local.xqbridge.ui.EngineArrow
import com.local.xqbridge.ui.EvalBarView
import com.local.xqbridge.ui.EvalChartView
import com.local.xqbridge.ui.XiangqiBoardView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "XQBridge"
        const val EXTRA_FROM_TILE = "extra_from_tile"
        private const val CACHE_SHARE_DUMP = "last_share_dump.json"
        private const val CACHE_QIPU_JSON = "last_qipu_data.json"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val game = GameSession()
    private lateinit var engine: PikafishController

    private lateinit var tvGameHeader: TextView
    private lateinit var tvSubStatus: TextView
    private lateinit var btnBlunderScan: MaterialButton
    private lateinit var evalBar: EvalBarView
    private lateinit var tvEngineInfo: TextView
    private lateinit var btnToggleEngine: MaterialButton
    private lateinit var scanProgressContainer: LinearLayout
    private lateinit var tvScanProgress: TextView
    private lateinit var progressScan: ProgressBar
    private lateinit var btnCancelScan: MaterialButton
    private lateinit var pvViews: List<TextView>
    private lateinit var boardView: XiangqiBoardView
    private lateinit var btnBackMainline: TextView
    private lateinit var btnPlayBestInstead: TextView
    private lateinit var scrollMoves: HorizontalScrollView
    private lateinit var moveStripLayout: LinearLayout
    private lateinit var btnAiSpar: MaterialButton

    private var lastCaptured: CapturedShare? = null
    private var pendingCapture: CapturedShare? = null
    private var latestPvLines: List<PvLine> = emptyList()
    private var latestReport: GameReviewReport? = null
    private var reviewSideFilter: Int = 0 // 0=全部, 1=仅红方, 2=仅黑方
    private var reviewIncludeInacc: Boolean = false
    private var reviewSortBySeverity: Boolean = false
    private var defaultSubStatus: String = "天天象棋「分享→QQ→皮卡鱼复盘」直达 · 点击棋盘任意位置自由拆棋"

    private val qqAuthLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val code = result.data?.getStringExtra(QqAuthActivity.EXTRA_OAUTH_CODE)
            if (!code.isNullOrBlank()) {
                fetchFromServer(oauthCode = code, captured = pendingCapture ?: lastCaptured)
            } else {
                tvSubStatus.text = "QQ 授权未返回 code，请重试"
            }
        } else {
            tvSubStatus.text = "已取消 QQ 授权"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        tvGameHeader = findViewById(R.id.tvGameHeader)
        tvSubStatus = findViewById(R.id.tvSubStatus)
        btnBlunderScan = findViewById(R.id.btnBlunderScan)
        evalBar = findViewById(R.id.evalBar)
        tvEngineInfo = findViewById(R.id.tvEngineInfo)
        btnToggleEngine = findViewById(R.id.btnToggleEngine)
        scanProgressContainer = findViewById(R.id.scanProgressContainer)
        tvScanProgress = findViewById(R.id.tvScanProgress)
        progressScan = findViewById(R.id.progressScan)
        btnCancelScan = findViewById(R.id.btnCancelScan)
        pvViews = listOf(
            findViewById(R.id.tvPv1),
            findViewById(R.id.tvPv2),
            findViewById(R.id.tvPv3),
            findViewById(R.id.tvPv4),
            findViewById(R.id.tvPv5)
        )
        boardView = findViewById(R.id.boardView)
        btnBackMainline = findViewById(R.id.btnBackMainline)
        btnPlayBestInstead = findViewById(R.id.btnPlayBestInstead)
        scrollMoves = findViewById(R.id.scrollMoves)
        moveStripLayout = findViewById(R.id.moveStripLayout)
        btnAiSpar = findViewById(R.id.btnAiSpar)

        engine = PikafishController(applicationContext) { snap ->
            onEngineSnapshot(snap)
        }
        engine.start()

        setupControls()
        restoreCachedGame()
        syncUiAndAnalyze()
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        engine.destroy()
        scope.cancel()
    }

    private fun setupControls() {
        btnBlunderScan.setOnClickListener {
            onBlunderScanClicked()
        }
        btnCancelScan.setOnClickListener {
            engine.cancelBatchScan()
        }
        findViewById<MaterialButton>(R.id.btnMenuTools).setOnClickListener {
            showToolsDialog()
        }
        findViewById<MaterialButton>(R.id.btnEngineConfig).setOnClickListener {
            showEngineSettingsDialog()
        }

        btnToggleEngine.setOnClickListener {
            val cur = engine.getSettings()
            val updated = cur.copy(enabled = !cur.enabled)
            engine.updateSettings(updated)
            updateEngineToggleUi(updated)
            if (!updated.enabled) {
                boardView.setArrows(emptyList())
            } else {
                triggerAnalysis()
            }
        }

        // Tapping any PV line plays its first move right onto the board!
        pvViews.forEachIndexed { index, tv ->
            tv.setOnClickListener {
                val pv = latestPvLines.getOrNull(index) ?: return@setOnClickListener
                val mv = pv.firstMove ?: return@setOnClickListener
                if (game.playMove(mv) != null) {
                    syncUiAndAnalyze()
                }
            }
        }

        boardView.onUserMove = { mv ->
            if (game.playMove(mv) != null) {
                syncUiAndAnalyze()
            }
        }

        btnBackMainline.setOnClickListener {
            if (game.backToMainline()) {
                syncUiAndAnalyze()
            }
        }

        btnPlayBestInstead.setOnClickListener {
            val cur = game.currentNode
            val curRev = cur.review
            val nextMainRev = if (cur.isMainline) cur.children.firstOrNull { it.isMainline }?.review else null
            if (curRev != null && curRev.grade != MoveGrade.NONE && curRev.bestMove != null && cur.parent != null) {
                // Currently viewing the blunder move -> step back to parent and play engine's best move as variation
                disableAiSparIfActive()
                game.jumpToNode(cur.parent)
                game.playMove(curRev.bestMove)
                syncUiAndAnalyze()
            } else if (nextMainRev != null && nextMainRev.grade != MoveGrade.NONE && nextMainRev.bestMove != null) {
                // Currently viewing the position right before the blunder -> directly play best move
                disableAiSparIfActive()
                game.playMove(nextMainRev.bestMove)
                syncUiAndAnalyze()
            }
        }

        findViewById<MaterialButton>(R.id.btnFirst).setOnClickListener {
            disableAiSparIfActive()
            game.stepFirst()
            syncUiAndAnalyze()
        }
        findViewById<MaterialButton>(R.id.btnPrev).setOnClickListener {
            disableAiSparIfActive()
            if (game.stepPrev()) {
                syncUiAndAnalyze()
            }
        }
        findViewById<MaterialButton>(R.id.btnNext).setOnClickListener {
            disableAiSparIfActive()
            if (game.stepNext()) {
                syncUiAndAnalyze()
            }
        }
        findViewById<MaterialButton>(R.id.btnLast).setOnClickListener {
            disableAiSparIfActive()
            game.stepLast()
            syncUiAndAnalyze()
        }
        findViewById<MaterialButton>(R.id.btnFlip).setOnClickListener {
            boardView.isFlipped = !boardView.isFlipped
        }
        btnAiSpar.setOnClickListener {
            val cur = engine.getSettings()
            val nextMode = when (cur.aiPlaySide) {
                0 -> XiangqiRules.SIDE_BLACK
                XiangqiRules.SIDE_BLACK -> XiangqiRules.SIDE_RED
                else -> 0
            }
            val updated = cur.copy(aiPlaySide = nextMode, enabled = true)
            engine.updateSettings(updated)
            updateEngineToggleUi(updated)
            val tip = when (nextMode) {
                XiangqiRules.SIDE_BLACK -> "陪练已开启：皮卡鱼执黑自动应子"
                XiangqiRules.SIDE_RED -> "陪练已开启：皮卡鱼执红自动应子"
                else -> "陪练已关闭：纯自由复盘推演模式"
            }
            Toast.makeText(this, tip, Toast.LENGTH_SHORT).show()
            triggerAnalysis()
        }

        updateEngineToggleUi(engine.getSettings())
    }

    private fun disableAiSparIfActive() {
        val cur = engine.getSettings()
        if (cur.aiPlaySide != 0) {
            val updated = cur.copy(aiPlaySide = 0)
            engine.updateSettings(updated)
            updateEngineToggleUi(updated)
        }
    }

    private fun updateEngineToggleUi(s: EngineSettings) {
        btnToggleEngine.text = if (s.enabled) "分析:开" else "分析:停"
        btnAiSpar.text = when (s.aiPlaySide) {
            XiangqiRules.SIDE_BLACK -> "陪练:AI黑"
            XiangqiRules.SIDE_RED -> "陪练:AI红"
            else -> "陪练:关"
        }
    }

    private fun restoreCachedGame() {
        val dumpFile = File(cacheDir, CACHE_SHARE_DUMP)
        if (dumpFile.exists()) {
            lastCaptured = CapturedShare.fromJsonString(dumpFile.readText())
        }
        val qipuFile = File(cacheDir, CACHE_QIPU_JSON)
        if (qipuFile.exists()) {
            val ok = game.loadFromTiantianJson(
                jsonText = qipuFile.readText(),
                fallbackTitle = lastCaptured?.title.orEmpty(),
                fallbackDesc = lastCaptured?.description.orEmpty()
            )
            if (ok) {
                val rounds = (game.getMainlinePlyCount() + 1) / 2
                defaultSubStatus = "已加载上次对局（共 $rounds 回合）· 点「查漏招」可一键找出双方臭棋"
                tvSubStatus.text = defaultSubStatus
                return
            }
        }
        val pgnFile = PgnExporter.getLatestPgnFile(this)
        if (pgnFile != null && game.loadFromPgn(pgnFile.readText())) {
            defaultSubStatus = "已恢复缓存棋谱 · 点击棋盘任意棋子可自由走支线"
            tvSubStatus.text = defaultSubStatus
            return
        }
        game.resetToStandardStart()
    }

    private fun resetScanState() {
        if (engine.isBatchScanning()) {
            engine.cancelBatchScan()
        }
        latestReport = null
        scanProgressContainer.visibility = View.GONE
        btnBlunderScan.text = "查漏招"
    }

    private fun syncUiAndAnalyze() {
        val node = game.currentNode
        val totalMainPlies = game.getMainlinePlyCount()
        val roundStr = if (node.ply == 0) "开局" else "第 ${(node.ply + 1) / 2} 回合 (${node.ply}/$totalMainPlies 步)"
        tvGameHeader.text = "${game.redName} vs ${game.blackName} · $roundStr"

        boardView.updateState(
            newBoard = node.boardAfter,
            newSideToMove = node.sideToMoveAfter,
            newLastMove = node.move
        )
        latestPvLines = emptyList()

        // If this node already has cached batch-scan eval, show eval bar & comparison arrows immediately
        if (node.hasEvaluation()) {
            val winFrac = BlunderAnalyzer.redWinProb(
                node.evalCpRed, node.evalMateRed, node.isTerminalLoss, node.sideToMoveAfter
            ).toFloat().coerceIn(0.02f, 0.98f)
            val scoreTxt = BlunderAnalyzer.formatScoreRed(
                node.evalCpRed, node.evalMateRed, node.isTerminalLoss, node.sideToMoveAfter
            )
            evalBar.setEvaluation(winFrac, scoreTxt)
        }
        boardView.setArrows(buildComparisonArrows(node, emptyList()))

        // Update review status banner & quick "改走最佳招" pill
        val curRev = node.review
        val nextMainRev = if (node.isMainline) node.children.firstOrNull { it.isMainline }?.review else null
        when {
            curRev != null && curRev.grade != MoveGrade.NONE -> {
                tvSubStatus.text = curRev.summaryBanner(game.redName, game.blackName)
                tvSubStatus.setTextColor(curRev.grade.badgeColor)
                if (curRev.bestMove != null && curRev.bestMoveChinese.isNotBlank()) {
                    btnPlayBestInstead.text = "改走 ${curRev.bestMoveChinese}"
                    btnPlayBestInstead.visibility = View.VISIBLE
                } else {
                    btnPlayBestInstead.visibility = View.GONE
                }
            }
            nextMainRev != null && (nextMainRev.grade == MoveGrade.BLUNDER || nextMainRev.grade == MoveGrade.MISTAKE) -> {
                val sideStr = if (nextMainRev.moverSide == XiangqiRules.SIDE_RED) "红方" else "黑方"
                tvSubStatus.text = "下步实战 $sideStr「${nextMainRev.actualMoveChinese}」为${nextMainRev.reasonTag}(${nextMainRev.grade.symbol}) · 红箭头=实战，绿箭头=应走「${nextMainRev.bestMoveChinese}」"
                tvSubStatus.setTextColor(nextMainRev.grade.badgeColor)
                if (nextMainRev.bestMove != null && nextMainRev.bestMoveChinese.isNotBlank()) {
                    btnPlayBestInstead.text = "试走 ${nextMainRev.bestMoveChinese}"
                    btnPlayBestInstead.visibility = View.VISIBLE
                } else {
                    btnPlayBestInstead.visibility = View.GONE
                }
            }
            else -> {
                tvSubStatus.text = defaultSubStatus
                tvSubStatus.setTextColor(Color.parseColor("#A8A29E"))
                btnPlayBestInstead.visibility = View.GONE
            }
        }

        btnBackMainline.visibility = if (game.isInVariation()) View.VISIBLE else View.GONE
        rebuildMoveStrip()
        triggerAnalysis()
    }

    private fun buildComparisonArrows(node: MoveNode, pvArrows: List<EngineArrow>): List<EngineArrow> {
        val settings = engine.getSettings()
        if (settings.arrowMode == 0) return emptyList()

        val result = ArrayList<EngineArrow>(pvArrows)
        if (!node.isMainline) return result

        val nextMain = node.children.firstOrNull { it.isMainline }
        val nextRev = nextMain?.review
        if (nextRev != null && (nextRev.grade == MoveGrade.BLUNDER || nextRev.grade == MoveGrade.MISTAKE)) {
            // If live PV arrows haven't arrived yet, show cached green best move immediately
            if (result.isEmpty() && nextRev.bestMove != null) {
                result.add(EngineArrow(nextRev.bestMove, 1, nextRev.beforeScoreText, isBlunder = false))
            }
            val topMove = result.firstOrNull { it.rank == 1 }?.move
            if (topMove != nextRev.actualMove) {
                result.add(
                    EngineArrow(
                        move = nextRev.actualMove,
                        rank = -1,
                        label = "实战${nextRev.grade.symbol}",
                        isBlunder = true
                    )
                )
            }
        }
        return result
    }

    private fun rebuildMoveStrip() {
        moveStripLayout.removeAllViews()
        val nodes = game.getActiveLineNodes()
        val curId = game.currentNode.id
        var activePillView: View? = null

        for (n in nodes) {
            val revGrade = n.review?.grade ?: MoveGrade.NONE
            val label = if (n.ply == 0) {
                "开局"
            } else {
                val rNum = (n.ply + 1) / 2
                val isRedMove = (n.ply % 2 == 1) xor (game.rootNode.sideToMoveAfter == XiangqiRules.SIDE_BLACK)
                val prefix = if (isRedMove) "$rNum." else ""
                val branchMark = if (!n.isMainline) "*" else ""
                val gradeMark = revGrade.symbol
                "$prefix${n.moveChinese}$branchMark$gradeMark"
            }

            val isSelected = n.id == curId
            val tv = TextView(this).apply {
                text = label
                textSize = 12f
                setPadding(dp(8), dp(3), dp(8), dp(3))
                gravity = Gravity.CENTER
                val bg = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(
                        when {
                            isSelected -> Color.parseColor("#B91C1C")
                            !n.isMainline -> Color.parseColor("#3F2E1E")
                            revGrade != MoveGrade.NONE -> revGrade.bgTintColor
                            else -> Color.parseColor("#262626")
                        }
                    )
                }
                background = bg
                setTextColor(
                    when {
                        isSelected -> Color.parseColor("#FEF3C7")
                        !n.isMainline -> Color.parseColor("#FCD34D")
                        revGrade != MoveGrade.NONE -> revGrade.badgeColor
                        else -> Color.parseColor("#D6D3D1")
                    }
                )
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = dp(4)
                }
                layoutParams = lp
                setOnClickListener {
                    disableAiSparIfActive()
                    game.jumpToNode(n)
                    syncUiAndAnalyze()
                }
            }
            moveStripLayout.addView(tv)
            if (isSelected) activePillView = tv
        }

        activePillView?.let { target ->
            scrollMoves.post {
                val scrollX = (target.left - scrollMoves.width / 2 + target.width / 2).coerceAtLeast(0)
                scrollMoves.smoothScrollTo(scrollX, 0)
            }
        }
    }

    private fun triggerAnalysis() {
        val node = game.currentNode
        val s = engine.getSettings()
        val isAiTurn = s.aiPlaySide != 0 && s.aiPlaySide == node.sideToMoveAfter

        if (!s.enabled && !isAiTurn) {
            pvViews[0].text = "引擎分析已暂停（点击右上「分析:停」恢复实时拆棋）"
            for (i in 1 until pvViews.size) pvViews[i].visibility = View.GONE
            return
        }

        if (engine.isBatchScanning()) {
            pvViews[0].text = "全盘扫描漏招中，完成后将自动弹出诊断报告并恢复多路拆棋..."
            for (i in 1 until pvViews.size) pvViews[i].visibility = View.GONE
        }

        engine.requestAnalysis(
            PikafishController.SearchJob(
                nodeId = node.id,
                rootFen = game.rootFen,
                movesIccs = game.getMovesIccsToCurrent(),
                currentBoard = XiangqiRules.cloneBoard(node.boardAfter),
                sideToMove = node.sideToMoveAfter,
                forceAiMoveTimeMs = if (isAiTurn) 800 else 0
            )
        )
    }

    private fun onEngineSnapshot(snap: EngineSnapshot) {
        tvEngineInfo.text = snap.statusText

        // Ignore stale snapshots from an older board node
        if (snap.nodesId != -1 && snap.nodesId != game.currentNode.id) return

        val pvs = snap.pvLines
        latestPvLines = pvs
        val settings = engine.getSettings()

        if (pvs.isNotEmpty()) {
            val top = pvs[0]
            if (top.depth >= game.currentNode.evalDepth) {
                game.currentNode.evalCpRed = top.cpRed
                game.currentNode.evalMateRed = top.mateRed
                game.currentNode.evalDepth = top.depth
            }
            evalBar.setEvaluation(top.redWinFraction(), top.scoreText())

            for (i in pvViews.indices) {
                val pv = pvs.getOrNull(i)
                if (pv != null && i < settings.multiPv) {
                    pvViews[i].visibility = View.VISIBLE
                    pvViews[i].text = "#${pv.rank} [${pv.scoreText()}] ${pv.movesChinese}"
                } else {
                    pvViews[i].visibility = View.GONE
                }
            }

            // Update board candidate arrows (preserving red blunder comparison arrow if applicable)
            val pvArrows = when (settings.arrowMode) {
                0 -> emptyList()
                1 -> listOfNotNull(
                    top.firstMove?.let { EngineArrow(it, 1, top.scoreText()) }
                )
                else -> pvs.mapNotNull { pv ->
                    pv.firstMove?.let { mv ->
                        EngineArrow(mv, pv.rank, if (pv.rank == 1) pv.scoreText() else "")
                    }
                }
            }
            boardView.setArrows(buildComparisonArrows(game.currentNode, pvArrows))
        } else if (!snap.isSearching) {
            boardView.setArrows(buildComparisonArrows(game.currentNode, emptyList()))
        }

        // Handle AI sparring auto-reply when search finishes
        if (snap.completedBestMove != null &&
            settings.aiPlaySide != 0 &&
            settings.aiPlaySide == game.currentNode.sideToMoveAfter
        ) {
            if (game.playMove(snap.completedBestMove) != null) {
                syncUiAndAnalyze()
            }
        }
    }

    // -------------------------------------------------------------------------
    // Incoming Tiantian Xiangqi Share / Tile Handling
    // -------------------------------------------------------------------------

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return

        val capturedUriStr = intent.getStringExtra(ShareBridgeActivity.EXTRA_CAPTURED_URI)
        if (!capturedUriStr.isNullOrBlank()) {
            intent.removeExtra(ShareBridgeActivity.EXTRA_CAPTURED_URI)
            val parsed = ShareUriParser.parseMqqApiUri(Uri.parse(capturedUriStr))
            lastCaptured = parsed
            processCapturedShare(parsed)
            return
        }

        val capturedText = intent.getStringExtra(ShareBridgeActivity.EXTRA_CAPTURED_TEXT)
        if (!capturedText.isNullOrBlank()) {
            intent.removeExtra(ShareBridgeActivity.EXTRA_CAPTURED_TEXT)
            tryImportFromText(capturedText, fromShare = true)
            return
        }

        if (intent.getBooleanExtra(EXTRA_FROM_TILE, false)) {
            intent.removeExtra(EXTRA_FROM_TILE)
            lastCaptured?.let { processCapturedShare(it) }
        }
    }

    private fun processCapturedShare(captured: CapturedShare) {
        val qid = captured.qipuId
        if (qid == null) {
            tvSubStatus.text = "捕获到分享，但未识别出 QipuId"
            return
        }
        val session = QqAuthStore.load(this)
        if (!session.hasCredentials()) {
            pendingCapture = captured
            tvSubStatus.text = "已截获 QipuId=$qid，首次请完成 QQ 授权..."
            qqAuthLauncher.launch(Intent(this, QqAuthActivity::class.java))
            return
        }
        fetchFromServer(oauthCode = null, captured = captured)
    }

    private fun fetchFromServer(oauthCode: String?, captured: CapturedShare?) {
        val qid = captured?.qipuId
        tvSubStatus.text = if (qid != null) "正在拉取天天象棋棋谱 (ID: $qid)..." else "正在完成 QQ 授权..."

        scope.launch {
            try {
                val (updatedSession, fetched) = withContext(Dispatchers.IO) {
                    QqChessClient.exchangeCodeAndFetch(
                        oauthCode = oauthCode,
                        existingSession = QqAuthStore.load(this@MainActivity),
                        qipuId = qid
                    )
                }
                QqAuthStore.save(this@MainActivity, updatedSession)

                if (fetched == null) {
                    tvSubStatus.text = "QQ 授权成功 (UIN ${updatedSession.uin})！在天天象棋点「分享→QQ」即可直达复盘。"
                    return@launch
                }

                runCatching {
                    File(cacheDir, CACHE_QIPU_JSON).writeText(fetched.sDataJson)
                }
                val loaded = game.loadFromTiantianJson(
                    jsonText = fetched.sDataJson,
                    fallbackTitle = fetched.titleHint.ifBlank { captured?.title.orEmpty() },
                    fallbackDesc = captured?.description.orEmpty(),
                    fallbackRed = fetched.redHint,
                    fallbackBlack = fetched.blackHint,
                    fallbackResult = fetched.resultHint
                )
                if (loaded) {
                    resetScanState()
                    val pgn = game.exportPgn(useIccs = false)
                    PgnExporter.writePgn(this@MainActivity, pgn)
                    disableAiSparIfActive()
                    val rounds = (game.getMainlinePlyCount() + 1) / 2
                    defaultSubStatus = "导谱成功：共 $rounds 回合 · 点「查漏招」可一键找出双方臭棋"
                    tvSubStatus.text = defaultSubStatus
                    syncUiAndAnalyze()
                } else {
                    tvSubStatus.text = "棋谱解析失败：非标准象棋局面"
                }
            } catch (e: AuthRequiredException) {
                QqAuthStore.clearAuth(this@MainActivity)
                pendingCapture = captured
                tvSubStatus.text = "${e.message}，正在唤起 QQ 授权..."
                qqAuthLauncher.launch(Intent(this@MainActivity, QqAuthActivity::class.java))
            } catch (e: Throwable) {
                Log.e(TAG, "Fetch error", e)
                tvSubStatus.text = "拉取失败：${e.message}"
                Toast.makeText(this@MainActivity, "拉取失败：${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun tryImportFromText(rawText: String, fromShare: Boolean): Boolean {
        val text = rawText.trim()
        if (text.isEmpty()) return false

        // 1. QipuId or Tiantian share URL?
        val qid = ShareUriParser.extractQipuId(text)
        if (qid != null) {
            val cap = CapturedShare(
                rawUri = text,
                shareId = "",
                appName = if (fromShare) "分享" else "输入",
                title = "",
                description = "",
                targetUrl = ShareUriParser.extractFirstHttpUrl(text).orEmpty(),
                imageUrl = "",
                qipuId = qid,
                extraParams = emptyMap()
            )
            lastCaptured = cap
            processCapturedShare(cap)
            return true
        }

        // 2. Direct FEN?
        if (game.loadFromFen(text)) {
            resetScanState()
            disableAiSparIfActive()
            defaultSubStatus = "已导入自定义 FEN 局面 · 可自由推演或开启 AI 陪练"
            tvSubStatus.text = defaultSubStatus
            syncUiAndAnalyze()
            return true
        }

        // 3. Chinese or ICCS PGN?
        if (game.loadFromPgn(text)) {
            resetScanState()
            disableAiSparIfActive()
            PgnExporter.writePgn(this, game.exportPgn(useIccs = false))
            val rounds = (game.getMainlinePlyCount() + 1) / 2
            defaultSubStatus = "已导入 PGN 棋谱（共 $rounds 回合）· 点「查漏招」可诊断双方臭棋"
            tvSubStatus.text = defaultSubStatus
            syncUiAndAnalyze()
            return true
        }

        Toast.makeText(this, "未能识别为有效的 QipuId、FEN 或象棋 PGN", Toast.LENGTH_SHORT).show()
        return false
    }

    // -------------------------------------------------------------------------
    // High-Freedom Tools & Engine Settings Dialogs
    // -------------------------------------------------------------------------

    private fun showToolsDialog() {
        val sess = QqAuthStore.load(this)
        val authDesc = if (sess.hasCredentials()) "QQ 授权管理 (已登录 UIN: ${sess.uin})" else "QQ 授权登录 (未授权)"

        val items = arrayOf(
            "重新拉取最近一次天天象棋分享",
            "粘贴 / 手动输入 FEN、PGN 或 QipuId",
            "新建标准开局（自由摆谱 / 人机对弈）",
            "复制当前盘面 FEN 字符串",
            "复制当前棋谱 PGN（中文纵线记谱）",
            "复制当前棋谱 PGN（ICCS 引擎坐标）",
            "导出 .pgn 文件分享给其他应用",
            "将上次截获的分享继续转发到手机 QQ",
            authDesc
        )

        AlertDialog.Builder(this)
            .setTitle("导谱与局面工具箱")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        val cap = lastCaptured
                        if (cap?.qipuId != null) {
                            processCapturedShare(cap)
                        } else {
                            Toast.makeText(this, "暂无分享记录：请在天天象棋点「分享→QQ→皮卡鱼复盘」", Toast.LENGTH_LONG).show()
                        }
                    }
                    1 -> showPasteImportDialog()
                    2 -> {
                        resetScanState()
                        disableAiSparIfActive()
                        game.resetToStandardStart()
                        defaultSubStatus = "已重置为标准开局 · 可自由走子拆棋或点右下角开启 AI 陪练"
                        tvSubStatus.text = defaultSubStatus
                        syncUiAndAnalyze()
                    }
                    3 -> {
                        val fen = game.getCurrentFen()
                        PgnExporter.copyToClipboard(this, "Xiangqi FEN", fen)
                        Toast.makeText(this, "已复制当前局面 FEN", Toast.LENGTH_SHORT).show()
                    }
                    4 -> {
                        val pgn = game.exportPgn(useIccs = false)
                        PgnExporter.copyToClipboard(this, "Xiangqi PGN", pgn)
                        Toast.makeText(this, "已复制中文 PGN（含当前支线）", Toast.LENGTH_SHORT).show()
                    }
                    5 -> {
                        val pgn = game.exportPgn(useIccs = true)
                        PgnExporter.copyToClipboard(this, "Xiangqi ICCS PGN", pgn)
                        Toast.makeText(this, "已复制 ICCS PGN", Toast.LENGTH_SHORT).show()
                    }
                    6 -> {
                        val pgn = game.exportPgn(useIccs = false)
                        val file = PgnExporter.writePgn(this, pgn)
                        PgnExporter.sharePgnFile(this, file)
                    }
                    7 -> {
                        val raw = lastCaptured?.rawUri
                        if (!raw.isNullOrBlank() && raw.startsWith("mqqapi://")) {
                            runCatching {
                                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(raw)).apply {
                                    component = ComponentName(
                                        "com.tencent.mobileqq",
                                        "com.tencent.mobileqq.activity.JumpActivity"
                                    )
                                })
                            }.onFailure {
                                Toast.makeText(this, "无法唤起手机 QQ: ${it.message}", Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            Toast.makeText(this, "暂无可转发的 QQ 分享记录", Toast.LENGTH_SHORT).show()
                        }
                    }
                    8 -> {
                        pendingCapture = lastCaptured
                        qqAuthLauncher.launch(Intent(this@MainActivity, QqAuthActivity::class.java))
                    }
                }
            }
            .show()
    }

    private fun showPasteImportDialog() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clipText = cm.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty().trim()

        val input = EditText(this).apply {
            hint = "粘贴 FEN、PGN 文本、天天象棋分享链接或纯数字 QipuId"
            setText(clipText)
            minLines = 4
            maxLines = 10
            textSize = 13f
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }

        AlertDialog.Builder(this)
            .setTitle("导入 FEN / PGN / QipuId")
            .setView(input)
            .setPositiveButton("导入") { _, _ ->
                tryImportFromText(input.text.toString(), fromShare = false)
            }
            .setNeutralButton("清空") { _, _ -> }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showEngineSettingsDialog() {
        val cur = engine.getSettings()
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(6))
        }

        // 1. MultiPV (1..5)
        val tvMultiPv = TextView(this).apply {
            text = "候选分支路数 (MultiPV): ${cur.multiPv} 路"
            textSize = 13.5f
        }
        val sbMultiPv = SeekBar(this).apply {
            max = 4
            progress = (cur.multiPv - 1).coerceIn(0, 4)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    tvMultiPv.text = "候选分支路数 (MultiPV): ${p + 1} 路"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        container.addView(tvMultiPv)
        container.addView(sbMultiPv)

        // 2. CPU Threads (1..8)
        val tvThreads = TextView(this).apply {
            text = "CPU 搜索线程数 (Threads): ${cur.threads} 核"
            textSize = 13.5f
            setPadding(0, dp(10), 0, 0)
        }
        val sbThreads = SeekBar(this).apply {
            max = 7
            progress = (cur.threads - 1).coerceIn(0, 7)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    tvThreads.text = "CPU 搜索线程数 (Threads): ${p + 1} 核"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        }
        container.addView(tvThreads)
        container.addView(sbThreads)

        // 3. Hash Size Spinner
        val hashOptions = listOf(32, 64, 128, 256, 512)
        val tvHash = TextView(this).apply {
            text = "置换表缓存 (Hash MB):"
            textSize = 13.5f
            setPadding(0, dp(10), 0, dp(4))
        }
        val spHash = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                hashOptions.map { "$it MB" }
            )
            setSelection(hashOptions.indexOf(cur.hashMb).takeIf { it >= 0 } ?: 2)
        }
        container.addView(tvHash)
        container.addView(spHash)

        // 4. Max Depth Spinner
        val depthValues = listOf(0, 16, 20, 24, 30)
        val depthLabels = listOf("无限深度 (持续深算)", "16 层", "20 层", "24 层", "30 层")
        val tvDepth = TextView(this).apply {
            text = "搜索深度上限:"
            textSize = 13.5f
            setPadding(0, dp(10), 0, dp(4))
        }
        val spDepth = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                depthLabels
            )
            setSelection(depthValues.indexOf(cur.maxDepth).takeIf { it >= 0 } ?: 0)
        }
        container.addView(tvDepth)
        container.addView(spDepth)

        // 5. Board Arrow Mode
        val arrowLabels = listOf("隐藏盘面箭头", "仅显示最佳着法箭头", "显示多路候选箭头 (绿/蓝/橙)")
        val tvArrow = TextView(this).apply {
            text = "棋盘提示箭头:"
            textSize = 13.5f
            setPadding(0, dp(10), 0, dp(4))
        }
        val spArrow = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                arrowLabels
            )
            setSelection(cur.arrowMode.coerceIn(0, 2))
        }
        container.addView(tvArrow)
        container.addView(spArrow)

        // 6. Clear Hash checkbox
        val cbClearHash = CheckBox(this).apply {
            text = "同时清空置换表缓存 (Clear Hash)"
            textSize = 13f
        }
        container.addView(cbClearHash)

        AlertDialog.Builder(this)
            .setTitle("Pikafish 2026-09-06 引擎调参")
            .setView(container)
            .setPositiveButton("应用并重算") { _, _ ->
                val updated = cur.copy(
                    multiPv = sbMultiPv.progress + 1,
                    threads = sbThreads.progress + 1,
                    hashMb = hashOptions[spHash.selectedItemPosition],
                    maxDepth = depthValues[spDepth.selectedItemPosition],
                    arrowMode = spArrow.selectedItemPosition
                )
                engine.updateSettings(updated, clearHash = cbClearHash.isChecked)
                updateEngineToggleUi(updated)
            }
            .setNegativeButton("取消", null)
            .show()
    }

    // -------------------------------------------------------------------------
    // Full-Game Blunder / Mistake Scanner & Interactive Diagnostic Report
    // -------------------------------------------------------------------------

    private fun onBlunderScanClicked() {
        if (engine.isBatchScanning()) {
            val partial = BlunderAnalyzer.buildReport(game)
            if (partial.scannedPositions >= 2) {
                showBlunderReportDialog(partial)
            } else {
                Toast.makeText(this, "正在扫描中，请稍候...", Toast.LENGTH_SHORT).show()
            }
            return
        }
        val totalPlies = game.getMainlinePlyCount()
        if (totalPlies < 1) {
            Toast.makeText(this, "当前棋局尚无实战着法，请先导入对局或走出棋步", Toast.LENGTH_SHORT).show()
            return
        }
        val cached = latestReport
        if (cached != null && cached.scannedPositions >= 2) {
            showBlunderReportDialog(cached)
        } else {
            showScanPrecisionDialog()
        }
    }

    private fun showScanPrecisionDialog() {
        val mainlineCount = game.getMainlineNodes().size
        val fastSec = ((mainlineCount * 120L) / 1000L).coerceAtLeast(2)
        val stdSec = ((mainlineCount * 260L) / 1000L).coerceAtLeast(4)
        val deepSec = ((mainlineCount * 550L) / 1000L).coerceAtLeast(8)

        val options = arrayOf(
            "极速扫描（120ms/步 · 约 ${fastSec} 秒）",
            "标准扫描（260ms/步 · 推荐 · 约 ${stdSec} 秒）",
            "深度扫描（550ms/步 · 复杂中局 · 约 ${deepSec} 秒）"
        )
        val times = intArrayOf(120, 260, 550)

        AlertDialog.Builder(this)
            .setTitle("全盘查漏招（红方 & 黑方）")
            .setItems(options) { _, which ->
                startFullGameScan(times[which])
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun startFullGameScan(moveTimeMs: Int) {
        val mainline = game.getMainlineNodes()
        if (mainline.size < 2) {
            Toast.makeText(this, "至少需要 1 步实战着法才能扫描漏招", Toast.LENGTH_SHORT).show()
            return
        }
        disableAiSparIfActive()
        game.clearMainlineReviews()
        latestReport = null

        val nodeById = HashMap<Int, MoveNode>(mainline.size * 2)
        val positions = mainline.map { n ->
            nodeById[n.id] = n
            PikafishController.BatchPosition(
                nodeId = n.id,
                ply = n.ply,
                rootFen = game.rootFen,
                movesIccs = game.getMovesIccsToNode(n),
                currentBoard = XiangqiRules.cloneBoard(n.boardAfter),
                sideToMove = n.sideToMoveAfter
            )
        }

        scanProgressContainer.visibility = View.VISIBLE
        progressScan.max = positions.size
        progressScan.progress = 0
        tvScanProgress.text = "正在扫描全盘 0/${positions.size} 局面..."
        btnBlunderScan.text = "扫描中"

        var redBad = 0
        var blackBad = 0

        engine.startBatchScan(
            positions = positions,
            moveTimeMs = moveTimeMs,
            onProgress = { done, total, eval ->
                val node = nodeById[eval.nodeId]
                var foundBad = false
                if (node != null) {
                    node.evalCpRed = eval.cpRed
                    node.evalMateRed = eval.mateRed
                    node.evalDepth = eval.depth
                    node.bestMove = eval.bestMove
                    node.bestMoveChinese = eval.bestMoveChinese
                    node.isTerminalLoss = eval.isTerminalLoss

                    val parent = node.parent
                    if (parent != null) {
                        val rev = BlunderAnalyzer.evaluateTransition(parent, node)
                        if (rev != null && (rev.grade == MoveGrade.BLUNDER || rev.grade == MoveGrade.MISTAKE)) {
                            foundBad = true
                            if (rev.moverSide == XiangqiRules.SIDE_RED) redBad++ else blackBad++
                        }
                    }
                }
                progressScan.progress = done
                val depthStr = if (eval.depth > 0) " · 深度${eval.depth}" else ""
                tvScanProgress.text = "全盘查漏 $done/$total$depthStr · 红漏:$redBad  黑漏:$blackBad"
                if (foundBad || done % 4 == 0 || done == total) {
                    rebuildMoveStrip()
                }
            },
            onComplete = { cancelled ->
                scanProgressContainer.visibility = View.GONE
                val report = BlunderAnalyzer.buildReport(game)
                if (report.scannedPositions >= 2) {
                    latestReport = report
                    val totalBad = report.redStats.blunders + report.redStats.mistakes +
                        report.blackStats.blunders + report.blackStats.mistakes
                    btnBlunderScan.text = if (totalBad > 0) "漏招($totalBad)" else "漏招报告"
                    syncUiAndAnalyze()
                    showBlunderReportDialog(report)
                } else {
                    btnBlunderScan.text = "查漏招"
                    if (cancelled) {
                        Toast.makeText(this, "已取消扫描", Toast.LENGTH_SHORT).show()
                    }
                    syncUiAndAnalyze()
                }
            }
        )
    }

    private fun showBlunderReportDialog(report: GameReviewReport) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#18181B"))
            setPadding(dp(14), dp(12), dp(14), dp(8))
        }

        // 1. Header
        val tvTitle = TextView(this).apply {
            val scannedPlies = (report.scannedPositions - 1).coerceAtLeast(0)
            text = "整局漏招诊断（已扫 $scannedPlies/${report.totalMainlinePlies} 步）"
            setTextColor(Color.parseColor("#F5F5F4"))
            textSize = 15.5f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        root.addView(tvTitle)

        // 2. Interactive Win-Rate Curve
        val chart = EvalChartView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(96)
            ).apply {
                topMargin = dp(8)
            }
        }
        root.addView(chart)

        val tvChartHint = TextView(this).apply {
            text = "红点=大漏/臭棋(??)  橙点=失误(?) · 点击曲线或下方任意条可直达复盘"
            setTextColor(Color.parseColor("#A1A1AA"))
            textSize = 10.5f
            setPadding(0, dp(3), 0, dp(8))
        }
        root.addView(tvChartHint)

        // 3. Red vs Black Summary Cards
        val statsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        fun makeSideCard(
            title: String,
            acc: Int,
            blunders: Int,
            mistakes: Int,
            inacc: Int,
            bgHex: String,
            titleColorHex: String
        ): LinearLayout {
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(7), dp(10), dp(7))
                background = GradientDrawable().apply {
                    cornerRadius = dp(8).toFloat()
                    setColor(Color.parseColor(bgHex))
                }
                addView(TextView(this@MainActivity).apply {
                    text = "$title · 吻合度 $acc%"
                    setTextColor(Color.parseColor(titleColorHex))
                    textSize = 12f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                })
                addView(TextView(this@MainActivity).apply {
                    text = "大漏:$blunders  失误:$mistakes  缓手:$inacc"
                    setTextColor(Color.parseColor("#E4E4E7"))
                    textSize = 11.5f
                    setPadding(0, dp(2), 0, 0)
                })
            }
        }
        val redCard = makeSideCard(
            title = "红 ${report.redStats.playerName}",
            acc = report.redStats.accuracyPct,
            blunders = report.redStats.blunders,
            mistakes = report.redStats.mistakes,
            inacc = report.redStats.inaccuracies,
            bgHex = "#2E1517",
            titleColorHex = "#FCA5A5"
        )
        val blackCard = makeSideCard(
            title = "黑 ${report.blackStats.playerName}",
            acc = report.blackStats.accuracyPct,
            blunders = report.blackStats.blunders,
            mistakes = report.blackStats.mistakes,
            inacc = report.blackStats.inaccuracies,
            bgHex = "#161E2E",
            titleColorHex = "#93C5FD"
        )
        statsRow.addView(redCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(4)
        })
        statsRow.addView(blackCard, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(4)
        })
        root.addView(statsRow)

        // 4. Filter Pills (All / Red Only / Black Only) + Sort Toggle
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val btnFilterAll = TextView(this)
        val btnFilterRed = TextView(this)
        val btnFilterBlack = TextView(this)
        val btnSort = TextView(this)

        fun styleFilterPill(tv: TextView, label: String, active: Boolean) {
            tv.text = label
            tv.textSize = 11.5f
            tv.gravity = Gravity.CENTER
            tv.setPadding(dp(9), dp(5), dp(9), dp(5))
            tv.setTextColor(Color.parseColor(if (active) "#FEF3C7" else "#D4D4D8"))
            tv.background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(Color.parseColor(if (active) "#B91C1C" else "#27272A"))
            }
        }
        filterRow.addView(btnFilterAll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(5) })
        filterRow.addView(btnFilterRed, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(5) })
        filterRow.addView(btnFilterBlack, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(5) })
        filterRow.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        filterRow.addView(btnSort, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(filterRow)

        val cbInacc = CheckBox(this).apply {
            text = "同时显示缓手 (?!)"
            setTextColor(Color.parseColor("#D4D4D8"))
            textSize = 11.5f
            isChecked = reviewIncludeInacc
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
        }
        root.addView(cbInacc)

        // 5. Scrollable Findings List
        val listContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(260)
            ).apply { topMargin = dp(4) }
            addView(listContainer)
        }
        root.addView(scroll)

        var dialogRef: AlertDialog? = null

        fun refreshReportList() {
            styleFilterPill(btnFilterAll, "全部", reviewSideFilter == 0)
            styleFilterPill(btnFilterRed, "只看红方", reviewSideFilter == XiangqiRules.SIDE_RED)
            styleFilterPill(btnFilterBlack, "只看黑方", reviewSideFilter == XiangqiRules.SIDE_BLACK)
            styleFilterPill(btnSort, if (reviewSortBySeverity) "按严重度" else "按回合", reviewSortBySeverity)

            chart.setData(
                evalPoints = report.evalPoints,
                totalGamePlies = report.totalMainlinePlies,
                currentPly = game.currentNode.ply,
                sideFilter = reviewSideFilter
            )

            listContainer.removeAllViews()
            var items = report.findings.filter { rev ->
                val sideOk = reviewSideFilter == 0 || rev.moverSide == reviewSideFilter
                val gradeOk = reviewIncludeInacc || rev.grade != MoveGrade.INACCURACY
                sideOk && gradeOk
            }
            if (reviewSortBySeverity) {
                items = items.sortedWith(
                    compareByDescending<MoveReview> { it.grade.ordinal }
                        .thenByDescending { it.winDropPct }
                        .thenByDescending { it.cpDrop }
                )
            }

            if (items.isEmpty()) {
                listContainer.addView(TextView(this@MainActivity).apply {
                    text = "该筛选条件下未发现明显漏招，这盘棋下得很稳健！"
                    setTextColor(Color.parseColor("#A1A1AA"))
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(dp(12), dp(36), dp(12), dp(36))
                })
                return
            }

            for (rev in items) {
                val card = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(8).toFloat()
                        setColor(Color.parseColor("#232329"))
                        setStroke(dp(1), rev.grade.bgTintColor)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                }

                val topLine = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val badge = TextView(this@MainActivity).apply {
                    text = "${rev.reasonTag} ${rev.grade.symbol}"
                    textSize = 11f
                    setTextColor(rev.grade.badgeColor)
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(4).toFloat()
                        setColor(rev.grade.bgTintColor)
                    }
                }
                val moveDesc = TextView(this@MainActivity).apply {
                    val sideWord = if (rev.moverSide == XiangqiRules.SIDE_RED) "红" else "黑"
                    text = "  第${rev.roundNum}回合 · ${sideWord}走 ${rev.actualMoveChinese}"
                    textSize = 13f
                    setTextColor(Color.parseColor("#F5F5F4"))
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val dropTv = TextView(this@MainActivity).apply {
                    text = if (rev.winDropPct > 0) "胜率 -${rev.winDropPct}%" else "丢杀"
                    textSize = 11.5f
                    setTextColor(rev.grade.badgeColor)
                }
                topLine.addView(badge)
                topLine.addView(moveDesc)
                topLine.addView(dropTv)
                card.addView(topLine)

                val botLine = TextView(this@MainActivity).apply {
                    val bestPart = if (rev.bestMoveChinese.isNotBlank()) "   应走：${rev.bestMoveChinese}" else ""
                    text = "局势 ${rev.beforeScoreText} → ${rev.afterScoreText}$bestPart"
                    textSize = 12f
                    setTextColor(Color.parseColor("#34D399"))
                    setPadding(0, dp(4), 0, 0)
                }
                card.addView(botLine)

                card.setOnClickListener {
                    dialogRef?.dismiss()
                    val node = game.findMainlineNodeById(rev.nodeId) ?: return@setOnClickListener
                    disableAiSparIfActive()
                    // Jump right BEFORE the blunder so red (actual) vs green (best) arrows appear side-by-side!
                    game.jumpToNode(node.parent ?: node)
                    syncUiAndAnalyze()
                }
                listContainer.addView(card)
            }
        }

        chart.onSelectPly = { pt ->
            dialogRef?.dismiss()
            val node = game.findMainlineNodeById(pt.nodeId)
            if (node != null) {
                disableAiSparIfActive()
                val jumpTarget = if (pt.grade == MoveGrade.BLUNDER || pt.grade == MoveGrade.MISTAKE) {
                    node.parent ?: node
                } else {
                    node
                }
                game.jumpToNode(jumpTarget)
                syncUiAndAnalyze()
            }
        }

        btnFilterAll.setOnClickListener { reviewSideFilter = 0; refreshReportList() }
        btnFilterRed.setOnClickListener { reviewSideFilter = XiangqiRules.SIDE_RED; refreshReportList() }
        btnFilterBlack.setOnClickListener { reviewSideFilter = XiangqiRules.SIDE_BLACK; refreshReportList() }
        btnSort.setOnClickListener { reviewSortBySeverity = !reviewSortBySeverity; refreshReportList() }
        cbInacc.setOnCheckedChangeListener { _, checked ->
            reviewIncludeInacc = checked
            refreshReportList()
        }

        refreshReportList()

        dialogRef = AlertDialog.Builder(this)
            .setView(root)
            .setPositiveButton("关闭", null)
            .setNeutralButton("重新扫描") { _, _ ->
                showScanPrecisionDialog()
            }
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
