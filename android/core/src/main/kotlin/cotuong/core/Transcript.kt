package cotuong.core

// Shareable one-line game record: start position, ICCS moves, "<n" back to the position after move n, "=" + position for a re-read
object Transcript {
    const val TAG = "#cotuong1"

    fun encode(timeline: List<MoveTracker.Snapshot>, moves: List<MoveTracker.MoveRecord>): String {
        val out = StringBuilder(TAG)
        // Move counts renumbered over the moves actually in the timeline (hand corrections can orphan records)
        val count = HashMap<Int, Int>().apply { put(0, 0) }
        var n = 0
        timeline.forEachIndexed { i, s ->
            out.append(' ')
            when {
                i == 0 -> out.append(s.state)
                s.move >= 0 -> { out.append(moves[s.move].move.iccs); n++; count[s.move + 1] = n }
                s.backTo != null -> out.append('<').append(count[s.backTo] ?: s.backTo)
                else -> out.append('=').append(s.state)
            }
        }
        return out.toString()
    }

    // Timeline and moves from the record in `text` (it ends at the first word that is not a step); null when absent or not replayable
    fun decode(text: String): Pair<List<MoveTracker.Snapshot>, List<MoveTracker.MoveRecord>>? {
        val tokens = text.substringAfter(TAG, "").trim().split(Regex("\\s+")).takeIf { text.contains(TAG) } ?: return null
        val start = tokens.firstOrNull()?.takeIf { it.length == Board.FILES * Board.RANKS } ?: return null
        val timeline = arrayListOf(MoveTracker.Snapshot(0.0, start, -1, false))
        val moves = ArrayList<MoveTracker.MoveRecord>()
        val after = hashMapOf(0 to start)
        var cur = start
        for ((i, tk) in tokens.drop(1).withIndex()) {
            val t = i + 1.0
            when {
                tk.startsWith("<") -> {
                    val back = tk.drop(1).toIntOrNull() ?: return null
                    cur = after[back] ?: return null
                    timeline += MoveTracker.Snapshot(t, cur, -1, true, back)
                }
                tk.startsWith("=") && tk.length == Board.FILES * Board.RANKS + 1 -> {
                    cur = tk.drop(1)
                    after[moves.size] = cur
                    timeline += MoveTracker.Snapshot(t, cur, -1, true)
                }
                tk.length == 4 && tk[0] in 'a'..'i' && tk[1].isDigit() && tk[2] in 'a'..'i' && tk[3].isDigit() -> {
                    val m = Board.Move(tk[0] - 'a', 9 - (tk[1] - '0'), tk[2] - 'a', 9 - (tk[3] - '0'))
                    val p = Board.at(cur, m.f1, m.r1)
                    if (!Board.isPiece(p)) return null
                    moves += MoveTracker.MoveRecord(t, Board.sideOf(p), m, "")
                    cur = Board.apply(cur, m)
                    after[moves.size] = cur
                    timeline += MoveTracker.Snapshot(t, cur, moves.size - 1, false)
                }
                else -> break
            }
        }
        return timeline to moves
    }
}
