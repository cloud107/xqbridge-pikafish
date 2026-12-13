package com.local.xqbridge

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.Inflater
import kotlin.math.abs

/**
 * Lossless converter from Tiantian Xiangqi `DataInfo.sData` JSON (or Zlib `sZipData`)
 * into standard Chinese Chess PGN (Chinese notation or ICCS notation, Pikafish / 象棋鱼 compatible).
 */
object XiangqiPgnConverter {

    private const val STANDARD_BINIT =
        "8979695949392919097717866646260600102030405060708012720323436383"
    private const val STANDARD_FEN_BOARD =
        "rnbakabnr/9/1c5c1/p1p1p1p1p/9/9/P1P1P1P1P/1C5C1/9/RNBAKABNR"

    private val binitIndexToPiece = intArrayOf(
        3, 2, 4, 5, 6, 5, 4, 2, 3,
        1, 1,
        0, 0, 0, 0, 0,
        10, 9, 11, 12, 13, 12, 11, 9, 10,
        8, 8,
        7, 7, 7, 7, 7
    )

    private val pieceToFen = mapOf(
        0 to 'P', 1 to 'C', 2 to 'N', 3 to 'R', 4 to 'B', 5 to 'A', 6 to 'K',
        7 to 'p', 8 to 'c', 9 to 'n', 10 to 'r', 11 to 'b', 12 to 'a', 13 to 'k'
    )

    private val pieceToCn = mapOf(
        0 to ("兵" to true), 1 to ("炮" to true), 2 to ("马" to true), 3 to ("车" to true),
        4 to ("相" to true), 5 to ("仕" to true), 6 to ("帅" to true),
        7 to ("卒" to false), 8 to ("炮" to false), 9 to ("马" to false), 10 to ("车" to false),
        11 to ("象" to false), 12 to ("士" to false), 13 to ("将" to false)
    )

    private const val RED_FILE_CHARS = "九八七六五四三二一"
    private const val RED_NUM_CHARS = "零一二三四五六七八九"
    private val straightPieces = setOf("车", "炮", "兵", "卒", "帅", "将")

    enum class NotationFormat(val pgnTag: String, val label: String) {
        CHINESE("Chinese", "中文纵线"),
        ICCS("ICCS", "ICCS 坐标")
    }

    data class ConvertResult(
        val pgn: String,
        val initialFen: String,
        val totalPlies: Int,
        val title: String,
        val redName: String,
        val blackName: String,
        val resultTag: String
    )

    fun inflateZlib(compressed: ByteArray): String {
        val inflater = Inflater()
        inflater.setInput(compressed)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        try {
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count > 0) {
                    out.write(buf, 0, count)
                } else if (inflater.needsInput() || inflater.needsDictionary()) {
                    break
                }
            }
        } finally {
            inflater.end()
        }
        return out.toString(StandardCharsets.UTF_8.name())
    }

    private fun binitToBoard(binitRaw: String?): Array<IntArray> {
        val board = Array(10) { IntArray(9) { -1 } }
        val binit = if (!binitRaw.isNullOrEmpty() && binitRaw.length >= 64) binitRaw else STANDARD_BINIT
        for (idx in 0 until 32) {
            val cCh = binit[idx * 2]
            val rCh = binit[idx * 2 + 1]
            if (cCh in '0'..'8' && rCh in '0'..'9') {
                val col = cCh - '0'
                val row = rCh - '0'
                board[row][col] = binitIndexToPiece[idx]
            }
        }
        return board
    }

    private fun boardToFen(board: Array<IntArray>, sideToMove: String): String {
        val rows = ArrayList<String>(10)
        for (r in 0 until 10) {
            var empty = 0
            val sb = StringBuilder()
            for (c in 0 until 9) {
                val p = board[r][c]
                if (p == -1) {
                    empty++
                } else {
                    if (empty > 0) {
                        sb.append(empty)
                        empty = 0
                    }
                    sb.append(pieceToFen[p] ?: '?')
                }
            }
            if (empty > 0) sb.append(empty)
            rows.add(sb.toString())
        }
        return "${rows.joinToString("/")} $sideToMove - - 0 1"
    }

    private fun moveToIccs(fc: Int, fr: Int, tc: Int, tr: Int): String {
        val fFile = ('a'.code + fc).toChar()
        val tFile = ('a'.code + tc).toChar()
        return "$fFile${9 - fr}$tFile${9 - tr}"
    }

    private fun moveToChinese(board: Array<IntArray>, fc: Int, fr: Int, tc: Int, tr: Int): String {
        val piece = board[fr][fc]
        val info = pieceToCn[piece] ?: return moveToIccs(fc, fr, tc, tr)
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

    private fun parseResultTag(raw: String?): String {
        val s = raw.orEmpty()
        return when {
            s.contains("1-0") || s.contains("先胜") || s.contains("红胜") -> "1-0"
            s.contains("0-1") || s.contains("先负") || s.contains("黑胜") -> "0-1"
            s.contains("0-0") || s.contains("1/2") || s.contains("和") -> "1/2-1/2"
            else -> "*"
        }
    }

    fun convertJsonToPgn(
        jsonText: String,
        format: NotationFormat = NotationFormat.CHINESE,
        fallbackTitle: String = "",
        fallbackDesc: String = "",
        fallbackRed: String = "",
        fallbackBlack: String = "",
        fallbackResult: String = ""
    ): ConvertResult {
        val root = JSONObject(jsonText)
        val moveInfo = root.optJSONObject("moveinfo") ?: JSONObject()
        val userInfo = root.optJSONObject("userinfo") ?: JSONObject()

        val binit = moveInfo.optString("binit", STANDARD_BINIT)
        val movelist = moveInfo.optString("movelist", "").trim()
        val firstNum = moveInfo.optInt("firstnum", 0)
        val sideToMove = if (firstNum == 1) "b" else "w"

        val board = binitToBoard(binit)
        val initialFen = boardToFen(board, sideToMove)
        val isStandard = initialFen == "$STANDARD_FEN_BOARD w - - 0 1"

        val title = root.optString("title").ifBlank { fallbackTitle }.ifBlank { "天天象棋对局" }
        val redName = userInfo.optString("redname").ifBlank { fallbackRed }.ifBlank { "红方" }
        val blackName = userInfo.optString("blackname").ifBlank { fallbackBlack }.ifBlank { "黑方" }
        val resultTag = parseResultTag(
            root.optString("result").ifBlank { fallbackResult }.ifBlank { fallbackDesc }
        )

        val moves = ArrayList<String>()
        var i = 0
        while (i + 3 < movelist.length) {
            val c0 = movelist[i]
            val c1 = movelist[i + 1]
            val c2 = movelist[i + 2]
            val c3 = movelist[i + 3]
            if (c0 !in '0'..'8' || c1 !in '0'..'9' || c2 !in '0'..'8' || c3 !in '0'..'9') break
            val fc = c0 - '0'
            val fr = c1 - '0'
            val tc = c2 - '0'
            val tr = c3 - '0'
            val mv = when (format) {
                NotationFormat.ICCS -> moveToIccs(fc, fr, tc, tr)
                NotationFormat.CHINESE -> moveToChinese(board, fc, fr, tc, tr)
            }
            moves.add(mv)
            board[tr][tc] = board[fr][fc]
            board[fr][fc] = -1
            i += 4
        }

        val dateStr = SimpleDateFormat("yyyy.MM.dd", Locale.US).format(Date())
        val sb = StringBuilder()
        sb.appendLine("[Game \"Chinese Chess\"]")
        sb.appendLine("[Event \"$title\"]")
        sb.appendLine("[Site \"天天象棋\"]")
        sb.appendLine("[Date \"$dateStr\"]")
        sb.appendLine("[Red \"$redName\"]")
        sb.appendLine("[Black \"$blackName\"]")
        sb.appendLine("[Result \"$resultTag\"]")
        sb.appendLine("[Format \"${format.pgnTag}\"]")
        if (!isStandard) {
            sb.appendLine("[FEN \"$initialFen\"]")
        }
        sb.appendLine()

        var idx = 0
        var round = 1
        if (sideToMove == "b" && moves.isNotEmpty()) {
            sb.appendLine("$round. ... ${moves[0]}")
            idx = 1
            round++
        }
        while (idx < moves.size) {
            val redMv = moves[idx]
            if (idx + 1 < moves.size) {
                sb.appendLine("$round. $redMv ${moves[idx + 1]}")
            } else {
                sb.appendLine("$round. $redMv")
            }
            idx += 2
            round++
        }
        sb.appendLine(resultTag)

        return ConvertResult(
            pgn = sb.toString(),
            initialFen = initialFen,
            totalPlies = moves.size,
            title = title,
            redName = redName,
            blackName = blackName,
            resultTag = resultTag
        )
    }
}
