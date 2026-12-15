package com.local.xqbridge.chess

import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MoveNode(
    val id: Int,
    val parent: MoveNode?,
    val move: ChessMove?,
    val moveChinese: String,
    val ply: Int,
    val boardAfter: Array<IntArray>,
    val sideToMoveAfter: Int,
    val isMainline: Boolean
) {
    val children = ArrayList<MoveNode>(2)
    var evalCpRed: Int? = null
    var evalMateRed: Int? = null
    var evalDepth: Int = 0
    var bestMove: ChessMove? = null
    var bestMoveChinese: String? = null
    var isTerminalLoss: Boolean = false
    var review: MoveReview? = null

    fun hasEvaluation(): Boolean = isTerminalLoss || evalCpRed != null || evalMateRed != null

    fun formattedScore(): String? {
        if (isTerminalLoss) {
            return if (sideToMoveAfter == XiangqiRules.SIDE_RED) "黑绝杀" else "红绝杀"
        }
        evalMateRed?.let { m ->
            return if (m > 0) "+M$m" else "-M${-m}"
        }
        evalCpRed?.let { cp ->
            val v = cp / 100.0
            return String.format(Locale.US, "%+.1f", v)
        }
        return null
    }
}

/**
 * Stateful Chinese Chess game & variation tree supporting:
 * - Loading Tiantian Xiangqi JSON (`sData`), standard/Chinese/ICCS PGN, or arbitrary FEN
 * - Stepping along mainline OR freely playing alternative branches at any move
 * - Jumping straight back to mainline divergence point
 */
class GameSession {

    var eventTitle: String = "自由推演"
        private set
    var redName: String = "红方"
        private set
    var blackName: String = "黑方"
        private set
    var redUin: Long = 0
        private set
    var blackUin: Long = 0
        private set

    fun playerSideFor(uin: Long): Int? = when {
        uin <= 0 || redUin == blackUin -> null
        uin == redUin -> XiangqiRules.SIDE_RED
        uin == blackUin -> XiangqiRules.SIDE_BLACK
        else -> null
    }

    var resultTag: String = "*"
        private set
    var rootFen: String = XiangqiRules.START_FEN
        private set

    private var nextNodeId = 1

    var rootNode: MoveNode = createRoot(
        board = XiangqiRules.binitToBoard(XiangqiRules.STANDARD_BINIT),
        sideToMove = XiangqiRules.SIDE_RED
    )
        private set(value) {
            field = value
            redUin = 0
            blackUin = 0
        }

    var currentNode: MoveNode = rootNode
        private set

    private fun createRoot(board: Array<IntArray>, sideToMove: Int): MoveNode {
        rootFen = XiangqiRules.boardToFen(board, sideToMove, 1)
        return MoveNode(
            id = nextNodeId++,
            parent = null,
            move = null,
            moveChinese = "开局",
            ply = 0,
            boardAfter = board,
            sideToMoveAfter = sideToMove,
            isMainline = true
        )
    }

    fun resetToStandardStart() {
        eventTitle = "自由摆谱推演"
        redName = "红方"
        blackName = "黑方"
        resultTag = "*"
        rootNode = createRoot(
            board = XiangqiRules.binitToBoard(XiangqiRules.STANDARD_BINIT),
            sideToMove = XiangqiRules.SIDE_RED
        )
        currentNode = rootNode
    }

    fun loadFromFen(fen: String, title: String = "FEN 局面推演"): Boolean {
        val parsed = XiangqiRules.parseFenStrict(fen) ?: return false
        eventTitle = title
        redName = "红方"
        blackName = "黑方"
        resultTag = "*"
        rootNode = createRoot(parsed.board, parsed.sideToMove)
        currentNode = rootNode
        return true
    }

    fun loadFromTiantianJson(
        jsonText: String,
        fallbackTitle: String = "",
        fallbackDesc: String = "",
        fallbackRed: String = "",
        fallbackBlack: String = "",
        fallbackResult: String = ""
    ): Boolean {
        return try {
            val root = JSONObject(jsonText)
            val moveInfo = root.optJSONObject("moveinfo") ?: JSONObject()
            val userInfo = root.optJSONObject("userinfo") ?: JSONObject()

            val binit = moveInfo.optString("binit", XiangqiRules.STANDARD_BINIT)
            val movelist = moveInfo.optString("movelist", "").trim()
            val firstNum = moveInfo.optInt("firstnum", 0)
            val startSide = if (firstNum == 1) XiangqiRules.SIDE_BLACK else XiangqiRules.SIDE_RED

            val initBoard = XiangqiRules.binitToBoard(binit)
            // Validate board before feeding to Pikafish
            val fenCheck = XiangqiRules.boardToFen(initBoard, startSide)
            if (XiangqiRules.parseFenStrict(fenCheck) == null) return false

            eventTitle = root.optString("title").ifBlank { fallbackTitle }.ifBlank { "天天象棋对局" }.trim()
            redName = userInfo.optString("redname").ifBlank { fallbackRed }.ifBlank { "红方" }.trim()
            blackName = userInfo.optString("blackname").ifBlank { fallbackBlack }.ifBlank { "黑方" }.trim()
            resultTag = parseResultTag(
                root.optString("result").ifBlank { fallbackResult }.ifBlank { fallbackDesc }
            )

            rootNode = createRoot(initBoard, startSide)
            redUin = userInfo.optLong("reduin")
            blackUin = userInfo.optLong("blackuin")
            var cursor = rootNode
            var i = 0
            while (i + 3 < movelist.length) {
                val c0 = movelist[i]
                val c1 = movelist[i + 1]
                val c2 = movelist[i + 2]
                val c3 = movelist[i + 3]
                if (c0 !in '0'..'8' || c1 !in '0'..'9' || c2 !in '0'..'8' || c3 !in '0'..'9') break
                val mv = ChessMove(c0 - '0', c1 - '0', c2 - '0', c3 - '0')
                val cn = XiangqiRules.moveToChinese(cursor.boardAfter, mv)
                val nextBoard = XiangqiRules.applyMove(cursor.boardAfter, mv)
                val nextSide = XiangqiRules.oppositeSide(cursor.sideToMoveAfter)
                val child = MoveNode(
                    id = nextNodeId++,
                    parent = cursor,
                    move = mv,
                    moveChinese = cn,
                    ply = cursor.ply + 1,
                    boardAfter = nextBoard,
                    sideToMoveAfter = nextSide,
                    isMainline = true
                )
                cursor.children.add(child)
                cursor = child
                i += 4
            }
            // Start review at opening (or ply 0) with full mainline ready to step through!
            currentNode = rootNode
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun loadFromPgn(pgnText: String): Boolean {
        val headers = LinkedHashMap<String, String>()
        val headerRegex = Regex("^\\[(\\w+)\\s+\"([^\"]*)\"\\]\\s*$")
        val bodyLines = ArrayList<String>()

        for (line in pgnText.lines()) {
            val trimmed = line.trim()
            val m = headerRegex.matchEntire(trimmed)
            if (m != null) {
                headers[m.groupValues[1]] = m.groupValues[2]
            } else if (trimmed.isNotEmpty()) {
                bodyLines.add(trimmed)
            }
        }

        val startParsed = headers["FEN"]?.let { XiangqiRules.parseFenStrict(it) }
            ?: XiangqiRules.parseFenStrict(XiangqiRules.START_FEN)
            ?: return false

        // Strip `{ ... }` comments and `( ... )` variations for clean mainline import
        val cleanBody = bodyLines.joinToString(" ")
            .replace(Regex("\\{[^}]*\\}"), " ")
            .replace(Regex("\\([^)]*\\)"), " ")

        val rawTokens = cleanBody.split(Regex("\\s+"))
        val tempRoot = createRoot(startParsed.board, startParsed.sideToMove)
        var cursor = tempRoot
        var parsedMoves = 0

        for (rawTok in rawTokens) {
            var tok = rawTok.trim()
            if (tok.isEmpty()) continue
            if (tok in setOf("1-0", "0-1", "1/2-1/2", "*", "...")) continue
            tok = tok.replace(Regex("^\\d+\\.+"), "")
            if (tok.isEmpty() || tok == "...") continue

            val mv = XiangqiRules.parseMoveToken(cursor.boardAfter, cursor.sideToMoveAfter, tok)
                ?: continue
            val cn = XiangqiRules.moveToChinese(cursor.boardAfter, mv)
            val nextBoard = XiangqiRules.applyMove(cursor.boardAfter, mv)
            val nextSide = XiangqiRules.oppositeSide(cursor.sideToMoveAfter)
            val child = MoveNode(
                id = nextNodeId++,
                parent = cursor,
                move = mv,
                moveChinese = cn,
                ply = cursor.ply + 1,
                boardAfter = nextBoard,
                sideToMoveAfter = nextSide,
                isMainline = true
            )
            cursor.children.add(child)
            cursor = child
            parsedMoves++
        }

        if (parsedMoves == 0 && !headers.containsKey("FEN")) return false

        eventTitle = headers["Event"].orEmpty().ifBlank { "导入 PGN 棋谱" }
        redName = (headers["Red"] ?: headers["White"]).orEmpty().ifBlank { "红方" }
        blackName = headers["Black"].orEmpty().ifBlank { "黑方" }
        resultTag = parseResultTag(headers["Result"])
        rootNode = tempRoot
        currentNode = rootNode
        return true
    }

    fun playMove(move: ChessMove): MoveNode? {
        val board = currentNode.boardAfter
        val side = currentNode.sideToMoveAfter
        val legal = XiangqiRules.generateLegalMoves(board, side)
        if (move !in legal) return null

        val existing = currentNode.children.firstOrNull { it.move == move }
        if (existing != null) {
            currentNode = existing
            return existing
        }

        val cn = XiangqiRules.moveToChinese(board, move)
        val nextBoard = XiangqiRules.applyMove(board, move)
        val nextSide = XiangqiRules.oppositeSide(side)
        // If root has no mainline yet (free play from scratch), first line is mainline
        val makeMain = currentNode.isMainline && currentNode.children.isEmpty()
        val node = MoveNode(
            id = nextNodeId++,
            parent = currentNode,
            move = move,
            moveChinese = cn,
            ply = currentNode.ply + 1,
            boardAfter = nextBoard,
            sideToMoveAfter = nextSide,
            isMainline = makeMain
        )
        currentNode.children.add(node)
        currentNode = node
        return node
    }

    fun stepPrev(): Boolean {
        val p = currentNode.parent ?: return false
        currentNode = p
        return true
    }

    fun stepNext(): Boolean {
        val next = currentNode.children.firstOrNull() ?: return false
        currentNode = next
        return true
    }

    fun stepFirst() {
        currentNode = rootNode
    }

    fun stepLast() {
        var cur = currentNode
        while (cur.children.isNotEmpty()) {
            cur = cur.children[0]
        }
        currentNode = cur
    }

    fun jumpToNode(node: MoveNode) {
        currentNode = node
    }

    fun isInVariation(): Boolean = !currentNode.isMainline

    fun backToMainline(): Boolean {
        if (currentNode.isMainline) return false
        var cur: MoveNode? = currentNode
        while (cur != null && !cur.isMainline) {
            cur = cur.parent
        }
        currentNode = cur ?: rootNode
        return true
    }

    /**
     * Returns the active linear sequence of MoveNodes from `rootNode` through `currentNode`
     * and continuing down `currentNode`'s primary continuation (`children[0]`).
     */
    fun getActiveLineNodes(): List<MoveNode> {
        val prefix = ArrayList<MoveNode>()
        var cur: MoveNode? = currentNode
        while (cur != null) {
            prefix.add(cur)
            cur = cur.parent
        }
        prefix.reverse()
        var tail = currentNode.children.firstOrNull()
        while (tail != null) {
            prefix.add(tail)
            tail = tail.children.firstOrNull()
        }
        return prefix
    }

    fun getMovesIccsToCurrent(): List<String> = getMovesIccsToNode(currentNode)

    fun getMovesIccsToNode(target: MoveNode): List<String> {
        val list = ArrayList<String>()
        var cur: MoveNode? = target
        while (cur != null && cur.move != null) {
            list.add(cur.move.iccs)
            cur = cur.parent
        }
        list.reverse()
        return list
    }

    fun getMainlineNodes(): List<MoveNode> {
        val list = ArrayList<MoveNode>()
        var cur: MoveNode? = rootNode
        while (cur != null) {
            list.add(cur)
            val next = cur.children.firstOrNull { it.isMainline }
            cur = next
        }
        return list
    }

    fun findMainlineNodeById(nodeId: Int): MoveNode? {
        return getMainlineNodes().firstOrNull { it.id == nodeId }
    }

    fun clearMainlineReviews() {
        for (n in getMainlineNodes()) {
            n.evalCpRed = null
            n.evalMateRed = null
            n.evalDepth = 0
            n.bestMove = null
            n.bestMoveChinese = null
            n.isTerminalLoss = false
            n.review = null
        }
    }

    fun getMainlinePlyCount(): Int {
        var cnt = 0
        var cur = rootNode
        while (cur.children.isNotEmpty() && cur.children[0].isMainline) {
            cur = cur.children[0]
            cnt++
        }
        return cnt
    }

    fun getCurrentFen(): String {
        val round = (currentNode.ply / 2) + 1
        return XiangqiRules.boardToFen(currentNode.boardAfter, currentNode.sideToMoveAfter, round)
    }

    fun exportPgn(useIccs: Boolean = false): String {
        val nodes = getActiveLineNodes().drop(1) // exclude root
        val dateStr = SimpleDateFormat("yyyy.MM.dd", Locale.US).format(Date())
        val sb = StringBuilder()
        sb.appendLine("[Game \"Chinese Chess\"]")
        sb.appendLine("[Event \"$eventTitle\"]")
        sb.appendLine("[Site \"XQBridge Pikafish\"]")
        sb.appendLine("[Date \"$dateStr\"]")
        sb.appendLine("[Red \"$redName\"]")
        sb.appendLine("[Black \"$blackName\"]")
        sb.appendLine("[Result \"$resultTag\"]")
        sb.appendLine("[Format \"${if (useIccs) "ICCS" else "Chinese"}\"]")
        if (rootFen != XiangqiRules.START_FEN) {
            sb.appendLine("[FEN \"$rootFen\"]")
        }
        sb.appendLine()

        var idx = 0
        var round = 1
        if (rootNode.sideToMoveAfter == XiangqiRules.SIDE_BLACK && nodes.isNotEmpty()) {
            val n0 = nodes[0]
            val tok = if (useIccs) n0.move!!.iccs else n0.moveChinese
            sb.appendLine("$round. ... $tok")
            idx = 1
            round++
        }
        while (idx < nodes.size) {
            val rNode = nodes[idx]
            val rTok = if (useIccs) rNode.move!!.iccs else rNode.moveChinese
            if (idx + 1 < nodes.size) {
                val bNode = nodes[idx + 1]
                val bTok = if (useIccs) bNode.move!!.iccs else bNode.moveChinese
                sb.appendLine("$round. $rTok $bTok")
            } else {
                sb.appendLine("$round. $rTok")
            }
            idx += 2
            round++
        }
        sb.appendLine(resultTag)
        return sb.toString()
    }

    private fun parseResultTag(raw: String?): String {
        val s = raw.orEmpty()
        return when {
            s.contains("1-0") || s.contains("先胜") || s.contains("红胜") -> "1-0"
            s.contains("0-1") || s.contains("先负") || s.contains("黑胜") -> "0-1"
            s.contains("0-0") || s.contains("1/2") || s.contains("和") -> "1/2-1/2"
            else -> "*"
        }
    }
}
