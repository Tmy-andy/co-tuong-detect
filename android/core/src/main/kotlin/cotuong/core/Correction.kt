package cotuong.core

// Replace (or delete when move is null) the move at timeline step `step`, then replay later moves on the corrected position
fun correctTimeline(
    timeline: List<MoveTracker.Snapshot>, moves: List<MoveTracker.MoveRecord>, step: Int, move: Board.Move?,
): Pair<List<MoveTracker.Snapshot>, List<MoveTracker.MoveRecord>> {
    val snap = timeline[step]
    val before = timeline[step - 1].state
    // Position after each move count, as takebacks refer to them
    val after = HashMap<Int, String>()
    var count = 0
    for (s in timeline.subList(0, step)) {
        if (s.move >= 0) count = s.move + 1
        after[count] = s.state
    }
    val newMoves = moves.toMutableList()
    val out = timeline.toMutableList()
    var cur = before
    var k = step
    if (move != null) {
        cur = Board.apply(before, move)
        newMoves[snap.move] = moves[snap.move].copy(side = Board.sideOf(Board.at(before, move.f1, move.r1)), move = move, note = "sửa tay")
        out[step] = snap.copy(state = cur)
        k++
    } else {
        out.removeAt(step)
    }
    after[snap.move + 1] = cur
    while (k < out.size) {
        val s = out[k]
        if (s.move >= 0) {
            val m = moves[s.move].move
            val p = Board.at(cur, m.f1, m.r1)
            // The recognized move no longer fits: from here the recognized positions stand, shown as a re-read
            if (!Board.isPiece(p) || m !in Board.legalMoves(cur, Board.sideOf(p))) { out[k] = s.copy(move = -1, resync = true); break }
            cur = Board.apply(cur, m)
            newMoves[s.move] = moves[s.move].copy(side = Board.sideOf(p))
            after[s.move + 1] = cur
        } else {
            cur = s.backTo?.let { after[it] } ?: break
        }
        out[k] = out[k].copy(state = cur)
        k++
    }
    return out to newMoves
}
