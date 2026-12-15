package com.local.xqbridge

import com.local.xqbridge.chess.ChessMove
import com.local.xqbridge.chess.GameSession
import com.local.xqbridge.chess.XiangqiRules
import com.local.xqbridge.engine.EngineSnapshot
import com.local.xqbridge.engine.PvLine
import org.junit.Assert.*
import org.junit.Test

class ReviewTest {
    private val game = GameSession()
    private val gameJson = """{"userinfo":{"reduin":11,"blackuin":"22"},"moveinfo":{"movelist":"7747"}}"""

    @Test fun perspectiveMatchesAccountRegardlessOfWhoseTurnItIs() {
        assertTrue(game.loadFromTiantianJson(gameJson))
        assertEquals(XiangqiRules.SIDE_BLACK, game.playerSideFor(22))
        assertEquals(XiangqiRules.SIDE_RED, game.currentNode.sideToMoveAfter)
        assertTrue(game.stepNext())
        assertEquals(XiangqiRules.SIDE_BLACK, game.playerSideFor(22))
        assertEquals(XiangqiRules.SIDE_RED, game.playerSideFor(11))
        assertTrue(game.loadFromTiantianJson("""{"userinfo":{"reduin":"22","blackuin":11}}"""))
        assertEquals(XiangqiRules.SIDE_RED, game.playerSideFor(22))
    }

    @Test fun missingAmbiguousAndSpectatorAccountsHaveNoAssignedSide() {
        assertTrue(game.loadFromTiantianJson(gameJson))
        for (id in listOf(0L, 33L)) {
            assertNull(game.playerSideFor(id))
        }
        assertTrue(game.loadFromTiantianJson(gameJson.replace("22", "11")))
        assertNull(game.playerSideFor(11))
        assertTrue(game.loadFromTiantianJson("""{"moveinfo":{"firstnum":1}}"""))
        assertNull(game.playerSideFor(22))
    }

    @Test fun newBoardsDoNotInheritThePreviousPlayer() {
        assertTrue(game.loadFromTiantianJson(gameJson))
        assertTrue(game.loadFromFen(XiangqiRules.START_FEN))
        assertNull(game.playerSideFor(22))
        assertTrue(game.loadFromTiantianJson(gameJson))
        assertTrue(game.loadFromPgn("1. h2e2"))
        assertNull(game.playerSideFor(22))
        assertTrue(game.loadFromTiantianJson(gameJson))
        game.resetToStandardStart()
        assertNull(game.playerSideFor(22))
    }

    private fun line(rank: Int, move: ChessMove?) =
        PvLine(rank, 14, 42, null, move, null, emptyList(), "")

    private fun snapshot(vararg pvs: PvLine) =
        EngineSnapshot("", true, true, "", 14, 100, game.currentNode.id, pvs.toList())

    @Test fun onlyRankOneFromTheCurrentPositionIsPlayable() {
        val move = ChessMove(1, 7, 4, 7)
        val second = line(2, move)
        val id = game.currentNode.id
        assertNull(snapshot(second).topLineFor(id))
        assertNull(snapshot(line(1, null), second).topLineFor(id))
        val first = line(1, move)
        val live = snapshot(second, first)
        assertSame(first, live.topLineFor(id))
        assertEquals(14, live.topLineFor(id)?.depth)
        assertNotNull(game.playMove(move))
        assertNull(live.topLineFor(game.currentNode.id))
    }

    @Test fun recommendedMoveBranchesWithoutReplacingTheGame() {
        assertTrue(game.loadFromTiantianJson(gameJson))
        val original = game.rootNode.children.single()
        val move = ChessMove(1, 7, 4, 7)
        val live = snapshot(line(1, move))
        assertNotNull(game.playMove(live.topLineFor(game.currentNode.id)!!.firstMove!!))
        assertTrue(game.isInVariation())
        assertEquals(move, game.currentNode.move)
        assertTrue(game.backToMainline())
        assertSame(original, game.playMove(original.move!!))
    }
}
