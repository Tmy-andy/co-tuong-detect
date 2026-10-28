package cotuong.app

import android.net.Uri
import android.widget.VideoView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import cotuong.core.Board
import cotuong.core.Edit
import cotuong.core.MoveTracker
import cotuong.core.Ohvui
import kotlinx.coroutines.delay

// Fixing the spots that block a replay in ohvui: video around the spot, board before it to add moves, nearby moves to delete
@Composable
fun FixScreen(
    title: String, timeline: List<MoveTracker.Snapshot>, moves: List<MoveTracker.MoveRecord>, videoPath: String?, canUndo: Boolean,
    onEdit: (Int, Edit) -> Unit, onUndo: () -> Unit, onDone: () -> Unit, onBack: () -> Unit,
) {
    val line = remember(timeline, moves) { Ohvui.line(timeline, moves) }
    val labels = remember(timeline, moves) { replayLabels(timeline, moves) }
    val spot = (line as? Ohvui.Line.NeedsFix)?.step
    var picked by remember(timeline) { mutableStateOf<Pair<Int, Int>?>(null) }
    Column(Modifier.fillMaxSize().paper()) {
        Plank("Sửa chỗ lỗi", title, onBack = onBack)
        PageColumn(Modifier.weight(1f)) {
            when {
                line is Ohvui.Line.Playable -> PaperCard(fill = Wood.GreenSoft, line = Wood.GreenLine) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppIcon(Ic.Check, 20.dp, Wood.Green); Text("Ván đã liền mạch: ${line.moves.size} nước", style = MaterialTheme.typography.titleMedium, color = Wood.GreenInk)
                    }
                    Text("Bấm OK để lưu và chạy trên app Cờ Tướng.", style = MaterialTheme.typography.bodyMedium)
                }
                line is Ohvui.Line.NotFromStart -> PaperCard(fill = Wood.Amber, line = Wood.AmberLine) {
                    Text("Video không bắt đầu từ thế khởi đầu", style = MaterialTheme.typography.titleMedium, color = Wood.Red2)
                    Text("Chế độ Hai Người Chơi chỉ đi được ván từ thế khởi đầu. Ván bày giữa chừng sẽ hỗ trợ sau.", style = MaterialTheme.typography.bodyMedium)
                }
                line is Ohvui.Line.Empty -> PaperCard { Text("Ván chưa có nước nào.", style = MaterialTheme.typography.bodyMedium) }
                spot != null -> {
                    val snap = timeline[spot]
                    val before = timeline[spot - 1]
                    PaperCard(fill = Wood.Amber, line = Wood.AmberLine) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppIcon(Ic.Info, 20.dp, Wood.Red2)
                            Text("${(line as Ohvui.Line.NeedsFix).why} · ${clock(snap.t)}", style = MaterialTheme.typography.labelLarge, color = Wood.Red2)
                        }
                        Text(if (snap.move >= 0) "Xem đoạn video, xoá nước sai rồi thêm nước đúng." else
                            "Xem đoạn video, thêm các nước bị sót trên bàn bên dưới cho tới khi khớp thế app đọc được, hoặc bỏ chỗ này.",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    if (videoPath != null) ClipPlayer(videoPath, maxOf(0.0, before.t - 2.0), snap.t + 2.0)
                    else Tip("Không còn video gốc trong máy, chỉ sửa được theo biên bản.")
                    // Board before the spot: piece, then one of its legal squares, inserts a move there
                    val base = before.state
                    val targets = remember(base, picked) {
                        val p = picked ?: return@remember emptyList()
                        Board.legalMoves(base, Board.sideOf(Board.at(base, p.first, p.second))).filter { it.f1 == p.first && it.r1 == p.second }.map { it.f2 to it.r2 }
                    }
                    Text("Thế cờ trước chỗ lỗi — chạm quân rồi chạm ô đến để thêm nước", style = MaterialTheme.typography.labelLarge)
                    FramedBoard(Modifier.fillMaxWidth()) {
                        BoardView(base, Modifier.fillMaxWidth(), picked = picked, targets = targets) { f, r ->
                            val p = picked
                            picked = if (p != null && (f to r) in targets) { onEdit(spot, Edit.Insert(Board.Move(p.first, p.second, f, r))); null }
                            else if (Board.isPiece(Board.at(base, f, r))) f to r else null
                        }
                    }
                    if (snap.move < 0) {
                        Text("Thế app đọc được trên video", style = MaterialTheme.typography.labelLarge)
                        Box(Modifier.fillMaxWidth(0.5f)) { BoardView(snap.state, Modifier.fillMaxWidth(), small = true) }
                    }
                    NearbyMoves(timeline, moves, labels, spot) { onEdit(it, Edit.Delete) }
                    if (snap.move < 0) BigButton("Bỏ chỗ resync này", { onEdit(spot, Edit.Delete) }, Modifier.fillMaxWidth(), Btn.Wood, Ic.Trash)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton("Hoàn tác", onUndo, Modifier.weight(1f), Btn.Ghost, enabled = canUndo)
                BigButton("OK", onDone, Modifier.weight(1.3f), Btn.Primary, Ic.Check, enabled = line is Ohvui.Line.Playable)
            }
        }
    }
}

// Moves a few steps around the spot, each deletable
@Composable
private fun NearbyMoves(timeline: List<MoveTracker.Snapshot>, moves: List<MoveTracker.MoveRecord>, labels: List<StepLabel>, spot: Int, onDelete: (Int) -> Unit) {
    PaperCard {
        Text("Các nước quanh chỗ lỗi", style = MaterialTheme.typography.titleMedium)
        for (k in maxOf(1, spot - 4)..minOf(timeline.lastIndex, spot + 3)) {
            val s = timeline[k]
            val shape = RoundedCornerShape(8.dp)
            Row(Modifier.fillMaxWidth().clip(shape).background(if (k == spot) Wood.GoldSoft else Color.Transparent)
                .then(if (k == spot) Modifier.border(2.dp, Wood.Gold, shape) else Modifier).padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                val rec = moves.getOrNull(s.move)
                val text = when {
                    rec != null -> "${if (rec.side == Board.RED) "Đỏ" else "Đen"} ${labels[k].full}" + if (rec.note.isNotEmpty()) " · ${rec.note}" else ""
                    s.backTo != null -> "↩ quay lại thế cũ"
                    else -> "↻ app nhận lại thế cờ"
                }
                Text("${clock(s.t)}  $text", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = if (k == spot) FontWeight.SemiBold else FontWeight.Normal)
                if (rec != null) RoundIcon(Ic.Trash, { onDelete(k) }, size = 36.dp, iconSize = 18.dp, tint = Wood.Red)
            }
        }
    }
}

// Video segment played in a loop
@Composable
private fun ClipPlayer(path: String, from: Double, to: Double) {
    var view by remember { mutableStateOf<VideoView?>(null) }
    PaperCard(padding = 8.dp) {
        AndroidView({ ctx -> VideoView(ctx).apply {
            setVideoURI(Uri.fromFile(java.io.File(path)))
            setOnPreparedListener { it.isLooping = false; it.setVolume(0f, 0f); seekTo((from * 1000).toInt()); start() }
            view = this
        } }, Modifier.fillMaxWidth().height(320.dp).clickable { view?.let { it.seekTo((from * 1000).toInt()); it.start() } })
        Text("Đoạn ${clock(from)} – ${clock(to)}, tự lặp lại. Chạm video để xem lại từ đầu.", style = MaterialTheme.typography.bodySmall)
    }
    LaunchedEffect(view, from, to) {
        val v = view ?: return@LaunchedEffect
        v.seekTo((from * 1000).toInt()); v.start()
        while (true) {
            delay(200)
            if (v.currentPosition >= to * 1000 || !v.isPlaying) { v.seekTo((from * 1000).toInt()); v.start() }
        }
    }
    DisposableEffect(Unit) { onDispose { view?.stopPlayback() } }
}
