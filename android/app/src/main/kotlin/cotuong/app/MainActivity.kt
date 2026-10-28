package cotuong.app

import android.Manifest
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cotuong.core.Board
import cotuong.core.MoveTracker
import cotuong.core.Transcript
import cotuong.core.correctTimeline
import cotuong.core.Edit
import cotuong.core.Ohvui
import cotuong.core.editTimeline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File

class MainActivity : ComponentActivity() {
    private val vm by lazy { ViewModelProvider(this)[MainViewModel::class.java] }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT))
        setContent { CoTuongTheme { App(vm) } }
        if (savedInstanceState == null) shared(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        shared(intent)
    }

    // Text shared into the app: a game record opens its replay, a link goes to the link box
    private fun shared(i: Intent?) {
        if (i?.action == Intent.ACTION_SEND) i.getStringExtra(Intent.EXTRA_TEXT)?.let { vm.receiveShared(it) }
    }
}

// Survives the activity (screen off, recreated window) so a running recognition keeps its result
object AppStore {
    val state = MutableStateFlow(UiState())
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    var job: Job? = null
}

enum class Screen { Home, Calibrate, Running, Replay, Fix }

// Flow: home (link, file or saved game) -> calibrate grid -> running -> replay
data class UiState(
    val screen: Screen = Screen.Home,
    val loading: Boolean = false,          // a link or file is being fetched
    val calibOk: Boolean? = null,          // auto-detect result: true found, false failed, null not run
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
    val export: ExportUi = ExportUi(),
    val detecting: Boolean = false,
    val runId: Int = 0,                    // bumped per recognition run; the replay keeps its step across corrections
    val title: String = "",                // video title, used as the saved game name
    val gameId: String? = null,            // saved game file of the current replay
    val saved: List<GameStore.Saved> = emptyList(),
    val redAtBottom: Boolean? = null,      // side the video shows at the bottom, for the ohvui replay
    val canUndo: Boolean = false,          // fix screen has an edit to take back
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val _s = AppStore.state
    val s = _s.asStateFlow()
    private var source: FrameSource? = null

    init { refreshSaved() }

    private fun refreshSaved() = viewModelScope.launch(Dispatchers.IO) {
        val list = GameStore.list(getApplication())
        _s.update { copy(saved = list) }
    }

    fun setUrl(u: String) = _s.update { copy(url = u) }

    fun fetch() = viewModelScope.launch(Dispatchers.IO) {
        val raw = _s.value.url.trim()
        if (raw.isBlank() || _s.value.loading) return@launch
        try {
            if (raw.contains(Transcript.TAG)) { importText(raw); return@launch }
            _s.update { copy(loading = true, status = "Đang tải…") }
            // Debug input: "file:///path.mp4|x,y,x,y,x,y,x,y" opens a local file with preset corners
            if (raw.startsWith("file://") || raw.startsWith("/")) {
                val parts = raw.split("|")
                val path = parts[0].removePrefix("file://")
                val c = parts.getOrNull(1)?.split(",")?.map { it.trim().toDouble() }?.toDoubleArray()?.takeIf { it.size == 8 }
                openVideo(path, File(path).name, c)
                return@launch
            }
            val f = YouTube.fetch(getApplication(), raw) { msg -> _s.update { copy(status = msg) } }
            openVideo(f.file.absolutePath, f.title, null)
        } catch (e: Exception) {
            Log.e("cotuong", "fetch failed", e)
            _s.update { copy(loading = false, status = "Lỗi tải: ${e.message}") }
        }
    }

    fun openLocal(uri: Uri) = viewModelScope.launch(Dispatchers.IO) {
        try {
            _s.update { copy(loading = true, status = "Đang mở video…") }
            val out = File(getApplication<Application>().cacheDir, "local_${uri.hashCode()}.mp4")
            getApplication<Application>().contentResolver.openInputStream(uri)!!.use { it.copyTo(out.outputStream()) }
            openVideo(out.absolutePath, "Video trong máy", null)
        } catch (e: Exception) {
            _s.update { copy(loading = false, status = "Lỗi mở file: ${e.message}") }
        }
    }

    // Opens the calibration screen; without preset corners the board is detected right away
    private fun openVideo(path: String, title: String, preset: DoubleArray?) {
        source?.close()
        val src = FrameSource(path); source = src
        val frame = src.frameAt(1.0) ?: src.frameAt(0.0)
        val w = frame?.width ?: 0; val h = frame?.height ?: 0
        val c = preset ?: doubleArrayOf(w * 0.1, h * 0.1, w * 0.9, h * 0.1, w * 0.9, h * 0.9, w * 0.1, h * 0.9)
        _s.update { copy(screen = Screen.Calibrate, loading = false, status = "", url = "", title = title, videoPath = path, duration = src.durationSec, frameSec = 1.0,
            frame = frame, corners = c, calibOk = null, moves = emptyList(), timeline = emptyList(), progress = null, gameId = null) }
        if (preset == null) autoCorners()
    }

    fun goHome() = _s.update { copy(screen = Screen.Home, frame = null, videoPath = null, timeline = emptyList(), moves = emptyList(), progress = null, status = "", export = ExportUi()) }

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
        _s.update { copy(detecting = true) }
        val r = try { AutoGrid.detectVideo({ src.frameAt(it, exact = false) }, src.durationSec) } catch (e: Throwable) { Log.e("cotuong", "autogrid", e); null }
        _s.update {
            if (r == null) copy(calibOk = false, detecting = false)
            else copy(calibOk = true, frame = r.frame, frameSec = r.sec, corners = r.corners, detecting = false)
        }
    }

    fun snap() = viewModelScope.launch(Dispatchers.Default) {
        val st = _s.value
        val fr = st.frame ?: return@launch; val c = st.corners ?: return@launch
        val r = Snap.refine(fr, c)
        _s.update { copy(corners = r) }
    }
    // Runs in the app-wide scope under a foreground service, so it goes on with the screen off or the app in the background
    fun run() {
        val st = _s.value
        val path = st.videoPath ?: return; val c = st.corners ?: return
        val app = getApplication<Application>()
        AppStore.job?.cancel()
        RunService.start(app)
        AppStore.job = AppStore.scope.launch {
            _s.update { copy(screen = Screen.Running, running = true, moves = emptyList(), timeline = emptyList(), progress = null, export = ExportUi(), gameId = null) }
            var lastNote = -1
            try {
                val pipeline = Pipeline(app)
                val tracker = pipeline.run(path, c, 4.0,
                    onProgress = { p ->
                        _s.update { copy(progress = p) }
                        val pct = (p.t / maxOf(1.0, p.duration) * 100).toInt().coerceIn(0, 100)
                        if (pct != lastNote) { lastNote = pct; RunService.progress(app, "$pct% · ${p.moves} nước", pct) }
                    },
                    isCancelled = { AppStore.job?.isActive != true })
                val msg = "Xong: ${tracker.moves.size} nước, ${tracker.events.size} resync"
                val id = System.currentTimeMillis().toString()
                GameStore.save(app, id, st.title.ifBlank { "Ván $id" }, tracker.timeline, tracker.moves)
                GameStore.saveMeta(app, id, GameStore.Meta(pipeline.redAtBottom, path))
                // Show the grid the run actually used (it may have been corrected by one cell)
                _s.update { copy(screen = if (tracker.timeline.isEmpty()) Screen.Calibrate else Screen.Replay, running = false, corners = pipeline.usedCorners ?: corners,
                    moves = tracker.moves.toList(), timeline = tracker.timeline.toList(), resyncs = tracker.events.size, runId = runId + 1, gameId = id, status = msg, redAtBottom = pipeline.redAtBottom,
                    calibOk = if (tracker.timeline.isEmpty()) false else calibOk) }
                RunService.finish(app, "${st.title}: ${tracker.moves.size} nước")
                refreshSaved()
            } catch (e: Exception) {
                _s.update { copy(screen = Screen.Calibrate, running = false, status = "Lỗi: ${e.message}") }
                RunService.finish(app, "Lỗi: ${e.message}")
            }
        }
    }

    fun stop() {
        AppStore.job?.cancel()
        _s.update { copy(screen = Screen.Calibrate, running = false) }
        getApplication<Application>().stopService(android.content.Intent(getApplication(), RunService::class.java))
    }

    // A shared game record: rebuild the replay without any video, and keep it with the saved games
    fun importText(text: String) {
        val game = Transcript.decode(text)
        if (game == null) { _s.update { copy(status = "Không đọc được biên bản") }; return }
        val id = System.currentTimeMillis().toString()
        val title = GameStore.titleOf(text)
        GameStore.save(getApplication(), id, title, game.first, game.second)
        _s.update { copy(screen = Screen.Replay, loading = false, url = "", timeline = game.first, moves = game.second, runId = runId + 1, gameId = id, title = title,
            frame = null, videoPath = null, progress = null, export = ExportUi(), status = "", redAtBottom = null) }
        refreshSaved()
    }

    fun receiveShared(text: String) {
        if (text.contains(Transcript.TAG)) viewModelScope.launch(Dispatchers.IO) { importText(text) }
        else { setUrl(text.trim()); fetch() }
    }

    fun openSaved(id: String) = viewModelScope.launch(Dispatchers.IO) {
        val (title, game) = GameStore.load(getApplication(), id) ?: return@launch
        val meta = GameStore.meta(getApplication(), id)
        _s.update { copy(screen = Screen.Replay, timeline = game.first, moves = game.second, runId = runId + 1, gameId = id, title = title,
            frame = null, videoPath = meta.videoPath, progress = null, export = ExportUi(), status = "", redAtBottom = meta.redAtBottom) }
    }

    fun deleteSaved(id: String) = viewModelScope.launch(Dispatchers.IO) {
        GameStore.delete(getApplication(), id)
        if (_s.value.gameId == id) _s.update { copy(gameId = null) }
        refreshSaved()
    }

    fun shareText(): String = _s.value.let { GameStore.shareText(it.title.ifBlank { "Ván cờ" }, it.timeline, it.moves) }

    fun shareSaved(id: String): String? = GameStore.load(getApplication(), id)?.let { (title, g) -> GameStore.shareText(title, g.first, g.second) }

    // Hand correction of one move (null = delete it); later moves are replayed on the corrected position
    fun correct(step: Int, move: Board.Move?) = _s.update {
        if (step !in 1..timeline.lastIndex || timeline[step].move < 0) return@update this
        val (tl, mv) = correctTimeline(timeline, moves, step, move)
        gameId?.let { GameStore.save(getApplication(), it, title.ifBlank { "Ván $it" }, tl, mv) }
        copy(timeline = tl, moves = mv, export = ExportUi())
    }

    // Fix screen: edits that make the game replayable, each one saved and undoable
    private val undo = ArrayList<Pair<List<MoveTracker.Snapshot>, List<MoveTracker.MoveRecord>>>()

    fun openFix() { undo.clear(); _s.update { copy(screen = Screen.Fix, canUndo = false) } }

    fun fixEdit(step: Int, edit: Edit) = _s.update {
        if (step !in 1..timeline.lastIndex) return@update this
        undo += timeline to moves
        val (tl, mv) = editTimeline(timeline, moves, step, edit)
        gameId?.let { GameStore.save(getApplication(), it, title.ifBlank { "Ván $it" }, tl, mv) }
        copy(timeline = tl, moves = mv, canUndo = true, export = ExportUi())
    }

    fun fixUndo() = _s.update {
        val (tl, mv) = undo.removeLastOrNull() ?: return@update this
        gameId?.let { GameStore.save(getApplication(), it, title.ifBlank { "Ván $it" }, tl, mv) }
        copy(timeline = tl, moves = mv, canUndo = undo.isNotEmpty())
    }

    fun fixDone() = _s.update { copy(screen = Screen.Replay, runId = runId + 1) }

    fun autoPlayLine() = Ohvui.line(_s.value.timeline, _s.value.moves)

    // Replay in ohvui; code/data is the screen-capture grant, data null to go without recording
    fun startAutoPlay(settings: Ohvui.Settings, code: Int, data: Intent?) {
        val st = _s.value
        AutoPlay.saveSettings(getApplication(), settings)
        val line = autoPlayLine() as? Ohvui.Line.Playable ?: return
        RecordService.start(getApplication(), AutoPlay.Request(st.title.ifBlank { "Ván cờ" }, line.moves, line.blackFirst, st.redAtBottom, settings, data != null), code, data)
    }

    fun exportVideo(speed: Float) {
        val st = _s.value
        if (st.export.running || st.timeline.isEmpty()) return
        _s.update { copy(export = ExportUi(running = true)) }
        AppStore.scope.launch {
            try {
                val where = ReplayExport.run(getApplication(), st.timeline, st.moves, speed) { p -> _s.update { copy(export = export.copy(pct = (p * 100).toInt())) } }
                _s.update { copy(export = ExportUi(done = where, uri = ReplayExport.lastUri)) }
            } catch (e: Exception) {
                Log.e("cotuong", "export failed", e)
                _s.update { copy(export = ExportUi(error = "Lỗi xuất video: ${e.message}")) }
            }
        }
    }

    private inline fun MutableStateFlow<UiState>.update(f: UiState.() -> UiState) { value = value.f() }
}

// Screen router with system back handling and the share / pick / permission launchers
@Composable
fun App(vm: MainViewModel = viewModel()) {
    val st by vm.s.collectAsState()
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.openLocal(it) } }
    // The progress notification needs this permission from Android 13; recognition runs either way
    val notifyPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.run() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    var confirm by remember { mutableStateOf<GameStore.Saved?>(null) }
    val auto by AutoPlay.status.collectAsState()
    var autoSheet by remember { mutableStateOf(false) }
    var askA11y by remember { mutableStateOf(false) }
    var autoSettings by remember { mutableStateOf(AutoPlay.loadSettings(context)) }
    // Screen-capture consent, whole screen only from Android 14
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        vm.startAutoPlay(autoSettings, r.resultCode, r.data?.takeIf { r.resultCode == android.app.Activity.RESULT_OK })
    }
    val startAuto = { s: Ohvui.Settings, record: Boolean ->
        autoSettings = s
        if (!AutoPlay.serviceEnabled(context)) askA11y = true
        else if (record) {
            val mpm = context.getSystemService(android.media.projection.MediaProjectionManager::class.java)
            capture.launch(if (Build.VERSION.SDK_INT >= 34) mpm.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()) else mpm.createScreenCaptureIntent())
        } else vm.startAutoPlay(s, 0, null)
    }
    val onAutoPlay = {
        when (vm.autoPlayLine()) {
            is Ohvui.Line.Playable -> if (AutoPlay.installed(context)) autoSheet = true
                else context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=${Ohvui.PACKAGE}")))
            else -> vm.openFix()
        }
    }
    // Back from a run: show its result
    LaunchedEffect(auto.finished) { if (auto.finished) autoSheet = true }
    val share = { text: String? -> if (text != null) context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Chia sẻ biên bản")) }
    val runNow = {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        else vm.run()
    }
    // Keyboard focus left on a previous screen would scroll the new one to a focusable control
    LaunchedEffect(st.screen) { focus.clearFocus() }
    BackHandler(enabled = st.screen == Screen.Calibrate || st.screen == Screen.Replay) { vm.goHome() }
    BackHandler(enabled = st.screen == Screen.Fix) { vm.fixDone() }
    when (st.screen) {
        Screen.Home -> HomeScreen(st, vm::setUrl,
            // Hide the keyboard so the loaded frame and buttons are reachable
            onLoad = { keyboard?.hide(); focus.clearFocus(); vm.fetch() }, onPick = { pick.launch(arrayOf("video/*")) },
            onOpen = vm::openSaved, onShare = { share(vm.shareSaved(it)) }, onDelete = { confirm = it })
        Screen.Calibrate -> CalibrateScreen(st, onBack = vm::goHome, onMove = vm::moveCorner, onSelect = vm::select, onNudge = vm::nudge,
            onSeek = vm::seek, onAuto = { vm.autoCorners() }, onSnap = { vm.snap() }, onRun = { runNow() })
        Screen.Running -> RunningScreen(st.title, st.progress, vm::stop)
        Screen.Replay -> ReplayScreen(st.title.ifBlank { "Ván cờ" }, "${st.moves.size} nước · ${dateOf(st.gameId?.toLongOrNull() ?: System.currentTimeMillis())}",
            st.timeline, st.moves, st.runId, st.export, onBack = vm::goHome, onCorrect = vm::correct, onShare = { share(vm.shareText()) },
            onExport = vm::exportVideo, onOpenVideo = {
                st.export.uri?.let { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(it, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
            }, onAutoPlay = onAutoPlay)
        Screen.Fix -> FixScreen(st.title.ifBlank { "Ván cờ" }, st.timeline, st.moves, st.videoPath, st.canUndo, onEdit = vm::fixEdit, onUndo = vm::fixUndo,
            onDone = { vm.fixDone(); if (vm.autoPlayLine() is Ohvui.Line.Playable) onAutoPlay() }, onBack = vm::fixDone)
    }
    if (autoSheet) AutoPlaySheet(autoSettings, st.redAtBottom, auto, onDismiss = { autoSheet = false; if (auto.finished) AutoPlay.status.value = AutoPlay.Status() },
        onStart = { s, rec -> startAuto(s, rec) }, onStop = { AutoPlay.cancel() }, onOpenVideo = {
            auto.video?.let { context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(it, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)) }
        })
    if (askA11y) AccessibilityDialog(onOpen = { askA11y = false; context.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) }, onDismiss = { askA11y = false })
    confirm?.let { g -> DeleteDialog(g, onCancel = { confirm = null }, onConfirm = { vm.deleteSaved(g.id); confirm = null }) }
}
