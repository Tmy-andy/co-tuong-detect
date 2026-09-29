package cotuong.app

import cotuong.core.Board
import org.opencv.android.OpenCVLoader
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// Frame -> 90-cell state (red at bottom) + confidence; implemented by the CNN and the per-video kNN
interface FrameClassifier : AutoCloseable {
    fun predictFrame(frame: YuvFrame, corners: DoubleArray): CellClassifier.Result
    val lastInferred: Int
}

// Per-video kNN on decoded frames; only cells whose pixels changed are re-classified, all of them every 8 frames
class KnnClassifier(private val templates: Adapt.Templates, private val offset: Pair<Int, Int>) : FrameClassifier {
    private val n = Board.FILES * Board.RANKS
    private var sampler: CellSampler? = null
    private val cur = ByteArray(n * Adapt.SIDE * Adapt.SIDE * 3)
    private val ref = ByteArray(cur.size)
    private val code = CharArray(n) { Board.UNKNOWN }
    private val conf = FloatArray(n) { -1f }
    private var frames = 0
    override var lastInferred = 0

    override fun predictFrame(frame: YuvFrame, corners: DoubleArray): CellClassifier.Result {
        val sm = sampler ?: CellSampler(frame, corners, offset.first, offset.second).also { sampler = it }
        sm.fillRgb(frame, cur)
        val full = frames++ % 8 == 0
        val cells = (0 until n).filter { full || Adapt.cellDiff(cur, ref, it) > 4f }
        templates.classify(cur, cells, code, conf)
        val cell = Adapt.SIDE * Adapt.SIDE * 3
        for (k in cells) cur.copyInto(ref, k * cell, k * cell, (k + 1) * cell)
        lastInferred = cells.size
        return templates.oriented(code, conf)
    }

    override fun close() { templates.close() }
}

// Per-video adaptation from the opening position (port of proto/classify.py initial_score, GridTemplateClassifier, ColorModel)
object Adapt {
    const val SIDE = 64                         // cell crop side from CellSampler (one grid step)
    private const val CELL = SIDE * SIDE * 3
    private const val N = Board.FILES * Board.RANKS
    val ready by lazy { OpenCVLoader.initLocal() }

    private val INITIAL_MASK = BooleanArray(N) { Board.INITIAL[it] != Board.EMPTY }

    // Cell k of a fillRgb buffer as an RGB Mat, optionally only the centre window of `side` pixels
    private fun cellMat(crops: ByteArray, k: Int, side: Int = SIDE): Mat {
        val full = Mat(SIDE, SIDE, CvType.CV_8UC3)
        full.put(0, 0, crops.copyOfRange(k * CELL, (k + 1) * CELL))
        if (side == SIDE) return full
        val o = (SIDE - side) / 2
        return full.submat(o, o + side, o, o + side).clone().also { full.release() }
    }

    internal fun median(a: FloatArray): Float { val s = a.copyOf(); s.sort(); return s[s.size / 2] }

    // median() of one interleaved 8-bit channel (optionally only pixels `at`) by histogram, without sorting
    internal fun byteMedian(b: ByteArray, ch: Int, chans: Int, at: IntArray? = null): Float {
        val hist = IntArray(256); val n = at?.size ?: (b.size / chans)
        if (at != null) for (p in at) hist[b[chans * p + ch].toInt() and 0xFF]++ else for (p in 0 until n) hist[b[chans * p + ch].toInt() and 0xFF]++
        var acc = 0
        for (v in 0 until 256) { acc += hist[v]; if (acc > n / 2) return v.toFloat() }
        return 255f
    }

    // Opening occupancy score (0..90): leave-one-out nearest centroid of style-agnostic cell features vs the known mask
    fun openingScore(crops: ByteArray): Int {
        val f = Array(N) { k ->
            val c = cellMat(crops, k, 38)
            val lab = Mat(); Imgproc.cvtColor(c, lab, Imgproc.COLOR_RGB2Lab)
            val lb = ByteArray(38 * 38 * 3); lab.get(0, 0, lb)
            val g = Mat(); Imgproc.cvtColor(c, g, Imgproc.COLOR_RGB2GRAY)
            val gf = Mat(); g.convertTo(gf, CvType.CV_32F)
            val mean = MatOfDouble(); val std = MatOfDouble(); Core.meanStdDev(gf, mean, std)
            val lap = Mat(); Imgproc.Laplacian(gf, lap, CvType.CV_32F); Core.absdiff(lap, org.opencv.core.Scalar(0.0), lap)
            val row = floatArrayOf(byteMedian(lb, 0, 3), byteMedian(lb, 1, 3), byteMedian(lb, 2, 3), std.get(0, 0)[0].toFloat(), Core.mean(lap).`val`[0].toFloat())
            listOf(c, lab, g, gf, lap, mean, std).forEach { it.release() }
            row
        }
        // Standardise each feature over the 90 cells
        for (j in 0 until 5) {
            val m = f.sumOf { it[j].toDouble() } / N
            val sd = sqrt(f.sumOf { (it[j] - m) * (it[j] - m) } / N) + 1e-6
            for (row in f) row[j] = ((row[j] - m) / sd).toFloat()
        }
        val s1 = DoubleArray(5); val s0 = DoubleArray(5)
        var n1 = 0; var n0 = 0
        for (k in 0 until N) for (j in 0 until 5) { if (INITIAL_MASK[k]) s1[j] += f[k][j].toDouble() else s0[j] += f[k][j].toDouble() }
        for (k in 0 until N) if (INITIAL_MASK[k]) n1++ else n0++
        var ok = 0
        for (k in 0 until N) {
            var d1 = 0.0; var d0 = 0.0
            for (j in 0 until 5) {
                val c1 = if (INITIAL_MASK[k]) (s1[j] - f[k][j]) / (n1 - 1) else s1[j] / n1
                val c0 = if (INITIAL_MASK[k]) s0[j] / n0 else (s0[j] - f[k][j]) / (n0 - 1)
                d1 += (f[k][j] - c1) * (f[k][j] - c1); d0 += (f[k][j] - c0) * (f[k][j] - c0)
            }
            if ((d1 < d0) == INITIAL_MASK[k]) ok++
        }
        return ok
    }

    // Median disc-centre offset of the opening pieces (Hough per 64 px crop), in canonical px; (0, 0) if too few discs
    fun pieceOffset(crops: ByteArray): Pair<Int, Int> {
        val dx = ArrayList<Double>(); val dy = ArrayList<Double>()
        for (k in 0 until N) if (INITIAL_MASK[k]) {
            val c = cellMat(crops, k)
            val g = Mat(); Imgproc.cvtColor(c, g, Imgproc.COLOR_RGB2GRAY); Imgproc.medianBlur(g, g, 5)
            val circ = Mat()
            Imgproc.HoughCircles(g, circ, Imgproc.HOUGH_GRADIENT, 1.0, 64.0, 120.0, 18.0, 17, 32)
            var best: DoubleArray? = null
            for (i in 0 until circ.cols()) {
                val p = circ.get(0, i)
                if (best == null || (p[0] - 32).let { it * it } + (p[1] - 32).let { it * it } < (best[0] - 32).let { it * it } + (best[1] - 32).let { it * it }) best = p
            }
            best?.let { dx += (it[0] - 32) * cotuong.core.Grid.STEP / SIDE; dy += (it[1] - 32) * cotuong.core.Grid.STEP / SIDE }
            listOf(c, g, circ).forEach { it.release() }
        }
        if (dx.size < 8) return 0 to 0
        val lim = 0.3 * cotuong.core.Grid.STEP
        fun med(a: List<Double>) = a.sorted()[a.size / 2].coerceIn(-lim, lim)
        return Math.round(med(dx)).toInt() to Math.round(med(dy)).toInt()
    }

    // Piece glyph window (0.6 step, as proto char_crop) resized to 48 px
    private fun charCrop(crops: ByteArray, k: Int): Mat {
        val c = cellMat(crops, k, 38)
        val out = Mat(); Imgproc.resize(c, out, Size(48.0, 48.0), 0.0, 0.0, Imgproc.INTER_AREA)
        c.release()
        return out
    }

    // Blurred 28x28 gray, zero-mean, unit norm
    internal fun feature(crop: Mat): FloatArray {
        val g = Mat(); Imgproc.cvtColor(crop, g, Imgproc.COLOR_RGB2GRAY)
        Imgproc.GaussianBlur(g, g, Size(0.0, 0.0), 0.8)
        val s = Mat(); Imgproc.resize(g, s, Size(28.0, 28.0), 0.0, 0.0, Imgproc.INTER_AREA)
        val f = Mat(); s.convertTo(f, CvType.CV_32F)
        val v = FloatArray(28 * 28); f.get(0, 0, v)
        listOf(g, s, f).forEach { it.release() }
        val m = v.average().toFloat()
        var n = 0.0
        for (i in v.indices) { v[i] -= m; n += v[i] * v[i] }
        val inv = if (n > 0) (1.0 / sqrt(n)).toFloat() else 0f
        for (i in v.indices) v[i] *= inv
        return v
    }

    // Colour cues: ink hue (cos, sin), ink s/v, disc s/v, ink-disc brightness
    internal fun colorFeatures(crop: Mat): FloatArray {
        val hsv = Mat(); Imgproc.cvtColor(crop, hsv, Imgproc.COLOR_RGB2HSV)
        val lab = Mat(); Imgproc.cvtColor(crop, lab, Imgproc.COLOR_RGB2Lab)
        val n = 48 * 48
        val hb = ByteArray(n * 3); hsv.get(0, 0, hb)
        val lb = ByteArray(n * 3); lab.get(0, 0, lb)
        hsv.release(); lab.release()
        val disc = FloatArray(3) { byteMedian(hb, it, 3) }
        val lm = FloatArray(3) { byteMedian(lb, it, 3) }
        val ink = (0 until n).filter { p ->
            var d = 0f
            for (i in 0 until 3) { val x = (lb[3 * p + i].toInt() and 0xFF) - lm[i]; d += x * x }
            d > 1600f
        }
        val inkAt = ink.toIntArray()
        val inkHsv = if (ink.size >= 20) FloatArray(3) { i -> byteMedian(hb, i, 3, inkAt) } else disc
        val ang = inkHsv[0] / 180.0 * 2 * PI
        return floatArrayOf((cos(ang) * 100).toFloat(), (sin(ang) * 100).toFloat(), inkHsv[1], inkHsv[2], disc[1], disc[2], inkHsv[2] - disc[2])
    }

    // Share of saturated red minus dark pixels; red pieces score higher
    private fun redness(crop: Mat): Double {
        val hsv = Mat(); Imgproc.cvtColor(crop, hsv, Imgproc.COLOR_RGB2HSV)
        val b = ByteArray(48 * 48 * 3); hsv.get(0, 0, b); hsv.release()
        var red = 0; var dark = 0
        for (p in 0 until 48 * 48) {
            val h = b[3 * p].toInt() and 0xFF; val s = b[3 * p + 1].toInt() and 0xFF; val v = b[3 * p + 2].toInt() and 0xFF
            if ((h < 20 || h > 150) && s > 90 && v > 70) red++
            if (v < 70) dark++
        }
        return (red - dark).toDouble() / (48 * 48)
    }

    // Red side = the half whose opening pieces are redder (crops are in view orientation)
    fun redAtBottom(crops: ByteArray): Boolean {
        var top = 0.0; var bot = 0.0
        for (k in 0 until N) if (INITIAL_MASK[k]) {
            val c = charCrop(crops, k)
            if (k / Board.FILES < 5) top += redness(c) else bot += redness(c)
            c.release()
        }
        return bot > top
    }

    // Per-video kNN over the 90 opening intersections with a red/black colour model; states come out red-at-bottom
    class Templates(crops: ByteArray, private val redAtBottom: Boolean, private val minSim: Float = 0.35f) : AutoCloseable {
        private val labels: CharArray
        private val side: CharArray                  // 'r', 'b' or ' ' for empty
        private val templates: Mat                   // (count x 784) CV_32F
        private val red: FloatArray; private val black: FloatArray; private val scale: FloatArray

        init {
            val init = if (redAtBottom) Board.INITIAL else Board.rotate180(Board.INITIAL)
            val feats = ArrayList<FloatArray>(); val lab = ArrayList<Char>()
            val redF = ArrayList<FloatArray>(); val blackF = ArrayList<FloatArray>()
            val shifts = listOf(0 to 0, -4 to 0, 4 to 0, 0 to -4, 0 to 4)
            for (k in 0 until N) {
                val crop = charCrop(crops, k)
                val code = init[k]
                if (Board.isPiece(code)) (if (code.isUpperCase()) redF else blackF) += colorFeatures(crop)
                for (ang in listOf(-15.0, 0.0, 15.0)) for ((dx, dy) in shifts) {
                    val m = Imgproc.getRotationMatrix2D(Point(24.0, 24.0), ang, 1.0)
                    m.put(0, 2, m.get(0, 2)[0] + dx); m.put(1, 2, m.get(1, 2)[0] + dy)
                    val a = Mat(); Imgproc.warpAffine(crop, a, m, Size(48.0, 48.0), Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
                    feats += feature(a); lab += code
                    a.release(); m.release()
                }
                crop.release()
            }
            labels = lab.toCharArray()
            side = CharArray(labels.size) { if (Board.isPiece(labels[it])) (if (labels[it].isUpperCase()) 'r' else 'b') else ' ' }
            templates = Mat(feats.size, 784, CvType.CV_32F)
            for ((i, f) in feats.withIndex()) templates.put(i, 0, f)
            red = mean(redF); black = mean(blackF)
            // Pooled per-feature spread + 8, as proto ColorModel
            scale = FloatArray(7) { j ->
                val d = redF.map { it[j] - red[j] } + blackF.map { it[j] - black[j] }
                val m = d.average()
                (sqrt(d.sumOf { (it - m) * (it - m) } / d.size) + 8.0).toFloat()
            }
        }

        private fun mean(a: List<FloatArray>) = FloatArray(7) { j -> a.map { it[j] }.average().toFloat() }

        private fun isRed(f: FloatArray): Boolean {
            var dr = 0f; var db = 0f
            for (j in 0 until 7) { val a = (f[j] - red[j]) / scale[j]; val b = (f[j] - black[j]) / scale[j]; dr += a * a; db += b * b }
            return dr < db
        }

        // Classify the given cells (view order indices) of a fillRgb buffer into codes/conf
        fun classify(crops: ByteArray, cells: List<Int>, code: CharArray, conf: FloatArray) {
            if (cells.isEmpty()) return
            val q = Mat(cells.size, 784, CvType.CV_32F)
            val chars = cells.map { charCrop(crops, it) }
            for ((i, c) in chars.withIndex()) q.put(i, 0, feature(c))
            val sim = Mat(); Core.gemm(q, templates, 1.0, Mat(), 0.0, sim, Core.GEMM_2_T)
            val row = FloatArray(labels.size)
            for ((i, k) in cells.withIndex()) {
                sim.get(i, 0, row)
                var e = -9f; var p = -9f
                for (t in row.indices) if (side[t] == ' ') { if (row[t] > e) e = row[t] } else if (row[t] > p) p = row[t]
                when {
                    maxOf(e, p) < minSim -> { code[k] = Board.UNKNOWN; conf[k] = -1f }
                    p <= e -> { code[k] = Board.EMPTY; conf[k] = 0f }
                    else -> {
                        val own = if (isRed(colorFeatures(chars[i]))) 'r' else 'b'
                        var best = -1; var bs = -9f
                        for (t in row.indices) if (side[t] == own && row[t] > bs) { bs = row[t]; best = t }
                        if (bs < minSim) { code[k] = Board.UNKNOWN; conf[k] = -1f } else { code[k] = labels[best]; conf[k] = bs }
                    }
                }
            }
            chars.forEach { it.release() }; q.release(); sim.release()
        }

        // View-order codes -> red-at-bottom state
        fun oriented(code: CharArray, conf: FloatArray): CellClassifier.Result {
            val s = String(code)
            return if (redAtBottom) CellClassifier.Result(s, conf.copyOf()) else CellClassifier.Result(Board.rotate180(s), conf.reversedArray())
        }

        override fun close() { templates.release() }
    }

    // Mean absolute byte difference of one cell between two fillRgb buffers, sampled every 7th byte
    fun cellDiff(a: ByteArray, b: ByteArray, k: Int): Float {
        var d = 0L; var n = 0
        var o = k * CELL
        val end = o + CELL
        while (o < end) { d += abs((a[o].toInt() and 0xFF) - (b[o].toInt() and 0xFF)); n++; o += 7 }
        return d.toFloat() / n
    }
}
