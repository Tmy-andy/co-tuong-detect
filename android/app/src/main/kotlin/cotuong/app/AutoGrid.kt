package cotuong.app

import android.graphics.Bitmap
import cotuong.core.Board
import cotuong.core.Grid
import cotuong.core.Homography
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// Automatic grid detection, port of proto/autogrid.py: LSD -> 2 line families -> vanishing points -> rectify -> lattice candidates -> score
object AutoGrid {
    private const val MIN_DISCS = 8
    private const val OUT = 1200
    private const val STEP = Grid.STEP.toDouble()
    private const val MARGIN = Grid.MARGIN.toDouble()

    class Result(val sec: Double, val frame: Bitmap, val corners: DoubleArray, val score: Double)

    // Frame analysis shared by all candidates of one frame
    private class Ctx(val w: Int, val h: Int, val edge: FloatArray, val discs: List<DoubleArray>)

    private val ready by lazy { OpenCVLoader.initLocal() }

    // Scan n frames in the first maxSec seconds, keep the best-scoring one and refine it
    fun detectVideo(frameAt: (Double) -> Bitmap?, durationSec: Double, maxSec: Double = 40.0, nFrames: Int = 6): Result? {
        if (!ready) return null
        val dur = minOf(maxSec, durationSec)
        class Best(val sec: Double, val bmp: Bitmap, val gray: Mat, val scale: Double, val corners: DoubleArray, val score: Double)
        var best: Best? = null
        for (k in 0 until nFrames) {
            val sec = (k + 0.5) / nFrames * dur
            val bmp = frameAt(sec) ?: continue
            val (gray, s) = toGray(bmp)
            val r = if (Core.mean(gray).`val`[0] < 20) null else detect(gray)
            if (r != null && (best == null || r.second > best.score)) { best?.gray?.release(); best = Best(sec, bmp, gray, s, r.first, r.second) }
            else gray.release()
        }
        val b = best ?: return null
        val (c, sc) = refine(context(b.gray), b.corners)
        b.gray.release()
        return Result(b.sec, b.bmp, DoubleArray(8) { c[it] / b.scale }, sc)
    }

    // Gray frame at most 900 px on its longer side (as the Python version), plus the scale applied
    private fun toGray(bmp: Bitmap): Pair<Mat, Double> {
        val rgba = Mat()
        Utils.bitmapToMat(bmp, rgba)
        val gray = Mat()
        Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
        rgba.release()
        val s = minOf(1.0, 900.0 / maxOf(gray.cols(), gray.rows()))
        if (s < 1.0) Imgproc.resize(gray, gray, Size(), s, s, Imgproc.INTER_AREA)
        return gray to s
    }

    private fun context(gray: Mat) = Ctx(gray.cols(), gray.rows(), edgeMap(gray), findDiscs(gray))

    // Best unrefined candidate of one frame, in that frame's coordinates
    private fun detect(gray: Mat): Pair<DoubleArray, Double>? {
        val seg = segments(gray)
        if (seg.size < 20) return null
        val fams = twoFamilies(seg) ?: return null
        if (fams.any { it.size < 4 }) return null
        val v1 = vanishingPoint(fams[0]) ?: return null
        val v2 = vanishingPoint(fams[1]) ?: return null
        val hr = rectify(gray.cols(), gray.rows(), v1, v2) ?: return null
        val (px, py) = profiles(gray, hr)
        val hrInv = hr.inverse()
        val ctx = context(gray)
        val sRange = OUT * 0.02 to OUT * 0.14
        val cands = ArrayList<DoubleArray>(fromDiscs(ctx, hr))
        for ((nx, ny) in listOf(9 to 10, 10 to 9)) {
            for (cx in candidates(px, nx, sRange)) for (cy in candidates(py, ny, sRange)) {
                val (ox, sx) = cx; val (oy, sy) = cy
                val ratio = if (nx == 9) sy / sx else sx / sy
                if (ratio <= 0.7 || ratio >= 1.4) continue
                cands += quad(hrInv, ox, oy, sx, sy, nx, ny)
            }
        }
        var best: Pair<DoubleArray, Double>? = null
        for (c in cands) {
            val sc = score(ctx, c)
            if (best == null || sc > best.second) best = c to sc
        }
        return best
    }

    // Rectified lattice window -> frame corners TL,TR,BR,BL; a 10-wide window means the board lies sideways
    private fun quad(hrInv: Homography, ox: Double, oy: Double, sx: Double, sy: Double, nx: Int, ny: Int): DoubleArray {
        val pts = listOf(ox to oy, ox + sx * (nx - 1) to oy, ox + sx * (nx - 1) to oy + sy * (ny - 1), ox to oy + sy * (ny - 1))
            .map { hrInv.map(it.first, it.second) }
        val order = if (nx == 9) listOf(0, 1, 2, 3) else listOf(1, 2, 3, 0)
        return DoubleArray(8) { pts[order[it / 2]][it % 2] }
    }

    private fun segments(gray: Mat): List<DoubleArray> {
        val lsd = Imgproc.createLineSegmentDetector()
        val lines = Mat()
        lsd.detect(gray, lines)
        val minLen = 0.035 * maxOf(gray.cols(), gray.rows())
        val out = ArrayList<DoubleArray>()
        for (i in 0 until lines.rows()) {
            val l = lines.get(i, 0)
            if (hypot(l[2] - l[0], l[3] - l[1]) > minLen) out += l
        }
        lines.release()
        return out
    }

    // Two dominant directions in the length-weighted angle histogram, at least 25 degrees apart
    private fun twoFamilies(seg: List<DoubleArray>, bins: Int = 180): List<List<DoubleArray>>? {
        val ang = seg.map { ((Math.toDegrees(atan2(it[3] - it[1], it[2] - it[0])) % 180) + 180) % 180 }
        val hist = DoubleArray(bins)
        for ((k, s) in seg.withIndex()) hist[((ang[k] / 180 * bins).toInt()) % bins] += hypot(s[2] - s[0], s[3] - s[1])
        val sm = gauss1d(hist, 3.0)
        val order = sm.indices.sortedByDescending { sm[it] }
        val a1 = order[0]
        val a2 = order.drop(1).firstOrNull { val d = Math.floorMod(it - a1, bins); d > 25 && d < bins - 25 } ?: return null
        val centers = doubleArrayOf(a1 * 180.0 / bins, a2 * 180.0 / bins)
        val fams = listOf(ArrayList<DoubleArray>(), ArrayList<DoubleArray>())
        for ((k, s) in seg.withIndex()) {
            val d = centers.map { abs(floorMod(ang[k] - it + 90, 180.0) - 90) }
            val f = if (d[0] <= d[1]) 0 else 1
            if (d[f] < 20) fams[f] += s
        }
        return fams
    }

    private fun floorMod(a: Double, m: Double) = ((a % m) + m) % m

    // v minimising sum w*(l.v)^2, IRLS with length weights
    private fun vanishingPoint(seg: List<DoubleArray>, iters: Int = 12): DoubleArray? {
        if (seg.size < 2) return null
        val lines = seg.map {
            val l = cross(doubleArrayOf(it[0], it[1], 1.0), doubleArrayOf(it[2], it[3], 1.0))
            val n = hypot(l[0], l[1]) + 1e-9
            doubleArrayOf(l[0] / n, l[1] / n, l[2] / n)
        }
        val length = seg.map { hypot(it[2] - it[0], it[3] - it[1]) }
        val w = length.toDoubleArray()
        var v = doubleArrayOf(0.0, 0.0, 1.0)
        repeat(iters) {
            val m = Mat(3, 3, CvType.CV_64F, Scalar(0.0))
            val acc = DoubleArray(9)
            for ((k, l) in lines.withIndex()) for (i in 0 until 3) for (j in 0 until 3) acc[i * 3 + j] += w[k] * l[i] * l[j]
            m.put(0, 0, *acc)
            val vals = Mat(); val vecs = Mat()
            Core.eigen(m, vals, vecs)
            v = DoubleArray(3) { vecs.get(2, it)[0] }   // smallest eigenvalue is last
            m.release(); vals.release(); vecs.release()
            val nv = hypot(v[0], v[1]) + 1e-9
            for ((k, l) in lines.withIndex()) {
                val r = abs(l[0] * v[0] + l[1] * v[1] + l[2] * v[2]) / nv
                w[k] = length[k] / (1.0 + (r / 3.0) * (r / 3.0))
            }
        }
        return v
    }

    private fun cross(a: DoubleArray, b: DoubleArray) =
        doubleArrayOf(a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])

    private fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { val i = it / 3; val j = it % 3; a[i * 3] * b[j] + a[i * 3 + 1] * b[3 + j] + a[i * 3 + 2] * b[6 + j] }

    private fun rectify(w: Int, h: Int, v1: DoubleArray, v2: DoubleArray): Homography? {
        val lInf = cross(v1, v2)
        if (abs(lInf[2]) < 1e-12) return null
        val hp = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, lInf[0] / lInf[2], lInf[1] / lInf[2], 1.0)
        val dirs = listOf(v1, v2).map { v ->
            val u = DoubleArray(3) { hp[it * 3] * v[0] + hp[it * 3 + 1] * v[1] + hp[it * 3 + 2] * v[2] }
            val n = hypot(u[0], u[1])
            if (n < 1e-12) return null
            doubleArrayOf(u[0] / n, u[1] / n)
        }
        val det = dirs[0][0] * dirs[1][1] - dirs[0][1] * dirs[1][0]
        if (abs(det) < 0.2) return null
        // Inverse of the 2x2 matrix whose columns are the two directions
        val a = doubleArrayOf(dirs[1][1] / det, -dirs[1][0] / det, 0.0, -dirs[0][1] / det, dirs[0][0] / det, 0.0, 0.0, 0.0, 1.0)
        var hm = mul(a, hp)
        val c = listOf(0.0 to 0.0, w.toDouble() to 0.0, w.toDouble() to h.toDouble(), 0.0 to h.toDouble()).map { Homography(hm).map(it.first, it.second) }
        if (c.any { p -> p.any { !it.isFinite() } }) return null
        val loX = c.minOf { it[0] }; val loY = c.minOf { it[1] }
        val span = maxOf(c.maxOf { it[0] } - loX, c.maxOf { it[1] } - loY)
        if (!(span > 1e-6 && span < 1e9)) return null
        val s = OUT / span
        hm = mul(doubleArrayOf(s, 0.0, -loX * s, 0.0, s, -loY * s, 0.0, 0.0, 1.0), hm)
        if (hm[0] * hm[4] - hm[1] * hm[3] < 0) hm = mul(doubleArrayOf(-1.0, 0.0, OUT.toDouble(), 0.0, 1.0, 0.0, 0.0, 0.0, 1.0), hm)
        return Homography(hm)
    }

    private fun toMat(hm: Homography) = Mat(3, 3, CvType.CV_64F).apply { put(0, 0, *hm.m) }

    // Column / row sums of |Sobel| inside the warped image, Gaussian sigma 2
    private fun profiles(gray: Mat, hr: Homography): Pair<DoubleArray, DoubleArray> {
        val hm = toMat(hr)
        val rect = Mat(); val mask = Mat()
        Imgproc.warpPerspective(gray, rect, hm, Size(OUT.toDouble(), OUT.toDouble()))
        val ones = Mat(gray.size(), CvType.CV_8U, Scalar(255.0))
        Imgproc.warpPerspective(ones, mask, hm, Size(OUT.toDouble(), OUT.toDouble()))
        val m = FloatArray(OUT * OUT)
        val mb = ByteArray(OUT * OUT); mask.get(0, 0, mb)
        for (i in m.indices) m[i] = if (mb[i].toInt() != 0) 1f else 0f
        val gx = Mat(); val gy = Mat()
        Imgproc.Sobel(rect, gx, CvType.CV_32F, 1, 0, 3)
        Imgproc.Sobel(rect, gy, CvType.CV_32F, 0, 1, 3)
        val ax = FloatArray(OUT * OUT); gx.get(0, 0, ax)
        val ay = FloatArray(OUT * OUT); gy.get(0, 0, ay)
        val px = DoubleArray(OUT); val py = DoubleArray(OUT)
        for (y in 0 until OUT) for (x in 0 until OUT) {
            val i = y * OUT + x
            px[x] += abs(ax[i]) * m[i]; py[y] += abs(ay[i]) * m[i]
        }
        listOf(hm, rect, mask, ones, gx, gy).forEach { it.release() }
        return gauss1d(px, 2.0) to gauss1d(py, 2.0)
    }

    // 1-D Gaussian with OpenCV's kernel size for float input and reflect-101 border
    private fun gauss1d(a: DoubleArray, sigma: Double): DoubleArray {
        val ks = (sigma * 8 + 1).roundToInt() or 1
        val r = ks / 2
        val k = DoubleArray(ks) { exp(-((it - r) * (it - r)) / (2 * sigma * sigma)) }
        val sum = k.sum(); for (i in k.indices) k[i] /= sum
        val n = a.size
        fun at(i: Int): Double { var j = i; if (n == 1) return a[0]; while (j < 0 || j >= n) j = if (j < 0) -j else 2 * n - 2 - j; return a[j] }
        return DoubleArray(n) { i -> var s = 0.0; for (t in -r..r) s += k[t + r] * at(i + t); s }
    }

    private fun seriesSum(prof: DoubleArray, n: Int, o: Double, s: Double): Double {
        var sum = 0.0
        for (k in 0 until n) sum += prof[(o + k * s).toInt().coerceIn(0, prof.size - 1)]
        return sum
    }

    // Top-K disjoint (offset, spacing) candidates, each refined locally
    private fun candidates(prof: DoubleArray, n: Int, sRange: Pair<Double, Double>, topK: Int = 6, coarse: Double = 2.0): List<Pair<Double, Double>> {
        val len = prof.size
        val found = ArrayList<DoubleArray>()
        var s = sRange.first
        while (s < sRange.second) {
            val span = s * (n - 1)
            if (span >= len) break
            var o = 0.0
            while (o < len - span) { found += doubleArrayOf(seriesSum(prof, n, o, s), o, s); o += coarse }
            s += coarse
        }
        found.sortWith(compareByDescending<DoubleArray> { it[0] }.thenByDescending { it[1] }.thenByDescending { it[2] })
        val out = ArrayList<Pair<Double, Double>>()
        for (f in found) {
            var o = f[1]; var sp = f[2]
            if (out.any { abs(o - it.first) < 0.5 * it.second && abs(sp - it.second) < 0.15 * it.second }) continue
            for (step in listOf(1.0, 0.4, 0.15)) {
                var improved = true
                while (improved) {
                    improved = false
                    for ((dO, dS) in listOf(step to 0.0, -step to 0.0, 0.0 to step, 0.0 to -step)) {
                        val o2 = o + dO; val s2 = sp + dS
                        if (s2 <= 2 || o2 < 0 || o2 + s2 * (n - 1) >= len) continue
                        if (seriesSum(prof, n, o2, s2) > seriesSum(prof, n, o, sp) + 1e-9) { o = o2; sp = s2; improved = true }
                    }
                }
            }
            out += o to sp
            if (out.size >= topK) break
        }
        return out
    }

    // Piece discs over a wide radius range; each grid candidate keeps the radii that fit its spacing
    private fun findDiscs(gray: Mat): List<DoubleArray> {
        val g = Mat()
        Imgproc.medianBlur(gray, g, 5)
        val m = minOf(gray.cols(), gray.rows()).toDouble()
        val circles = Mat()
        Imgproc.HoughCircles(g, circles, Imgproc.HOUGH_GRADIENT, 1.0, (m * 0.045).toInt().toDouble(), 120.0, 26.0, (m * 0.018).toInt(), (m * 0.08).toInt())
        val out = ArrayList<DoubleArray>()
        for (i in 0 until circles.cols()) out += circles.get(0, i)
        g.release(); circles.release()
        return out
    }

    // Discs whose radius fits the grid step and that sit on intersections (systematic offset of thick pieces removed)
    private fun discScore(discs: List<DoubleArray>, corners: DoubleArray): Double {
        if (discs.size < MIN_DISCS) return 0.0
        val hm = Homography.fromCorners(corners)
        var nRad = 0
        val dx = ArrayList<Double>(); val dy = ArrayList<Double>()
        for (d in discs) {
            val p = hm.map(d[0], d[1]); val q = hm.map(d[0] + d[2], d[1])
            if (p.any { !it.isFinite() } || q.any { !it.isFinite() }) return 0.0
            val rad = hypot(q[0] - p[0], q[1] - p[1]) / STEP
            if (!(rad > 0.28 && rad < 0.58)) continue
            nRad++
            val f = Math.rint((p[0] - MARGIN) / STEP); val r = Math.rint((p[1] - MARGIN) / STEP)
            if (f < 0 || f >= Board.FILES || r < 0 || r >= Board.RANKS) continue
            dx += p[0] - (MARGIN + f * STEP); dy += p[1] - (MARGIN + r * STEP)
        }
        if (dx.size < MIN_DISCS) return 0.0
        val mx = median(dx).coerceIn(-0.3 * STEP, 0.3 * STEP); val my = median(dy).coerceIn(-0.3 * STEP, 0.3 * STEP)
        var align = 0.0
        for (i in dx.indices) align += (1.0 - hypot(dx[i] - mx, dy[i] - my) / (0.35 * STEP)).coerceIn(0.0, 1.0)
        align /= dx.size
        return align * dx.size / nRad
    }

    private fun median(a: List<Double>): Double {
        val s = a.sorted(); val n = s.size
        return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2
    }

    private fun canon(f: Double, r: Double) = doubleArrayOf(MARGIN + f * STEP, MARGIN + r * STEP)

    private val LINES = (0 until 10).map { canon(0.0, it.toDouble()) to canon(8.0, it.toDouble()) } +
        listOf(0.0, 8.0).map { canon(it, 0.0) to canon(it, 9.0) } +
        (1..7).map { canon(it.toDouble(), 0.0) to canon(it.toDouble(), 4.0) } +
        (1..7).map { canon(it.toDouble(), 5.0) to canon(it.toDouble(), 9.0) }
    private val PALACE = listOf(canon(3.0, 0.0) to canon(5.0, 2.0), canon(5.0, 0.0) to canon(3.0, 2.0), canon(3.0, 7.0) to canon(5.0, 9.0), canon(5.0, 7.0) to canon(3.0, 9.0))
    private val RIVER = (1..7).map { canon(it.toDouble(), 4.0) to canon(it.toDouble(), 5.0) }
    private val OUTSIDE = listOf(-0.5, 9.5).map { canon(0.0, it) to canon(8.0, it) } + listOf(-0.5, 8.5).map { canon(it, 0.0) to canon(it, 9.0) }
    private val CENTERS = (0 until 8).flatMap { f -> (0 until 9).map { r -> canon(f + 0.5, r + 0.5).let { it to it } } }

    // Real board pattern: + grid lines vs cell centres, + palace diagonals, - river, - just outside the border
    private fun lineScore(ctx: Ctx, corners: DoubleArray): Double {
        val hinv = Homography.fromCorners(corners).inverse()
        fun sample(pairs: List<Pair<DoubleArray, DoubleArray>>, n: Int = 24, need: Double = 0.9): Double? {
            val vals = ArrayList<Double>()
            var total = 0
            for ((a, b) in pairs) for (k in 0 until n) {
                val t = if (n == 1) 0.0 else k.toDouble() / (n - 1)
                val p = hinv.map(a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t)
                if (p.any { !it.isFinite() }) return null
                total++
                if (p[0] >= 0 && p[0] < ctx.w && p[1] >= 0 && p[1] < ctx.h) vals += ctx.edge[p[1].toInt() * ctx.w + p[0].toInt()].toDouble()
            }
            if (vals.size.toDouble() / total < need || vals.size < n) return null
            return median(vals)
        }
        val sLine = sample(LINES) ?: return 0.0
        val sBg = sample(CENTERS, n = 2) ?: return 0.0
        if (sLine <= 1e-6) return 0.0
        var total = minOf(1.5, sLine) * maxOf(0.0, 1.0 - sBg / sLine)
        sample(PALACE)?.let { total += 0.4 * minOf(1.0, it / sLine) }
        sample(RIVER)?.let { total -= 0.6 * minOf(1.0, it / sLine) }
        val outs = OUTSIDE.mapNotNull { sample(listOf(it), need = 0.6) }
        if (outs.isNotEmpty()) total -= 0.8 * minOf(1.0, outs.average() / sLine)
        return total
    }

    // Sobel magnitude, Gaussian sigma 2, normalised by its 90th percentile
    private fun edgeMap(gray: Mat): FloatArray {
        val gx = Mat(); val gy = Mat(); val e = Mat()
        Imgproc.Sobel(gray, gx, CvType.CV_32F, 1, 0, 3)
        Imgproc.Sobel(gray, gy, CvType.CV_32F, 0, 1, 3)
        Core.magnitude(gx, gy, e)
        Imgproc.GaussianBlur(e, e, Size(0.0, 0.0), 2.0)
        val a = FloatArray(gray.cols() * gray.rows()); e.get(0, 0, a)
        listOf(gx, gy, e).forEach { it.release() }
        val s = a.copyOf(); s.sort()
        val pos = 0.9 * (s.size - 1); val lo = pos.toInt(); val hi = minOf(lo + 1, s.size - 1)
        val p90 = s[lo] + (s[hi] - s[lo]) * (pos - lo)
        for (i in a.indices) a[i] = (a[i] / (p90 + 1e-6)).toFloat()
        return a
    }

    private fun cellAspect(c: DoubleArray): Double {
        fun d(i: Int, j: Int) = hypot(c[2 * i] - c[2 * j], c[2 * i + 1] - c[2 * j + 1])
        val wid = (d(1, 0) + d(2, 3)) / 2 / (Board.FILES - 1)
        val hei = (d(3, 0) + d(2, 1)) / 2 / (Board.RANKS - 1)
        return hei / (wid + 1e-9)
    }

    private fun score(ctx: Ctx, corners: DoubleArray): Double {
        val a = cellAspect(corners)
        if (!(a > 0.65 && a < 1.55)) return -1e9
        return 2.0 * discScore(ctx.discs, corners) + lineScore(ctx, corners)
    }

    // Grid periods from piece positions: for spacing s the best phase is the argument of sum exp(2*pi*i*x/s)
    private fun latticeCandidates(x: DoubleArray, rMed: Double, topK: Int = 3): List<Triple<Double, Double, Double>> {
        if (x.size < MIN_DISCS) return emptyList()
        val out = ArrayList<Triple<Double, Double, Double>>()
        var s = 2.0 * rMed
        while (s < 3.0 * rMed) {
            var re = 0.0; var im = 0.0
            for (v in x) { val a = 2 * PI * v / s; re += cos(a); im += sin(a) }
            val ph = floorMod(atan2(im, re) / (2 * PI) * s, s)
            out += Triple(sqrt(re * re + im * im) / x.size, s, ph)
            s += 0.01 * rMed
        }
        out.sortWith(compareByDescending<Triple<Double, Double, Double>> { it.first }.thenByDescending { it.second }.thenByDescending { it.third })
        val picked = ArrayList<Triple<Double, Double, Double>>()
        for (c in out) {
            if (picked.any { abs(c.second - it.second) < 0.08 * it.second }) continue
            picked += c
            if (picked.size >= topK) break
        }
        return picked
    }

    // Windows of n consecutive lines covering the most pieces
    private fun windows(x: DoubleArray, s: Double, ph: Double, n: Int, topK: Int = 3): List<Double> {
        val idx = x.map { Math.rint((it - ph) / s).toInt() }
        val lo = idx.min(); val hi = idx.max()
        val scored = (lo - n + 1..hi).map { st -> idx.count { it >= st && it < st + n } to st }
            .sortedWith(compareByDescending<Pair<Int, Int>> { it.first }.thenByDescending { it.second })
        return scored.take(topK).map { ph + it.second * s }
    }

    private fun fromDiscs(ctx: Ctx, hr: Homography): List<DoubleArray> {
        if (ctx.discs.size < MIN_DISCS) return emptyList()
        val px = ArrayList<Double>(); val py = ArrayList<Double>(); val rr = ArrayList<Double>()
        for (d in ctx.discs) {
            val p = hr.map(d[0], d[1]); val q = hr.map(d[0] + d[2], d[1])
            if (p.any { !it.isFinite() } || q.any { !it.isFinite() }) return emptyList()
            if (p[0] > 0 && p[0] < OUT && p[1] > 0 && p[1] < OUT) { px += p[0]; py += p[1]; rr += hypot(q[0] - p[0], q[1] - p[1]) }
        }
        if (px.size < MIN_DISCS) return emptyList()
        val rMed = median(rr)
        val xs = px.toDoubleArray(); val ys = py.toDoubleArray()
        val hrInv = hr.inverse()
        val out = ArrayList<DoubleArray>()
        for ((_, sx, phx) in latticeCandidates(xs, rMed)) for ((_, sy, phy) in latticeCandidates(ys, rMed))
            for ((nx, ny) in listOf(9 to 10, 10 to 9))
                for (ox in windows(xs, sx, phx, nx)) for (oy in windows(ys, sy, phy, ny)) out += quad(hrInv, ox, oy, sx, sy, nx, ny)
        return out
    }

    // Coordinate descent on the 8 corner coordinates against the full score
    private fun refine(ctx: Ctx, corners: DoubleArray, steps: List<Double> = listOf(32.0, 16.0, 8.0, 4.0, 2.0)): Pair<DoubleArray, Double> {
        var c = corners.copyOf()
        var best = score(ctx, c)
        for (step in steps) {
            var improved = true
            while (improved) {
                improved = false
                for (i in 0 until 8) for (sgn in listOf(-1.0, 1.0)) {
                    val t = c.copyOf(); t[i] += sgn * step
                    val v = score(ctx, t)
                    if (v > best + 1e-6) { best = v; c = t; improved = true }
                }
            }
        }
        return c to best
    }
}
