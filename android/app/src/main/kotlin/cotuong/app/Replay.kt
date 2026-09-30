package cotuong.app

import android.graphics.Canvas as NativeCanvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import cotuong.core.Board
import cotuong.core.MoveTracker
import cotuong.core.Notation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.roundToInt

private const val RED_GLYPHS = "KAEHRCP帥仕相傌俥炮兵"
private const val BLACK_GLYPHS = "kaehrcp將士象馬車砲卒"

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

val SPEEDS = listOf(0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f, 3f)

// Slide time grows with distance so long moves stay readable; hold is the pause after landing
fun moveMillis(m: Board.Move?, speed: Float): Int {
    if (m == null) return 0
    val dist = maxOf(kotlin.math.abs(m.f2 - m.f1), kotlin.math.abs(m.r2 - m.r1))
    return ((220 + 55 * dist) / speed).toInt()
}

fun holdMillis(isMove: Boolean, speed: Float): Int = ((if (isMove) 650 else 1000) / speed).toInt()

// Board painter on android.graphics so the screen and the MP4 export share one drawing
class BoardRenderer {
    private val wood = 0xFFE9C68E.toInt()
    private val line = 0xFF5B3A1A.toInt()
    private val disc = 0xFFF7E6C4.toInt()
    private val redInk = 0xFFC62828.toInt()
    private val blackInk = 0xFF212121.toInt()
    private val highlight = 0xFF1E88E5.toInt()
    private val pick = 0xFF2E7D32.toInt()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    // Height is width * 1.1 (9x10 grid with one-cell margins); picked/targets mark a piece being moved by hand and its legal squares
    fun draw(
        c: NativeCanvas, width: Float, state: String, move: Board.Move?, before: String?, progress: Float,
        picked: Pair<Int, Int>? = null, targets: List<Pair<Int, Int>> = emptyList(),
    ) {
        val cell = width / 10f
        fun x(f: Int) = cell * (f + 1)
        fun y(r: Int) = cell * (r + 1)
        fill.color = wood
        c.drawRect(0f, 0f, width, width * 1.1f, fill)
        stroke.pathEffect = null; stroke.color = line; stroke.strokeWidth = cell * 0.025f
        for (r in 0 until Board.RANKS) c.drawLine(x(0), y(r), x(8), y(r), stroke)
        for (f in 0 until Board.FILES) {
            if (f == 0 || f == 8) c.drawLine(x(f), y(0), x(f), y(9), stroke)
            else { c.drawLine(x(f), y(0), x(f), y(4), stroke); c.drawLine(x(f), y(5), x(f), y(9), stroke) }
        }
        for (top in listOf(0, 7)) {
            c.drawLine(x(3), y(top), x(5), y(top + 2), stroke)
            c.drawLine(x(5), y(top), x(3), y(top + 2), stroke)
        }
        val m = cell * 0.12f
        stroke.strokeWidth = cell * 0.05f
        c.drawRect(x(0) - m, y(0) - m, x(8) + m, y(9) + m, stroke)
        label(c, "楚 河", cell * 3f, cell * 5.5f, cell * 0.55f, (line and 0x00FFFFFF) or 0xB0000000.toInt(), false)
        label(c, "漢 界", cell * 7f, cell * 5.5f, cell * 0.55f, (line and 0x00FFFFFF) or 0xB0000000.toInt(), false)
        val redFiles = "九八七六五四三二一"
        for (f in 0 until Board.FILES) {
            label(c, "${f + 1}", x(f), cell * 0.35f, cell * 0.3f, line, false)
            label(c, redFiles[f].toString(), x(f), cell * 10.65f, cell * 0.3f, line, false)
        }
        if (move != null) {
            stroke.color = highlight; stroke.strokeWidth = cell * 0.04f
            stroke.pathEffect = DashPathEffect(floatArrayOf(cell * 0.1f, cell * 0.07f), 0f)
            c.drawCircle(x(move.f1), y(move.r1), cell * 0.2f, stroke)
            stroke.pathEffect = null
            val captured = before?.let { Board.at(it, move.f2, move.r2) }
            if (captured != null && Board.isPiece(captured) && progress < 1f) piece(c, captured, x(move.f2), y(move.r2), cell, ((1f - progress) / 0.15f).coerceAtMost(1f))
        }
        for (r in 0 until Board.RANKS) for (f in 0 until Board.FILES) {
            val p = Board.at(state, f, r)
            if (!Board.isPiece(p) || (move != null && f == move.f2 && r == move.r2)) continue
            piece(c, p, x(f), y(r), cell, 1f)
        }
        if (move != null) {
            val px = x(move.f1) + (x(move.f2) - x(move.f1)) * progress
            val py = y(move.r1) + (y(move.r2) - y(move.r1)) * progress
            piece(c, Board.at(state, move.f2, move.r2), px, py, cell, 1f)
            stroke.color = highlight; stroke.strokeWidth = cell * 0.05f
            c.drawCircle(px, py, cell * 0.47f, stroke)
        }
        if (picked != null) {
            stroke.color = pick; stroke.strokeWidth = cell * 0.07f
            c.drawCircle(x(picked.first), y(picked.second), cell * 0.47f, stroke)
        }
        fill.color = pick; fill.alpha = 0xC0
        for ((f, r) in targets) c.drawCircle(x(f), y(r), cell * 0.14f, fill)
    }

    private fun piece(c: NativeCanvas, code: Char, cx: Float, cy: Float, cell: Float, alpha: Float) {
        val a = (alpha * 255).toInt()
        val ink = if (code.isUpperCase()) redInk else blackInk
        val r = cell * 0.44f
        fill.color = 0x40000000; fill.alpha = (0x40 * alpha).toInt()
        c.drawCircle(cx, cy + r * 0.08f, r, fill)
        fill.color = disc; fill.alpha = a
        c.drawCircle(cx, cy, r, fill)
        stroke.color = ink; stroke.alpha = a
        stroke.strokeWidth = r * 0.08f; c.drawCircle(cx, cy, r, stroke)
        stroke.strokeWidth = r * 0.04f; c.drawCircle(cx, cy, r * 0.8f, stroke)
        label(c, glyphOf(code), cx, cy, r * 1.05f, (ink and 0x00FFFFFF) or (a shl 24), true)
    }

    fun label(c: NativeCanvas, s: String, cx: Float, cy: Float, size: Float, color: Int, bold: Boolean) {
        text.color = color; text.textSize = size
        text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val fm = text.fontMetrics
        c.drawText(s, cx, cy - (fm.ascent + fm.descent) / 2f, text)
    }
}

// Replay of recognized moves: animated board, transport controls, clickable WXF move list, hand corrections, MP4 download
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReplayPanel(
    timeline: List<MoveTracker.Snapshot>, moves: List<MoveTracker.MoveRecord>, runId: Int,
    exporting: Boolean, exportMsg: String, onExport: (Float) -> Unit, onCorrect: (Int, Board.Move?) -> Unit,
) {
    if (timeline.isEmpty()) return
    val labels = remember(timeline, moves) { replayLabels(timeline, moves) }
    val renderer = remember { BoardRenderer() }
    // Keyed by run, not by timeline, so a correction keeps the viewer on the corrected step
    var step by remember(runId) { mutableIntStateOf(timeline.lastIndex) }
    if (step > timeline.lastIndex) step = timeline.lastIndex
    var playing by remember(runId) { mutableStateOf(false) }
    var editing by remember(runId) { mutableStateOf(false) }
    var picked by remember(runId, step, editing) { mutableStateOf<Pair<Int, Int>?>(null) }
    var speedIdx by remember { mutableIntStateOf(SPEEDS.indexOf(1f)) }
    val speed = SPEEDS[speedIdx]
    val snap = timeline[step]
    val prev = timeline.getOrNull(step - 1)
    val rec = moves.getOrNull(snap.move)
    // fresh animation per step, starting at 0 in the very first frame; only a single step forward slides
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

    Text("Tái hiện bàn cờ", style = MaterialTheme.typography.titleMedium)
    val moveNo = timeline.subList(0, step + 1).count { it.move >= 0 }
    val caption = if (rec != null) "Nước $moveNo/${timeline.count { it.move >= 0 }} · ${if (rec.side == Board.RED) "Đỏ" else "Đen"}: ${labels[step].full}" else labels[step].full
    Text(caption)
    val progress = anim.value
    // Editing shows the position before the move; the new move is picked as piece then legal square
    val base = if (editing && prev != null) prev.state else null
    val targets = remember(base, picked) {
        val p = picked
        if (base == null || p == null) emptyList()
        else Board.legalMoves(base, Board.sideOf(Board.at(base, p.first, p.second))).filter { it.f1 == p.first && it.r1 == p.second }.map { it.f2 to it.r2 }
    }
    Canvas(Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(10f / 11f).pointerInput(base, targets) {
        if (base == null) return@pointerInput
        detectTapGestures { o ->
            val cell = size.width / 10f
            val f = (o.x / cell - 1f).roundToInt(); val r = (o.y / cell - 1f).roundToInt()
            if (f !in 0 until Board.FILES || r !in 0 until Board.RANKS) return@detectTapGestures
            val p = picked
            if (p != null && (f to r) in targets) {
                onCorrect(step, Board.Move(p.first, p.second, f, r)); editing = false
            } else picked = if (Board.isPiece(Board.at(base, f, r))) f to r else null
        }
    }) {
        drawIntoCanvas {
            if (base != null) renderer.draw(it.nativeCanvas, size.width, base, null, null, 1f, picked, targets)
            else renderer.draw(it.nativeCanvas, size.width, snap.state, rec?.move, prev?.state, progress)
        }
    }
    if (editing) {
        Text("Chạm quân cần đi rồi chạm ô đích (chấm xanh) để thay nước này.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { onCorrect(step, null); editing = false; if (step > 0) step-- }) { Text("Xoá nước này") }
            TextButton(onClick = { editing = false }) { Text("Huỷ") }
        }
    } else if (rec != null && step > 0) {
        OutlinedButton(onClick = { playing = false; editing = true }) { Text("Sửa nước này") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { playing = false; editing = false; step = 0 }, contentPadding = PaddingValues(8.dp)) { Text("⏮") }
        OutlinedButton(onClick = { playing = false; editing = false; if (step > 0) step-- }, contentPadding = PaddingValues(8.dp)) { Text("◀") }
        Button(onClick = { editing = false; if (!playing && step == timeline.lastIndex) step = 0; playing = !playing }) { Text(if (playing) "Dừng" else "Phát") }
        OutlinedButton(onClick = { playing = false; editing = false; if (step < timeline.lastIndex) step++ }, contentPadding = PaddingValues(8.dp)) { Text("▶") }
        OutlinedButton(onClick = { playing = false; editing = false; step = timeline.lastIndex }, contentPadding = PaddingValues(8.dp)) { Text("⏭") }
    }
    if (timeline.size > 1) Slider(value = step.toFloat(), onValueChange = { playing = false; editing = false; step = it.toInt() },
        valueRange = 0f..timeline.lastIndex.toFloat(), steps = maxOf(0, timeline.size - 2), modifier = Modifier.widthIn(max = 420.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Tốc độ")
        OutlinedButton(onClick = { if (speedIdx > 0) speedIdx-- }, enabled = speedIdx > 0, contentPadding = PaddingValues(8.dp)) { Text("−") }
        Text("${if (speed % 1f == 0f) speed.toInt() else speed}×", Modifier.widthIn(min = 40.dp), style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = { if (speedIdx < SPEEDS.lastIndex) speedIdx++ }, enabled = speedIdx < SPEEDS.lastIndex, contentPadding = PaddingValues(8.dp)) { Text("+") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { onExport(speed) }, enabled = !exporting) { Text(if (exporting) "Đang xuất…" else "Tải video MP4") }
        Text(exportMsg, style = MaterialTheme.typography.bodySmall)
    }
    Text("Biên bản (ký pháp WXF):", style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        labels.forEachIndexed { i, l ->
            val color = if (i == step) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
            Surface(color = color, shape = MaterialTheme.shapes.small, modifier = Modifier.clickable { playing = false; editing = false; step = i }) {
                Text(l.short, Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
