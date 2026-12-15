package com.local.xqbridge.chess

import java.io.InputStream
import java.nio.ByteBuffer

/** Sorted position keys point into a compact, read-only list of continuations. */
class OpeningBook(input: InputStream) {
    private val data = ByteBuffer.wrap(input.readBytes())
    val limit = data.int
    private val keys = LongArray(data.int)
    private val offsets = IntArray(keys.size)

    init {
        for (i in keys.indices) {
            keys[i] = data.long
            offsets[i] = data.position()
            val count = data.get().toInt() and 255
            data.position(data.position() + count * 4)
        }
    }

    private fun choices(node: MoveNode): Map<ChessMove, Int> {
        val counts = mutableMapOf<ChessMove, Int>()
        // A symmetric position can be looked up twice. Keep the larger frequency, never double it.
        for (mirror in listOf(false, true)) {
            fun column(c: Int) = if (mirror) 8 - c else c
            var key = node.sideToMoveAfter.toLong()
            for (row in node.boardAfter) for (c in 0..8) {
                key = (key xor (row[column(c)] + 2).toLong()) * 1099511628211L
            }
            val index = keys.binarySearch(key)
            if (index < 0) continue
            var offset = offsets[index]
            repeat(data.get(offset++).toInt() and 255) {
                val id = data.getShort(offset).toInt()
                val count = data.getShort(offset + 2).toInt() and 65535
                offset += 4
                val from = id / 90
                val to = id % 90
                val move = ChessMove(column(from % 9), from / 9, column(to % 9), to / 9)
                counts[move] = maxOf(counts[move] ?: 0, count)
            }
        }
        return counts
    }

    sealed interface Result {
        data object NonStandard : Result
        data class Covered(val plies: Int) : Result
        data class NoContinuation(val plies: Int) : Result
        data class Outside(val node: MoveNode, val choices: Map<ChessMove, Int>) : Result
    }

    fun analyze(root: MoveNode): Result {
        if (root.sideToMoveAfter != XiangqiRules.SIDE_RED ||
            !root.boardAfter.contentDeepEquals(XiangqiRules.binitToBoard(XiangqiRules.STANDARD_BINIT))
        ) return Result.NonStandard
        var position = root
        while (position.ply < limit) {
            val next = position.children.firstOrNull { it.isMainline } ?: break
            val moves = choices(position)
            if (moves.isEmpty()) return Result.NoContinuation(position.ply)
            if (next.move !in moves) return Result.Outside(next, moves)
            position = next
        }
        return Result.Covered(position.ply)
    }
}
