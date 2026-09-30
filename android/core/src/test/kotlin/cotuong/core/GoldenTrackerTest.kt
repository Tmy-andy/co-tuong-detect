package cotuong.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

// Replay chuỗi state do proto/run.py --dump-states ghi ra, so move list với out/<tag>.moves.json
class GoldenTrackerTest {
    private fun res(name: String) = javaClass.getResourceAsStream("/golden/$name")!!.bufferedReader().readText()

    private fun replay(tag: String) {
        val tracker = MoveTracker()
        for (line in res("$tag.states.jsonl").lineSequence().filter { it.isNotBlank() }) {
            val o = Json.parseToJsonElement(line).jsonObject
            val t = o["t"]!!.jsonPrimitive.content.toDouble()
            val rows = o["state"]!!.jsonArray.map { it.jsonPrimitive.content }
            tracker.feed(t, Board.fromRows(rows))
        }
        val expected = Json.parseToJsonElement(res("$tag.moves.json")).jsonObject["moves"]!!.jsonArray.map {
            val m = it.jsonObject
            "${m["side"]!!.jsonPrimitive.content} ${m["iccs"]!!.jsonPrimitive.content}"
        }
        val actual = tracker.moves.map { "${it.side} ${it.iccs}" }
        assertEquals(expected, actual, "move list khác Python ($tag)")
        val expectedResync = Json.parseToJsonElement(res("$tag.moves.json")).jsonObject["events"]!!.jsonArray.size
        assertEquals(expectedResync, tracker.events.size, "số resync khác Python ($tag)")
        assertEquals(tracker.moves.indices.toList(), tracker.timeline.filter { it.move >= 0 }.map { it.move }, "timeline thiếu nước ($tag)")
        assertEquals(tracker.committed, tracker.timeline.last().state, "timeline lệch state cuối ($tag)")
    }

    @Test fun app2() = replay("2")
    @Test fun thangCotay2() = replay("sample-thang-cotay-2")
    @Test fun benchYBta() = replay("bench-YBtaTnvGxug")
    @Test fun bench8OSp() = replay("bench-8OSpD1Lo-P8")
    @Test fun benchN6k0() = replay("bench-n6kOGwMqptY")

    @Test fun initialLegalMoves() {
        assertEquals(44, Board.legalMoves(Board.INITIAL, Board.RED).size)
    }

    @Test fun wxfNotation() {
        var s = Board.INITIAL
        val played = ArrayList<String>()
        for (m in listOf(Board.Move(7, 7, 4, 7), Board.Move(1, 0, 2, 2), Board.Move(7, 9, 6, 7), Board.Move(0, 0, 1, 0), Board.Move(8, 9, 8, 8), Board.Move(1, 0, 1, 1))) {
            played += Notation.wxf(s, m); s = Board.apply(s, m)
        }
        assertEquals(listOf("C2=5", "H2+3", "H2+3", "R1=2", "R1+1", "R2+1"), played)
        s = listOf(Board.Move(7, 7, 4, 7), Board.Move(1, 7, 1, 3), Board.Move(1, 3, 4, 3)).fold(Board.INITIAL, Board::apply)
        assertEquals("C-=4", Notation.wxf(s, Board.Move(4, 7, 5, 7)))
        assertEquals("C++2", Notation.wxf(s, Board.Move(4, 3, 4, 1)))
    }

    @Test fun twoPlySequence() {
        var s = Board.INITIAL
        s = Board.apply(s, Board.Move(7, 7, 4, 7))
        s = Board.apply(s, Board.Move(1, 0, 2, 2))
        val seq = Board.findSequence(Board.INITIAL, s, Board.RED, 2)!!
        assertEquals(listOf("r h2e2", "b b9c7"), seq.map { "${it.first} ${it.second.iccs}" })
    }
}
