package cotuong.app

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import cotuong.core.Board
import cotuong.core.Grid
import cotuong.core.Homography
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

// 90-cell classifier on the ONNX CNN (assets/cell_cnn.onnx); returns a 90-char state + confidence
class CellClassifier(context: Context) : FrameClassifier {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val classes: List<String>
    private val mean: FloatArray
    private val std: FloatArray
    var minProb = 0.5f
    var offsetX = 0
    var offsetY = 0
    var redAtBottom: Boolean? = null

    init {
        val bytes = context.assets.open("cell_cnn.onnx").readBytes()
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
        // NNAPI when the device supports it, plain CPU otherwise
        session = try {
            env.createSession(bytes, OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads); addNnapi() })
        } catch (e: Throwable) {
            env.createSession(bytes, OrtSession.SessionOptions().apply { setIntraOpNumThreads(threads) })
        }
        val meta = Json.parseToJsonElement(context.assets.open("classes.json").bufferedReader().readText()).jsonObject
        classes = meta["classes"]!!.jsonArray.map { it.jsonPrimitive.content }
        mean = meta["mean"]!!.jsonArray.map { it.jsonPrimitive.content.toFloat() }.toFloatArray()
        std = meta["std"]!!.jsonArray.map { it.jsonPrimitive.content.toFloat() }.toFloatArray()
    }

    data class Result(val state: String, val conf: FloatArray)

    private val codeOf = mapOf(
        "r_ju" to 'R', "r_ma" to 'H', "r_xiang" to 'E', "r_shi" to 'A', "r_shuai" to 'K', "r_pao" to 'C', "r_bing" to 'P',
        "b_ju" to 'r', "b_ma" to 'h', "b_xiang" to 'e', "b_shi" to 'a', "b_jiang" to 'k', "b_pao" to 'c', "b_zu" to 'p',
    )

    // --- Fast path: cached pixel map + CNN only on cells whose pixels changed ---
    private val n = Board.FILES * Board.RANKS
    private val cellLen = 3 * 64 * 64
    private val rgb = FloatArray(n * cellLen)
    private var refRgb: FloatArray? = null          // sampled pixels of the last inference per cell
    private val code = CharArray(n) { Board.UNKNOWN }
    private val conf = FloatArray(n) { -1f }
    private var sampler: CellSampler? = null
    private var frameCount = 0
    var changeThresh = 0.05f                        // mean abs diff of normalized pixels
    var refreshEvery = 8                            // full re-scan every N frames
    override var lastInferred = 0
    var tSample = 0L; var tRun = 0L

    override fun predictFrame(frame: YuvFrame, corners: DoubleArray): Result {
        val sm = sampler ?: CellSampler(frame, corners, offsetX, offsetY).also { sampler = it }
        val s0 = System.nanoTime()
        sm.fill(frame, mean, std, rgb)
        val s1 = System.nanoTime()
        val ref = refRgb
        val full = ref == null || frameCount % refreshEvery == 0
        val idx = ArrayList<Int>(if (full) n else 8)
        for (k in 0 until n) {
            if (full) { idx += k; continue }
            var d = 0f
            var o = k * cellLen
            val end = o + cellLen
            while (o < end) { d += abs(rgb[o] - ref!![o]); o += 7 }     // sample every 7th value
            if (d * 7f / cellLen > changeThresh) idx += k
        }
        lastInferred = idx.size
        if (idx.isNotEmpty()) {
            val flat = FloatArray(idx.size * cellLen)
            for ((row, k) in idx.withIndex()) rgb.copyInto(flat, row * cellLen, k * cellLen, (k + 1) * cellLen)
            val input = OnnxTensor.createTensor(env, FloatBuffer.wrap(flat), longArrayOf(idx.size.toLong(), 3, 64, 64))
            val logits = input.use { session.run(mapOf(session.inputNames.first() to it)).use { out -> (out[0].value as Array<FloatArray>) } }
            val dst = refRgb ?: FloatArray(n * cellLen).also { refRgb = it }
            for ((row, k) in idx.withIndex()) {
                val lg = logits[row]
                val mx = lg.max()
                var sum = 0f
                for (x in lg) sum += exp(x - mx)
                var best = 0
                for (i in lg.indices) if (lg[i] > lg[best]) best = i
                val p = exp(lg[best] - mx) / sum
                val cls = classes[best]
                when {
                    cls == "unknown" || p < minProb -> { code[k] = Board.UNKNOWN; conf[k] = -1f }
                    cls == "grid" -> { code[k] = Board.EMPTY; conf[k] = 0f }
                    else -> { code[k] = codeOf[cls]!!; conf[k] = p }
                }
                rgb.copyInto(dst, k * cellLen, k * cellLen, (k + 1) * cellLen)
            }
        }
        tSample += s1 - s0; tRun += System.nanoTime() - s1
        frameCount++
        val v = Result(String(code), conf.copyOf())
        if (redAtBottom == null) {
            var topRed = 0; var topN = 0; var botRed = 0; var botN = 0
            for (r in 0 until Board.RANKS) for (f in 0 until Board.FILES) {
                val c = Board.at(v.state, f, r)
                if (!Board.isPiece(c)) continue
                if (r < 5) { topN++; if (c.isUpperCase()) topRed++ } else { botN++; if (c.isUpperCase()) botRed++ }
            }
            if (topN + botN >= 16) redAtBottom = botRed.toFloat() / maxOf(1, botN) >= topRed.toFloat() / maxOf(1, topN)
        }
        return if (redAtBottom != false) v else Result(Board.rotate180(v.state), v.conf.reversedArray())
    }

    override fun close() { session.close() }
}

// Refine the 4 grid corners by edge strength along the grid lines (port of grid.snap), on a downscaled frame
object Snap {
    private class Edge(val w: Int, val h: Int, val v: FloatArray)

    private fun edgeMap(bmp: Bitmap, maxDim: Int = 700): Pair<Edge, Float> {
        val s = minOf(1f, maxDim.toFloat() / maxOf(bmp.width, bmp.height))
        val w = (bmp.width * s).toInt(); val h = (bmp.height * s).toInt()
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        val px = IntArray(w * h); small.getPixels(px, 0, w, 0, 0, w, h)
        val g = FloatArray(w * h) { val p = px[it]; (0.299f * (p shr 16 and 0xff) + 0.587f * (p shr 8 and 0xff) + 0.114f * (p and 0xff)) }
        val e = FloatArray(w * h)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val gx = g[i - w + 1] + 2 * g[i + 1] + g[i + w + 1] - g[i - w - 1] - 2 * g[i - 1] - g[i + w - 1]
            val gy = g[i + w - 1] + 2 * g[i + w] + g[i + w + 1] - g[i - w - 1] - 2 * g[i - w] - g[i - w + 1]
            e[i] = sqrt(gx * gx + gy * gy)
        }
        // làm mờ hộp 5x5 x2 ≈ Gauss
        var cur = e
        repeat(2) {
            val out = FloatArray(w * h)
            for (y in 2 until h - 2) for (x in 2 until w - 2) {
                var sum = 0f
                for (dy in -2..2) for (dx in -2..2) sum += cur[(y + dy) * w + x + dx]
                out[y * w + x] = sum / 25f
            }
            cur = out
        }
        return Edge(w, h, cur) to s
    }

    private fun lineScore(edge: Edge, corners: DoubleArray, scale: Float): Double {
        val inv = Homography.fromCorners(corners).inverse()
        var sum = 0.0; var n = 0
        fun sample(x0: Double, y0: Double, x1: Double, y1: Double) {
            for (k in 0 until 20) {
                val t = k / 19.0
                val p = inv.map(x0 + (x1 - x0) * t, y0 + (y1 - y0) * t)
                val x = (p[0] * scale).toInt(); val y = (p[1] * scale).toInt()
                if (x in 0 until edge.w && y in 0 until edge.h) { sum += edge.v[y * edge.w + x]; n++ }
            }
        }
        for (r in 0 until Board.RANKS) for (f in 0 until Board.FILES) {
            if (f + 1 < Board.FILES) sample(Grid.canonX(f), Grid.canonY(r), Grid.canonX(f + 1), Grid.canonY(r))
            if (r + 1 < Board.RANKS) sample(Grid.canonX(f), Grid.canonY(r), Grid.canonX(f), Grid.canonY(r + 1))
        }
        return if (n > 0) sum / n else 0.0
    }

    fun refine(frame: Bitmap, corners: DoubleArray): DoubleArray {
        val (edge, scale) = edgeMap(frame)
        val c = corners.copyOf()
        var best = lineScore(edge, c, scale)
        for (step in listOf(8.0, 4.0, 2.0, 1.0)) {
            var improved = true
            while (improved) {
                improved = false
                for (i in 0 until 8) for (sgn in listOf(-1.0, 1.0)) {
                    val t = c.copyOf(); t[i] += sgn * step
                    val v = lineScore(edge, t, scale)
                    if (v > best + 1e-6) { best = v; t.copyInto(c); improved = true }
                }
            }
        }
        return c
    }
}
