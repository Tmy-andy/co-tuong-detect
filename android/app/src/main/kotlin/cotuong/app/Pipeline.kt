package cotuong.app

import android.content.Context
import android.util.Log
import cotuong.core.Board
import cotuong.core.Grid
import cotuong.core.Homography
import cotuong.core.MoveTracker
import org.opencv.core.Mat
import java.util.concurrent.ArrayBlockingQueue
import kotlin.math.abs
import kotlin.concurrent.thread

// Calibrated video -> move list
class Pipeline(private val context: Context) {
    data class Progress(val t: Double, val duration: Double, val moves: Int, val resyncs: Int, val speed: Double, val log: String, val state: String? = null)

    private class Item(val t: Double, val frame: YuvFrame?)

    // Corners actually used (a one-cell grid miss may have been corrected from the opening position)
    var usedCorners: DoubleArray? = null; private set
    // Side the video shows at the bottom, from the opening or the CNN pass; null when unknown
    var redAtBottom: Boolean? = null; private set
    private var openingRab: Boolean? = null
    private var openingFound = false

    fun run(
        path: String, corners: DoubleArray, sampleFps: Double = 4.0,
        onProgress: (Progress) -> Unit, isCancelled: () -> Boolean,
    ): MoveTracker {
        val status = { msg: String, t: Double, dur: Double -> onProgress(Progress(t, dur, 0, 0, 0.0, msg)) }
        openingFound = false
        openingRab = null
        val (clf, useCorners) = chooseClassifier(path, corners, isCancelled, status)
        usedCorners = useCorners
        val note = if (useCorners !== corners) "Lưới lệch một ô, đã tự sửa theo thế khởi đầu" else null
        val first = track(path, clf, useCorners, sampleFps, note, onProgress, isCancelled)
        redAtBottom = openingRab ?: (clf as? CellClassifier)?.redAtBottom
        // No opening to learn from: learn the piece style from mid-game positions the CNN pass confirmed, then re-run if better
        if (openingFound || !Adapt.ready || isCancelled() || first.tracker.events.isEmpty() || first.anchors.isEmpty()) return done(first.tracker)
        val rab = (clf as? CellClassifier)?.redAtBottom != false
        val knn = try { learnFromAnchors(path, useCorners, first.anchors, rab, isCancelled, status) } catch (e: Throwable) { Log.e("cotuong", "anchors", e); null }
        if (knn == null || isCancelled()) return done(first.tracker)
        val again = "Đã học kiểu quân từ ${first.anchors.size} thế giữa ván, quét lại"
        return done(track(path, knn, useCorners, sampleFps, again, onProgress, isCancelled).tracker)
    }

    private fun done(tracker: MoveTracker): MoveTracker {
        Log.i("cotuong", "done: ${tracker.moves.size} moves, ${tracker.events.size} resync")
        return tracker
    }

    // Frame agreeing with a well-confirmed committed state; label = that state with the frame's unclear cells left out
    private class Anchor(val t: Double, val label: String, val committed: String)

    private class Pass(val tracker: MoveTracker, val anchors: List<Anchor>)

    // One recognition pass over the whole video; decoding runs on its own thread so it overlaps with inference
    private fun track(
        path: String, clf: FrameClassifier, useCorners: DoubleArray, sampleFps: Double, note: String?,
        onProgress: (Progress) -> Unit, isCancelled: () -> Boolean,
    ): Pass {
        val logs = ArrayDeque<String>()
        val tracker = MoveTracker(log = { logs.addLast(it); if (logs.size > 8) logs.removeFirst() })
        val anchors = ArrayList<Anchor>()
        if (note != null) logs.addLast(note)
        val dec = SequentialDecoder(path)
        val queue = ArrayBlockingQueue<Item>(3)
        val producer = thread(name = "decode") {
            try {
                dec.forEachFrame(sampleFps, isCancelled) { t, frame -> queue.put(Item(t, frame)) }
            } catch (e: Throwable) {
                Log.e("cotuong", "decode: ${e.message}")
            } finally {
                queue.put(Item(0.0, null))
            }
        }
        val start = System.nanoTime()
        var lastReport = -1.0
        var gate: CleanGate? = null
        clf.use {
            while (!isCancelled()) {
                val item = queue.take()
                val frame = item.frame ?: break
                val g = gate ?: CleanGate(frame, useCorners).also { gate = it }
                if (g.isClean(frame)) {
                    val res = clf.predictFrame(frame, useCorners)
                    // Skip frames where the board is mostly hidden, as proto/run.py does
                    val nNow = res.state.count { Board.isPiece(it) }
                    val nCom = tracker.committed?.count { Board.isPiece(it) } ?: 0
                    if (nNow >= 4 && nNow >= 0.6 * nCom) {
                        tracker.feed(item.t, res.state)
                        val com = tracker.committed
                        if (com != null && tracker.sinceResync >= ANCHOR_PLIES && res.state.count { it == Board.UNKNOWN } <= ANCHOR_UNKNOWN &&
                            Board.matches(com, res.state) && anchors.lastOrNull()?.committed != com)
                            anchors += Anchor(item.t, String(CharArray(com.length) { if (res.state[it] == Board.UNKNOWN) Board.UNKNOWN else com[it] }), com)
                    }
                }
                if (item.t - lastReport >= 1.0) {
                    lastReport = item.t
                    val speed = item.t / ((System.nanoTime() - start) / 1e9)
                    onProgress(Progress(item.t, dec.durationSec, tracker.moves.size, tracker.events.size, speed, logs.joinToString("\n"), tracker.committed))
                }
            }
        }
        producer.join(2000)
        val speed = dec.durationSec / ((System.nanoTime() - start) / 1e9)
        Log.i("cotuong", "pass: ${tracker.moves.size} moves, ${tracker.events.size} resync, ${anchors.size} anchors, ${(System.nanoTime() - start) / 1_000_000} ms")
        onProgress(Progress(dec.durationSec, dec.durationSec, tracker.moves.size, tracker.events.size, speed, logs.joinToString("\n")))
        return Pass(tracker, anchors)
    }

    // Disc kNN from up to 5 anchors (proto anchor_classifier), kept only when it clearly beats the CNN on sampled frames
    private fun learnFromAnchors(
        path: String, corners: DoubleArray, anchors: List<Anchor>, rab: Boolean,
        isCancelled: () -> Boolean, status: (String, Double, Double) -> Unit,
    ): FrameClassifier? {
        val dec = SequentialDecoder(path)
        val dur = dec.durationSec
        status("Đang học kiểu quân từ thế giữa ván…", 0.0, dur)
        val mainI = anchors.indices.maxBy { i -> anchors[i].label.count { Board.isPiece(it) } }
        var rest = anchors.filterIndexed { i, _ -> i != mainI }
        if (rest.size > MAX_ANCHORS - 1) rest = (0 until MAX_ANCHORS - 1).map { rest[it * rest.size / (MAX_ANCHORS - 1)] }
        val picked = listOf(anchors[mainI]) + rest
        val canons = HashMap<Anchor, Mat>()
        var sampler: CanonSampler? = null
        dec.framesAt(picked.map { it.t }.sorted(), isCancelled, exact = true) { pts, yf ->
            val a = picked.minBy { abs(it.t - pts) }
            val sm = sampler ?: CanonSampler(yf, corners).also { sampler = it }
            canons.put(a, sm.fill(yf))?.release()
        }
        val view = { st: String -> if (rab) st else Board.rotate180(st) }
        val main = canons[picked[0]]
        val model = if (main == null) null else HoughModel.build(main, rab, (0 until 360 step 30).map { it.toDouble() },
            listOf(0 to 0, -4 to 0, 4 to 0, 0 to -4, 0 to 4), view(picked[0].label), rest.mapNotNull { a -> canons[a]?.let { it to view(a.label) } })
        val nLearnt = canons.size
        canons.values.forEach { it.release() }
        if (model == null) return null
        status("Đang chọn cách nhận quân…", 0.0, dur)
        val cnnQ = ArrayList<Pair<Int, Boolean>>(); val knnQ = ArrayList<Pair<Int, Boolean>>()
        CellClassifier(context).use { cnn ->
            HoughKnn(model).use { knn ->
                SequentialDecoder(path).framesAt((0 until 30).map { (it + 0.5) / 30 * dur }, isCancelled) { _, yf ->
                    val c = cnn.predictFrame(yf, corners).state
                    cnnQ += c.count { it == Board.UNKNOWN } to MoveTracker.plausible(c)
                    val k = knn.predictFrame(yf, corners).state
                    knnQ += k.count { it == Board.UNKNOWN } to MoveTracker.plausible(k)
                }
            }
        }
        if (cnnQ.isEmpty()) return null
        val qCnn = cnnQ.count { it.first <= 2 && it.second }; val qKnn = knnQ.count { it.first <= 2 && it.second }
        Log.i("cotuong", "anchors: ${anchors.size}, learnt from $nLearnt, cnn=$qCnn knn=$qKnn of ${cnnQ.size}")
        return if (qKnn - qCnn > 0.1 * cnnQ.size) HoughKnn(model) else null
    }

    private class Opening(val frame: YuvFrame, val corners: DoubleArray)

    // Grid moved by whole cells (df files, dr ranks): the frame corners of the shifted canonical grid
    private fun shiftCorners(corners: DoubleArray, df: Int, dr: Int): DoubleArray {
        if (df == 0 && dr == 0) return corners
        val inv = Homography.fromCorners(corners).inverse()
        return DoubleArray(8).also { out ->
            for (i in 0 until 4) {
                val p = inv.map(Grid.canonCorners[2 * i] - df * Grid.STEP, Grid.canonCorners[2 * i + 1] - dr * Grid.STEP)
                out[2 * i] = p[0]; out[2 * i + 1] = p[1]
            }
        }
    }

    // First ~3 min at 2 fps: opening position held for 3 samples (calibrated grid first, then one-cell shifts);
    // the template frame is the middle of that stretch, away from intro overlays and the first move
    private fun findOpening(path: String, corners: DoubleArray, isCancelled: () -> Boolean, onScan: (Double) -> Unit): Opening? {
        val shifts = listOf(0 to 0, 1 to 0, -1 to 0, 0 to 1, 0 to -1)
        val samplers = HashMap<Pair<Int, Int>, CellSampler>()
        val crops = ByteArray(Board.FILES * Board.RANKS * Adapt.SIDE * Adapt.SIDE * 3)
        var run = 0; var last: Pair<Int, Int>? = null; var shift: Pair<Int, Int>? = null; var t0 = 0.0
        val kept = ArrayList<YuvFrame>(); var stride = 1; var seen = 0
        var done = false
        SequentialDecoder(path).forEachFrame(2.0, { isCancelled() || done }) { t, frame ->
            if (t > 180.0) { done = true; return@forEachFrame }
            onScan(t)
            fun score(s: Pair<Int, Int>): Int {
                val sm = samplers.getOrPut(s) { CellSampler(frame, shiftCorners(corners, s.first, s.second), 0, 0) }
                sm.fillRgb(frame, crops)
                return Adapt.openingScore(crops)
            }
            val cands = shift?.let { listOf(it) } ?: shifts
            var best = score(cands[0]) to cands[0]
            if (best.first < MIN_OPENING && cands.size > 1) for (s in cands.drop(1)) { val v = score(s); if (v > best.first) best = v to s }
            val ok = best.first >= MIN_OPENING
            if (shift != null && (!ok || t - t0 > 60.0)) { done = true; return@forEachFrame }
            run = if (ok && best.second == last) run + 1 else if (ok) 1 else 0
            last = best.second
            if (run >= 3) {
                if (shift == null) t0 = t
                shift = best.second
                // Keep at most 30 frames of the stretch by thinning, so its middle stays representative
                if (seen++ % stride == 0) kept += frame
                if (kept.size > 30) {
                    val thin = kept.filterIndexed { i, _ -> i % 2 == 0 }
                    kept.clear(); kept.addAll(thin); stride *= 2
                }
            }
        }
        val s = shift ?: return null
        return Opening(kept[kept.size / 2], shiftCorners(corners, s.first, s.second))
    }

    // CNN by default; per-video kNN when the opening is found and kNN reads plausible boards clearly more often
    private fun chooseClassifier(
        path: String, corners: DoubleArray, isCancelled: () -> Boolean, status: (String, Double, Double) -> Unit,
    ): Pair<FrameClassifier, DoubleArray> {
        if (!Adapt.ready) return CellClassifier(context) to corners
        val src = FrameSource(path)
        try {
            val dur = src.durationSec
            val op = findOpening(path, corners, isCancelled) { t -> status("Đang tìm thế khởi đầu…", t, dur) }
            openingFound = op != null
            if (op == null) return CellClassifier(context) to corners
            val crops = ByteArray(Board.FILES * Board.RANKS * Adapt.SIDE * Adapt.SIDE * 3)
            CellSampler(op.frame, op.corners, 0, 0).fillRgb(op.frame, crops)
            val rab = Adapt.redAtBottom(crops)
            openingRab = rab
            // Disc-based templates (as proto TemplateClassifier, phone-sized: rotations every 30 degrees, 5 shifts);
            // when Hough misses opening pieces, intersection templates instead (proto GridTemplateClassifier)
            val canon = CanonSampler(op.frame, op.corners).fill(op.frame)
            val hough = HoughModel.build(canon, rab, (0 until 360 step 30).map { it.toDouble() }, listOf(0 to 0, -4 to 0, 4 to 0, 0 to -4, 0 to 4))
            canon.release()
            val offset = Adapt.pieceOffset(crops)
            val makeKnn: () -> FrameClassifier = if (hough != null && hough.nRef >= 30) {
                { HoughKnn(hough) }
            } else {
                CellSampler(op.frame, op.corners, offset.first, offset.second).fillRgb(op.frame, crops)
                val templates = Adapt.Templates(crops, rab)
                ({ KnnClassifier(templates, offset) })
            }
            // Plausible board (both kings, legal piece counts) with at most 2 unclear cells, on 30 frames spread over the video
            status("Đang chọn cách nhận quân…", 0.0, dur)
            var qCnn = 0; var qKnn = 0; var total = 0
            CellClassifier(context).use { cnn ->
                val knn = makeKnn()
                // Decoder frames, not retriever bitmaps: templates and the main pass see the same colour conversion
                SequentialDecoder(path).framesAt((0 until 30).map { (it + 0.5) / 30 * dur }, isCancelled) { _, yf ->
                    total++
                    val c = cnn.predictFrame(yf, op.corners).state
                    if (c.count { it == Board.UNKNOWN } <= 2 && MoveTracker.plausible(c)) qCnn++
                    val k = knn.predictFrame(yf, op.corners).state
                    if (k.count { it == Board.UNKNOWN } <= 2 && MoveTracker.plausible(k)) qKnn++
                }
                if (knn is HoughKnn) knn.close()
            }
            val useKnn = total > 0 && qKnn - qCnn > 0.1 * total
            Log.i("cotuong", "adapt: hough=${hough?.nRef} offset=$offset cnn=$qCnn knn=$qKnn of $total -> ${if (useKnn) "kNN" else "CNN"}")
            if (!useKnn) return CellClassifier(context) to op.corners
            return makeKnn() to op.corners
        } catch (e: Throwable) {
            Log.e("cotuong", "adapt", e)
            return CellClassifier(context) to corners
        } finally {
            src.close()
        }
    }

    companion object {
        private const val MIN_OPENING = 82
        private const val ANCHOR_PLIES = 6       // plies since the last resync before a frame counts as a confirmed label
        private const val ANCHOR_UNKNOWN = 12    // unclear cells allowed in an anchor frame; they get no label
        private const val MAX_ANCHORS = 5
    }
}
