package cotuong.core

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

// Shared game records replay to the same positions and move list
class TranscriptTest {
    private fun mv(s: String) = Board.Move(s[0] - 'a', 9 - (s[1] - '0'), s[2] - 'a', 9 - (s[3] - '0'))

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

    @Test fun roundTripWithTakebackAndReread() {
        val (g, moves) = game("h2e2", "h9g7", "h0g2")
        val reread = Board.apply(g[1].state, mv("b0c2"))
        val tl = g + MoveTracker.Snapshot(4.0, g[1].state, -1, true, 1) + MoveTracker.Snapshot(5.0, reread, -1, true)
        val text = "1. C2=5 H8+7\n" + Transcript.encode(tl, moves) + "\n"
        val (out, outMoves) = Transcript.decode(text)!!
        assertEquals(tl.map { it.state }, out.map { it.state })
        assertEquals(moves.map { it.move }, outMoves.map { it.move })
        assertEquals(1, out[4].backTo)
    }

    @Test fun correctedTimelineRenumbersMoves() {
        val (tl, moves) = game("h2e2", "a0a1", "h9g7", "h0g2")
        val (fixed, fixedMoves) = correctTimeline(tl, moves, 2, null)
        val (out, outMoves) = Transcript.decode(Transcript.encode(fixed, fixedMoves))!!
        assertEquals(fixed.map { it.state }, out.map { it.state })
        assertEquals(3, outMoves.size)
    }

    @Test fun recordPastedOnOneLineWithTrailingText() {
        val (tl, moves) = game("h2e2", "h9g7")
        val text = "Cờ Tướng - Ván 1 1. C2=5 H8+7 " + Transcript.encode(tl, moves) + " Mở bằng app Cờ Tướng để xem lại ván này."
        assertEquals(2, Transcript.decode(text)!!.second.size)
    }

    @Test fun rejectsTextWithoutRecord() {
        assertNull(Transcript.decode("https://www.youtube.com/watch?v=abc"))
    }
}
