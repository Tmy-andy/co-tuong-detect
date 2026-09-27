package cotuong.app

import android.content.Context
import android.util.Log
import cotuong.core.Board
import cotuong.core.MoveTracker
import java.util.concurrent.ArrayBlockingQueue
import kotlin.concurrent.thread

// Calibrated video -> move list; decoding runs on its own thread so it overlaps with CNN inference
class Pipeline(private val context: Context) {
    data class Progress(val t: Double, val duration: Double, val moves: Int, val resyncs: Int, val speed: Double, val log: String)

    private class Item(val t: Double, val frame: YuvFrame?)

    fun run(
        path: String, corners: DoubleArray, sampleFps: Double = 4.0,
        onProgress: (Progress) -> Unit, isCancelled: () -> Boolean,
    ): MoveTracker {
        val logs = ArrayDeque<String>()
        val tracker = MoveTracker(log = { logs.addLast(it); if (logs.size > 8) logs.removeFirst() })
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
        var tTrack = 0L; var tWait = 0L; var n = 0
        var gate: CleanGate? = null
        var nOccluded = 0
        CellClassifier(context).use { clf ->
            while (!isCancelled()) {
                val w0 = System.nanoTime()
                val item = queue.take()
                tWait += System.nanoTime() - w0
                val frame = item.frame ?: break
                val g = gate ?: CleanGate(frame, corners).also { gate = it }
                if (g.isClean(frame)) {
                    val res = clf.predictFrame(frame, corners)
                    // Skip frames where the board is mostly hidden, as proto/run.py does
                    val nNow = res.state.count { Board.isPiece(it) }
                    val nCom = tracker.committed?.count { Board.isPiece(it) } ?: 0
                    val t2 = System.nanoTime()
                    if (nNow >= 4 && nNow >= 0.6 * nCom) tracker.feed(item.t, res.state)
                    tTrack += System.nanoTime() - t2
                } else nOccluded++
                n++
                if (n % 20 == 0) Log.d("cotuong", "n=$n t=${"%.1f".format(item.t)} occluded=$nOccluded cells=${clf.lastInferred} moves=${tracker.moves.size} " +
                    "ms=${(System.nanoTime() - start) / n / 1_000_000} wait=${tWait / n / 1_000_000} sample=${clf.tSample / n / 1_000_000} cnn=${clf.tRun / n / 1_000_000} track=${tTrack / n / 1_000_000}")
                if (item.t - lastReport >= 1.0) {
                    lastReport = item.t
                    val speed = item.t / ((System.nanoTime() - start) / 1e9)
                    onProgress(Progress(item.t, dec.durationSec, tracker.moves.size, tracker.events.size, speed, logs.joinToString("\n")))
                }
            }
        }
        producer.join(2000)
        val speed = dec.durationSec / ((System.nanoTime() - start) / 1e9)
        onProgress(Progress(dec.durationSec, dec.durationSec, tracker.moves.size, tracker.events.size, speed, logs.joinToString("\n")))
        return tracker
    }
}
