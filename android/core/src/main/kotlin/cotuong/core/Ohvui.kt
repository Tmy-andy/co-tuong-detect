package cotuong.core

import kotlin.math.roundToInt
import kotlin.math.sqrt

// Replaying a game in the ohvui Co Tuong app (Two Players mode): line check, screen points, screenshot reading
object Ohvui {
    const val PACKAGE = "com.ohvui.cotuong"

    data class Pt(val x: Float, val y: Float)

    // Board intersections in pixels: column c at x0 + dx*c, row r at y0 + dy*r (row 0 = top row on screen)
    data class Grid(val x0: Float, val y0: Float, val dx: Float, val dy: Float) {
        fun point(c: Int, r: Int) = Pt(x0 + dx * c, y0 + dy * r)
    }

    // ohvui points in pixels for a w x h window; main screen scales with the window, board and menu with its width (measured at 720x1600 and 1080x2340)
    // Dialogs scale with the width around their vertical centre dialogMid, which sits off the window centre on some phones (Redmi Note 14+)
    class Layout(val w: Int, val h: Int, val dialogMid: Float = h * DIALOG_MID) {
        private fun f(x: Float, y: Float) = Pt(x * w, y * h)
        private fun dy(y: Float) = dialogMid + (y - DIALOG_MID) * (1600f / 720f) * w
        private fun d(x: Float, y: Float) = Pt(x * w, dy(y))
        fun withDialog(mid: Float) = Layout(w, h, mid)
        val twoPlayers = f(0.58f, 0.575f)
        val confirmYes = d(0.286f, 0.622f)
        val confirmNo = d(0.714f, 0.622f)
        val red = d(0.625f, 0.468f)
        val black = d(0.789f, 0.468f)
        val firstNext = d(0.807f, 0.562f)
        val start = d(0.5f, 0.667f)
        val exit = f(0.085f, 0.942f)
        val menu = f(0.233f, 0.942f)
        val flipBoard = Pt(0.439f * w, menu.y - 0.423f * w)
        val flipPieces = Pt(0.439f * w, menu.y - 0.295f * w)
        val header = d(0.5f, 0.2865f)
        val dialogBody = f(0.08f, 0.4f)
        val logo = f(0.458f, 0.206f)
        val twoPlayersWood = f(0.778f, 0.578f)
        val firstLabel = floatArrayOf(0.593f * w, dy(0.549f), 0.769f * w, dy(0.575f))
        val grid: Grid = (0.1106f * w).let { dx -> Grid(0.0583f * w, 0.5405f * h - 4.5f * 0.99f * dx, dx, 0.99f * dx) }
    }

    // Dialog centre as a fraction of the window height at 720x1600
    private const val DIALOG_MID = 0.504f

    // Vertical centre of the open dialog: the cream run through the body sample point on its column, null when no dialog is there
    fun dialogMid(shot: Shot, l: Layout): Float? {
        val x = l.dialogBody.x.roundToInt(); val y0 = l.dialogBody.y.roundToInt()
        fun cream(y: Int) = shot.rgb(x, y).let { c -> ((c shr 16) and 255) > 220 && ((c shr 8) and 255) > 190 && (c and 255) > 130 }
        if (!cream(y0)) return null
        val gap = maxOf(2, (l.h * 0.01f).toInt())
        fun edge(step: Int): Int {
            var y = y0; var last = y0
            while (y in 0 until l.h && Math.abs(y - last) <= gap) { if (cream(y)) last = y; y += step }
            return last
        }
        return (edge(-1) + edge(1)) / 2f
    }

    // Layout with the dialog points moved onto the dialog in the shot
    fun dialogLayout(shot: Shot, l: Layout) = dialogMid(shot, l)?.let { l.withDialog(it) } ?: l

    enum class Side { AUTO, RED, BLACK }

    // Display options picked in this app; defaults leave ohvui as it opens
    data class Settings(val side: Side = Side.AUTO, val flipBoard: Boolean = false, val flipPieces: Boolean = false, val delayMs: Long = 1500)

    // Colour picked in the New Game box: AUTO follows the video, red when its bottom side is unknown (imported games)
    fun pickBlack(s: Settings, redAtBottom: Boolean?) = when (s.side) {
        Side.AUTO -> redAtBottom == false
        Side.RED -> false
        Side.BLACK -> true
    }

    fun blackBottom(s: Settings, redAtBottom: Boolean?) = pickBlack(s, redAtBottom) != s.flipBoard

    // Screen cell (column, row from top) of canonical square (file, rank), red at the canonical bottom
    fun screenCell(f: Int, r: Int, blackBottom: Boolean) = if (blackBottom) (8 - f) to (9 - r) else f to r

    sealed interface Line {
        data class Playable(val moves: List<Board.Move>, val blackFirst: Boolean) : Line
        object Empty : Line
        object NotFromStart : Line
        // Timeline step to fix before the game can be replayed
        data class NeedsFix(val step: Int, val why: String) : Line
    }

    // Main line of the game: takebacks drop the moves they undo, a re-read that changes the position has to be fixed by hand
    fun line(timeline: List<MoveTracker.Snapshot>, moves: List<MoveTracker.MoveRecord>): Line {
        if (timeline.isEmpty()) return Line.Empty
        if (timeline[0].state != Board.INITIAL) return Line.NotFromStart
        val out = ArrayList<Board.Move>()
        val lenAfter = hashMapOf(0 to 0)
        var cur = Board.INITIAL
        val states = arrayListOf(cur)
        val first = timeline.firstOrNull { it.move >= 0 }?.let { moves[it.move].move }
        val blackFirst = first != null && Board.at(cur, first.f1, first.r1).let { Board.isPiece(it) && Board.sideOf(it) == Board.BLACK }
        for (k in 1 until timeline.size) {
            val s = timeline[k]
            when {
                s.move >= 0 -> {
                    val m = moves[s.move].move
                    val pc = Board.at(cur, m.f1, m.r1)
                    val side = if ((out.size % 2 == 0) != blackFirst) Board.RED else Board.BLACK
                    if (!Board.isPiece(pc) || Board.sideOf(pc) != side || m !in Board.legalMoves(cur, side)) return Line.NeedsFix(k, "Nước không hợp lệ hoặc sai lượt")
                    cur = Board.apply(cur, m)
                    out += m; states += cur
                    lenAfter[s.move + 1] = out.size
                }
                s.backTo != null -> {
                    val n = lenAfter[s.backTo] ?: return Line.NeedsFix(k, "Không rõ thế cờ quay lại")
                    while (out.size > n) { out.removeAt(out.size - 1); states.removeAt(states.size - 1) }
                    cur = states.last()
                }
                s.state != cur -> return Line.NeedsFix(k, "App nhận lại thế cờ (resync)")
            }
        }
        return if (out.isEmpty()) Line.Empty else Line.Playable(out, blackFirst)
    }

    // Screenshot as ARGB pixels, possibly downscaled: callers use window pixels, scale maps them to stored pixels
    class Shot(val px: IntArray, val w: Int, val h: Int, val scale: Float = 1f) {
        val width: Float get() = w / scale

        fun rgb(x: Int, y: Int): Int = px[(y * scale).toInt().coerceIn(0, h - 1) * w + (x * scale).toInt().coerceIn(0, w - 1)]

        // Mean colour of a small square around a point
        fun mean(pt: Pt): Triple<Int, Int, Int> {
            val half = maxOf(6, (width / 120).toInt())
            val cx = pt.x.roundToInt(); val cy = pt.y.roundToInt()
            var r = 0L; var g = 0L; var b = 0L; var n = 0
            for (y in cy - half until cy + half) for (x in cx - half until cx + half) {
                val c = rgb(x, y); r += (c shr 16) and 255; g += (c shr 8) and 255; b += c and 255; n++
            }
            return Triple((r / n).toInt(), (g / n).toInt(), (b / n).toInt())
        }
    }

    private const val EMPTY_SD = 48.0

    // Occupancy in screen order (row 0 = top): '.' empty, 'R' red piece, 'b' black piece
    fun readCells(shot: Shot, g: Grid): String {
        val k = maxOf(4, (g.dx * 0.28f).roundToInt())
        val sb = StringBuilder(90)
        for (r in 0 until Board.RANKS) for (c in 0 until Board.FILES) {
            val pt = g.point(c, r)
            val cx = pt.x.roundToInt(); val cy = pt.y.roundToInt()
            var n = 0; var red = 0
            val sum = DoubleArray(3); val sq = DoubleArray(3)
            for (y in cy - k until cy + k step 2) for (x in cx - k until cx + k step 2) {
                val px = shot.rgb(x, y)
                val cr = (px shr 16) and 255; val cg = (px shr 8) and 255; val cb = px and 255
                sum[0] += cr; sum[1] += cg; sum[2] += cb
                sq[0] += cr * cr.toDouble(); sq[1] += cg * cg.toDouble(); sq[2] += cb * cb.toDouble()
                if (cr > 150 && cg < 90 && cb < 90) red++
                n++
            }
            val sd = (0..2).sumOf { sqrt(maxOf(0.0, sq[it] / n - (sum[it] / n) * (sum[it] / n))) } / 3
            sb.append(if (sd < EMPTY_SD) '.' else if (red > 0.1 * n) 'R' else 'b')
        }
        return sb.toString()
    }

    // Expected occupancy on screen for a canonical position
    fun expectedCells(state: String, blackBottom: Boolean): String {
        val occ = state.map { if (!Board.isPiece(it)) '.' else if (it.isUpperCase()) 'R' else 'b' }.joinToString("")
        return if (blackBottom) occ.reversed() else occ
    }

    fun mismatches(a: String, b: String) = a.indices.count { a[it] != b[it] }

    // Grid matching an expected position near the layout guess, with its mismatch count; a guess that already reads right is kept
    fun fitGrid(shot: Shot, guess: Grid, expected: String): Pair<Grid, Int> {
        val first = mismatches(readCells(shot, guess), expected)
        if (first == 0) return guess to 0
        // Coarse pass over offsets of 0.2 cell, then a fine pass of 0.05 cell around the best; result = centre of the best offsets
        fun around(c: Grid, step: Float, n: Int, scales: List<Float>): Pair<Grid, Int> {
            var bestMiss = Int.MAX_VALUE
            val best = ArrayList<Grid>()
            for (scale in scales) for (oy in -n..n) for (ox in -n..n) {
                val dx = c.dx * scale; val dy = c.dy * scale
                val g = Grid(c.x0 + 4 * (c.dx - dx) + ox * step * c.dx, c.y0 + 4.5f * (c.dy - dy) + oy * step * c.dy, dx, dy)
                val m = mismatches(readCells(shot, g), expected)
                if (m < bestMiss) { bestMiss = m; best.clear() }
                if (m == bestMiss) best += g
            }
            val k = best.size.toFloat()
            return Grid(best.sumOf { it.x0.toDouble() }.toFloat() / k, best.sumOf { it.y0.toDouble() }.toFloat() / k,
                best.sumOf { it.dx.toDouble() }.toFloat() / k, best.sumOf { it.dy.toDouble() }.toFloat() / k) to bestMiss
        }
        val coarse = around(guess, 0.2f, 3, listOf(0.95f, 1f, 1.05f))
        val fine = around(coarse.first, 0.05f, 2, listOf(0.98f, 1f, 1.02f))
        return listOf(guess to first, coarse, fine).minBy { it.second }
    }

    enum class Screen { MAIN, NEW_GAME, CONFIRM, OTHER }

    private fun Triple<Int, Int, Int>.cream() = first > 220 && second > 190 && third > 130
    private fun Triple<Int, Int, Int>.orange() = first > 185 && second in 130..195 && third < 110
    private fun Triple<Int, Int, Int>.dark() = first + second + third < 150

    // Which ohvui screen a screenshot shows; OTHER covers the board, menus, splash and ads
    fun screenOf(shot: Shot, l: Layout): Screen {
        val body = shot.mean(l.dialogBody); val head = shot.mean(dialogLayout(shot, l).header)
        if (body.cream() && head.orange()) return Screen.NEW_GAME
        // ohvui sometimes shows this box without dimming the main screen behind it
        if (body.cream()) return Screen.CONFIRM
        val wood = shot.mean(l.twoPlayersWood)
        if (!body.cream() && shot.mean(l.logo).dark() && wood.first > 180 && wood.third < 110) return Screen.MAIN
        return Screen.OTHER
    }

    enum class First { RED, BLACK, AUTO }

    // Current "Đi Trước" value in the New Game box, told apart by the width of its label (ĐỎ < ĐEN < TỰ ĐỘNG)
    fun firstOf(shot: Shot, l: Layout): First {
        val (x0, y0, x1, y1) = dialogLayout(shot, l).firstLabel.map { it.roundToInt() }
        var lo = Int.MAX_VALUE; var hi = -1
        for (y in y0 until y1) for (x in x0 until x1) {
            val c = shot.rgb(x, y)
            if (((c shr 16) and 255) + ((c shr 8) and 255) + (c and 255) < 200) { if (x < lo) lo = x; if (x > hi) hi = x }
        }
        val width = if (hi < 0) 0f else (hi - lo).toFloat() / shot.width
        return if (width < 0.055f) First.RED else if (width < 0.10f) First.BLACK else First.AUTO
    }
}
