package cotuong.core

import java.util.ArrayDeque

// Lọc state ổn định (vote đa số theo ô) và suy nước đi từ chuỗi state. Port 1:1 từ proto/moves.py.
class MoveTracker(
    private val windowSize: Int = 3,
    private val minAgree: Int = 2,
    private val maxPly: Int = 4,
    private val resyncAfterSec: Double = 3.0,
    private val resyncAfterStates: Int = 3,
    private val log: (String) -> Unit = {},
) {
    data class MoveRecord(val t: Double, val side: Char, val move: Board.Move, val note: String) {
        val iccs get() = move.iccs
    }
    data class ResyncEvent(val t: Double, val diff: Int, val why: String, val backTo: Int?)
    // Replay step: board after a move (move = index in moves) or a start/resync position (move = -1)
    data class Snapshot(val t: Double, val state: String, val move: Int, val resync: Boolean)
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

    private fun sidesToTry(): List<Char> = side?.let { listOf(it) } ?: listOf(Board.RED, Board.BLACK)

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
                !Board.matches(com, stable) && !onlyVanished(stable)
            ) resync(t, stable, "quá lâu không giải thích được")
            return
        }
        lastStable = stable
        val com = committed
        if (com == null) {
            if (stable.contains(Board.UNKNOWN)) return
            committed = stable
            side = if (stable == Board.INITIAL) Board.RED else null
            sinceResync = if (side != null) 3 else 0
            history += HistoryEntry(stable, 0, side)
            timeline += Snapshot(t, stable, -1, false)
            log(String.format("[%7.1fs] state đầu tiên%s", t, if (side != null) " = thế khởi đầu" else " (giữa ván, chưa rõ lượt)"))
            return
        }
        if (Board.matches(com, stable)) {
            pending = null; unexplained = 0; unexplainedSince = null
            return
        }
        for (ply in 1..maxPly) for (s in sidesToTry()) {
            val seq = Board.findSequence(com, stable, s, ply) ?: continue
            if (seq.isEmpty()) continue
            var new: String = com
            for ((_, m) in seq) new = Board.apply(new, m)
            commit(t, new, seq, if (ply == 1) "" else "$ply-ply")
            return
        }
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
        if (unexplained >= resyncAfterStates || t - since >= resyncAfterSec)
            resync(t, stable, String.format("%d state, %.1fs", unexplained, t - since))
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
        val state = Board.fillUnknown(obs, com)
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
        timeline += Snapshot(t, state, -1, true)
        sinceResync = 0
        pending = null; unexplained = 0; unexplainedSince = null
    }

    private fun commit(t: Double, state: String, seq: List<Pair<Char, Board.Move>>, note: String) {
        var cur = committed!!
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
