package cotuong.app

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas as NativeCanvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cotuong.core.Board
import cotuong.core.MoveTracker
import cotuong.core.Notation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

private const val RED_GLYPHS = "KAEHRCP帥仕相傌俥炮兵"
private const val BLACK_GLYPHS = "kaehrcp將士象馬車砲卒"
private val PIECE_NAME = mapOf('K' to "Tướng", 'A' to "Sĩ", 'E' to "Tượng", 'H' to "Mã", 'R' to "Xe", 'C' to "Pháo", 'P' to "Tốt")

// Piece code -> Chinese character (red and black use different glyphs)
fun glyphOf(c: Char): String {
    val set = if (c.isUpperCase()) RED_GLYPHS else BLACK_GLYPHS
    val i = set.indexOf(c)
    return if (i in 0..6) set[i + 7].toString() else "?"
}

// Per-timeline-step labels in WXF: short for the move list, full (with move number) for captions
data class StepLabel(val short: String, val full: String)

fun replayLabels(timeline: List<MoveTracker.Snapshot>, moves: List<MoveTracker.MoveRecord>): List<StepLabel> {
    var n = 0
    var lastRed = false
    // Numbering state after each move count, restored when the video goes back to an earlier position
    val saved = HashMap<Int, Pair<Int, Boolean>>().apply { put(0, 0 to false) }
    return timeline.mapIndexed { i, s ->
        val rec = moves.getOrNull(s.move)
        if (rec == null) {
            val back = s.backTo?.let { saved[it] }
            if (back != null) {
                n = back.first; lastRed = back.second
                return@mapIndexed if (n == 0) StepLabel("↩ đầu", "Quay lại thế cờ ban đầu") else StepLabel("↩ $n", "Quay lại thế sau nước $n")
            }
            lastRed = false
            return@mapIndexed if (s.resync) StepLabel("↻", "Nhận lại thế cờ") else StepLabel("Bắt đầu", "Thế cờ ban đầu")
        }
        val w = Notation.wxf(timeline[i - 1].state, rec.move)
        val label = if (rec.side == Board.RED) {
            n++; lastRed = true
            StepLabel("$n. $w", "$n. $w")
        } else {
            val cont = lastRed
            if (!cont) n++
            lastRed = false
            StepLabel(if (cont) w else "$n. … $w", "$n. … $w")
        }
        saved[s.move + 1] = n to lastRed
        label
    }
}

// WXF move in words, e.g. "Mã 5 tiến 4 ăn Tốt"
fun describeMove(wxf: String, captured: Char?): String {
    val m = Regex("^([KAEHRCP])([1-9+\\-])([+\\-=])([1-9])$").find(wxf)
    var t = if (m == null) wxf else {
        val (p, from, act, to) = m.destructured
        val where = when (from) { "+" -> "trước"; "-" -> "sau"; else -> from }
        "${PIECE_NAME[p[0]]} $where ${when (act) { "+" -> "tiến"; "-" -> "thoái"; else -> "bình" }} $to"
    }
    if (captured != null && Board.isPiece(captured)) t += " ăn ${PIECE_NAME[captured.uppercaseChar()]}"
    return t
}

// Move number and WXF text of a step label ("11. H5+4", "10. … R2+9", "E5+3")
private fun splitLabel(full: String): Pair<Int?, String> {
    val m = Regex("^(\\d+)\\. (… )?(.*)$").find(full) ?: return null to full
    return m.groupValues[1].toInt() to m.groupValues[3]
}

// Two-column record: one row per move number (red | black), full-width rows for takebacks and re-reads
data class RecRow(val n: Int = 0, val red: Int? = null, val black: Int? = null, val note: String? = null, val noteStep: Int = -1)

fun recordRows(timeline: List<MoveTracker.Snapshot>, moves: List<MoveTracker.MoveRecord>, labels: List<StepLabel>): List<RecRow> {
    val rows = ArrayList<RecRow>()
    for (i in 1..timeline.lastIndex) {
        val rec = moves.getOrNull(timeline[i].move)
        if (rec == null) { rows += RecRow(note = if (timeline[i].backTo != null) "↩ ${labels[i].full}" else "↻ Nhận lại thế cờ", noteStep = i); continue }
        val n = splitLabel(labels[i].full).first ?: rows.lastOrNull()?.n ?: 0
        val last = rows.lastOrNull()
        if (rec.side == Board.BLACK && last != null && last.note == null && last.n == n && last.black == null) rows[rows.lastIndex] = last.copy(black = i)
        else rows += if (rec.side == Board.RED) RecRow(n, red = i) else RecRow(n, black = i)
    }
    return rows
}

val SPEEDS = listOf(0.5f, 1f, 1.5f, 2f, 3f)
val SPEED_LABELS = listOf("0,5×", "1×", "1,5×", "2×", "3×")

// Slide time grows with distance so long moves stay readable; hold is the pause after landing
fun moveMillis(m: Board.Move?, speed: Float): Int {
    if (m == null) return 0
    val dist = maxOf(kotlin.math.abs(m.f2 - m.f1), kotlin.math.abs(m.r2 - m.r1))
    return ((220 + 55 * dist) / speed).toInt()
}

fun holdMillis(isMove: Boolean, speed: Float): Int = ((if (isMove) 650 else 1000) / speed).toInt()

// Board painter on android.graphics so the screen and the MP4 export share one drawing
class BoardRenderer(grain: Bitmap? = null) {
    private val line = 0xFF5B3A1A.toInt()
    private val redInk = 0xFFB3261E.toInt()
    private val blackInk = 0xFF2A1B10.toInt()
    private val highlight = 0xFF1F6FB8.toInt()
    private val pick = 0xFF2E7D32.toInt()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val grainPaint = grain?.let { Paint().apply { shader = BitmapShader(it, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) } }
    private val glyphFace = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    private val numberFace = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)

    // Height is width * 1.1 (9x10 grid with one-cell margins); picked/targets mark a hand move, small = thumbnail
    fun draw(
        c: NativeCanvas, width: Float, state: String, move: Board.Move?, before: String?, progress: Float,
        picked: Pair<Int, Int>? = null, targets: List<Pair<Int, Int>> = emptyList(), small: Boolean = false,
    ) {
        val cell = width / 10f
        val h = width * 1.1f
        fun x(f: Int) = cell * (f + 1)
        fun y(r: Int) = cell * (r + 1)
        fill.shader = LinearGradient(0f, 0f, width * 0.4f, h, intArrayOf(0xFFF2D6A2.toInt(), 0xFFE3BA7E.toInt(), 0xFFD8AB6C.toInt()), floatArrayOf(0f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, width, h, fill)
        fill.shader = null
        grainPaint?.let { c.drawRect(0f, 0f, width, h, it) }
        stroke.pathEffect = null; stroke.color = line
        stroke.strokeWidth = cell * (if (small) 0.12f else 0.07f)
        val m = cell * 0.18f
        c.drawRect(x(0) - m, y(0) - m, x(8) + m, y(9) + m, stroke)
        stroke.strokeWidth = cell * (if (small) 0.06f else 0.03f)
        for (r in 0 until Board.RANKS) c.drawLine(x(0), y(r), x(8), y(r), stroke)
        for (f in 0 until Board.FILES) {
            if (f == 0 || f == 8) c.drawLine(x(f), y(0), x(f), y(9), stroke)
            else { c.drawLine(x(f), y(0), x(f), y(4), stroke); c.drawLine(x(f), y(5), x(f), y(9), stroke) }
        }
        for (top in listOf(0, 7)) { c.drawLine(x(3), y(top), x(5), y(top + 2), stroke); c.drawLine(x(5), y(top), x(3), y(top + 2), stroke) }
        if (!small) {
            val river = (line and 0x00FFFFFF) or 0x9E000000.toInt()
            label(c, "楚 河", cell * 3f, cell * 5.5f, cell * 0.5f, river, true, glyphFace)
            label(c, "漢 界", cell * 7f, cell * 5.5f, cell * 0.5f, river, true, glyphFace)
            val redFiles = "九八七六五四三二一"
            for (f in 0 until Board.FILES) {
                label(c, "${f + 1}", x(f), cell * 0.42f, cell * 0.3f, line, true, numberFace)
                label(c, redFiles[f].toString(), x(f), cell * 10.6f, cell * 0.3f, 0xFF8F1D17.toInt(), true, glyphFace)
            }
            stroke.strokeWidth = cell * 0.025f
            val marks = listOf(1 to 2, 7 to 2, 1 to 7, 7 to 7, 0 to 3, 2 to 3, 4 to 3, 6 to 3, 8 to 3, 0 to 6, 2 to 6, 4 to 6, 6 to 6, 8 to 6)
            for ((f, r) in marks) for (dx in listOf(-1, 1)) for (dy in listOf(-1, 1)) {
                if ((f == 0 && dx < 0) || (f == 8 && dx > 0)) continue
                val px = x(f); val py = y(r); val a = cell * 0.09f; val b = cell * 0.24f
                c.drawLine(px + dx * a, py + dy * b, px + dx * a, py + dy * a, stroke)
                c.drawLine(px + dx * a, py + dy * a, px + dx * b, py + dy * a, stroke)
            }
        }
        if (move != null) {
            stroke.color = highlight; stroke.strokeWidth = cell * 0.05f
            stroke.pathEffect = DashPathEffect(floatArrayOf(cell * 0.1f, cell * 0.07f), 0f)
            c.drawCircle(x(move.f1), y(move.r1), cell * 0.24f, stroke)
            stroke.pathEffect = null
            val captured = before?.let { Board.at(it, move.f2, move.r2) }
            if (captured != null && Board.isPiece(captured) && progress < 1f) piece(c, captured, x(move.f2), y(move.r2), cell, ((1f - progress) / 0.15f).coerceAtMost(1f), small)
        }
        for (r in 0 until Board.RANKS) for (f in 0 until Board.FILES) {
            val p = Board.at(state, f, r)
            if (!Board.isPiece(p) || (move != null && f == move.f2 && r == move.r2)) continue
            piece(c, p, x(f), y(r), cell, 1f, small)
        }
        if (move != null) {
            val px = x(move.f1) + (x(move.f2) - x(move.f1)) * progress
            val py = y(move.r1) + (y(move.r2) - y(move.r1)) * progress
            piece(c, Board.at(state, move.f2, move.r2), px, py, cell, 1f, small)
            stroke.color = highlight; stroke.strokeWidth = cell * 0.07f
            c.drawCircle(px, py, cell * 0.48f, stroke)
        }
        if (picked != null) {
            stroke.color = pick; stroke.strokeWidth = cell * 0.09f
            c.drawCircle(x(picked.first), y(picked.second), cell * 0.5f, stroke)
        }
        for ((f, r) in targets) {
            if (Board.isPiece(Board.at(state, f, r))) {
                stroke.color = pick; stroke.strokeWidth = cell * 0.08f
                stroke.pathEffect = DashPathEffect(floatArrayOf(cell * 0.14f, cell * 0.08f), 0f)
                c.drawCircle(x(f), y(r), cell * 0.5f, stroke)
                stroke.pathEffect = null
            } else { fill.color = pick; fill.alpha = 0xE6; c.drawCircle(x(f), y(r), cell * 0.16f, fill); fill.alpha = 0xFF }
        }
    }

    private fun piece(c: NativeCanvas, code: Char, cx: Float, cy: Float, cell: Float, alpha: Float, small: Boolean) {
        val a = (alpha * 255).toInt()
        val ink = if (code.isUpperCase()) redInk else blackInk
        val r = cell * 0.43f
        fill.color = 0x47462810; fill.alpha = (0x47 * alpha).toInt()
        c.drawCircle(cx + cell * 0.04f, cy + cell * 0.07f, r, fill)
        fill.color = 0xFFFFFFFF.toInt()
        fill.shader = RadialGradient(cx - r * 0.25f, cy - r * 0.35f, r * 1.5f, intArrayOf(0xFFFFF9EA.toInt(), 0xFFF4DFB4.toInt(), 0xFFDDBB84.toInt()), floatArrayOf(0f, 0.68f, 1f), Shader.TileMode.CLAMP)
        fill.alpha = a
        c.drawCircle(cx, cy, r, fill)
        fill.shader = null
        stroke.color = ink; stroke.alpha = a
        stroke.strokeWidth = cell * (if (small) 0.08f else 0.05f); c.drawCircle(cx, cy, r, stroke)
        if (!small) { stroke.strokeWidth = cell * 0.022f; stroke.alpha = (a * 0.75f).toInt(); c.drawCircle(cx, cy, cell * 0.34f, stroke) }
        stroke.alpha = 0xFF
        label(c, glyphOf(code), cx, cy, cell * (if (small) 0.56f else 0.5f), (ink and 0x00FFFFFF) or (a shl 24), true, glyphFace)
    }

    fun label(c: NativeCanvas, s: String, cx: Float, cy: Float, size: Float, color: Int, bold: Boolean, face: Typeface? = null) {
        text.color = color; text.textSize = size
        text.typeface = face ?: if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val fm = text.fontMetrics
        c.drawText(s, cx, cy - (fm.ascent + fm.descent) / 2f, text)
    }
}

// Wood-framed board canvas; taps are reported as (file, rank)
@Composable
fun BoardView(
    state: String, modifier: Modifier = Modifier, move: Board.Move? = null, before: String? = null, progress: Float = 1f,
    picked: Pair<Int, Int>? = null, targets: List<Pair<Int, Int>> = emptyList(), small: Boolean = false, onTap: ((Int, Int) -> Unit)? = null,
) {
    val grain = LocalGrain.current
    val renderer = remember(grain) { BoardRenderer(grain?.asAndroidBitmap()) }
    val tap by rememberUpdatedState(onTap)
    val shape = RoundedCornerShape(if (small) 6.dp else 10.dp)
    Canvas(modifier.aspectRatio(10f / 11f).shadow(if (small) 1.dp else 4.dp, shape).clip(shape).pointerInput(onTap != null) {
        if (onTap == null) return@pointerInput
        detectTapGestures { o ->
            val cell = size.width / 10f
            val f = (o.x / cell - 1f).roundToInt(); val r = (o.y / cell - 1f).roundToInt()
            if (f in 0 until Board.FILES && r in 0 until Board.RANKS) tap?.invoke(f, r)
        }
    }) {
        drawIntoCanvas { renderer.draw(it.nativeCanvas, size.width, state, move, before, progress, picked, targets, small) }
    }
}

// Board inside a darker wooden frame
@Composable
fun FramedBoard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Box(modifier.shadow(6.dp, shape).clip(shape).wood(Color(0xFFB9864C), Color(0xFF99693A)).padding(8.dp)) { content() }
}

data class ExportUi(val running: Boolean = false, val pct: Int = 0, val done: String? = null, val uri: android.net.Uri? = null, val error: String? = null)

// Replay of recognized moves: caption, animated board, transport, tools, two-column record, hand corrections, MP4 export
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReplayScreen(
    title: String, sub: String, timeline: List<MoveTracker.Snapshot>, moves: List<MoveTracker.MoveRecord>, runId: Int,
    export: ExportUi, onBack: () -> Unit, onCorrect: (Int, Board.Move?) -> Unit, onShare: () -> Unit,
    onExport: (Float) -> Unit, onOpenVideo: () -> Unit, onAutoPlay: () -> Unit,
) {
    if (timeline.isEmpty()) return
    val labels = remember(timeline, moves) { replayLabels(timeline, moves) }
    val rows = remember(timeline, moves) { recordRows(timeline, moves, labels) }
    val total = remember(timeline) { timeline.count { it.move >= 0 } }
    // Keyed by run, not by timeline, so a correction keeps the viewer on the corrected step
    var step by remember(runId) { mutableIntStateOf(timeline.lastIndex) }
    if (step > timeline.lastIndex) step = timeline.lastIndex
    var playing by remember(runId) { mutableStateOf(false) }
    var editing by remember(runId) { mutableStateOf(false) }
    var picked by remember(runId, step, editing) { mutableStateOf<Pair<Int, Int>?>(null) }
    var fixed by remember(runId, step) { mutableStateOf<String?>(null) }
    var speedIdx by remember { mutableIntStateOf(1) }
    var sheet by remember { mutableStateOf(false) }
    val speed = SPEEDS[speedIdx]
    val snap = timeline[step]
    val prev = timeline.getOrNull(step - 1)
    val rec = moves.getOrNull(snap.move)
    // Fresh animation per step, starting at 0 in the very first frame; only a single step forward slides
    var lastStep by remember(runId) { mutableIntStateOf(step) }
    val anim = remember(timeline, step) { Animatable(if (step == lastStep + 1) 0f else 1f) }
    LaunchedEffect(timeline, step) {
        lastStep = step
        anim.animateTo(1f, tween(moveMillis(rec?.move, speed), easing = FastOutSlowInEasing))
    }
    LaunchedEffect(playing, step, speed) {
        if (!playing) return@LaunchedEffect
        snapshotFlow { anim.value }.first { it >= 1f }
        delay(holdMillis(rec != null, speed).toLong())
        if (step < timeline.lastIndex) step++ else playing = false
    }
    val go = { i: Int -> playing = false; editing = false; step = i.coerceIn(0, timeline.lastIndex) }
    val moveNo = remember(timeline, step) { timeline.subList(0, step + 1).count { it.move >= 0 } }
    val (_, wxfNow) = splitLabel(labels[step].full)
    val desc = when {
        rec != null -> describeMove(wxfNow, prev?.let { Board.at(it.state, rec.move.f2, rec.move.r2) })
        snap.backTo != null -> "Video bình luận quay lại thế cũ"
        snap.resync -> "App nhận lại thế cờ trên video"
        else -> "Thế cờ ban đầu"
    }
    // Editing shows the position before the move; the new move is picked as piece then legal square
    val base = if (editing && prev != null) prev.state else null
    val targets = remember(base, picked) {
        val p = picked
        if (base == null || p == null) emptyList()
        else Board.legalMoves(base, Board.sideOf(Board.at(base, p.first, p.second))).filter { it.f1 == p.first && it.r1 == p.second }.map { it.f2 to it.r2 }
    }
    val onTap: ((Int, Int) -> Unit)? = if (base == null) null else { f, r ->
        val p = picked
        if (p != null && (f to r) in targets) {
            val mv = Board.Move(p.first, p.second, f, r)
            val w = Notation.wxf(base, mv)
            onCorrect(step, mv); editing = false
            fixed = "${splitLabel(labels[step].full).first ?: ""}. $w · ${describeMove(w, Board.at(base, f, r))}"
        } else picked = if (Board.isPiece(Board.at(base, f, r)) && rec != null && Board.sideOf(Board.at(base, f, r)) == rec.side) f to r else null
    }

    val board: @Composable (Modifier) -> Unit = { m ->
        FramedBoard(m) {
            if (base != null) BoardView(base, Modifier.fillMaxWidth(), picked = picked, targets = targets, onTap = onTap)
            else BoardView(snap.state, Modifier.fillMaxWidth(), move = rec?.move, before = prev?.state, progress = anim.value)
        }
    }
    val caption: @Composable () -> Unit = {
        when {
            editing -> PaperCard(fill = Wood.Amber, line = Wood.AmberLine) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(Ic.Edit, 20.dp, Wood.Red2)
                    Text("Đang sửa: ${if (rec?.side == Board.RED) "Đỏ" else "Đen"} ${labels[step].full} ($desc)", style = MaterialTheme.typography.labelLarge, color = Wood.Red2)
                }
                Text("1. Chạm quân cần đi (viền xanh lá).\n2. Chạm chấm xanh để chọn ô đến.", style = MaterialTheme.typography.bodyMedium)
            }
            fixed != null -> PaperCard(fill = Wood.GreenSoft, line = Wood.GreenLine) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(Ic.Check, 20.dp, Wood.Green); Text("Đã thay nước", style = MaterialTheme.typography.labelMedium, color = Wood.GreenInk)
                }
                Text(fixed!!, fontFamily = NumberFont, fontSize = 20.sp, color = Wood.GreenInk)
                Text("Các nước sau được tính lại. Nước không còn hợp lệ sẽ hiện ↻ và giữ kết quả nhận diện.", style = MaterialTheme.typography.bodySmall)
            }
            else -> PaperCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.clip(RoundedCornerShape(50)).background(Wood.Red).padding(horizontal = 12.dp, vertical = 3.dp)) {
                        Text(if (rec != null) "Nước $moveNo/$total" else if (step == 0) "Bắt đầu" else "Thế cờ", style = MaterialTheme.typography.labelMedium, color = Wood.Paper2)
                    }
                    if (rec != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Box(Modifier.size(12.dp).clip(CircleShape).background(if (rec.side == Board.RED) Wood.Red else Color(0xFF2A1B10)))
                        Text(if (rec.side == Board.RED) "Đỏ đi" else "Đen đi", style = MaterialTheme.typography.labelMedium, color = Wood.Ink2)
                    }
                }
                Text(if (rec != null) labels[step].full else labels[step].full.let { if (snap.backTo != null) "↩ $it" else it }, fontFamily = NumberFont, fontSize = 22.sp, color = Wood.Ink)
                Text(desc, style = MaterialTheme.typography.bodyMedium, color = Wood.Ink2, modifier = Modifier.offset(y = (-6).dp))
            }
        }
    }
    val controls: @Composable () -> Unit = {
        if (editing) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BigButton("Xoá nước này", { onCorrect(step, null); editing = false; if (step > 0) step-- }, Modifier.weight(1.35f), Btn.Danger, Ic.Trash)
            BigButton("Huỷ", { editing = false }, Modifier.weight(1f), Btn.Ghost)
        } else {
            PaperCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                    RoundIcon(Ic.First, { go(0) }, iconSize = 20.dp)
                    RoundIcon(Ic.Prev, { go(step - 1) })
                    Box(Modifier.size(56.dp).shadow(4.dp, CircleShape).clip(CircleShape).background(Brush.verticalGradient(listOf(Color(0xFFC43429), Wood.RedBottom)))
                        .clickable { editing = false; if (!playing && step == timeline.lastIndex) step = 0; playing = !playing }, contentAlignment = Alignment.Center) {
                        AppIcon(if (playing) Ic.Pause else Ic.Play, 26.dp, Wood.Paper2)
                    }
                    RoundIcon(Ic.Next, { go(step + 1) })
                    RoundIcon(Ic.Last, { go(timeline.lastIndex) }, iconSize = 20.dp)
                }
                if (timeline.size > 1) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("$moveNo", style = MaterialTheme.typography.bodySmall, modifier = Modifier.widthIn(min = 24.dp))
                    Slider(value = step.toFloat(), onValueChange = { go(it.roundToInt()) }, valueRange = 0f..timeline.lastIndex.toFloat(), modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(thumbColor = Wood.Red, activeTrackColor = Wood.Red, inactiveTrackColor = Wood.Divider))
                    Text("$total", style = MaterialTheme.typography.bodySmall, modifier = Modifier.widthIn(min = 24.dp))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Tốc độ", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Segmented(SPEED_LABELS, speedIdx) { speedIdx = it }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ToolButton("Sửa nước", Ic.Edit, Modifier.weight(1f), enabled = rec != null && step > 0) { playing = false; editing = true; fixed = null }
                ToolButton("Chia sẻ", Ic.Share, Modifier.weight(1f)) { onShare() }
                ToolButton("Xuất MP4", Ic.Film, Modifier.weight(1f)) { playing = false; sheet = true }
            }
            BigButton("Đi lại trên app Cờ Tướng", { playing = false; onAutoPlay() }, Modifier.fillMaxWidth(), Btn.Wood, Ic.Play)
        }
    }
    val record: @Composable (Modifier) -> Unit = { m -> RecordCard(rows, labels, step, total, m) { go(it) } }

    Column(Modifier.fillMaxSize().paper()) {
        Plank(title, sub, onBack = { if (editing) editing = false else onBack() })
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (maxWidth >= 700.dp) Row(Modifier.fillMaxSize().padding(18.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                board(Modifier.fillMaxHeight().aspectRatio(10f / 11.4f))
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    caption(); controls(); record(Modifier.height(280.dp))
                }
            } else PageColumn(Modifier.fillMaxSize()) {
                caption(); board(Modifier.fillMaxWidth()); controls(); record(Modifier.height(330.dp))
            }
        }
    }
    if (sheet) ExportSheet(export, onDismiss = { sheet = false }, onExport = onExport, onOpen = onOpenVideo)
}

@Composable
private fun ToolButton(text: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(modifier.height(76.dp).shadow(2.dp, shape).clip(shape).wood(Color(0xFFF0D29E), Color(0xFFDDB176), 0.5f).border(1.dp, Wood.Edge, shape)
        .clickable(enabled = enabled, onClick = onClick).padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        val tint = if (enabled) Wood.Ink else Wood.Ink2.copy(alpha = 0.45f)
        AppIcon(icon, 22.dp, tint)
        Spacer(Modifier.height(4.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = tint)
    }
}

// Record table: sticky Red | Black header, current move highlighted in gold, auto-scrolled into view
@Composable
private fun RecordCard(rows: List<RecRow>, labels: List<StepLabel>, step: Int, total: Int, modifier: Modifier, onPick: (Int) -> Unit) {
    val list = rememberLazyListState()
    val rowOfStep = remember(rows, step) { rows.indexOfFirst { it.red == step || it.black == step || it.noteStep == step } }
    LaunchedEffect(rowOfStep) {
        if (rowOfStep < 0) return@LaunchedEffect
        val visible = list.layoutInfo.visibleItemsInfo
        if (visible.isEmpty() || rowOfStep <= visible.first().index || rowOfStep >= visible.last().index) list.animateScrollToItem(maxOf(0, rowOfStep - 2))
    }
    PaperCard {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { AppIcon(Ic.Moves, 20.dp); Text("Biên bản", style = MaterialTheme.typography.titleMedium) }
            Text("$total nước · ký pháp WXF", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
        }
        val shape = RoundedCornerShape(12.dp)
        Column(modifier.fillMaxWidth().clip(shape).background(Color(0xFFFFFBF3)).border(1.dp, Color(0xFFE3CFA9), shape)) {
            Row(Modifier.fillMaxWidth().background(Wood.Paper3).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("#", Modifier.width(44.dp), style = MaterialTheme.typography.labelMedium)
                SideHead("Đỏ", Wood.Red, Modifier.weight(1f)); SideHead("Đen", Color(0xFF2A1B10), Modifier.weight(1f))
            }
            LazyColumn(state = list, modifier = Modifier.fillMaxWidth().weight(1f)) {
                itemsIndexed(rows) { _, row ->
                    if (row.note != null) Text(row.note, Modifier.fillMaxWidth().background(if (row.noteStep == step) Wood.GoldSoft else Color.Transparent)
                        .clickable { onPick(row.noteStep) }.padding(horizontal = 10.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium, fontStyle = FontStyle.Italic, color = Wood.Ink2)
                    else Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("${row.n}", Modifier.width(44.dp).padding(start = 6.dp), style = MaterialTheme.typography.bodyMedium, color = Wood.Ink2)
                        MoveCell(row.red?.let { splitLabel(labels[it].full).second }, row.red == step, Wood.Red2, Modifier.weight(1f)) { row.red?.let(onPick) }
                        MoveCell(row.black?.let { splitLabel(labels[it].full).second }, row.black == step, Wood.Ink, Modifier.weight(1f)) { row.black?.let(onPick) }
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFFF0E3CB)))
                }
            }
        }
        Text("↩ video bình luận quay lại thế cũ · ↻ app nhận lại thế cờ", style = MaterialTheme.typography.labelSmall, color = Wood.Ink2)
    }
}

@Composable
private fun SideHead(text: String, dot: Color, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(dot)); Text(text, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun MoveCell(text: String?, on: Boolean, color: Color, modifier: Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Box(modifier.padding(2.dp).clip(shape).background(if (on) Wood.GoldSoft else Color.Transparent).then(if (on) Modifier.border(2.dp, Wood.Gold, shape) else Modifier)
        .clickable(enabled = text != null, onClick = onClick).padding(horizontal = 8.dp, vertical = 8.dp)) {
        Text(text ?: if (color == Wood.Red2) "…" else "", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = if (text == null) Wood.Ink2 else color)
    }
}

// Bottom sheet: pick a speed, export, then open the saved video
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExportSheet(export: ExportUi, onDismiss: () -> Unit, onExport: (Float) -> Unit, onOpen: () -> Unit) {
    var sp by remember { mutableIntStateOf(1) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Wood.Paper2, dragHandle = {
        Box(Modifier.padding(top = 12.dp).size(44.dp, 5.dp).clip(RoundedCornerShape(3.dp)).background(Wood.Border2))
    }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 12.dp, bottom = 24.dp).windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { AppIcon(Ic.Film); Text("Xuất video MP4", style = MaterialTheme.typography.titleLarge) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Tốc độ", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Segmented(SPEED_LABELS.take(4), sp) { if (!export.running) sp = it }
            }
            Text("720 × 880 · 30 hình/giây", style = MaterialTheme.typography.bodySmall)
            if (export.running || export.done != null || export.error != null) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(export.error ?: if (export.done != null) "Đã lưu: ${export.done}" else "Đang xuất…", style = MaterialTheme.typography.bodyMedium,
                        color = if (export.error != null) Wood.Red else Wood.Ink, modifier = Modifier.weight(1f))
                    if (export.running) Text("${export.pct}%", fontFamily = NumberFont, fontSize = 17.sp)
                }
                LinearProgressIndicator(progress = { if (export.done != null) 1f else export.pct / 100f }, Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)),
                    color = Wood.Red, trackColor = Color(0xFFEFE3CC), drawStopIndicator = {})
            }
            Tip("Lưu vào thư mục Movies/CoTuong trên điện thoại.", Ic.Folder)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton(if (export.done != null || export.running) "Đóng" else "Huỷ", onDismiss, Modifier.weight(1f), Btn.Ghost)
                when {
                    export.done != null && export.uri != null -> BigButton("Mở video", onOpen, Modifier.weight(1.3f), Btn.Primary, Ic.Play)
                    export.running -> BigButton("Đang xuất…", {}, Modifier.weight(1.3f), Btn.Primary, enabled = false)
                    else -> BigButton("Xuất video", { onExport(SPEEDS[sp]) }, Modifier.weight(1.3f), Btn.Primary, Ic.Download)
                }
            }
        }
    }
}
