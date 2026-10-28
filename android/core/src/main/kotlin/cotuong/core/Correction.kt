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

// Hand edit at a timeline step, used to fix re-reads: insert a move before the step, replace it, or delete it (a move or a re-read)
sealed interface Edit {
    data class Insert(val move: Board.Move) : Edit
    data class Replace(val move: Board.Move) : Edit
    object Delete : Edit
}

// Applies one edit and rebuilds the whole timeline: moves renumbered, a re-read matching the position is dropped, a move that no longer fits becomes a re-read
fun editTimeline(
    timeline: List<MoveTracker.Snapshot>, moves: List<MoveTracker.MoveRecord>, step: Int, edit: Edit,
): Pair<List<MoveTracker.Snapshot>, List<MoveTracker.MoveRecord>> {
    // One op per timeline step after the start: a move record (old index or null), or the snapshot itself
    data class Op(val snap: MoveTracker.Snapshot, val rec: MoveTracker.MoveRecord?, val oldIdx: Int?)
    val ops = timeline.drop(1).map { s -> if (s.move >= 0) Op(s, moves[s.move], s.move) else Op(s, null, null) }.toMutableList()
    val k = step - 1
    val t0 = timeline[step - 1].t
    when (edit) {
        is Edit.Insert -> {
            val t = timeline.getOrNull(step)?.t?.let { (t0 + it) / 2 } ?: (t0 + 0.5)
            ops.add(k, Op(MoveTracker.Snapshot(t, "", 0, false), MoveTracker.MoveRecord(t, Board.RED, edit.move, "thêm tay"), null))
        }
        is Edit.Replace -> ops[k].let { o ->
            val rec = (o.rec ?: MoveTracker.MoveRecord(o.snap.t, Board.RED, edit.move, "")).copy(move = edit.move, note = "sửa tay")
            ops[k] = Op(o.snap.copy(move = 0, resync = false, backTo = null), rec, o.oldIdx)
        }
        Edit.Delete -> ops.removeAt(k)
    }
    var cur = timeline[0].state
    val out = arrayListOf(timeline[0])
    val newMoves = ArrayList<MoveTracker.MoveRecord>()
    val after = hashMapOf(0 to cur)
    val newCount = hashMapOf(0 to 0)
    for (o in ops) {
        val rec = o.rec
        if (rec != null) {
            val m = rec.move
            val p = Board.at(cur, m.f1, m.r1)
            if (Board.isPiece(p) && m in Board.legalMoves(cur, Board.sideOf(p))) {
                cur = Board.apply(cur, m)
                newMoves += rec.copy(side = Board.sideOf(p))
                out += MoveTracker.Snapshot(o.snap.t, cur, newMoves.size - 1, false)
                after[newMoves.size] = cur
                o.oldIdx?.let { newCount[it + 1] = newMoves.size }
                continue
            }
            // Recognized position stands as a re-read; hand-made moves that do not fit are dropped
            if (o.oldIdx == null || o.snap.state.isEmpty()) continue
            if (o.snap.state != cur) { cur = o.snap.state; out += MoveTracker.Snapshot(o.snap.t, cur, -1, true); after[newMoves.size] = cur }
            continue
        }
        val back = o.snap.backTo
        if (back != null) {
            val n = newCount[back] ?: continue
            cur = after[n] ?: continue
            out += MoveTracker.Snapshot(o.snap.t, cur, -1, true, n)
        } else if (o.snap.state != cur) {
            cur = o.snap.state
            out += MoveTracker.Snapshot(o.snap.t, cur, -1, true)
            after[newMoves.size] = cur
        }
    }
    return out to newMoves
}
