package cotuong.app

import cotuong.core.Board
import cotuong.core.Grid
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfDouble
import org.opencv.core.Point
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

// Per-video model learnt from the opening frame: disc radius/offset, glyph templates per side, colour and empty-cell models
// (port of proto/classify.py TemplateClassifier, on the canonical board at full scale)
class HoughModel private constructor(
    val rmin: Int, val rmax: Int, val offset: Pair<Double, Double>, val nRef: Int, val redAtBottom: Boolean,
    private val tpl: Map<Char, Mat>, private val labels: Map<Char, CharArray>,
    private val red: FloatArray, private val black: FloatArray, private val scale: FloatArray,
    private val boardColor: FloatArray, private val colorTol: Double, private val stdMax: Double,
) : AutoCloseable {

    // Detected discs assigned to cells (view order index -> centre x, y)
    fun detect(canon: Mat): MutableMap<Int, Pair<Double, Double>> = assign(discs(canon, rmin, rmax), offset)

    fun isRed(crop: Mat): Boolean {
        val f = Adapt.colorFeatures(crop)
        var dr = 0f; var db = 0f
        for (j in 0 until 7) { val a = (f[j] - red[j]) / scale[j]; val b = (f[j] - black[j]) / scale[j]; dr += a * a; db += b * b }
        return dr < db
    }

    // Best template of each crop's own side, (code, similarity), with one matrix product per side
    fun classifyAll(crops: List<Mat>): List<Pair<Char, Float>> {
        val out = MutableList(crops.size) { Board.UNKNOWN to -1f }
        val bySide = crops.indices.groupBy { if (isRed(crops[it])) 'r' else 'b' }
        for ((side, idx) in bySide) {
            val t = tpl[side] ?: continue
            val q = Mat(idx.size, 784, CvType.CV_32F)
            idx.forEachIndexed { row, i -> q.put(row, 0, Adapt.feature(crops[i])) }
            val sim = Mat(); Core.gemm(q, t, 1.0, Mat(), 0.0, sim, Core.GEMM_2_T)
            idx.forEachIndexed { row, i ->
                val r = sim.row(row); val mm = Core.minMaxLoc(r)
                out[i] = labels.getValue(side)[mm.maxLoc.x.toInt()] to mm.maxVal.toFloat()
                r.release()
            }
            q.release(); sim.release()
        }
        return out
    }

    fun isEmpty(canon: Mat, k: Int): Boolean {
        val (col, std) = cellStats(canon, k)
        var d = 0.0
        for (i in 0 until 3) d += (col[i] - boardColor[i]).toDouble().let { it * it }
        return sqrt(d) <= colorTol && std <= stdMax
    }

    override fun close() { tpl.values.forEach { it.release() } }

    companion object {
        private const val STEP = Grid.STEP.toDouble()
        private const val MARGIN = Grid.MARGIN.toDouble()
        private const val CHAR = 60                    // glyph window in canonical px (proto CHAR_SIDE)
        private const val N = Board.FILES * Board.RANKS

        fun point(k: Int) = (MARGIN + (k % Board.FILES) * STEP) to (MARGIN + (k / Board.FILES) * STEP)

        // Hough discs on the median-blurred gray board: (x, y, r)
        fun discs(canon: Mat, rmin: Int, rmax: Int): List<DoubleArray> {
            val g = Mat(); Imgproc.cvtColor(canon, g, Imgproc.COLOR_RGB2GRAY); Imgproc.medianBlur(g, g, 5)
            val c = Mat()
            Imgproc.HoughCircles(g, c, Imgproc.HOUGH_GRADIENT, 1.0, (STEP * 0.7).toInt().toDouble(), 120.0, 25.0, rmin, rmax)
            val out = (0 until c.cols()).map { c.get(0, it) }
            g.release(); c.release()
            return out
        }

        // Nearest intersection within half a step, one disc per cell (closest wins)
        fun assign(circles: List<DoubleArray>, offset: Pair<Double, Double>): MutableMap<Int, Pair<Double, Double>> {
            val best = HashMap<Int, DoubleArray>()
            for (c in circles) {
                val gx = c[0] - offset.first; val gy = c[1] - offset.second
                val f = ((gx - MARGIN) / STEP).roundToInt(); val r = ((gy - MARGIN) / STEP).roundToInt()
                if (f !in 0 until Board.FILES || r !in 0 until Board.RANKS) continue
                val k = r * Board.FILES + f
                val (cx, cy) = point(k)
                val d = hypot(gx - cx, gy - cy)
                if (d < 0.5 * STEP && (best[k] == null || d < best[k]!![2])) best[k] = doubleArrayOf(c[0], c[1], d)
            }
            return best.mapValuesTo(HashMap()) { it.value[0] to it.value[1] }
        }

        private fun offsetOf(circles: List<DoubleArray>): Pair<Double, Double> {
            if (circles.isEmpty()) return 0.0 to 0.0
            val dx = circles.map { c -> val f = ((c[0] - MARGIN) / STEP).roundToInt().coerceIn(0, Board.FILES - 1); c[0] - (MARGIN + f * STEP) }
            val dy = circles.map { c -> val r = ((c[1] - MARGIN) / STEP).roundToInt().coerceIn(0, Board.RANKS - 1); c[1] - (MARGIN + r * STEP) }
            return dx.sorted()[dx.size / 2] to dy.sorted()[dy.size / 2]
        }

        // Glyph window around (x, y) resized to 48 px
        fun charCrop(canon: Mat, x: Double, y: Double): Mat {
            val h = CHAR / 2
            val x0 = (x.roundToInt() - h).coerceIn(0, canon.cols() - CHAR); val y0 = (y.roundToInt() - h).coerceIn(0, canon.rows() - CHAR)
            val out = Mat(); Imgproc.resize(canon.submat(Rect(x0, y0, CHAR, CHAR)), out, Size(48.0, 48.0), 0.0, 0.0, Imgproc.INTER_AREA)
            return out
        }

        // Median Lab and gray std of the glyph window at intersection k
        fun cellStats(canon: Mat, k: Int): Pair<FloatArray, Double> {
            val (x, y) = point(k)
            val h = CHAR / 2
            val roi = canon.submat(Rect(x.toInt() - h, y.toInt() - h, CHAR, CHAR))
            val lab = Mat(); Imgproc.cvtColor(roi, lab, Imgproc.COLOR_RGB2Lab)
            val b = ByteArray(CHAR * CHAR * 3); lab.get(0, 0, b)
            val col = FloatArray(3) { i -> Adapt.byteMedian(b, i, 3) }
            val g = Mat(); Imgproc.cvtColor(roi, g, Imgproc.COLOR_RGB2GRAY)
            val m = MatOfDouble(); val s = MatOfDouble(); Core.meanStdDev(g, m, s)
            val std = s.get(0, 0)[0]
            listOf(lab, g, m, s).forEach { it.release() }
            return col to std
        }

        // Model from a labelled canonical frame (opening by default) plus extra labelled frames; null when a side has no template
        fun build(
            canon: Mat, redAtBottom: Boolean, rotations: List<Double>, shifts: List<Pair<Int, Int>>,
            label: String? = null, extra: List<Pair<Mat, String>> = emptyList(),
        ): HoughModel? {
            val init = label ?: if (redAtBottom) Board.INITIAL else Board.rotate180(Board.INITIAL)
            val wide = discs(canon, (STEP * 0.32).toInt(), (STEP * 0.5).toInt())
            val radius = if (wide.isNotEmpty()) wide.map { it[2] }.sorted()[wide.size / 2] else STEP * 0.4
            val rmin = (radius - 5).toInt(); val rmax = (radius + 5).toInt()
            val offset = offsetOf(discs(canon, rmin, rmax))
            val pieces = assign(discs(canon, rmin, rmax), offset)
            val feats = mapOf('r' to ArrayList<FloatArray>(), 'b' to ArrayList())
            val labs = mapOf('r' to ArrayList<Char>(), 'b' to ArrayList())
            val cf = mapOf('r' to ArrayList<FloatArray>(), 'b' to ArrayList())
            val sources = listOf(Triple(canon, init, pieces)) + extra.map { (c, l) -> Triple(c, l, assign(discs(c, rmin, rmax), offset)) }
            for ((img, lab, pcs) in sources) for ((k, p) in pcs) {
                val code = lab[k]
                if (!Board.isPiece(code)) continue
                val side = if (code.isUpperCase()) 'r' else 'b'
                val crop = charCrop(img, p.first, p.second)
                cf.getValue(side) += Adapt.colorFeatures(crop)
                for (ang in rotations) for ((dx, dy) in shifts) {
                    val m = Imgproc.getRotationMatrix2D(Point(24.0, 24.0), ang, 1.0)
                    m.put(0, 2, m.get(0, 2)[0] + dx); m.put(1, 2, m.get(1, 2)[0] + dy)
                    val a = Mat(); Imgproc.warpAffine(crop, a, m, Size(48.0, 48.0), Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
                    feats.getValue(side) += Adapt.feature(a); labs.getValue(side) += code
                    a.release(); m.release()
                }
                crop.release()
            }
            if (feats.values.any { it.isEmpty() }) return null
            val tpl = feats.mapValues { (_, v) -> Mat(v.size, 784, CvType.CV_32F).also { m -> v.forEachIndexed { i, f -> m.put(i, 0, f) } } }
            fun mean(a: List<FloatArray>) = FloatArray(7) { j -> a.map { it[j] }.average().toFloat() }
            val red = mean(cf.getValue('r')); val black = mean(cf.getValue('b'))
            val scale = FloatArray(7) { j ->
                val d = cf.getValue('r').map { it[j] - red[j] } + cf.getValue('b').map { it[j] - black[j] }
                val m = d.average()
                (sqrt(d.sumOf { (it - m) * (it - m) } / d.size) + 8.0).toFloat()
            }
            // Empty cells of the opening that Hough left alone define "empty"; anything else unmatched is unclear
            val stats = (0 until N).filter { init[it] == Board.EMPTY && it !in pieces }.map { cellStats(canon, it) }
            val boardColor = FloatArray(3) { i -> Adapt.median(FloatArray(stats.size) { stats[it].first[i] }) }
            val dist = stats.map { s -> sqrt((0 until 3).sumOf { i -> (s.first[i] - boardColor[i]).toDouble().let { it * it } }) }
            return HoughModel(rmin, rmax, offset, pieces.size, redAtBottom, tpl, labs.mapValues { it.value.toCharArray() },
                red, black, scale, boardColor, (dist.maxOrNull() ?: 0.0) * 1.5 + 12, (stats.maxOfOrNull { it.second } ?: 0.0) * 1.5 + 4)
        }
    }
}

// Per-video disc-based kNN on decoded frames; Hough misses are bridged from the previous frame when the glyph is unchanged
class HoughKnn(private val model: HoughModel, private val minConf: Float = 0.35f) : FrameClassifier {
    private val n = Board.FILES * Board.RANKS
    private var sampler: CanonSampler? = null
    private var prevCanon: Mat? = null
    private var prevPieces: Map<Int, Pair<Double, Double>> = emptyMap()
    private var prevSmall: Mat? = null
    private var last: CellClassifier.Result? = null
    override var lastInferred = 0

    override fun predictFrame(frame: YuvFrame, corners: DoubleArray): CellClassifier.Result {
        val sm = sampler ?: CanonSampler(frame, corners).also { sampler = it }
        val canon = sm.fill(frame)
        // A frame with no visible change anywhere (largest pixel difference, so one moved piece counts) keeps its result
        val small = Mat(); Imgproc.resize(canon, small, Size(125.0, 137.0), 0.0, 0.0, Imgproc.INTER_AREA)
        Imgproc.cvtColor(small, small, Imgproc.COLOR_RGB2GRAY)
        val ps = prevSmall
        if (ps != null && last != null) {
            val d = Mat(); Core.absdiff(small, ps, d)
            val still = Core.minMaxLoc(d).maxVal < 12.0
            d.release()
            if (still) { small.release(); canon.release(); lastInferred = 0; return last!! }
        }
        prevSmall?.release(); prevSmall = small
        val pieces = model.detect(canon)
        prevCanon?.let { pc ->
            for ((k, p) in prevPieces) if (k !in pieces) {
                val a = HoughModel.charCrop(pc, p.first, p.second); val b = HoughModel.charCrop(canon, p.first, p.second)
                val d = Mat(); Core.absdiff(a, b, d)
                if (Core.mean(d).`val`.take(3).average() < 10.0) pieces[k] = p
                listOf(a, b, d).forEach { it.release() }
            }
        }
        val code = CharArray(n) { Board.EMPTY }
        val conf = FloatArray(n)
        val keys = pieces.keys.toList()
        val crops = keys.map { k -> pieces.getValue(k).let { p -> HoughModel.charCrop(canon, p.first, p.second) } }
        model.classifyAll(crops).forEachIndexed { i, (c, s) ->
            val k = keys[i]
            if (s < minConf) { code[k] = Board.UNKNOWN; conf[k] = -1f } else { code[k] = c; conf[k] = s }
        }
        crops.forEach { it.release() }
        for (k in 0 until n) if (k !in pieces && !model.isEmpty(canon, k)) { code[k] = Board.UNKNOWN; conf[k] = -1f }
        lastInferred = pieces.size
        prevCanon?.release(); prevCanon = canon; prevPieces = pieces
        val s = String(code)
        val res = if (model.redAtBottom) CellClassifier.Result(s, conf) else CellClassifier.Result(Board.rotate180(s), conf.reversedArray())
        last = res
        return res
    }

    // The model is shared (quality check and main pass), so it is not released here
    override fun close() { prevCanon?.release(); prevSmall?.release() }
}
