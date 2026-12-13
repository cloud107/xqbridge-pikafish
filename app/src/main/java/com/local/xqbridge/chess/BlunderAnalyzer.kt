package com.local.xqbridge.chess

import java.util.Locale
import kotlin.math.exp
import kotlin.math.roundToInt

enum class MoveGrade(
    val symbol: String,
    val label: String,
    val badgeColor: Int,
    val bgTintColor: Int
) {
    NONE("", "", 0xFFD6D3D1.toInt(), 0xFF292524.toInt()),
    INACCURACY("?!", "缓手", 0xFFFDE047.toInt(), 0xFF422006.toInt()),
    MISTAKE("?", "失误", 0xFFFB923C.toInt(), 0xFF7C2D12.toInt()),
    BLUNDER("??", "大漏", 0xFFFCA5A5.toInt(), 0xFF7F1D1D.toInt())
}

data class MoveReview(
    val nodeId: Int,
    val ply: Int,
    val roundNum: Int,
    val moverSide: Int,
    val actualMove: ChessMove,
    val actualMoveChinese: String,
    val bestMove: ChessMove?,
    val bestMoveChinese: String,
    val grade: MoveGrade,
    val reasonTag: String,
    val beforeScoreText: String,
    val afterScoreText: String,
    val winDropPct: Int,
    val cpDrop: Int,
    val accuracy: Double
) {
    fun sideLabel(redName: String, blackName: String): String {
        return if (moverSide == XiangqiRules.SIDE_RED) "红方($redName)" else "黑方($blackName)"
    }

    fun shortSideLabel(): String = if (moverSide == XiangqiRules.SIDE_RED) "红" else "黑"

    fun summaryBanner(redName: String, blackName: String): String {
        val side = if (moverSide == XiangqiRules.SIDE_RED) "红方" else "黑方"
        val bestHint = if (bestMoveChinese.isNotBlank()) " · 应走「$bestMoveChinese」" else ""
        return "【$reasonTag ${grade.symbol}】第${roundNum}回合 $side $actualMoveChinese ($beforeScoreText → $afterScoreText)$bestHint"
    }
}

data class SideStats(
    val side: Int,
    val playerName: String,
    val moveCount: Int,
    val accuracyPct: Int,
    val blunders: Int,
    val mistakes: Int,
    val inaccuracies: Int
)

data class EvalPoint(
    val nodeId: Int,
    val ply: Int,
    val redWinFrac: Float,
    val grade: MoveGrade,
    val moverSide: Int
)

data class GameReviewReport(
    val totalMainlinePlies: Int,
    val scannedPositions: Int,
    val redStats: SideStats,
    val blackStats: SideStats,
    val findings: List<MoveReview>,
    val evalPoints: List<EvalPoint>
)

/**
 * Classifies each mainline move into Blunder (??), Mistake (?), Inaccuracy (?!), or Good,
 * using win-probability drop + centipawn drop + mate swings (missed mate / walked into mate).
 */
object BlunderAnalyzer {

    fun redWinProb(cpRed: Int?, mateRed: Int?, isTerminalLoss: Boolean, sideToMove: Int): Double {
        if (isTerminalLoss) {
            // sideToMove has 0 legal moves -> opposite side won
            return if (sideToMove == XiangqiRules.SIDE_RED) 0.0 else 1.0
        }
        if (mateRed != null) {
            return if (mateRed > 0) 1.0 else 0.0
        }
        val cp = (cpRed ?: 0).toDouble()
        return 1.0 / (1.0 + exp(-cp / 260.0))
    }

    fun formatScoreRed(cpRed: Int?, mateRed: Int?, isTerminalLoss: Boolean, sideToMove: Int): String {
        if (isTerminalLoss) {
            return if (sideToMove == XiangqiRules.SIDE_RED) "黑绝杀" else "红绝杀"
        }
        mateRed?.let { m ->
            return if (m > 0) "红杀M$m" else "黑杀M${-m}"
        }
        val cp = cpRed ?: 0
        return String.format(Locale.US, "%+.2f", cp / 100.0)
    }

    /**
     * Evaluates the move that led from `parent` to `node`, updating `node.review` if both
     * `parent` and `node` have valid engine evaluations.
     */
    fun evaluateTransition(parent: MoveNode, node: MoveNode): MoveReview? {
        val actualMove = node.move ?: return null
        if (!parent.hasEvaluation() || !node.hasEvaluation()) return null

        val moverSide = parent.sideToMoveAfter
        val sign = if (moverSide == XiangqiRules.SIDE_RED) 1 else -1
        val roundNum = (node.ply + 1) / 2

        val beforeScoreText = formatScoreRed(
            parent.evalCpRed, parent.evalMateRed, parent.isTerminalLoss, parent.sideToMoveAfter
        )
        val afterScoreText = formatScoreRed(
            node.evalCpRed, node.evalMateRed, node.isTerminalLoss, node.sideToMoveAfter
        )

        val bestMove = parent.bestMove
        val bestMoveChinese = parent.bestMoveChinese.orEmpty()

        // If mover delivered checkmate/stalemate OR played Pikafish's exact #1 best move -> zero loss!
        if (node.isTerminalLoss || (bestMove != null && bestMove == actualMove)) {
            val rev = MoveReview(
                nodeId = node.id,
                ply = node.ply,
                roundNum = roundNum,
                moverSide = moverSide,
                actualMove = actualMove,
                actualMoveChinese = node.moveChinese,
                bestMove = bestMove,
                bestMoveChinese = bestMoveChinese,
                grade = MoveGrade.NONE,
                reasonTag = "佳着",
                beforeScoreText = beforeScoreText,
                afterScoreText = afterScoreText,
                winDropPct = 0,
                cpDrop = 0,
                accuracy = 100.0
            )
            node.review = rev
            return rev
        }

        val beforeRedWin = redWinProb(parent.evalCpRed, parent.evalMateRed, parent.isTerminalLoss, parent.sideToMoveAfter)
        val afterRedWin = redWinProb(node.evalCpRed, node.evalMateRed, node.isTerminalLoss, node.sideToMoveAfter)

        val beforeMoverWin = if (moverSide == XiangqiRules.SIDE_RED) beforeRedWin else 1.0 - beforeRedWin
        val afterMoverWin = if (moverSide == XiangqiRules.SIDE_RED) afterRedWin else 1.0 - afterRedWin
        val winDrop = (beforeMoverWin - afterMoverWin).coerceAtLeast(0.0)

        val beforeMateMover = parent.evalMateRed?.times(sign)
        val afterMateMover = node.evalMateRed?.times(sign)

        val beforeCpMover = when {
            beforeMateMover != null && beforeMateMover > 0 -> 2500
            beforeMateMover != null && beforeMateMover < 0 -> -2500
            else -> (parent.evalCpRed ?: 0) * sign
        }
        val afterCpMover = when {
            afterMateMover != null && afterMateMover > 0 -> 2500
            afterMateMover != null && afterMateMover < 0 -> -2500
            else -> (node.evalCpRed ?: 0) * sign
        }
        val cpDrop = (beforeCpMover - afterCpMover).coerceAtLeast(0)

        // Classify blunder / missed mate / walked into mate / mistake / inaccuracy
        val walkedIntoMate = (beforeMateMover == null || beforeMateMover > 0) &&
            (afterMateMover != null && afterMateMover < 0) &&
            beforeMoverWin >= 0.12 // Avoid noisy horizon mate when already dead lost (-600cp)

        val missedMate = (beforeMateMover != null && beforeMateMover > 0) &&
            (afterMateMover == null || afterMateMover < 0)

        val (grade, reason) = when {
            walkedIntoMate -> MoveGrade.BLUNDER to "送杀"
            missedMate && (afterMateMover != null || afterCpMover < 350) -> MoveGrade.BLUNDER to "漏杀"
            missedMate -> MoveGrade.MISTAKE to "漏杀"
            winDrop >= 0.20 && cpDrop >= 180 -> MoveGrade.BLUNDER to "大漏"
            cpDrop >= 380 && afterCpMover < 450 && beforeMoverWin >= 0.15 -> MoveGrade.BLUNDER to "大漏"
            winDrop >= 0.10 && cpDrop >= 95 -> MoveGrade.MISTAKE to "失误"
            cpDrop >= 190 && afterCpMover < 450 && beforeMoverWin >= 0.12 -> MoveGrade.MISTAKE to "失误"
            winDrop >= 0.055 && cpDrop >= 55 -> MoveGrade.INACCURACY to "缓手"
            else -> MoveGrade.NONE to ""
        }

        val accuracy = (100.0 * exp(-3.6 * winDrop)).coerceIn(0.0, 100.0)
        val rev = MoveReview(
            nodeId = node.id,
            ply = node.ply,
            roundNum = roundNum,
            moverSide = moverSide,
            actualMove = actualMove,
            actualMoveChinese = node.moveChinese,
            bestMove = bestMove,
            bestMoveChinese = bestMoveChinese,
            grade = grade,
            reasonTag = reason,
            beforeScoreText = beforeScoreText,
            afterScoreText = afterScoreText,
            winDropPct = (winDrop * 100.0).roundToInt(),
            cpDrop = cpDrop,
            accuracy = accuracy
        )
        node.review = rev
        return rev
    }

    /**
     * Re-evaluates all scanned mainline transitions in `game` and aggregates a full report.
     */
    fun buildReport(game: GameSession): GameReviewReport {
        val mainline = game.getMainlineNodes()
        var scannedCount = 0
        val points = ArrayList<EvalPoint>(mainline.size)
        val findings = ArrayList<MoveReview>()

        var redMoves = 0
        var redAccSum = 0.0
        var redBlunders = 0
        var redMistakes = 0
        var redInacc = 0

        var blackMoves = 0
        var blackAccSum = 0.0
        var blackBlunders = 0
        var blackMistakes = 0
        var blackInacc = 0

        for (i in mainline.indices) {
            val node = mainline[i]
            if (node.hasEvaluation()) scannedCount++

            val rev = if (i > 0) evaluateTransition(mainline[i - 1], node) else null
            if (rev != null) {
                if (rev.moverSide == XiangqiRules.SIDE_RED) {
                    redMoves++
                    redAccSum += rev.accuracy
                    when (rev.grade) {
                        MoveGrade.BLUNDER -> redBlunders++
                        MoveGrade.MISTAKE -> redMistakes++
                        MoveGrade.INACCURACY -> redInacc++
                        MoveGrade.NONE -> Unit
                    }
                } else {
                    blackMoves++
                    blackAccSum += rev.accuracy
                    when (rev.grade) {
                        MoveGrade.BLUNDER -> blackBlunders++
                        MoveGrade.MISTAKE -> blackMistakes++
                        MoveGrade.INACCURACY -> blackInacc++
                        MoveGrade.NONE -> Unit
                    }
                }
                if (rev.grade != MoveGrade.NONE) {
                    findings.add(rev)
                }
            }

            if (node.hasEvaluation()) {
                val winFrac = redWinProb(
                    node.evalCpRed, node.evalMateRed, node.isTerminalLoss, node.sideToMoveAfter
                ).toFloat()
                points.add(
                    EvalPoint(
                        nodeId = node.id,
                        ply = node.ply,
                        redWinFrac = winFrac,
                        grade = rev?.grade ?: MoveGrade.NONE,
                        moverSide = rev?.moverSide ?: 0
                    )
                )
            }
        }

        val redStats = SideStats(
            side = XiangqiRules.SIDE_RED,
            playerName = game.redName,
            moveCount = redMoves,
            accuracyPct = if (redMoves > 0) (redAccSum / redMoves).roundToInt() else 0,
            blunders = redBlunders,
            mistakes = redMistakes,
            inaccuracies = redInacc
        )
        val blackStats = SideStats(
            side = XiangqiRules.SIDE_BLACK,
            playerName = game.blackName,
            moveCount = blackMoves,
            accuracyPct = if (blackMoves > 0) (blackAccSum / blackMoves).roundToInt() else 0,
            blunders = blackBlunders,
            mistakes = blackMistakes,
            inaccuracies = blackInacc
        )

        return GameReviewReport(
            totalMainlinePlies = (mainline.size - 1).coerceAtLeast(0),
            scannedPositions = scannedCount,
            redStats = redStats,
            blackStats = blackStats,
            findings = findings,
            evalPoints = points
        )
    }
}
