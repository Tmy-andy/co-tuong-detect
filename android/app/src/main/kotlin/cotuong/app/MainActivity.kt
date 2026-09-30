package cotuong.app

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cotuong.core.Board
import cotuong.core.Grid
import cotuong.core.Homography
import cotuong.core.MoveTracker
import cotuong.core.correctTimeline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.hypot

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { App() } }
    }
}

// Three steps: paste link -> calibrate grid -> run
data class UiState(
    val url: String = "",
    val status: String = "",
    val videoPath: String? = null,
    val duration: Double = 0.0,
    val frameSec: Double = 0.0,
    val frame: Bitmap? = null,
    val corners: DoubleArray? = null,      // TL,TR,BR,BL in frame coordinates
    val running: Boolean = false,
    val progress: Pipeline.Progress? = null,
    val moves: List<MoveTracker.MoveRecord> = emptyList(),
    val timeline: List<MoveTracker.Snapshot> = emptyList(),
    val resyncs: Int = 0,
    val selected: Int = 0,                 // corner targeted by the nudge buttons
    val exporting: Boolean = false,
    val exportMsg: String = "",
    val detecting: Boolean = false,
    val runId: Int = 0,                    // bumped per recognition run; the replay keeps its step across corrections
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val _s = MutableStateFlow(UiState())
    val s = _s.asStateFlow()
    private var job: Job? = null
    private var source: FrameSource? = null

    fun setUrl(u: String) = _s.update { copy(url = u) }

    fun fetch() = viewModelScope.launch(Dispatchers.IO) {
        try {
            _s.update { copy(status = "Đang tải…") }
            val raw = _s.value.url.trim()
            // Debug input: "file:///path.mp4|x,y,x,y,x,y,x,y" opens a local file with preset corners
            if (raw.startsWith("file://") || raw.startsWith("/")) {
                val parts = raw.split("|")
                val path = parts[0].removePrefix("file://")
                openVideo(path, File(path).name)
                if (parts.size > 1) {
                    val c = parts[1].split(",").map { it.trim().toDouble() }.toDoubleArray()
                    if (c.size == 8) _s.update { copy(corners = c) }
                }
                return@launch
            }
            val f = YouTube.fetch(getApplication(), raw) { msg -> _s.update { copy(status = msg) } }
            openVideo(f.file.absolutePath, "${f.title} (${f.width}x${f.height})")
        } catch (e: Exception) {
            Log.e("cotuong", "fetch failed", e)
            _s.update { copy(status = "Lỗi tải: ${e.message}") }
        }
    }

    fun openLocal(uri: Uri) = viewModelScope.launch(Dispatchers.IO) {
        try {
            val out = File(getApplication<Application>().cacheDir, "local_${uri.hashCode()}.mp4")
            getApplication<Application>().contentResolver.openInputStream(uri)!!.use { it.copyTo(out.outputStream()) }
            openVideo(out.absolutePath, out.name)
        } catch (e: Exception) {
            _s.update { copy(status = "Lỗi mở file: ${e.message}") }
        }
    }

    private fun openVideo(path: String, title: String) {
        source?.close()
        val src = FrameSource(path); source = src
        val frame = src.frameAt(1.0) ?: src.frameAt(0.0)
        val w = frame?.width ?: 0; val h = frame?.height ?: 0
        val c = doubleArrayOf(w * 0.1, h * 0.1, w * 0.9, h * 0.1, w * 0.9, h * 0.9, w * 0.1, h * 0.9)
        _s.update { copy(status = title, videoPath = path, duration = src.durationSec, frameSec = 1.0, frame = frame, corners = c, moves = emptyList(), timeline = emptyList(), progress = null) }
    }

    // Latest seek request only; exact = false while dragging (nearest keyframe), true on release
    private val seekReq = MutableStateFlow<Pair<Double, Boolean>?>(null)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            seekReq.filterNotNull().collectLatest { (sec, exact) ->
                val fr = source?.frameAt(sec, exact) ?: return@collectLatest
                ensureActive()
                _s.update { copy(frameSec = sec, frame = fr) }
            }
        }
    }

    fun seek(sec: Double, exact: Boolean = true) { seekReq.value = sec to exact }

    fun moveCorner(i: Int, x: Double, y: Double) = _s.update {
        val c = corners?.copyOf() ?: return@update this
        c[2 * i] = x; c[2 * i + 1] = y
        copy(corners = c, selected = i)
    }

    fun select(i: Int) = _s.update { copy(selected = i) }

    fun nudge(dx: Double, dy: Double) = _s.update {
        val c = corners?.copyOf() ?: return@update this
        c[2 * selected] += dx; c[2 * selected + 1] += dy
        copy(corners = c)
    }

    // Detect the board on the best of several early frames and show that frame with its corners
    fun autoCorners() = viewModelScope.launch(Dispatchers.Default) {
        val src = source ?: return@launch
        _s.update { copy(status = "Đang dò bàn cờ…", detecting = true) }
        val r = try { AutoGrid.detectVideo({ src.frameAt(it, exact = false) }, src.durationSec) } catch (e: Throwable) { Log.e("cotuong", "autogrid", e); null }
        _s.update {
            if (r == null) copy(status = "Không tự dò được bàn cờ, hãy kéo 4 góc", detecting = false)
            else copy(status = "Đã dò bàn cờ ở frame ${"%.1f".format(r.sec)}s", frame = r.frame, frameSec = r.sec, corners = r.corners, detecting = false)
        }
    }

    fun snap() = viewModelScope.launch(Dispatchers.Default) {
        val st = _s.value
        val fr = st.frame ?: return@launch; val c = st.corners ?: return@launch
        _s.update { copy(status = "Snap…") }
        val r = Snap.refine(fr, c)
        _s.update { copy(corners = r, status = "Snap xong") }
    }
    fun run() {
        val st = _s.value
        val path = st.videoPath ?: return; val c = st.corners ?: return
        job?.cancel()
        job = viewModelScope.launch(Dispatchers.Default) {
            _s.update { copy(running = true, moves = emptyList(), timeline = emptyList(), progress = null, exportMsg = "") }
            try {
                val pipeline = Pipeline(getApplication())
                val tracker = pipeline.run(path, c, 4.0,
                    onProgress = { p -> _s.update { copy(progress = p) } },
                    isCancelled = { job?.isActive != true })
                // Show the grid the run actually used (it may have been corrected by one cell)
                _s.update { copy(running = false, corners = pipeline.usedCorners ?: corners, moves = tracker.moves.toList(), timeline = tracker.timeline.toList(), resyncs = tracker.events.size, runId = runId + 1, status = "Xong: ${tracker.moves.size} nước, ${tracker.events.size} resync") }
            } catch (e: Exception) {
                _s.update { copy(running = false, status = "Lỗi: ${e.message}") }
            }
        }
    }

    fun stop() { job?.cancel(); _s.update { copy(running = false) } }

    // Hand correction of one move (null = delete it); later moves are replayed on the corrected position
    fun correct(step: Int, move: Board.Move?) = _s.update {
        if (step !in 1..timeline.lastIndex || timeline[step].move < 0) return@update this
        val (tl, mv) = correctTimeline(timeline, moves, step, move)
        copy(timeline = tl, moves = mv, exportMsg = "", status = if (move == null) "Đã xoá một nước" else "Đã sửa một nước")
    }

    fun exportVideo(speed: Float) {
        val st = _s.value
        if (st.exporting || st.timeline.isEmpty()) return
        _s.update { copy(exporting = true, exportMsg = "0%") }
        viewModelScope.launch(Dispatchers.Default) {
            try {
                val where = ReplayExport.run(getApplication(), st.timeline, st.moves, speed) { p -> _s.update { copy(exportMsg = "${(p * 100).toInt()}%") } }
                _s.update { copy(exporting = false, exportMsg = "Đã lưu: $where") }
            } catch (e: Exception) {
                Log.e("cotuong", "export failed", e)
                _s.update { copy(exporting = false, exportMsg = "Lỗi xuất video: ${e.message}") }
            }
        }
    }

    private inline fun MutableStateFlow<UiState>.update(f: UiState.() -> UiState) { value = value.f() }
}

@Composable
fun App(vm: MainViewModel = viewModel()) {
    val st by vm.s.collectAsState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.openLocal(it) } }
    Column(Modifier.fillMaxSize().padding(12.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(st.url, vm::setUrl, Modifier.fillMaxWidth(), label = { Text("Link YouTube") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = vm::fetch, enabled = st.url.isNotBlank() && !st.running) { Text("Tải") }
            OutlinedButton(onClick = { pick.launch(arrayOf("video/*")) }, enabled = !st.running) { Text("Chọn file") }
        }
        Text(st.status, style = MaterialTheme.typography.bodySmall)

        st.frame?.let { fr ->
            Text("Kéo 4 góc lưới cho khớp 4 giao điểm ngoài cùng (frame ${"%.1f".format(st.frameSec)}s)")
            CornerEditor(fr, st.corners!!, st.selected,
                onMove = { i, x, y -> if (!st.running) vm.moveCorner(i, x, y) })
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf("TL", "TR", "BR", "BL").forEachIndexed { i, name ->
                    FilterChip(selected = st.selected == i, onClick = { vm.select(i) }, label = { Text(name) })
                }
                Spacer(Modifier.width(8.dp))
                for ((label, d) in listOf("←" to (-2.0 to 0.0), "→" to (2.0 to 0.0), "↑" to (0.0 to -2.0), "↓" to (0.0 to 2.0)))
                    OutlinedButton(onClick = { vm.nudge(d.first, d.second) }, enabled = !st.running, contentPadding = PaddingValues(6.dp)) { Text(label) }
            }
            // Thumb follows the finger at once; the preview frame catches up in the background
            var dragging by remember { mutableStateOf(false) }
            var pos by remember { mutableStateOf(st.frameSec.toFloat()) }
            LaunchedEffect(st.frameSec) { if (!dragging) pos = st.frameSec.toFloat() }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Slider(value = pos, onValueChange = { dragging = true; pos = it; vm.seek(it.toDouble(), exact = false) },
                    onValueChangeFinished = { dragging = false; vm.seek(pos.toDouble()) },
                    valueRange = 0f..maxOf(1f, st.duration.toFloat()), enabled = !st.running, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                Text("${clock(pos.toDouble())} / ${clock(st.duration)}", style = MaterialTheme.typography.bodySmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = vm::autoCorners, enabled = !st.running && !st.detecting) { Text("Tự căn góc") }
                OutlinedButton(onClick = vm::snap, enabled = !st.running) { Text("Snap") }
                if (st.running) Button(onClick = vm::stop) { Text("Dừng") }
                else Button(onClick = vm::run) { Text("Chạy nhận diện") }
            }
        }
        st.progress?.let { p ->
            LinearProgressIndicator(progress = { (p.t / maxOf(1.0, p.duration)).toFloat() }, Modifier.fillMaxWidth())
            Text("${"%.0f".format(p.t)}/${"%.0f".format(p.duration)}s · ${p.moves} nước · ${p.resyncs} resync · tốc độ ${"%.1f".format(p.speed)}× thời gian thật")
        }
        if (!st.running) ReplayPanel(st.timeline, st.moves, st.runId, st.exporting, st.exportMsg, vm::exportVideo, vm::correct)
    }
}

private fun clock(sec: Double): String { val s = sec.toInt().coerceAtLeast(0); return "%d:%02d".format(s / 60, s % 60) }

// Frame + 9x10 grid overlay + 4 draggable corners; loupe (3x zoom) follows the corner being dragged
@Composable
fun CornerEditor(frame: Bitmap, corners: DoubleArray, selected: Int, onMove: (Int, Double, Double) -> Unit) {
    var size by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val scale = if (size.width > 0) minOf(size.width.toFloat() / frame.width, size.height.toFloat() / frame.height) else 1f
    val offX = if (size.width > 0) (size.width - frame.width * scale) / 2f else 0f
    val offY = if (size.width > 0) (size.height - frame.height * scale) / 2f else 0f
    var active by remember { mutableStateOf(-1) }
    // The gesture handler outlives recompositions, so it reads the latest corners and callback through these
    val cornersNow by rememberUpdatedState(corners)
    val onMoveNow by rememberUpdatedState(onMove)
    val image = remember(frame) { frame.asImageBitmap() }
    // Whole frame fitted to the screen width (portrait videos capped at 560dp tall) so every corner stays reachable
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val ar = frame.width.toFloat() / frame.height
        Box(Modifier.width(minOf(maxWidth, 560.dp * ar)).aspectRatio(ar).align(Alignment.Center).onSizeChanged { size = it }) {
            Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            Canvas(Modifier.fillMaxSize().pointerInput(scale, offX, offY) {
                // Only touches near a corner are taken; anywhere else the page keeps scrolling
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var best = -1; var bd = 60f * density
                    for (i in 0 until 4) {
                        val d = hypot(down.position.x - (offX + cornersNow[2 * i] * scale), down.position.y - (offY + cornersNow[2 * i + 1] * scale)).toFloat()
                        if (d < bd) { bd = d; best = i }
                    }
                    if (best < 0) return@awaitEachGesture
                    active = best
                    down.consume()
                    drag(down.id) { change ->
                        onMoveNow(best, ((change.position.x - offX) / scale).toDouble(), ((change.position.y - offY) / scale).toDouble())
                        change.consume()
                    }
                    active = -1
                }
            }) {
                val inv = Homography.fromCorners(corners).inverse()
                fun pt(f: Int, r: Int): Offset { val p = inv.map(Grid.canonX(f), Grid.canonY(r)); return Offset(offX + p[0].toFloat() * scale, offY + p[1].toFloat() * scale) }
                for (r in 0 until Board.RANKS) drawLine(Color.Green, pt(0, r), pt(Board.FILES - 1, r), 2f)
                for (f in 0 until Board.FILES) drawLine(Color.Green, pt(f, 0), pt(f, Board.RANKS - 1), 2f)
                for (i in 0 until 4) {
                    val c = Offset(offX + corners[2 * i].toFloat() * scale, offY + corners[2 * i + 1].toFloat() * scale)
                    drawCircle(if (i == selected) Color.Yellow else Color.Red, 16f, c)
                    drawCircle(Color.Red, 16f, c, style = androidx.compose.ui.graphics.drawscope.Stroke(3f))
                }
                // loupe: 3x zoom around the dragged corner, drawn in the corner of the box farthest from the finger
                if (active >= 0) {
                    val zoom = 3f; val r = 80.dp.toPx()
                    val cx = corners[2 * active].toFloat(); val cy = corners[2 * active + 1].toFloat()
                    val src = (r * 2 / zoom / scale).toInt()
                    val sx = (cx - src / 2f).toInt().coerceIn(0, maxOf(0, frame.width - src))
                    val sy = (cy - src / 2f).toInt().coerceIn(0, maxOf(0, frame.height - src))
                    val fx = offX + cx * scale
                    val center = Offset(if (fx > this.size.width / 2) r + 8 else this.size.width - r - 8, r + 8)
                    clipPath(androidx.compose.ui.graphics.Path().apply { addOval(androidx.compose.ui.geometry.Rect(center, r)) }) {
                        drawImage(image, srcOffset = androidx.compose.ui.unit.IntOffset(sx, sy), srcSize = androidx.compose.ui.unit.IntSize(src, src),
                            dstOffset = androidx.compose.ui.unit.IntOffset((center.x - r).toInt(), (center.y - r).toInt()), dstSize = androidx.compose.ui.unit.IntSize((2 * r).toInt(), (2 * r).toInt()))
                        val mx = center.x - r + (cx - sx) * (2 * r / src); val my = center.y - r + (cy - sy) * (2 * r / src)
                        drawLine(Color.Red, Offset(mx - 30, my), Offset(mx + 30, my), 2f)
                        drawLine(Color.Red, Offset(mx, my - 30), Offset(mx, my + 30), 2f)
                    }
                    drawCircle(Color.White, r, center, style = androidx.compose.ui.graphics.drawscope.Stroke(4f))
                }
            }
        }
    }
    Spacer(Modifier.height(4.dp))
    Text("Góc: " + corners.toList().chunked(2).joinToString(" ") { "(${it[0].toInt()},${it[1].toInt()})" }, style = MaterialTheme.typography.bodySmall)
}
