package cotuong.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cotuong.core.Ohvui

private val DELAYS = listOf(2500L, 1500L, 800L)
private val DELAY_LABELS = listOf("Chậm", "Vừa", "Nhanh")

// Options for replaying in the ohvui app, then progress and result of the run
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AutoPlaySheet(
    initial: Ohvui.Settings, redAtBottom: Boolean?, status: AutoPlay.Status, onDismiss: () -> Unit,
    onStart: (Ohvui.Settings, Boolean) -> Unit, onStop: () -> Unit, onOpenVideo: () -> Unit,
) {
    var s by remember { mutableStateOf(initial) }
    var record by remember { mutableStateOf(true) }
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = Wood.Paper2, dragHandle = {
        Box(Modifier.padding(top = 12.dp).size(44.dp, 5.dp).clip(RoundedCornerShape(3.dp)).background(Wood.Border2))
    }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 12.dp, bottom = 24.dp).windowInsetsPadding(WindowInsets.navigationBars),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) { AppIcon(Ic.Play); Text("Đi lại trên app Cờ Tướng", style = MaterialTheme.typography.titleLarge) }
            if (status.running) {
                Text(status.text, style = MaterialTheme.typography.bodyLarge)
                LinearProgressIndicator(progress = { if (status.total > 0) status.done / status.total.toFloat() else 0f }, Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)),
                    color = Wood.Red, trackColor = Color(0xFFEFE3CC), drawStopIndicator = {})
                BigButton("Dừng", onStop, Modifier.fillMaxWidth(), Btn.Danger, Ic.Stop)
                return@Column
            }
            if (status.finished) PaperCard(fill = if (status.error == null) Wood.GreenSoft else Wood.Amber, line = if (status.error == null) Wood.GreenLine else Wood.AmberLine) {
                Text(if (status.error == null) "Đã đi xong ${status.total} nước" else "Dừng ở nước ${status.done + 1}/${status.total}: ${status.error}",
                    style = MaterialTheme.typography.labelLarge, color = if (status.error == null) Wood.GreenInk else Wood.Red2)
                status.videoName?.let { Text("Video: $it", style = MaterialTheme.typography.bodySmall) }
                if (status.video != null) BigButton("Mở video", onOpenVideo, Modifier.fillMaxWidth(), Btn.Primary, Ic.Play)
            }
            Text("Hướng bàn cờ", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Segmented(listOf("Theo video", "Đỏ dưới", "Đen dưới"), s.side.ordinal) { s = s.copy(side = Ohvui.Side.entries[it]) }
            Text(when (redAtBottom) { true -> "Video: đỏ ở dưới"; false -> "Video: đen ở dưới"; null -> "Video: không rõ hướng, mặc định đỏ ở dưới" },
                style = MaterialTheme.typography.bodySmall)
            SwitchRow("Xoay Bàn", "Đảo bàn 180° sau khi vào ván", s.flipBoard) { s = s.copy(flipBoard = it) }
            SwitchRow("Xoay Quân Cờ", "Xoay chữ quân phía trên cho dễ đọc", s.flipPieces) { s = s.copy(flipPieces = it) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Tốc độ", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Segmented(DELAY_LABELS, DELAYS.indexOf(s.delayMs).let { if (it < 0) 1 else it }) { s = s.copy(delayMs = DELAYS[it]) }
            }
            SwitchRow("Quay màn hình", "Lưu video vào Movies/CoTuong", record) { record = it }
            Tip("Không chạm vào màn hình khi app đang tự đi quân.", Ic.Info)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                BigButton("Đóng", onDismiss, Modifier.weight(1f), Btn.Ghost)
                BigButton("Bắt đầu", { onStart(s, record) }, Modifier.weight(1.3f), Btn.Primary, Ic.Play)
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!on) }, verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(sub, style = MaterialTheme.typography.bodySmall)
        }
        Switch(on, onChange, colors = SwitchDefaults.colors(checkedTrackColor = Wood.Red))
    }
}

// Why the accessibility permission is needed and where to turn it on
@Composable
fun AccessibilityDialog(onOpen: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, containerColor = Wood.Paper2,
        title = { Text("Bật quyền Trợ năng", style = MaterialTheme.typography.titleLarge) },
        text = {
            Text("App cần quyền Trợ năng để tự bấm nước đi vào app Cờ Tướng.\n\n" +
                "1. Mở Cài đặt → Hỗ trợ tiếp cận (Trợ năng) → Ứng dụng đã tải xuống.\n2. Chọn \"Cờ Tướng tự đi quân\" và bật.\n\n" +
                "Nếu mục bị mờ hoặc báo \"Ứng dụng đã bị từ chối cấp quyền\": Android 13 trở lên khoá quyền này với app cài bằng file APK, không phải lỗi app. Mở khoá như sau:\n" +
                "1. Vào Cài đặt → Ứng dụng (có máy phải vào thêm Quản lý ứng dụng) → Cờ Tướng.\n" +
                "2. Bật mục \"Cho phép cài đặt hạn chế\" (Redmi/Xiaomi ghi \"Cho phép cài đặt giới hạn\"). Không thấy mục này thì bấm dấu ⋮ ở góc trên bên phải để tìm. Máy có thể hỏi vân tay hoặc mật khẩu.\n" +
                "3. Quay lại Hỗ trợ tiếp cận → Ứng dụng đã tải xuống → \"Cờ Tướng tự đi quân\" và bật lên.",
                style = MaterialTheme.typography.bodyMedium, fontSize = 15.sp,
                modifier = Modifier.verticalScroll(rememberScrollState()))
        },
        confirmButton = { TextButton(onOpen) { Text("Mở Cài đặt", color = Wood.Red) } },
        dismissButton = { TextButton(onDismiss) { Text("Để sau", color = Wood.Ink2) } })
}
