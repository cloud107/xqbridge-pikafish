package com.local.xqbridge

import com.local.xqbridge.chess.*
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class OpeningBookTest {
    private val book = File("src/main/assets/openings.bin").inputStream().use { OpeningBook(it) }
    private val game = GameSession()

    @Test fun commonOpeningAndItsMirrorAreCovered() {
        for (line in listOf("1. h2e2 h9g7 2. h0g2 i9h9", "1. b2e2 b9c7 2. b0c2 a9b9")) {
            assertTrue(game.loadFromPgn(line))
            assertEquals(OpeningBook.Result.Covered(4), book.analyze(game.rootNode))
        }
    }

    @Test fun identifiesFirstMissingMoveAndKeepsTheMainline() {
        assertTrue(game.loadFromPgn("1. h2e2 h9g7 2. h0g2 i9h9"))
        game.stepLast()
        val before = game.currentNode
        val moves = XiangqiRules.generateLegalMoves(before.boardAfter, before.sideToMoveAfter)
        for (move in moves) {
            val candidate = GameSession()
            assertTrue(candidate.loadFromPgn("1. h2e2 h9g7 2. h0g2 i9h9 3. ${move.iccs}"))
            val report = book.analyze(candidate.rootNode)
            if (report !is OpeningBook.Result.Outside) continue
            assertEquals(5, report.node.ply)
            assertEquals(move, report.node.move)
            assertTrue(report.choices.keys.all { it in moves })
            assertTrue(report.choices.isNotEmpty())
            assertFalse(report.choices.containsKey(move))
            candidate.jumpToNode(report.node.parent!!)
            candidate.playMove(report.choices.keys.first())
            assertTrue(candidate.isInVariation())
            assertEquals(report, book.analyze(candidate.rootNode))
            return
        }
        fail("Expected at least one unrecorded continuation")
    }

    @Test fun identifiesBlackWhenRedFollowedTheBook() {
        assertTrue(game.loadFromPgn("1. h2e2 h9g7 2. h0g2 i9h9 3. i0h0 e9e8"))
        val result = book.analyze(game.rootNode) as OpeningBook.Result.Outside
        assertEquals(6, result.node.ply)
        assertEquals(XiangqiRules.SIDE_BLACK, result.node.parent!!.sideToMoveAfter)
    }

    @Test fun videoExampleReachesTheAdvertisedDecision() {
        assertTrue(game.loadFromPgn(File("../docs/Example.pgn").readText()))
        assertEquals(19, game.getMainlinePlyCount())
        val result = book.analyze(game.rootNode) as OpeningBook.Result.Outside
        assertEquals(11, result.node.ply)
        assertEquals("车二退二", result.node.moveChinese)
        assertEquals("h6g6", result.choices.keys.single().iccs)
        val before = result.node.parent!!
        game.jumpToNode(before)
        for (step in listOf("h6h9", "g7h9", "b0c2")) {
            assertNotNull(game.playMove(XiangqiRules.parseIccs(step)!!))
        }
        assertTrue(game.backToMainline())
        assertSame(before, game.currentNode)
        assertTrue(game.stepNext())
        assertSame(result.node, game.currentNode)
    }

    @Test fun doesNotBlameEitherPlayerWithoutCoverage() {
        assertEquals(OpeningBook.Result.Covered(0), book.analyze(game.rootNode))
        val empty = OpeningBook(byteArrayOf(0,0,0,24,0,0,0,0).inputStream())
        assertTrue(game.loadFromPgn("1. h2e2"))
        assertEquals(OpeningBook.Result.NoContinuation(0), empty.analyze(game.rootNode))
        assertTrue(game.loadFromFen(XiangqiRules.START_FEN.replace(" w ", " b ")))
        assertEquals(OpeningBook.Result.NonStandard, book.analyze(game.rootNode))
    }
}
