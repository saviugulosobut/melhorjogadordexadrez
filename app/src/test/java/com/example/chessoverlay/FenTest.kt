package com.example.chessoverlay

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FenTest {
    @Test
    fun acceptsPositionsPublishedByChessCom() {
        assertTrue(Fen.forEngine(Fen.START + " w KQkq - 0 1"))
        assertTrue(Fen.forEngine("rnbqkbnr/pppppppp/8/8/4P3/8/PPPP1PPP/RNBQKBNR b KQkq e3 0 1"))
        assertTrue(Fen.forEngine("rnbqkbnr/pp1ppppp/8/2p5/4P3/8/PPPP1PPP/RNBQKBNR w KQkq c6 0 2"))
    }

    @Test
    fun rejectsImpossiblePositionMetadata() {
        val kings = "4k3/8/8/8/8/8/8/4K3"
        assertTrue(Fen.forEngine("$kings w - - 0 1"))
        assertFalse(Fen.forEngine("$kings w K - 0 1"))
        assertFalse(Fen.forEngine("$kings b - e3 0 1"))
        assertFalse(Fen.forEngine("4k3/4R3/8/8/8/8/8/4K3 w - - 0 1"))
    }

    @Test
    fun rejectsMalformedFieldsAndExtraCommands() {
        assertFalse(Fen.forEngine(Fen.START + " x - - 0 1"))
        assertFalse(Fen.forEngine(Fen.START + " w - - 0 1\ngo infinite"))
        assertFalse(Fen.forEngine("4k3/8/8/8/8/8/X7/4K3 w - - 0 1"))
    }
}
