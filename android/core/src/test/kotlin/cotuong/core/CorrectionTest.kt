package cotuong.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

// Hand corrections of a recognized move list: later moves are replayed on the corrected position
class CorrectionTest {
    private fun mv(s: String) = Board.Move(s[0] - 'a', 9 - (s[1] - '0'), s[2] - 'a', 9 - (s[3] - '0'))

    // Timeline of a plain game from the opening: start snapshot, then one snapshot per move
    private fun game(vararg iccs: String): Pair<List<MoveTracker.Snapshot>, List<MoveTracker.MoveRecord>> {
        var cur = Board.INITIAL
        val tl = arrayListOf(MoveTracker.Snapshot(0.0, cur, -1, false))
        val moves = ArrayList<MoveTracker.MoveRecord>()
        iccs.forEachIndexed { i, s ->
            val m = mv(s)
            moves += MoveTracker.MoveRecord(i + 1.0, Board.sideOf(Board.at(cur, m.f1, m.r1)), m, "")
            cur = Board.apply(cur, m)
            tl += MoveTracker.Snapshot(i + 1.0, cur, i, false)
        }
        return tl to moves
    }

    private fun play(vararg iccs: String) = iccs.fold(Board.INITIAL) { s, m -> Board.apply(s, mv(m)) }

    @Test fun replaceReplaysLaterMoves() {
        val (tl, moves) = game("b2e2", "h9g7", "h0g2")
        val (out, mv2) = correctTimeline(tl, moves, 1, mv("h2e2"))
        assertEquals(play("h2e2", "h9g7", "h0g2"), out.last().state)
        assertEquals("h2e2", mv2[0].move.iccs)
        assertEquals(4, out.size)
    }

    @Test fun laterMoveNoLongerLegalBecomesReread() {
        val (tl, moves) = game("h2e2", "h9g7", "e2e6")
        val (out, _) = correctTimeline(tl, moves, 1, mv("h2i2"))
        assertEquals(play("h2i2", "h9g7"), out[2].state)
        assertEquals(-1, out[3].move)
        assertEquals(true, out[3].resync)
        assertEquals(tl[3].state, out[3].state)
    }

    @Test fun deleteSpuriousMove() {
        val (tl, moves) = game("h2e2", "a0a1", "h9g7", "h0g2")
        val (out, _) = correctTimeline(tl, moves, 2, null)
        assertEquals(4, out.size)
        assertEquals(play("h2e2", "h9g7", "h0g2"), out.last().state)
    }

    @Test fun takebackUsesCorrectedPosition() {
        val (g, moves) = game("b2e2", "h9g7", "h0g2")
        // The video goes back to the position after move 1, then replays move 3
        val tl = g + MoveTracker.Snapshot(4.0, g[1].state, -1, true, 1) +
            MoveTracker.Snapshot(5.0, Board.apply(g[1].state, mv("h9g7")), 1, false)
        val (out, _) = correctTimeline(tl, moves, 1, mv("h2e2"))
        assertEquals(play("h2e2"), out[4].state)
        assertEquals(play("h2e2", "h9g7"), out[5].state)
    }
}
