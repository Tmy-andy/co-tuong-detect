package cotuong.app

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import cotuong.core.Board
import cotuong.core.Grid
import cotuong.core.Homography
import kotlin.math.hypot

private val DATE = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault())
fun dateOf(time: Long): String = DATE.format(java.util.Date(time))

// Home: open a new game (link, shared record or local video) and the saved games
@Composable
fun HomeScreen(
    st: UiState, onUrl: (String) -> Unit, onLoad: () -> Unit, onPick: () -> Unit,
    onOpen: (String) -> Unit, onShare: (String) -> Unit, onDelete: (GameStore.Saved) -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxSize().paper()) {
        Plank("Cờ Tướng", "Xem lại ván cờ từ video", lead = { Logo() })
        PageColumn(Modifier.fillMaxSize()) {
            PaperCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { AppIcon(Ic.Link); Text("Mở ván mới", style = MaterialTheme.typography.titleLarge) }
                Text("Dán link YouTube hoặc biên bản được chia sẻ", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                OutlinedTextField(st.url, onUrl, Modifier.fillMaxWidth(), singleLine = true, enabled = !st.loading,
                    placeholder = { Text("https://youtube.com/watch?v=…", color = Color(0xFFA08667), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    textStyle = MaterialTheme.typography.bodyLarge, shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Wood.Red, unfocusedBorderColor = Color(0xFFCFAF7C), focusedContainerColor = Color(0xFFFFFAF0),
                        unfocusedContainerColor = Color(0xFFFFFAF0), cursorColor = Wood.Red),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go), keyboardActions = KeyboardActions(onGo = { onLoad() }),
                    trailingIcon = {
                        Row(Modifier.padding(end = 6.dp).height(42.dp).clip(RoundedCornerShape(10.dp)).background(Wood.Paper3).border(1.dp, Color(0xFFCFAF7C), RoundedCornerShape(10.dp))
                            .clickable { clipboard.getText()?.text?.let(onUrl) }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            AppIcon(Ic.Paste, 18.dp, Wood.Ink); Text("Dán", style = MaterialTheme.typography.labelMedium)
                        }
                    })
                BigButton(if (st.loading) "Đang tải…" else "Tải video", onLoad, Modifier.fillMaxWidth(), Btn.Primary, Ic.Download, enabled = st.url.isNotBlank() && !st.loading)
                BigButton("Chọn video trong máy", onPick, Modifier.fillMaxWidth(), Btn.Wood, Ic.Folder, enabled = !st.loading)
                if (st.loading) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Wood.Red, strokeWidth = 2.dp); Text(st.status, style = MaterialTheme.typography.bodySmall)
                } else if (st.status.isNotBlank()) Text(st.status, style = MaterialTheme.typography.bodySmall, color = Wood.Red)
                else Tip("Trong YouTube hoặc Zalo, bấm Chia sẻ → Cờ Tướng để mở thẳng trong app.")
            }
            if (st.saved.isEmpty()) PaperCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.width(96.dp).alpha(0.55f)) { BoardView(Board.INITIAL, Modifier.fillMaxWidth(), small = true) }
                    Text("Chưa có ván nào", style = MaterialTheme.typography.titleLarge)
                    Text("Dán link video cờ tướng ở trên. App tự nhận nước đi và lưu ván tại đây để xem lại bất cứ lúc nào.",
                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                    Text("Ván đã lưu", style = MaterialTheme.typography.titleLarge)
                    Text("${st.saved.size} ván", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                }
                for (g in st.saved) GameCard(g, { onOpen(g.id) }, { onShare(g.id) }, { onDelete(g) })
            }
        }
    }
}

@Composable
private fun GameCard(g: GameStore.Saved, onOpen: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    PaperCard(Modifier.fillMaxWidth().clickable(onClick = onOpen), padding = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            BoardView(g.last, Modifier.width(72.dp), small = true)
            Column(Modifier.weight(1f)) {
                Text(g.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppIcon(Ic.Moves, 16.dp, Wood.Ink2); Text("${g.moves} nước · ${dateOf(g.time)}", style = MaterialTheme.typography.bodySmall)
                }
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.height(44.dp).shadow(2.dp, RoundedCornerShape(12.dp)).clip(RoundedCornerShape(12.dp))
                    .background(Brush.verticalGradient(listOf(Wood.RedTop, Wood.RedBottom))).clickable(onClick = onOpen).padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                    Text("Mở", style = MaterialTheme.typography.labelMedium, color = Wood.Paper2)
                }
                Box {
                    RoundIcon(Ic.More, { menu = true })
                    DropdownMenu(menu, { menu = false }, containerColor = Color(0xFFFFFBF3)) {
                        DropdownMenuItem(text = { Text("Chia sẻ biên bản", style = MaterialTheme.typography.bodyMedium) }, leadingIcon = { AppIcon(Ic.Share, 18.dp) },
                            onClick = { menu = false; onShare() })
                        DropdownMenuItem(text = { Text("Xoá ván", style = MaterialTheme.typography.bodyMedium, color = Wood.Red) }, leadingIcon = { AppIcon(Ic.Trash, 18.dp, Wood.Red) },
                            onClick = { menu = false; onDelete() })
                    }
                }
            }
        }
    }
}

// Confirmation before a saved game is removed for good
@Composable
fun DeleteDialog(g: GameStore.Saved, onCancel: () -> Unit, onConfirm: () -> Unit) {
    Dialog(onDismissRequest = onCancel) {
        Column(Modifier.fillMaxWidth().shadow(12.dp, RoundedCornerShape(22.dp)).clip(RoundedCornerShape(22.dp)).background(Wood.Paper2).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(Modifier.size(52.dp).clip(CircleShape).background(Color(0xFFFBE3DF)), contentAlignment = Alignment.Center) { AppIcon(Ic.Trash, 26.dp, Wood.Red) }
            Text("Xoá ván này?", style = MaterialTheme.typography.titleLarge)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Wood.Paper3).padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(g.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text("${g.moves} nước · ${dateOf(g.time)}", style = MaterialTheme.typography.bodySmall)
            }
            Text("Biên bản và các nước đã sửa tay sẽ bị xoá khỏi máy, không khôi phục được.", style = MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton("Huỷ", onCancel, Modifier.weight(1f), Btn.Ghost)
                BigButton("Xoá", onConfirm, Modifier.weight(1f), Btn.Primary, Ic.Trash)
            }
        }
    }
}

// Calibration: video frame with the grid, time scrubber, auto-detect status, manual corner nudges, start button
@Composable
fun CalibrateScreen(
    st: UiState, onBack: () -> Unit, onMove: (Int, Double, Double) -> Unit, onSelect: (Int) -> Unit, onNudge: (Double, Double) -> Unit,
    onSeek: (Double, Boolean) -> Unit, onAuto: () -> Unit, onSnap: () -> Unit, onRun: () -> Unit,
) {
    val frame = st.frame ?: return
    var open by remember { mutableStateOf(false) }
    LaunchedEffect(st.calibOk) { if (st.calibOk == false) open = true }
    Column(Modifier.fillMaxSize().paper()) {
        Plank("Căn bàn cờ", st.title.ifBlank { null }, onBack = onBack)
        PageColumn(Modifier.weight(1f)) {
            CornerEditor(frame, st.corners!!, st.selected, onMove)
            // Thumb follows the finger at once; the preview frame catches up in the background
            var dragging by remember { mutableStateOf(false) }
            var pos by remember { mutableStateOf(st.frameSec.toFloat()) }
            LaunchedEffect(st.frameSec) { if (!dragging) pos = st.frameSec.toFloat() }
            Column {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Slider(value = pos, onValueChange = { dragging = true; pos = it; onSeek(it.toDouble(), false) },
                        onValueChangeFinished = { dragging = false; onSeek(pos.toDouble(), true) },
                        valueRange = 0f..maxOf(1f, st.duration.toFloat()), modifier = Modifier.weight(1f),
                        colors = SliderDefaults.colors(thumbColor = Wood.Red, activeTrackColor = Wood.Red, inactiveTrackColor = Wood.Divider))
                    Text("${clock(pos.toDouble())} / ${clock(st.duration)}", style = MaterialTheme.typography.bodySmall)
                }
                Text("Tua tới đoạn nhìn rõ cả bàn cờ, không bị tay che.", style = MaterialTheme.typography.bodySmall)
            }
            val (fill, line, ink) = when (st.calibOk) { false -> Triple(Wood.Amber, Wood.AmberLine, Wood.Red2); else -> Triple(Wood.GreenSoft, Wood.GreenLine, Wood.GreenInk) }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(fill).border(1.dp, line, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (st.detecting) CircularProgressIndicator(Modifier.size(20.dp), color = Wood.Green, strokeWidth = 2.dp)
                else AppIcon(if (st.calibOk == false) Ic.Info else Ic.Check, 20.dp, ink)
                val msg = when {
                    st.detecting -> "Đang dò bàn cờ…"
                    st.calibOk == true -> "Đã tự dò bàn cờ ở giây ${st.frameSec.toInt()}. Lưới xanh cần trùng các giao điểm."
                    st.calibOk == false -> "Chưa dò được bàn cờ. Tua tới đoạn rõ bàn rồi bấm Căn lại, hoặc kéo 4 chấm."
                    else -> "Kiểm tra lưới xanh trùng các giao điểm trên bàn."
                }
                Text(msg, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = ink)
                Row(Modifier.height(40.dp).clip(RoundedCornerShape(10.dp)).background(Color.White).border(1.dp, Color(0xFF9CC38E), RoundedCornerShape(10.dp))
                    .clickable(enabled = !st.detecting, onClick = onAuto).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppIcon(Ic.Target, 18.dp, Wood.GreenInk); Text("Căn lại", style = MaterialTheme.typography.labelMedium, color = Wood.GreenInk)
                }
            }
            PaperCard {
                Row(Modifier.fillMaxWidth().clickable { open = !open }, horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("Chỉnh tay", style = MaterialTheme.typography.titleMedium)
                    AppIcon(if (open) Ic.Up else Ic.Down, 18.dp, Wood.Ink2)
                }
                if (open) {
                    Text("Kéo 4 chấm đỏ trên video, hoặc chọn góc bên dưới rồi bấm mũi tên để dịch từng chút.", style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceAround, verticalAlignment = Alignment.CenterVertically) {
                        CornerPicker(st.selected, onSelect)
                        ArrowPad(onNudge)
                    }
                    Text(buildString { append("Đang chỉnh: "); append(listOf("góc trên trái", "góc trên phải", "góc dưới phải", "góc dưới trái")[st.selected]) },
                        Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Wood.Divider))
                    BigButton("Khớp lưới theo đường kẻ", onSnap, Modifier.fillMaxWidth(), Btn.Ghost, Ic.Grid, height = 48.dp)
                }
            }
        }
        Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0x00F7EEDC), Wood.Paper), endY = 60f))
            .windowInsetsPadding(WindowInsets.navigationBars).padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp), contentAlignment = Alignment.Center) {
            BigButton("Bắt đầu nhận diện", onRun, Modifier.widthIn(max = 608.dp).fillMaxWidth(), Btn.Primary, Ic.Play, enabled = !st.detecting, height = 60.dp)
        }
    }
}

fun clock(sec: Double): String { val s = sec.toInt().coerceAtLeast(0); return "%d:%02d".format(s / 60, s % 60) }

// Mini board with four corner targets; the selected one matches the yellow dot on the video
@Composable
private fun CornerPicker(selected: Int, onSelect: (Int) -> Unit) {
    Box(Modifier.size(132.dp, 140.dp)) {
        Canvas(Modifier.fillMaxSize().padding(20.dp).clip(RoundedCornerShape(6.dp)).wood(Color(0xFFF2D6A2), Color(0xFFDDB176))) {
            for (i in 0..9) drawLine(Color(0x595B3A1A), Offset(0f, size.height * i / 9), Offset(size.width, size.height * i / 9), 1.dp.toPx())
            for (i in 0..8) drawLine(Color(0x595B3A1A), Offset(size.width * i / 8, 0f), Offset(size.width * i / 8, size.height), 1.dp.toPx())
        }
        for ((i, a) in listOf(Alignment.TopStart, Alignment.TopEnd, Alignment.BottomEnd, Alignment.BottomStart).withIndex()) {
            val on = i == selected
            Box(Modifier.align(a).size(44.dp).shadow(2.dp, CircleShape).clip(CircleShape).background(Wood.Paper2)
                .border(2.dp, if (on) Wood.Red else Wood.Border2, CircleShape).clickable { onSelect(i) }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(14.dp).clip(CircleShape).background(Color.White).padding(2.dp).clip(CircleShape).background(if (on) Color(0xFFFFC83D) else Color(0xFFE53935)))
            }
        }
    }
}

@Composable
private fun ArrowPad(onNudge: (Double, Double) -> Unit) {
    val key: @Composable (androidx.compose.ui.graphics.vector.ImageVector, Double, Double) -> Unit = { v, dx, dy ->
        Box(Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).background(Wood.Paper3).border(1.dp, Wood.Border2, RoundedCornerShape(12.dp)).clickable { onNudge(dx, dy) },
            contentAlignment = Alignment.Center) { AppIcon(v, 22.dp, Wood.Ink) }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        key(Ic.Up, 0.0, -2.0)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { key(Ic.Left, -2.0, 0.0); key(Ic.Down, 0.0, 2.0); key(Ic.Right, 2.0, 0.0) }
    }
}

// Frame + 9x10 grid overlay + 4 draggable corners; loupe (3x zoom) follows the corner being dragged
@Composable
fun CornerEditor(frame: Bitmap, corners: DoubleArray, selected: Int, onMove: (Int, Double, Double) -> Unit) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val scale = if (size.width > 0) minOf(size.width.toFloat() / frame.width, size.height.toFloat() / frame.height) else 1f
    val offX = if (size.width > 0) (size.width - frame.width * scale) / 2f else 0f
    val offY = if (size.width > 0) (size.height - frame.height * scale) / 2f else 0f
    var active by remember { mutableStateOf(-1) }
    // The gesture handler outlives recompositions, so it reads the latest corners and callback through these
    val cornersNow by rememberUpdatedState(corners)
    val onMoveNow by rememberUpdatedState(onMove)
    val image = remember(frame) { frame.asImageBitmap() }
    // Whole frame fitted to the screen width (portrait videos capped at 520dp tall) so every corner stays reachable
    BoxWithConstraints(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Brush.radialGradient(listOf(Color(0xFF3B2A1C), Color(0xFF15100B))))) {
        val ar = frame.width.toFloat() / frame.height
        Box(Modifier.width(minOf(maxWidth, 520.dp * ar)).aspectRatio(ar).align(Alignment.Center).onSizeChanged { size = it }) {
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
                val green = Color(0xF239E26B)
                val faint = Color(0x5539E26B)
                val w = 1.6.dp.toPx()
                // River band shaded and inner files faint across it, as on a real board, so a sideways grid shows at once
                drawPath(androidx.compose.ui.graphics.Path().apply {
                    val a = pt(0, 4); val b = pt(Board.FILES - 1, 4); val c = pt(Board.FILES - 1, 5); val d = pt(0, 5)
                    moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); lineTo(d.x, d.y); close()
                }, Color(0x3339E26B))
                for (r in 0 until Board.RANKS) drawLine(green, pt(0, r), pt(Board.FILES - 1, r), w)
                for (f in 0 until Board.FILES) {
                    if (f == 0 || f == Board.FILES - 1) { drawLine(green, pt(f, 0), pt(f, Board.RANKS - 1), w); continue }
                    drawLine(green, pt(f, 0), pt(f, 4), w)
                    drawLine(faint, pt(f, 4), pt(f, 5), w)
                    drawLine(green, pt(f, 5), pt(f, Board.RANKS - 1), w)
                }
                for (i in 0 until 4) {
                    val c = Offset(offX + corners[2 * i].toFloat() * scale, offY + corners[2 * i + 1].toFloat() * scale)
                    drawCircle(Color(0x73000000), 14.dp.toPx(), c + Offset(0f, 2.dp.toPx()))
                    drawCircle(Color.White, 13.dp.toPx(), c)
                    drawCircle(if (i == selected) Color(0xFFFFC83D) else Color(0xFFE53935), 10.dp.toPx(), c)
                }
                // Loupe: 3x zoom around the dragged corner, drawn in the top corner away from the finger
                if (active >= 0) {
                    val zoom = 3f; val r = 64.dp.toPx()
                    val cx = corners[2 * active].toFloat(); val cy = corners[2 * active + 1].toFloat()
                    val src = (r * 2 / zoom / scale).toInt()
                    val sx = (cx - src / 2f).toInt().coerceIn(0, maxOf(0, frame.width - src))
                    val sy = (cy - src / 2f).toInt().coerceIn(0, maxOf(0, frame.height - src))
                    val fx = offX + cx * scale
                    val center = Offset(if (fx > this.size.width / 2) r + 8 else this.size.width - r - 8, r + 8)
                    clipPath(androidx.compose.ui.graphics.Path().apply { addOval(androidx.compose.ui.geometry.Rect(center, r)) }) {
                        drawImage(image, srcOffset = IntOffset(sx, sy), srcSize = IntSize(src, src),
                            dstOffset = IntOffset((center.x - r).toInt(), (center.y - r).toInt()), dstSize = IntSize((2 * r).toInt(), (2 * r).toInt()))
                        val mx = center.x - r + (cx - sx) * (2 * r / src); val my = center.y - r + (cy - sy) * (2 * r / src)
                        drawLine(Color(0xFFE53935), Offset(mx - 24, my), Offset(mx + 24, my), 2f)
                        drawLine(Color(0xFFE53935), Offset(mx, my - 24), Offset(mx, my + 24), 2f)
                    }
                    drawCircle(Color.White, r, center, style = Stroke(4f))
                }
            }
        }
    }
}

// Recognition progress: ring, stats, stages, live position, stop button; also runs with the screen off
@Composable
fun RunningScreen(title: String, p: Pipeline.Progress?, onStop: () -> Unit) {
    val log = p?.log.orEmpty()
    val stage = when {
        p == null || log.contains("tìm thế khởi đầu") -> 0
        log.contains("chọn cách nhận quân") || log.contains("học kiểu quân từ") && p.speed == 0.0 -> 1
        else -> 2
    }
    val frac = if (p != null && stage == 2) (p.t / maxOf(1.0, p.duration)).toFloat().coerceIn(0f, 1f) else 0f
    val eta = if (p != null && stage == 2 && p.speed > 0) ((p.duration - p.t) / p.speed).toInt() else -1
    Column(Modifier.fillMaxSize().paper()) {
        Plank("Đang nhận diện", title.ifBlank { null })
        PageColumn(Modifier.weight(1f)) {
            PaperCard {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    Box(Modifier.size(132.dp), contentAlignment = Alignment.Center) {
                        Canvas(Modifier.fillMaxSize()) {
                            val w = 12.dp.toPx()
                            drawArc(Color(0xFFEFE0C2), 0f, 360f, false, topLeft = Offset(w / 2, w / 2), size = androidx.compose.ui.geometry.Size(size.width - w, size.height - w), style = Stroke(w))
                            drawArc(Wood.Red, -90f, 360f * frac, false, topLeft = Offset(w / 2, w / 2), size = androidx.compose.ui.geometry.Size(size.width - w, size.height - w), style = Stroke(w, cap = StrokeCap.Round))
                        }
                        Text(if (stage == 2) "${(frac * 100).toInt()}%" else "…", fontFamily = NumberFont, fontSize = 32.sp)
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column { Text("${p?.moves ?: 0} nước", fontFamily = NumberFont, fontSize = 24.sp); Text("đã nhận", style = MaterialTheme.typography.bodySmall) }
                        Column {
                            Text(when { eta < 0 -> "Đang chuẩn bị"; eta >= 90 -> "Còn ~${(eta + 59) / 60} phút"; else -> "Còn ~$eta giây" }, fontFamily = NumberFont, fontSize = 20.sp)
                            if (p != null && p.speed > 0) Text("nhanh ${"%.1f".format(p.speed).replace('.', ',')}× thời gian thật", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                LinearProgressIndicator(progress = { frac }, Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)), color = Wood.Red, trackColor = Color(0xFFEFE3CC), drawStopIndicator = {})
            }
            PaperCard {
                Text("Các bước", style = MaterialTheme.typography.titleMedium)
                listOf("Tìm thế cờ khởi đầu", "Chọn cách nhận quân cho video này", "Nhận diện nước đi").forEachIndexed { i, s ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                            when {
                                i < stage -> Box(Modifier.fillMaxSize().clip(CircleShape).background(Wood.Green), contentAlignment = Alignment.Center) { AppIcon(Ic.Check, 16.dp, Color.White) }
                                i == stage -> CircularProgressIndicator(Modifier.fillMaxSize(), color = Wood.Red, strokeWidth = 2.dp)
                                else -> Box(Modifier.fillMaxSize().clip(CircleShape).border(2.dp, Wood.Border2, CircleShape))
                            }
                        }
                        Text(s, style = MaterialTheme.typography.bodyMedium, color = if (i > stage) Color(0xFF9C8466) else Wood.Ink)
                    }
                }
            }
            p?.state?.let { s ->
                PaperCard {
                    Text("Thế cờ vừa nhận", style = MaterialTheme.typography.titleMedium)
                    FramedBoard(Modifier.fillMaxWidth(0.72f).align(Alignment.CenterHorizontally)) { BoardView(s, Modifier.fillMaxWidth()) }
                }
            }
            Tip("Bạn có thể tắt màn hình hoặc dùng app khác, việc nhận diện vẫn tiếp tục. Tiến trình hiện trên thanh thông báo.")
            BigButton("Dừng nhận diện", onStop, Modifier.fillMaxWidth(), Btn.Danger, Ic.Stop)
        }
    }
}
