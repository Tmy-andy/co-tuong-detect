package cotuong.core

// WXF notation (e.g. "C2=5", "H8+7", "R+=4", "25=4"); state is the board before the move
object Notation {
    fun wxf(state: String, m: Board.Move): String {
        val code = Board.at(state, m.f1, m.r1)
        val red = code.isUpperCase()
        val type = code.uppercaseChar()
        fun fileNo(f: Int) = if (red) 9 - f else f + 1
        fun ahead(r: Int, than: Int) = if (red) r < than else r > than
        val sameFile = (0 until Board.RANKS).filter { Board.at(state, m.f1, it) == code }
        val prefix = when {
            type == 'P' && sameFile.size >= 2 && pawnNumbering(state, code) -> {
                val order = sameFile.sortedWith { a, b -> if (ahead(a, b)) -1 else if (ahead(b, a)) 1 else 0 }
                "${order.indexOf(m.r1) + 1}${fileNo(m.f1)}"
            }
            sameFile.size == 2 -> {
                val other = sameFile.first { it != m.r1 }
                "$type${if (ahead(m.r1, other)) "+" else "-"}"
            }
            else -> "$type${fileNo(m.f1)}"
        }
        val action = when {
            m.r2 == m.r1 -> "=${fileNo(m.f2)}"
            else -> {
                val dir = if (ahead(m.r2, m.r1)) "+" else "-"
                val straight = type in "KRCP"
                dir + if (straight) "${kotlin.math.abs(m.r2 - m.r1)}" else "${fileNo(m.f2)}"
            }
        }
        return prefix + action
    }

    // Pawns use numbered form when a file holds 3+ of them or several files hold 2+
    private fun pawnNumbering(state: String, code: Char): Boolean {
        val perFile = (0 until Board.FILES).map { f -> (0 until Board.RANKS).count { Board.at(state, f, it) == code } }
        return perFile.any { it >= 3 } || perFile.count { it >= 2 } >= 2
    }
}
