package com.local.xqbridge.chess

import kotlin.math.abs

data class ChessMove(
    val fc: Int,
    val fr: Int,
    val tc: Int,
    val tr: Int
) {
    val iccs: String
        get() = "${('a'.code + fc).toChar()}${9 - fr}${('a'.code + tc).toChar()}${9 - tr}"
}

/**
 * Complete Chinese Chess (Xiangqi) rules engine, FEN validator, ICCS & Chinese move codec.
 *
 * Board coordinates:
 * - `col` in `0..8` (left to right from Red's view; `a..i` in ICCS)
 * - `row` in `0..9` (top to bottom; `0` = Black back rank / ICCS rank `9`, `9` = Red back rank / ICCS rank `0`)
 *
 * Piece codes:
 * - Empty: `-1`
 * - Red (`side = 1`): `0=兵(P), 1=炮(C), 2=马(N), 3=车(R), 4=相(B), 5=仕(A), 6=帅(K)`
 * - Black (`side = 2`): `7=卒(p), 8=炮(c), 9=马(n), 10=车(r), 11=象(b), 12=士(a), 13=将(k)`
 */
object XiangqiRules {

    const val SIDE_RED = 1
    const val SIDE_BLACK = 2

    const val START_FEN =
        "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR w - - 0 1"

    const val STANDARD_BINIT =
        "8979695949392919097717866646260600102030405060708012720323436383"

    private val binitIndexToPiece = intArrayOf(
        3, 2, 4, 5, 6, 5, 4, 2, 3,
        1, 1,
        0, 0, 0, 0, 0,
        10, 9, 11, 12, 13, 12, 11, 9, 10,
        8, 8,
        7, 7, 7, 7, 7
    )

    private val fenCharToPiece = mapOf(
        'P' to 0, 'C' to 1, 'N' to 2, 'R' to 3, 'B' to 4, 'A' to 5, 'K' to 6,
        'p' to 7, 'c' to 8, 'n' to 9, 'r' to 10, 'b' to 11, 'a' to 12, 'k' to 13
    )

    private val pieceToFenChar = fenCharToPiece.entries.associate { (k, v) -> v to k }

    private val pieceToCn = mapOf(
        0 to ("兵" to true), 1 to ("炮" to true), 2 to ("马" to true), 3 to ("车" to true),
        4 to ("相" to true), 5 to ("仕" to true), 6 to ("帅" to true),
        7 to ("卒" to false), 8 to ("炮" to false), 9 to ("马" to false), 10 to ("车" to false),
        11 to ("象" to false), 12 to ("士" to false), 13 to ("将" to false)
    )

    private const val RED_FILE_CHARS = "九八七六五四三二一"
    private const val RED_NUM_CHARS = "零一二三四五六七八九"
    private val straightPieces = setOf("车", "炮", "兵", "卒", "帅", "将")

    fun pieceSide(piece: Int): Int = when (piece) {
        in 0..6 -> SIDE_RED
        in 7..13 -> SIDE_BLACK
        else -> 0
    }

    fun oppositeSide(side: Int): Int = if (side == SIDE_RED) SIDE_BLACK else SIDE_RED

    fun pieceLabel(piece: Int): String = pieceToCn[piece]?.first ?: ""

    fun cloneBoard(board: Array<IntArray>): Array<IntArray> =
        Array(10) { r -> board[r].clone() }

    fun binitToBoard(binitRaw: String?): Array<IntArray> {
        val board = Array(10) { IntArray(9) { -1 } }
        val binit = if (!binitRaw.isNullOrEmpty() && binitRaw.length >= 64) binitRaw else STANDARD_BINIT
        for (idx in 0 until 32) {
            val cCh = binit[idx * 2]
            val rCh = binit[idx * 2 + 1]
            if (cCh in '0'..'8' && rCh in '0'..'9') {
                board[rCh - '0'][cCh - '0'] = binitIndexToPiece[idx]
            }
        }
        return board
    }

    data class ParsedFen(
        val board: Array<IntArray>,
        val sideToMove: Int,
        val normalizedFen: String
    )

    /**
     * Strictly parses & validates a Xiangqi FEN so invalid FENs can never crash Pikafish C++.
     */
    fun parseFenStrict(fenRaw: String): ParsedFen? {
        val trimmed = fenRaw.trim().removePrefix("FEN:").removePrefix("fen:").trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(Regex("\\s+"))
        val ranks = parts[0].split("/")
        if (ranks.size != 10) return null

        val board = Array(10) { IntArray(9) { -1 } }
        var redKings = 0
        var blackKings = 0

        for (r in 0 until 10) {
            var c = 0
            for (ch in ranks[r]) {
                if (ch in '1'..'9') {
                    c += (ch - '0')
                } else {
                    val p = fenCharToPiece[ch] ?: return null
                    if (c >= 9) return null
                    if (p == 6) {
                        if (c !in 3..5 || r !in 7..9) return null
                        redKings++
                    } else if (p == 13) {
                        if (c !in 3..5 || r !in 0..2) return null
                        blackKings++
                    }
                    board[r][c] = p
                    c++
                }
            }
            if (c != 9) return null
        }
        if (redKings != 1 || blackKings != 1) return null

        val stmToken = parts.getOrNull(1)?.lowercase() ?: "w"
        val side = when (stmToken) {
            "b" -> SIDE_BLACK
            "w", "r" -> SIDE_RED
            else -> return null
        }

        // Reject illegal position where opponent to move can immediately capture King
        // (including kings facing each other directly)
        if (kingsFacing(board)) return null
        if (isKingAttacked(board, oppositeSide(side))) return null

        val normFen = boardToFen(board, side)
        return ParsedFen(board, side, normFen)
    }

    fun boardToFen(board: Array<IntArray>, sideToMove: Int, moveNumber: Int = 1): String {
        val sb = StringBuilder()
        for (r in 0 until 10) {
            if (r > 0) sb.append('/')
            var empty = 0
            for (c in 0 until 9) {
                val p = board[r][c]
                if (p == -1) {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(pieceToFenChar[p] ?: 'P')
                }
            }
            if (empty > 0) sb.append(empty)
        }
        val stm = if (sideToMove == SIDE_BLACK) "b" else "w"
        sb.append(" $stm - - 0 ${moveNumber.coerceAtLeast(1)}")
        return sb.toString()
    }

    fun parseIccs(iccs: String): ChessMove? {
        val s = iccs.trim().lowercase()
        if (s.length < 4) return null
        val fc = s[0] - 'a'
        val fr = 9 - (s[1] - '0')
        val tc = s[2] - 'a'
        val tr = 9 - (s[3] - '0')
        if (fc !in 0..8 || tc !in 0..8 || fr !in 0..9 || tr !in 0..9) return null
        return ChessMove(fc, fr, tc, tr)
    }

    fun applyMove(board: Array<IntArray>, move: ChessMove): Array<IntArray> {
        val next = cloneBoard(board)
        next[move.tr][move.tc] = next[move.fr][move.fc]
        next[move.fr][move.fc] = -1
        return next
    }

    fun kingsFacing(board: Array<IntArray>): Boolean {
        var rkCol = -1
        var rkRow = -1
        var bkCol = -1
        var bkRow = -1
        for (r in 0..2) {
            for (c in 3..5) {
                if (board[r][c] == 13) {
                    bkCol = c; bkRow = r
                }
            }
        }
        for (r in 7..9) {
            for (c in 3..5) {
                if (board[r][c] == 6) {
                    rkCol = c; rkRow = r
                }
            }
        }
        if (rkCol == -1 || bkCol == -1 || rkCol != bkCol) return false
        for (r in (bkRow + 1) until rkRow) {
            if (board[r][rkCol] != -1) return false
        }
        return true
    }

    fun isKingAttacked(board: Array<IntArray>, kingSide: Int): Boolean {
        if (kingsFacing(board)) return true
        val targetKing = if (kingSide == SIDE_RED) 6 else 13
        var kc = -1
        var kr = -1
        for (r in 0 until 10) {
            for (c in 0 until 9) {
                if (board[r][c] == targetKing) {
                    kc = c; kr = r
                    break
                }
            }
            if (kc != -1) break
        }
        if (kc == -1) return true

        val enemyRook = if (kingSide == SIDE_RED) 10 else 3
        val enemyCannon = if (kingSide == SIDE_RED) 8 else 1
        val enemyKnight = if (kingSide == SIDE_RED) 9 else 2
        val enemyPawn = if (kingSide == SIDE_RED) 7 else 0

        // 1. Rook & Cannon orthogonal rays
        val dirs = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
        for (d in dirs) {
            var c = kc + d[0]
            var r = kr + d[1]
            var screens = 0
            while (c in 0..8 && r in 0..9) {
                val p = board[r][c]
                if (p != -1) {
                    if (screens == 0) {
                        if (p == enemyRook) return true
                        screens = 1
                    } else {
                        if (p == enemyCannon) return true
                        break
                    }
                }
                c += d[0]
                r += d[1]
            }
        }

        // 2. Enemy Knight attacks (check candidate knight squares and their leg square)
        val knightOffsets = arrayOf(
            intArrayOf(-2, -1, -1, -1), intArrayOf(-2, 1, -1, 1),
            intArrayOf(2, -1, 1, -1), intArrayOf(2, 1, 1, 1),
            intArrayOf(-1, -2, -1, -1), intArrayOf(1, -2, 1, -1),
            intArrayOf(-1, 2, -1, 1), intArrayOf(1, 2, 1, 1)
        )
        for (ko in knightOffsets) {
            val nc = kc + ko[0]
            val nr = kr + ko[1]
            if (nc in 0..8 && nr in 0..9 && board[nr][nc] == enemyKnight) {
                // Knight at (nc, nr) jumps to (kc, kr): leg is orthogonal 1 step from (nc, nr)
                val dc = kc - nc
                val dr = kr - nr
                val legC = nc + if (abs(dc) == 2) dc / 2 else 0
                val legR = nr + if (abs(dr) == 2) dr / 2 else 0
                if (board[legR][legC] == -1) return true
            }
        }

        // 3. Enemy Pawn attacks
        // Enemy Black pawn moves +1 in row, or sideways when row >= 5; Enemy Red pawn moves -1 in row, or sideways when row <= 4.
        val forwardFromEnemy = if (kingSide == SIDE_RED) -1 else 1 // square where enemy pawn comes from
        val pr = kr + forwardFromEnemy
        if (pr in 0..9 && board[pr][kc] == enemyPawn) return true
        if (kc - 1 >= 0 && board[kr][kc - 1] == enemyPawn) return true
        if (kc + 1 <= 8 && board[kr][kc + 1] == enemyPawn) return true

        return false
    }

    fun generateLegalMoves(board: Array<IntArray>, sideToMove: Int): List<ChessMove> {
        val result = ArrayList<ChessMove>(48)
        for (r in 0 until 10) {
            for (c in 0 until 9) {
                val p = board[r][c]
                if (pieceSide(p) == sideToMove) {
                    generatePiecePseudoMoves(board, c, r, p, sideToMove, result)
                }
            }
        }
        return result.filter { mv ->
            val next = applyMove(board, mv)
            !isKingAttacked(next, sideToMove)
        }
    }

    fun generateLegalMovesFrom(board: Array<IntArray>, fc: Int, fr: Int): List<ChessMove> {
        val p = board[fr][fc]
        val side = pieceSide(p)
        if (side == 0) return emptyList()
        val pseudo = ArrayList<ChessMove>(18)
        generatePiecePseudoMoves(board, fc, fr, p, side, pseudo)
        return pseudo.filter { mv ->
            val next = applyMove(board, mv)
            !isKingAttacked(next, side)
        }
    }

    private fun generatePiecePseudoMoves(
        board: Array<IntArray>,
        fc: Int,
        fr: Int,
        piece: Int,
        side: Int,
        out: MutableList<ChessMove>
    ) {
        fun canLand(tc: Int, tr: Int): Boolean {
            if (tc !in 0..8 || tr !in 0..9) return false
            return pieceSide(board[tr][tc]) != side
        }

        when (piece) {
            6, 13 -> { // King
                val rMin = if (side == SIDE_RED) 7 else 0
                val rMax = if (side == SIDE_RED) 9 else 2
                val dirs = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
                for (d in dirs) {
                    val tc = fc + d[0]
                    val tr = fr + d[1]
                    if (tc in 3..5 && tr in rMin..rMax && canLand(tc, tr)) {
                        out.add(ChessMove(fc, fr, tc, tr))
                    }
                }
            }
            5, 12 -> { // Advisor
                val rMin = if (side == SIDE_RED) 7 else 0
                val rMax = if (side == SIDE_RED) 9 else 2
                val dirs = arrayOf(intArrayOf(1, 1), intArrayOf(1, -1), intArrayOf(-1, 1), intArrayOf(-1, -1))
                for (d in dirs) {
                    val tc = fc + d[0]
                    val tr = fr + d[1]
                    if (tc in 3..5 && tr in rMin..rMax && canLand(tc, tr)) {
                        out.add(ChessMove(fc, fr, tc, tr))
                    }
                }
            }
            4, 11 -> { // Elephant
                val rMin = if (side == SIDE_RED) 5 else 0
                val rMax = if (side == SIDE_RED) 9 else 4
                val dirs = arrayOf(intArrayOf(2, 2), intArrayOf(2, -2), intArrayOf(-2, 2), intArrayOf(-2, -2))
                for (d in dirs) {
                    val tc = fc + d[0]
                    val tr = fr + d[1]
                    val ec = fc + d[0] / 2
                    val er = fr + d[1] / 2
                    if (tc in 0..8 && tr in rMin..rMax && board[er][ec] == -1 && canLand(tc, tr)) {
                        out.add(ChessMove(fc, fr, tc, tr))
                    }
                }
            }
            2, 9 -> { // Knight
                val jumps = arrayOf(
                    intArrayOf(1, -2, 0, -1), intArrayOf(-1, -2, 0, -1),
                    intArrayOf(1, 2, 0, 1), intArrayOf(-1, 2, 0, 1),
                    intArrayOf(2, -1, 1, 0), intArrayOf(2, 1, 1, 0),
                    intArrayOf(-2, -1, -1, 0), intArrayOf(-2, 1, -1, 0)
                )
                for (j in jumps) {
                    val lc = fc + j[2]
                    val lr = fr + j[3]
                    val tc = fc + j[0]
                    val tr = fr + j[1]
                    if (lc in 0..8 && lr in 0..9 && board[lr][lc] == -1 && canLand(tc, tr)) {
                        out.add(ChessMove(fc, fr, tc, tr))
                    }
                }
            }
            3, 10 -> { // Rook
                val dirs = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
                for (d in dirs) {
                    var tc = fc + d[0]
                    var tr = fr + d[1]
                    while (tc in 0..8 && tr in 0..9) {
                        val target = board[tr][tc]
                        if (target == -1) {
                            out.add(ChessMove(fc, fr, tc, tr))
                        } else {
                            if (pieceSide(target) != side) out.add(ChessMove(fc, fr, tc, tr))
                            break
                        }
                        tc += d[0]
                        tr += d[1]
                    }
                }
            }
            1, 8 -> { // Cannon
                val dirs = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))
                for (d in dirs) {
                    var tc = fc + d[0]
                    var tr = fr + d[1]
                    var jumped = false
                    while (tc in 0..8 && tr in 0..9) {
                        val target = board[tr][tc]
                        if (!jumped) {
                            if (target == -1) {
                                out.add(ChessMove(fc, fr, tc, tr))
                            } else {
                                jumped = true
                            }
                        } else if (target != -1) {
                            if (pieceSide(target) != side) {
                                out.add(ChessMove(fc, fr, tc, tr))
                            }
                            break
                        }
                        tc += d[0]
                        tr += d[1]
                    }
                }
            }
            0, 7 -> { // Pawn
                val dr = if (side == SIDE_RED) -1 else 1
                if (canLand(fc, fr + dr)) {
                    out.add(ChessMove(fc, fr, fc, fr + dr))
                }
                val crossedRiver = if (side == SIDE_RED) fr <= 4 else fr >= 5
                if (crossedRiver) {
                    if (canLand(fc - 1, fr)) out.add(ChessMove(fc, fr, fc - 1, fr))
                    if (canLand(fc + 1, fr)) out.add(ChessMove(fc, fr, fc + 1, fr))
                }
            }
        }
    }

    fun moveToChinese(board: Array<IntArray>, move: ChessMove): String =
        moveToChinese(board, move.fc, move.fr, move.tc, move.tr)

    fun moveToChinese(board: Array<IntArray>, fc: Int, fr: Int, tc: Int, tr: Int): String {
        val piece = board[fr][fc]
        val info = pieceToCn[piece] ?: return ChessMove(fc, fr, tc, tr).iccs
        val (name, isRed) = info

        val dr = tr - fr
        val action: String
        val dest: String
        if (dr == 0) {
            action = "平"
            dest = if (isRed) RED_FILE_CHARS[tc].toString() else (tc + 1).toString()
        } else {
            val isForward = if (isRed) dr < 0 else dr > 0
            action = if (isForward) "进" else "退"
            dest = if (name in straightPieces) {
                val step = abs(dr)
                if (isRed) RED_NUM_CHARS[step].toString() else step.toString()
            } else {
                if (isRed) RED_FILE_CHARS[tc].toString() else (tc + 1).toString()
            }
        }

        val sameFileRows = (0 until 10).filter { board[it][fc] == piece }
        if (piece in setOf(0, 1, 2, 3, 7, 8, 9, 10) && sameFileRows.size >= 2) {
            val ordered = if (isRed) sameFileRows.sorted() else sameFileRows.sortedDescending()
            val rankIdx = ordered.indexOf(fr)

            if (piece == 0 || piece == 7) {
                val otherMulti = mutableListOf<Pair<Int, Int>>()
                for (c in 0 until 9) {
                    if (c == fc) continue
                    val cnt = (0 until 10).count { board[it][c] == piece }
                    if (cnt >= 2) otherMulti.add(c to cnt)
                }
                if (otherMulti.isNotEmpty()) {
                    var totalIdx = rankIdx
                    for ((c, cnt) in otherMulti) {
                        if ((isRed && c > fc) || (!isRed && c < fc)) totalIdx += cnt
                    }
                    val prefix = if (isRed) "一二三四五"[totalIdx].toString() else (totalIdx + 1).toString()
                    return "$prefix$name$action$dest"
                }
            }

            val prefix = when (sameFileRows.size) {
                2 -> if (rankIdx == 0) "前" else "后"
                3 -> arrayOf("前", "中", "后")[rankIdx]
                else -> if (isRed) "一二三四五"[rankIdx].toString() else (rankIdx + 1).toString()
            }
            return "$prefix$name$action$dest"
        }

        val fileStr = if (isRed) RED_FILE_CHARS[fc].toString() else (fc + 1).toString()
        return "$name$fileStr$action$dest"
    }

    private fun normalizeCnToken(raw: String): String {
        val sb = StringBuilder()
        for (ch in raw.trim()) {
            val mapped = when (ch) {
                in '０'..'９' -> ('0'.code + (ch.code - '０'.code)).toChar()
                '車' -> '车'
                '馬' -> '马'
                '砲', '包' -> '炮'
                '將' -> '将'
                '帥' -> '帅'
                '進' -> '进'
                '後' -> '后'
                '象', '相' -> '象'
                '士', '仕' -> '士'
                '卒', '兵' -> '兵'
                '一' -> '1'; '二' -> '2'; '三' -> '3'; '四' -> '4'; '五' -> '5'
                '六' -> '6'; '七' -> '7'; '八' -> '8'; '九' -> '9'
                else -> ch
            }
            sb.append(mapped)
        }
        return sb.toString()
    }

    /**
     * Resolves either an ICCS token (`h2e2`) or a Chinese notation token (`炮二平五` / `马８进７`)
     * into a legal `ChessMove` on `board`.
     */
    fun parseMoveToken(board: Array<IntArray>, sideToMove: Int, token: String): ChessMove? {
        val legal = generateLegalMoves(board, sideToMove)
        parseIccs(token)?.let { cand ->
            return legal.firstOrNull { it == cand }
        }
        val normTarget = normalizeCnToken(token)
        if (normTarget.length < 4) return null
        return legal.firstOrNull { mv ->
            normalizeCnToken(moveToChinese(board, mv)) == normTarget
        }
    }

    /**
     * Formats an ICCS PV list (e.g. `["h2e2", "h9g7", ...]`) into readable Chinese moves.
     */
    fun formatPvToChinese(
        startBoard: Array<IntArray>,
        iccsMoves: List<String>,
        maxPlies: Int = 8
    ): String {
        var cur = cloneBoard(startBoard)
        val out = ArrayList<String>()
        for (iccs in iccsMoves.take(maxPlies)) {
            val mv = parseIccs(iccs) ?: break
            if (cur[mv.fr][mv.fc] == -1) break
            out.add(moveToChinese(cur, mv))
            cur = applyMove(cur, mv)
        }
        return out.joinToString(" ")
    }
}
