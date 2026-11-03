package cotuong.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import cotuong.core.Board
import cotuong.core.Ohvui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

// Replay request and progress shared by the activity, the recorder and the accessibility service
object AutoPlay {
    data class Request(val title: String, val moves: List<Board.Move>, val blackFirst: Boolean, val redAtBottom: Boolean?, val settings: Ohvui.Settings, val record: Boolean)

    data class Status(
        val running: Boolean = false, val text: String = "", val done: Int = 0, val total: Int = 0,
        val error: String? = null, val finished: Boolean = false, val video: Uri? = null, val videoName: String? = null,
    )

    val status = MutableStateFlow(Status())
    @Volatile var pending: Request? = null
    @Volatile var job: Job? = null

    fun installed(c: Context) = c.packageManager.getLaunchIntentForPackage(Ohvui.PACKAGE) != null

    fun serviceEnabled(c: Context): Boolean {
        val me = ComponentName(c, AutoPlayService::class.java).flattenToString()
        val list = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        return list.split(':').any { it.equals(me, true) }
    }

    fun cancel() { job?.cancel() }

    private const val PREFS = "autoplay"

    fun loadSettings(c: Context): Ohvui.Settings = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).let { p ->
        Ohvui.Settings(Ohvui.Side.entries[p.getInt("side", 0).coerceIn(0, 2)], p.getBoolean("flipBoard", false), p.getBoolean("flipPieces", false), p.getLong("delay", 1500))
    }

    fun saveSettings(c: Context, s: Ohvui.Settings) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        .putInt("side", s.side.ordinal).putBoolean("flipBoard", s.flipBoard).putBoolean("flipPieces", s.flipPieces).putLong("delay", s.delayMs).apply()
}

// Taps the ohvui app through accessibility gestures and reads its screen to check every step
class AutoPlayService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onServiceConnected() { instance = this }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onDestroy() { if (instance === this) instance = null; scope.coroutineContext[Job]?.cancel(); super.onDestroy() }

    // Runs a request; onEnd gets an error message or null
    fun play(req: AutoPlay.Request, onEnd: suspend (String?) -> Unit) {
        AutoPlay.job?.cancel()
        AutoPlay.job = scope.launch {
            AutoPlay.status.value = AutoPlay.Status(running = true, text = "Đang mở app Cờ Tướng…", total = req.moves.size)
            val err = try { Driver(req).run(); null } catch (e: kotlinx.coroutines.CancellationException) { "Đã dừng" } catch (e: Exception) {
                Log.e("cotuong", "autoplay", e); e.message ?: e.toString()
            }
            Log.i("cotuong", "autoplay end: ${err ?: "ok"}")
            withContext(kotlinx.coroutines.NonCancellable) { onEnd(err) }
        }
    }

    private fun say(text: String, done: Int? = null) {
        val s = AutoPlay.status.value
        AutoPlay.status.value = s.copy(text = text, done = done ?: s.done)
        Log.i("cotuong", "autoplay: $text")
    }

    private suspend fun tap(p: Ohvui.Pt, win: Rect) = suspendCancellableCoroutine { cont ->
        val path = Path().apply { moveTo(win.left + p.x, win.top + p.y) }
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 60)).build()
        val ok = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) { if (cont.isActive) cont.resume(true) }
            override fun onCancelled(d: GestureDescription?) { if (cont.isActive) cont.resume(false) }
        }, null)
        if (!ok && cont.isActive) cont.resume(false)
    }

    private var lastShot = 0L

    // Screenshot of the ohvui window (Android 11+), null where the platform has no accessibility screenshots
    private suspend fun shot(win: Rect): Ohvui.Shot? {
        if (Build.VERSION.SDK_INT < 30) return null
        // The system refuses shots that come too close together (code 4): try again a little later
        val bmp = (0 until 3).firstNotNullOfOrNull { k -> if (k > 0) delay(400); grab() } ?: return null
        // Window crop, downscaled to at most 720 px wide into a reused buffer (full-size frames run the heap out)
        val x = win.left.coerceIn(0, bmp.width - 1); val y = win.top.coerceIn(0, bmp.height - 1)
        val cw = minOf(win.width(), bmp.width - x); val ch = minOf(win.height(), bmp.height - y)
        val scale = minOf(1f, 720f / cw)
        val w = (cw * scale).toInt(); val h = (ch * scale).toInt()
        val crop = Bitmap.createBitmap(bmp, x, y, cw, ch)
        val small = if (scale < 1f) Bitmap.createScaledBitmap(crop, w, h, true) else crop
        val px = buffer?.takeIf { it.size == w * h } ?: IntArray(w * h).also { buffer = it }
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== crop) small.recycle()
        if (crop !== bmp) crop.recycle()
        bmp.recycle()
        return Ohvui.Shot(px, w, h, scale)
    }

    @androidx.annotation.RequiresApi(30)
    private suspend fun grab(): Bitmap? {
        val wait = 360 - (System.currentTimeMillis() - lastShot)
        if (wait > 0) delay(wait)
        lastShot = System.currentTimeMillis()
        return suspendCancellableCoroutine<Bitmap?> { cont ->
            takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(r: ScreenshotResult) {
                    val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                    val sw = hw?.copy(Bitmap.Config.ARGB_8888, false)
                    hw?.recycle(); r.hardwareBuffer.close()
                    if (cont.isActive) cont.resume(sw)
                }
                override fun onFailure(code: Int) { Log.w("cotuong", "screenshot failed $code"); if (cont.isActive) cont.resume(null) }
            })
        }
    }

    private var buffer: IntArray? = null

    // Bounds of the ohvui game view (below the status bar on some phones); one within 1.5% of the screen edges counts as the screen (some builds report it shifted)
    private fun ohvuiWindow(): Rect? {
        val root = windows.firstOrNull { it.root?.packageName == Ohvui.PACKAGE }?.root ?: return null
        val r = Rect().also { root.getBoundsInScreen(it) }
        if (r.isEmpty) return null
        var best = Rect(r)
        val b = Rect()
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 6) return
            n.getBoundsInScreen(b)
            if (b.width() >= r.width() * 0.9f && b.height() >= r.height() * 0.8f && b.width().toLong() * b.height() < best.width().toLong() * best.height()) best.set(b)
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        walk(root, 0)
        val s = screenRect()
        val tol = s.height() * 0.015f
        val near = Math.abs(best.left - s.left) <= tol && Math.abs(best.top - s.top) <= tol && Math.abs(best.right - s.right) <= tol && Math.abs(best.bottom - s.bottom) <= tol
        return if (near) s else best
    }

    // Closes a full-screen ad shown by ohvui (ads are native views, the game itself has none); true when one was found
    private fun closeAd(): Boolean {
        val roots = windows.mapNotNull { it.root }.filter { it.packageName == Ohvui.PACKAGE }
        val nodes = ArrayList<android.view.accessibility.AccessibilityNodeInfo>()
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 30 || nodes.size > 400) return
            nodes += n
            for (i in 0 until n.childCount) walk(n.getChild(i), depth + 1)
        }
        roots.forEach { walk(it, 0) }
        fun label(n: android.view.accessibility.AccessibilityNodeInfo) = "${n.text ?: ""} ${n.contentDescription ?: ""}".trim().lowercase()
        val close = nodes.firstOrNull { n -> label(n).let { t -> AD_CLOSE.any { t == it || t.startsWith("$it ") } } }
        if (close != null) {
            Log.i("cotuong", "autoplay ad: ${label(close)}")
            var c: android.view.accessibility.AccessibilityNodeInfo? = close
            while (c != null && !c.isClickable) c = c.parent
            if (c?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true) return true
            val r = Rect().also { close.getBoundsInScreen(it) }
            dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }, 0, 60)).build(), null, null)
            return true
        }
        if (nodes.any { label(it) in AD_TAGS }) { Log.i("cotuong", "autoplay ad: back"); performGlobalAction(GLOBAL_ACTION_BACK); return true }
        return false
    }

    private fun screenRect(): Rect = if (Build.VERSION.SDK_INT >= 30) getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        else android.util.DisplayMetrics().also { @Suppress("DEPRECATION") getSystemService(android.view.WindowManager::class.java).defaultDisplay.getRealMetrics(it) }.let { Rect(0, 0, it.widthPixels, it.heightPixels) }

    private inner class Driver(val req: AutoPlay.Request) {
        val s = req.settings
        val pickBlack = Ohvui.pickBlack(s, req.redAtBottom)
        val blackBottom = Ohvui.blackBottom(s, req.redAtBottom)
        var win = screenRect()
        var l = Ohvui.Layout(win.width(), win.height())
        var grid = l.grid

        suspend fun tapAt(p: Ohvui.Pt) { tap(p, win) }

        suspend fun run() {
            open()
            newGame()
            board()
            moves()
            say("Xong ${req.moves.size} nước", req.moves.size)
            delay(3500)
        }

        // Fresh ohvui task so it starts from its main screen
        suspend fun open() {
            val i = packageManager.getLaunchIntentForPackage(Ohvui.PACKAGE) ?: error("Chưa cài app Cờ Tướng (ohvui)")
            startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            val t0 = System.currentTimeMillis()
            while (ohvuiWindow() == null) {
                if (System.currentTimeMillis() - t0 > 20_000) error("App Cờ Tướng không mở lên")
                delay(300)
            }
            win = ohvuiWindow() ?: win
            l = Ohvui.Layout(win.width(), win.height()); grid = l.grid
            delay(800)
        }

        // Main screen -> Two Players -> (decline resuming) -> New Game box -> colour, first mover -> Start
        suspend fun newGame() {
            say("Đang vào chế độ Hai Người Chơi…")
            if (Build.VERSION.SDK_INT < 30) {
                tapAt(l.twoPlayers); delay(2000); tapAt(l.confirmNo); delay(1500)
                tapAt(if (pickBlack) l.black else l.red); delay(500)
                tapAt(l.start); delay(2500)
                return
            }
            val t0 = System.currentTimeMillis()
            var others = 0
            var last: Ohvui.Screen? = null
            while (true) {
                if (System.currentTimeMillis() - t0 > 45_000) error("Không vào được ván mới trong app Cờ Tướng")
                // The game view can settle below the status bar only after the splash
                ohvuiWindow()?.takeIf { it != win }?.let { win = it; l = Ohvui.Layout(win.width(), win.height()); grid = l.grid }
                val sh = shot(win) ?: error("Không chụp được màn hình")
                val screen = Ohvui.screenOf(sh, l)
                Log.i("cotuong", "autoplay screen $screen win=$win shot=${sh.w}x${sh.h} head=${sh.mean(l.header)} body=${sh.mean(l.dialogBody)} logo=${sh.mean(l.logo)}")
                // Act only on a screen seen on two shots in a row: ohvui drops taps while a screen fades in
                val stable = screen == last
                last = screen
                if (!stable && screen != Ohvui.Screen.OTHER) continue
                val d = Ohvui.dialogLayout(sh, l)
                when (screen) {
                    Ohvui.Screen.MAIN -> { others = 0; tapAt(l.twoPlayers); last = null; delay(900) }
                    Ohvui.Screen.CONFIRM -> { others = 0; tapAt(d.confirmNo); last = null; delay(900) }
                    Ohvui.Screen.NEW_GAME -> {
                        tapAt(if (pickBlack) d.black else d.red); delay(500)
                        val want = if (req.blackFirst) Ohvui.First.BLACK else Ohvui.First.RED
                        var set = false
                        for (k in 0 until 4) {
                            val f = Ohvui.firstOf(shot(win) ?: error("Không chụp được màn hình"), l)
                            if (f == want) { set = true; break }
                            tapAt(d.firstNext); delay(500)
                        }
                        if (!set) error("Không chỉnh được ô Đi Trước")
                        tapAt(d.start); delay(1200)
                        return
                    }
                    // Splash, ads, or a game left open: wait, then leave it through its exit button
                    Ohvui.Screen.OTHER -> {
                        if (closeAd()) { others = 0; delay(1200); continue }
                        others++
                        if (others == 8) { tapAt(l.exit); delay(1200); val c = shot(win); if (c != null && Ohvui.screenOf(c, l) == Ohvui.Screen.CONFIRM) { tapAt(Ohvui.dialogLayout(c, l).confirmYes); delay(2000) } }
                        else delay(700)
                    }
                }
            }
        }

        // Finds the board at the opening position, then applies the display options
        suspend fun board() {
            fit(Board.INITIAL, pickBlack, "Không thấy bàn cờ ở thế khởi đầu")
            if (s.flipBoard) { tapAt(l.menu); delay(900); tapAt(l.flipBoard); delay(1500); fit(Board.INITIAL, blackBottom, "Xoay bàn không đúng") }
            if (s.flipPieces) { tapAt(l.menu); delay(900); tapAt(l.flipPieces); delay(1500) }
        }

        suspend fun fit(state: String, bb: Boolean, err: String) {
            if (Build.VERSION.SDK_INT < 30) return
            repeat(8) {
                val sh = shot(win) ?: error("Không chụp được màn hình")
                val (g, miss) = withContext(Dispatchers.Default) { Ohvui.fitGrid(sh, l.grid, Ohvui.expectedCells(state, bb)) }
                Log.i("cotuong", "autoplay grid fit: $miss off")
                if (miss == 0) { grid = g; return }
                delay(500)
            }
            error(err)
        }

        suspend fun moves() {
            var cur = Board.INITIAL
            for ((i, m) in req.moves.withIndex()) {
                val start = System.currentTimeMillis()
                say("Nước ${i + 1}/${req.moves.size}", i)
                val next = Board.apply(cur, m)
                val (c1, r1) = Ohvui.screenCell(m.f1, m.r1, blackBottom)
                val (c2, r2) = Ohvui.screenCell(m.f2, m.r2, blackBottom)
                var ok = false
                // Taps during an ohvui animation are dropped: retry both taps, then the target alone (the piece may be selected), then both again
                for (attempt in 0..3) {
                    if (attempt > 0) delay(300)
                    if (attempt == 2) tapAt(grid.point(c2, r2))
                    else { tapAt(grid.point(c1, r1)); delay(450); tapAt(grid.point(c2, r2)) }
                    ok = confirm(next, cur, last = i == req.moves.lastIndex)
                    Log.i("cotuong", "autoplay move ${i + 1} ${m.iccs} attempt $attempt ok=$ok")
                    if (ok) break
                }
                if (!ok) error("Nước ${i + 1} không khớp trên app Cờ Tướng")
                cur = next
                // At least 600 ms after the board settles so the next selection is not swallowed by the landing effect
                delay(maxOf(600L, s.delayMs - (System.currentTimeMillis() - start)))
            }
        }

        // Waits until the screen shows the position after the move; false when it still shows the one before (tap missed)
        suspend fun confirm(next: String, prev: String, last: Boolean): Boolean {
            if (Build.VERSION.SDK_INT < 30) { delay(900); return true }
            val want = Ohvui.expectedCells(next, blackBottom)
            val before = Ohvui.expectedCells(prev, blackBottom)
            val t0 = System.currentTimeMillis()
            var seen = ""
            var still = -1L
            while (System.currentTimeMillis() - t0 < 2500) {
                delay(250)
                val sh = shot(win) ?: return true
                seen = Ohvui.readCells(sh, grid)
                if (Ohvui.mismatches(seen, want) == 0) return true
                // Board left untouched for about a second: the tap was dropped, retry without waiting out the timeout
                val now = System.currentTimeMillis()
                if (Ohvui.mismatches(seen, before) == 0) { if (still < 0) still = now else if (now - still >= 900) { Log.i("cotuong", "autoplay confirm: tap dropped"); return false } }
                else still = -1
            }
            var toPrev = Ohvui.mismatches(seen, before)
            Log.i("cotuong", "autoplay confirm: ${Ohvui.mismatches(seen, want)} off target, $toPrev off previous")
            // Neither position: an effect may still cover the board, look once more
            if (toPrev > 1) {
                if (closeAd()) delay(1000)
                delay(1500)
                seen = Ohvui.readCells(shot(win) ?: return true, grid)
                if (Ohvui.mismatches(seen, want) == 0) return true
                toPrev = Ohvui.mismatches(seen, before)
            }
            if (toPrev <= 1) return false
            // The final move may open a result box over the board: accepted once the board is no longer the previous position
            if (last) return true
            error("Bàn cờ trên app Cờ Tướng khác dự kiến sau nước này")
        }
    }

    companion object {
        @Volatile var instance: AutoPlayService? = null
        private val AD_CLOSE = listOf("tiếp tục đến ứng dụng", "continue to app", "đóng quảng cáo", "close ad", "đóng", "close", "bỏ qua", "skip", "skip ad", "×", "x")
        private val AD_TAGS = setOf("quảng cáo", "ad", "ads", "advertisement", "sponsored")
    }
}
