package cotuong.core

// Luật cờ tướng trên state 90 ký tự (r*9+f): đỏ in hoa, đen in thường, '.' trống, '?' không rõ.
// Port 1:1 từ proto/board.py — thứ tự sinh nước đi phải giữ nguyên để tìm chuỗi nước cho cùng kết quả.
object Board {
    const val FILES = 9
    const val RANKS = 10
    const val RED = 'r'
    const val BLACK = 'b'
    const val EMPTY = '.'
    const val UNKNOWN = '?'

    val INITIAL: String = listOf(
        "rheakaehr", ".........", ".c.....c.", "p.p.p.p.p", ".........",
        ".........", "P.P.P.P.P", ".C.....C.", ".........", "RHEAKAEHR",
    ).joinToString("")

    data class Move(val f1: Int, val r1: Int, val f2: Int, val r2: Int) {
        // ICCS: cột a-i từ trái, hàng 0-9 từ dưới (phía đỏ) lên
        val iccs: String get() = "${'a' + f1}${9 - r1}${'a' + f2}${9 - r2}"
    }

    fun idx(f: Int, r: Int) = r * FILES + f
    fun at(s: String, f: Int, r: Int) = s[idx(f, r)]
    fun isPiece(c: Char) = c != EMPTY && c != UNKNOWN
    fun sideOf(c: Char) = if (c.isUpperCase()) RED else BLACK
    fun other(side: Char) = if (side == RED) BLACK else RED
    fun rotate180(s: String) = s.reversed()
    fun fromRows(rows: List<String>) = rows.joinToString("")
    fun toRows(s: String) = (0 until RANKS).map { s.substring(it * FILES, (it + 1) * FILES) }

    private fun inPalace(f: Int, r: Int, side: Char) =
        f in 3..5 && if (side == RED) r in 7..9 else r in 0..2

    private fun ownHalf(r: Int, side: Char) = if (side == RED) r >= 5 else r <= 4

    private fun pieceMoves(s: String, f: Int, r: Int): List<Move> {
        val code = at(s, f, r)
        val side = sideOf(code)
        val out = ArrayList<Move>()
        fun ok(f2: Int, r2: Int): Boolean {
            if (f2 !in 0 until FILES || r2 !in 0 until RANKS) return false
            val t = at(s, f2, r2)
            return t == EMPTY || sideOf(t) != side
        }
        when (code.uppercaseChar()) {
            'K' -> for ((df, dr) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                val f2 = f + df; val r2 = r + dr
                if (ok(f2, r2) && inPalace(f2, r2, side)) out += Move(f, r, f2, r2)
            }
            'A' -> for ((df, dr) in listOf(1 to 1, 1 to -1, -1 to 1, -1 to -1)) {
                val f2 = f + df; val r2 = r + dr
                if (ok(f2, r2) && inPalace(f2, r2, side)) out += Move(f, r, f2, r2)
            }
            'E' -> for ((df, dr) in listOf(2 to 2, 2 to -2, -2 to 2, -2 to -2)) {
                val f2 = f + df; val r2 = r + dr
                if (ok(f2, r2) && ownHalf(r2, side) && at(s, f + df / 2, r + dr / 2) == EMPTY) out += Move(f, r, f2, r2)
            }
            'H' -> for ((df, dr, lf, lr) in listOf(
                Quad(1, 2, 0, 1), Quad(-1, 2, 0, 1), Quad(1, -2, 0, -1), Quad(-1, -2, 0, -1),
                Quad(2, 1, 1, 0), Quad(2, -1, 1, 0), Quad(-2, 1, -1, 0), Quad(-2, -1, -1, 0),
            )) {
                val f2 = f + df; val r2 = r + dr
                if (ok(f2, r2) && at(s, f + lf, r + lr) == EMPTY) out += Move(f, r, f2, r2)
            }
            'R', 'C' -> for ((df, dr) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)) {
                var f2 = f + df; var r2 = r + dr
                var jumped = false
                while (f2 in 0 until FILES && r2 in 0 until RANKS) {
                    val target = at(s, f2, r2)
                    if (target == EMPTY) {
                        if (!jumped) out += Move(f, r, f2, r2)
                    } else if (code.uppercaseChar() == 'R') {
                        if (sideOf(target) != side) out += Move(f, r, f2, r2)
                        break
                    } else {
                        if (jumped) {
                            if (sideOf(target) != side) out += Move(f, r, f2, r2)
                            break
                        }
                        jumped = true
                    }
                    f2 += df; r2 += dr
                }
            }
            'P' -> {
                val fwd = if (side == RED) -1 else 1
                val cands = ArrayList<Pair<Int, Int>>()
                cands += f to r + fwd
                if (!ownHalf(r, side)) { cands += f + 1 to r; cands += f - 1 to r }
                for ((f2, r2) in cands) if (ok(f2, r2)) out += Move(f, r, f2, r2)
            }
        }
        return out
    }

    private data class Quad(val a: Int, val b: Int, val c: Int, val d: Int)
    private operator fun Quad.component1() = a
    private operator fun Quad.component2() = b
    private operator fun Quad.component3() = c
    private operator fun Quad.component4() = d

    private fun kingsFacing(s: String): Boolean {
        for (f in 0 until FILES) {
            var a = -1; var b = -1
            for (r in 0 until RANKS) {
                val c = at(s, f, r)
                if (c == 'K' || c == 'k') { if (a < 0) a = r else b = r }
            }
            if (a >= 0 && b >= 0) {
                var clear = true
                for (r in a + 1 until b) if (at(s, f, r) != EMPTY) { clear = false; break }
                if (clear) return true
            }
        }
        return false
    }

    fun apply(s: String, m: Move): String {
        val arr = s.toCharArray()
        arr[idx(m.f2, m.r2)] = arr[idx(m.f1, m.r1)]
        arr[idx(m.f1, m.r1)] = EMPTY
        return String(arr)
    }

    fun legalMoves(s: String, side: Char): List<Move> {
        val out = ArrayList<Move>()
        for (r in 0 until RANKS) for (f in 0 until FILES) {
            val c = at(s, f, r)
            if (isPiece(c) && sideOf(c) == side)
                for (m in pieceMoves(s, f, r)) if (!kingsFacing(apply(s, m))) out += m
        }
        return out
    }

    // Ô khác nhau, bỏ qua ô UNKNOWN ở b; thứ tự (f, r) với r ngoài, f trong
    fun diffCells(a: String, b: String): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        for (r in 0 until RANKS) for (f in 0 until FILES) {
            val i = idx(f, r)
            if (b[i] != UNKNOWN && a[i] != b[i]) out += f to r
        }
        return out
    }

    fun matches(a: String, b: String) = diffCells(a, b).isEmpty()

    fun fillUnknown(obs: String, base: String): String {
        val arr = obs.toCharArray()
        for (i in arr.indices) if (arr[i] == UNKNOWN) arr[i] = base[i]
        return String(arr)
    }

    // Chuỗi ≤ maxPly nước hợp lệ luân phiên biến src thành dst (ô UNKNOWN ở dst là wildcard);
    // chỉ xét nước chạm ô khác biệt
    fun findSequence(src: String, dst: String, side: Char, maxPly: Int): List<Pair<Char, Move>>? {
        val diff = diffCells(src, dst).toHashSet()
        if (diff.isEmpty() || diff.size > 2 * maxPly) return null
        return search(src, dst, side, maxPly, diff)
    }

    // mine/theirs = previous move of the side to move / of the opponent within this sequence
    private fun search(src: String, dst: String, side: Char, ply: Int, diff: Set<Pair<Int, Int>>, mine: Move? = null, theirs: Move? = null): List<Pair<Char, Move>>? {
        val left = diffCells(src, dst).size
        if (left == 0) return emptyList()
        // A move changes exactly two cells, so more mismatches than 2 per remaining ply cannot be closed
        if (left > 2 * ply) return null
        for (m in legalMoves(src, side)) {
            if ((m.f1 to m.r1) !in diff && (m.f2 to m.r2) !in diff) continue
            // Undoing one's own previous move only pads the sequence
            if (mine != null && m.f1 == mine.f2 && m.r1 == mine.r2 && m.f2 == mine.f1 && m.r2 == mine.r1) continue
            val rest = search(apply(src, m), dst, other(side), ply - 1, diff, theirs, m) ?: continue
            return listOf(side to m) + rest
        }
        return null
    }
}
