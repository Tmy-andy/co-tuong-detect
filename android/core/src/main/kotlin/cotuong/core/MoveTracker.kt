package cotuong.core

import java.util.ArrayDeque

// Lọc state ổn định (vote đa số theo ô) và suy nước đi từ chuỗi state. Port 1:1 từ proto/moves.py.
class MoveTracker(
    private val windowSize: Int = 3,
    private val minAgree: Int = 2,
    private val maxPly: Int = 5,
    private val resyncAfterSec: Double = 3.0,
    private val resyncAfterStates: Int = 3,
    private val log: (String) -> Unit = {},
) {
    data class MoveRecord(val t: Double, val side: Char, val move: Board.Move, val note: String) {
        val iccs get() = move.iccs
    }
    data class ResyncEvent(val t: Double, val diff: Int, val why: String, val backTo: Int?)
    // Replay step: board after a move (move = index in moves) or a start/resync position (move = -1); backTo = move count of an earlier position the resync returned to
    data class Snapshot(val t: Double, val state: String, val move: Int, val resync: Boolean, val backTo: Int? = null)
    private data class HistoryEntry(val state: String, val moveCount: Int, val side: Char?)

    private val window = ArrayDeque<String>()
    private val longWindow = ArrayDeque<String>()
    var committed: String? = null; private set
    var side: Char? = null; private set
    private var lastStable: String? = null
    private var pending: Pair<String, Double>? = null
    private var unexplained = 0
    private var unexplainedSince: Double? = null
    val moves = ArrayList<MoveRecord>()
    val events = ArrayList<ResyncEvent>()
    val timeline = ArrayList<Snapshot>()
    private val history = ArrayList<HistoryEntry>()
    var sinceResync = 0; private set

    // Undo info for the latest commit
    private class LastCommit(val before: String, val side: Char?, val sinceResync: Int, val nMoves: Int, val nTimeline: Int, val plies: Int)
    private var lastCommit: LastCommit? = null

    // Some videos let black open, so the initial position tries both sides with red first
    private fun sidesFor(state: String?, side: Char?): List<Char> =
        if (state == Board.INITIAL) listOf(Board.RED, Board.BLACK) else side?.let { listOf(it) } ?: listOf(Board.RED, Board.BLACK)

    private fun sidesToTry(): List<Char> = sidesFor(committed, side)

    // Fewest-ply legal sequence from src to dst, trying sides in order at each ply
    private fun shortest(src: String, dst: String, sides: List<Char>): List<Pair<Char, Board.Move>>? {
        for (ply in 1..maxPly) for (s in sides) {
            val seq = Board.findSequence(src, dst, s, ply) ?: continue
            if (seq.isNotEmpty()) return seq
        }
        return null
    }

    private fun commitSeq(t: Double, base: String, seq: List<Pair<Char, Board.Move>>, note: String) {
        var new = base
        for ((_, m) in seq) new = Board.apply(new, m)
        commit(t, new, seq, if (note.isNotEmpty()) note else if (seq.size == 1) "" else "${seq.size}-ply")
    }

    private fun rewind(lc: LastCommit) {
        while (moves.size > lc.nMoves) moves.removeAt(moves.size - 1)
        while (timeline.size > lc.nTimeline) timeline.removeAt(timeline.size - 1)
        history.removeAt(history.size - 1)
        committed = lc.before; side = lc.side; sinceResync = lc.sinceResync
        lastCommit = null
    }

    private fun push(dq: ArrayDeque<String>, s: String, max: Int) {
        dq.addLast(s)
        while (dq.size > max) dq.removeFirst()
    }

    fun feed(t: Double, state: String) {
        push(window, state, windowSize)
        push(longWindow, state, 12)
        if (window.size < windowSize) return
        if (committed == null && longWindow.size >= 6) {
            val first = vote(longWindow, 3)
            if (first != null && unknownOk(first)) {
                val stable = first.replace(Board.UNKNOWN, Board.EMPTY)
                window.clear()
                repeat(windowSize) { window.addLast(stable) }
            }
        }
        val stable = vote(window, minAgree)
        if (stable == null || stable == lastStable) {
            val since = unexplainedSince
            val com = committed
            if (stable != null && since != null && com != null && t - since >= resyncAfterSec &&
                !Board.matches(com, maskOverLimit(stable, com)) && !onlyVanished(stable) && !otherSide(t, stable) && !occupancyFallback(t, stable)
            ) resync(t, stable, "quá lâu không giải thích được")
            return
        }
        lastStable = stable
        val com = committed
        if (com == null) {
            if (stable.contains(Board.UNKNOWN)) return
            // A few misread cells away from the opening position means it is the opening position
            val first = if (Board.diffCells(Board.INITIAL, stable).size <= 4) Board.INITIAL else stable
            // Fade-ins and overlays produce impossible positions: wait for a plausible one
            if (!plausible(first)) return
            committed = first
            side = if (first == Board.INITIAL) Board.RED else null
            sinceResync = if (side != null) 3 else 0
            history += HistoryEntry(first, 0, side)
            timeline += Snapshot(t, first, -1, false)
            log(String.format("[%7.1fs] state đầu tiên%s", t, if (side != null) " = thế khởi đầu" else " (giữa ván, chưa rõ lượt)"))
            return
        }
        if (Board.matches(com, stable)) {
            pending = null; unexplained = 0; unexplainedSince = null
            return
        }
        val fwd = shortest(com, stable, sidesToTry())
        // Jumping in one go to an earlier position is a commentary takeback, not several moves (a single undo stays a move)
        if ((fwd == null || fwd.size >= 2) && history.any { it.state == stable }) { resync(t, stable, "quay lại thế cũ"); return }
        if (fwd != null && fwd.size <= 2) { commitSeq(t, com, fwd, ""); return }
        if (fwd == null && (overLimit(t, stable) || phantom(t, stable))) return
        if (fwd == null) colorSlip(com, stable)?.let { (s, m) -> commit(t, Board.apply(com, m), listOf(s to m), "màu"); return }
        // A long or missing explanation may mean the previous commit was misread: redo it when that is shorter
        val lc = lastCommit
        val back = lc?.let { shortest(it.before, stable, sidesFor(it.before, it.side)) }
        if (lc != null && back != null && back.size < lc.plies + (fwd?.size ?: (maxPly + 1))) {
            rewind(lc)
            log(String.format("[%7.1fs] sửa lại %d nước vừa ghi", t, lc.plies))
            commitSeq(t, lc.before, back, "sửa")
            return
        }
        if (fwd != null) { commitSeq(t, com, fwd, ""); return }
        if (pending?.first != stable) {
            pending = stable to t
            val d = Board.diffCells(com, stable)
            log(String.format("[%7.1fs]   ? %d ô khác: ", t, d.size) + d.take(12).joinToString(" ") { (f, r) ->
                "${'a' + f}${9 - r}:${com[Board.idx(f, r)]}>${stable[Board.idx(f, r)]}"
            })
        }
        if (onlyVanished(stable)) return
        if (unexplainedSince == null) unexplainedSince = t
        var nNow = 0; var nCom = 0
        for (i in stable.indices) {
            if (Board.isPiece(stable[i])) nNow++
            if (Board.isPiece(com[i]) && stable[i] != Board.UNKNOWN) nCom++
        }
        if (nNow >= nCom) unexplained++
        val since = unexplainedSince!!
        if ((unexplained >= resyncAfterStates || t - since >= resyncAfterSec) && !otherSide(t, stable) && !occupancyFallback(t, stable))
            resync(t, stable, String.format("%d state, %.1fs", unexplained, t - since))
    }

    // Turn went wrong (a missed or spurious move): before resyncing, explain obs by 1-2 plies starting with the other side
    private fun otherSide(t: Double, obs: String): Boolean {
        val com = committed ?: return false
        val s = side ?: return false
        val filled = capCounts(Board.fillUnknown(obs, com), com)
        if (history.any { it.state == filled }) return false     // an earlier position: the resync records it as a takeback
        val other = if (s == Board.RED) Board.BLACK else Board.RED
        for (ply in 1..2) {
            val seq = Board.findSequence(com, obs, other, ply)
            if (!seq.isNullOrEmpty()) { commitSeq(t, com, seq, "đổi lượt"); return true }
        }
        return false
    }

    // Identity misreads pushing a piece type over its count: explain obs with those cells kept as committed
    private fun overLimit(t: Double, obs: String): Boolean {
        val com = committed ?: return false
        val masked = maskOverLimit(obs, com)
        if (masked == obs) return false
        if (Board.matches(com, masked)) { pending = null; unexplained = 0; unexplainedSince = null; return true }
        val seq = shortest(com, masked, sidesToTry())
        if (seq != null && seq.size <= 2) { commitSeq(t, com, seq, "nhầm quân"); return true }
        return false
    }

    // Pieces are located more reliably than identified: before resyncing, explain obs by occupancy alone.
    // Same occupancy = identities misread, keep the position; else the 1-2 ply legal line reproducing the
    // occupancy with the most matching identities, if it is the unique best. Returns true when handled.
    // Up to 2 pieces appearing on empty cells (overlays, "check" effects) with the rest explained by at most 2 legal plies:
    // ignore them. Returns true when handled.
    private fun phantom(t: Double, obs: String): Boolean {
        val com = committed ?: return false
        val appeared = obs.indices.filter { !Board.isPiece(com[it]) && Board.isPiece(obs[it]) }
        if (appeared.size !in 1..2) return false
        val options = appeared.map { listOf(it) } + (if (appeared.size == 2) listOf(appeared) else emptyList())
        for (drop in options) {
            val masked = String(CharArray(obs.length) { if (it in drop) Board.UNKNOWN else obs[it] })
            if (Board.matches(com, masked)) { pending = null; unexplained = 0; unexplainedSince = null; return true }
            val seq = shortest(com, masked, sidesToTry())
            if (seq != null && seq.size <= 2) { commitSeq(t, com, seq, "bỏ ô lạ"); return true }
        }
        return false
    }

    private fun occupancyFallback(t: Double, obs: String): Boolean {
        val com = committed ?: return false
        val cells = obs.indices.filter { obs[it] != Board.UNKNOWN }
        fun occSame(s: String) = cells.all { Board.isPiece(s[it]) == Board.isPiece(obs[it]) }
        fun agree(s: String) = cells.count { s[it] == obs[it] }
        if (occSame(com)) { pending = null; unexplained = 0; unexplainedSince = null; return true }
        for (plies in 1..2) {
            val cands = ArrayList<Triple<Int, List<Pair<Char, Board.Move>>, String>>()
            for (s in sidesToTry()) for (m1 in Board.legalMoves(com, s)) {
                val s1 = Board.apply(com, m1)
                if (plies == 1) { if (occSame(s1)) cands += Triple(agree(s1), listOf(s to m1), s1); continue }
                val o = Board.other(s)
                for (m2 in Board.legalMoves(s1, o)) {
                    val s2 = Board.apply(s1, m2)
                    if (occSame(s2)) cands += Triple(agree(s2), listOf(s to m1, o to m2), s2)
                }
            }
            if (cands.isEmpty()) continue
            cands.sortByDescending { it.first }
            if (cands.size > 1 && cands[1].first == cands[0].first && cands[1].third != cands[0].third) return false
            commit(t, cands[0].third, cands[0].second, "chỗ")
            return true
        }
        return false
    }

    // One legal move explaining obs when its changed destination cell only has the wrong colour
    private fun colorSlip(com: String, obs: String): Pair<Char, Board.Move>? {
        val diff = Board.diffCells(com, obs).toHashSet()
        if (diff.size !in 1..2) return null
        for (s in sidesToTry()) for (m in Board.legalMoves(com, s)) {
            if ((m.f1 to m.r1) !in diff || (m.f2 to m.r2) !in diff) continue
            val after = Board.apply(com, m)
            val rest = Board.diffCells(after, obs)
            if (rest.size == 1 && rest[0] == (m.f2 to m.r2) &&
                after[Board.idx(m.f2, m.r2)].equals(obs[Board.idx(m.f2, m.r2)], ignoreCase = true)) return s to m
        }
        return null
    }

    private fun onlyVanished(state: String): Boolean {
        val com = committed ?: return false
        return Board.diffCells(com, state).all { (f, r) ->
            val i = Board.idx(f, r)
            Board.isPiece(com[i]) && state[i] == Board.EMPTY
        }
    }

    private fun resync(t: Double, obs: String, why: String) {
        val com = committed!!
        val n = Board.diffCells(com, obs).size
        val state = capCounts(Board.fillUnknown(obs, com), com)
        // Overlays (score tables, outros) read as boards without both kings: never resync onto an impossible position
        if (state == com || !plausible(state)) { pending = null; unexplained = 0; unexplainedSince = null; return }
        val back = history.lastOrNull { it.state == state }?.moveCount
        events += ResyncEvent(t, n, why, back)
        if (back != null) {
            side = history.first { it.moveCount == back }.side
            log(String.format("[%7.1fs] RESYNC (%s): quay về thế sau nước %d", t, why, back))
        } else {
            side = null
            log(String.format("[%7.1fs] RESYNC (%s): %d ô khác — nhận state mới", t, why, n))
        }
        committed = state
        timeline += Snapshot(t, state, -1, true, back)
        sinceResync = 0
        lastCommit = null
        pending = null; unexplained = 0; unexplainedSince = null
    }

    private fun commit(t: Double, state: String, seq: List<Pair<Char, Board.Move>>, note: String) {
        var cur = committed!!
        lastCommit = LastCommit(cur, side, sinceResync, moves.size, timeline.size, seq.size)
        for ((s, m) in seq) {
            moves += MoveRecord(t, s, m, note)
            cur = Board.apply(cur, m)
            timeline += Snapshot(t, cur, moves.size - 1, false)
            log(String.format("[%7.1fs] %3d. %c %s %s", t, moves.size, s, m.iccs, note))
        }
        committed = state
        sinceResync += seq.size
        side = Board.other(seq.last().first)
        history += HistoryEntry(state, moves.size, side)
        pending = null; unexplained = 0; unexplainedSince = null
    }

    companion object {
        private val LIMITS = mapOf('K' to 1, 'A' to 2, 'E' to 2, 'H' to 2, 'R' to 2, 'C' to 2, 'P' to 5)

        // Both kings present and no piece type over its legal count
        fun plausible(state: String): Boolean =
            state.count { it == 'K' } == 1 && state.count { it == 'k' } == 1 &&
                LIMITS.all { (up, max) -> state.count { it == up } <= max && state.count { it == up.lowercaseChar() } <= max }

        // Occupied cells read as a piece type over its legal count keep base's piece (persistent identity misreads)
        fun maskOverLimit(state: String, base: String): String {
            val over = LIMITS.flatMap { (up, max) -> listOf(up, up.lowercaseChar()).filter { ch -> state.count { it == ch } > max } }.toSet()
            if (over.isEmpty()) return state
            return String(CharArray(state.length) { if (state[it] in over && Board.isPiece(base[it])) base[it] else state[it] })
        }

        // Cells pushing a piece type over its legal count keep the base value
        fun capCounts(state: String, base: String): String {
            val arr = state.toCharArray()
            for ((up, max) in LIMITS) for (ch in listOf(up, up.lowercaseChar())) {
                var extra = arr.count { it == ch } - max
                for (i in arr.indices) if (extra > 0 && arr[i] == ch && base[i] != ch) { arr[i] = base[i]; extra-- }
            }
            return String(arr)
        }

        // Mode theo từng ô, phiếu UNKNOWN chỉ tính khi không có phiếu thật; null nếu có ô không đạt minAgree
        fun vote(states: Collection<String>, minAgree: Int): String? {
            val out = CharArray(Board.FILES * Board.RANKS)
            for (i in out.indices) {
                val votes = states.map { it[i] }.filter { it != Board.UNKNOWN }
                if (votes.isEmpty()) { out[i] = Board.UNKNOWN; continue }
                // most_common(1): đếm, hoà thì lấy giá trị xuất hiện trước
                val counts = LinkedHashMap<Char, Int>()
                for (v in votes) counts[v] = (counts[v] ?: 0) + 1
                var best = votes[0]; var n = 0
                for ((k, c) in counts) if (c > n) { best = k; n = c }
                if (n < minOf(minAgree, votes.size) || (votes.size < minAgree && n < votes.size)) return null
                out[i] = best
            }
            return String(out)
        }

        // Bỏ qua dải biên bị khuất (cột 0/8 hoặc hàng 0/9 có ≥8 ô không rõ), phần còn lại ≤2 ô không rõ
        fun unknownOk(state: String): Boolean {
            val unk = HashSet<Pair<Int, Int>>()
            for (r in 0 until Board.RANKS) for (f in 0 until Board.FILES)
                if (Board.at(state, f, r) == Board.UNKNOWN) unk += f to r
            for (f in listOf(0, Board.FILES - 1)) {
                val col = (0 until Board.RANKS).map { f to it }.toSet()
                if ((unk intersect col).size >= 8) unk -= col
            }
            for (r in listOf(0, Board.RANKS - 1)) {
                val row = (0 until Board.FILES).map { it to r }.toSet()
                if ((unk intersect row).size >= 7) unk -= row
            }
            return unk.size <= 2
        }
    }
}
