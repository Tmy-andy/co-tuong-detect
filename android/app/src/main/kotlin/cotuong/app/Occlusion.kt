package cotuong.app

import cotuong.core.Grid
import cotuong.core.Homography
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

// Occluded-frame gate (hand, object, title card): large blob differing from the last clean board; port of proto/occlusion.py
class CleanGate(
    frame: YuvFrame, corners: DoubleArray,
    private val thresh: Float = 40f, private val maxBlobCells: Double = 6.0, private val staticFrames: Int = 3,
) {
    private val w = (Grid.CANON_W * SCALE).toInt()
    private val h = (Grid.CANON_H * SCALE).toInt()
    private val map1 = Mat(); private val map2 = Mat()
    private val stride = frame.yStride
    private var last: Mat? = null
    private var prev: Mat? = null
    private var static = 0
    var lastBlob = 0.0; private set

    init {
        val inv = Homography.fromCorners(corners).inverse()
        val xs = FloatArray(w * h); val ys = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val xc = (x + 0.5) / SCALE - 0.5; val yc = (y + 0.5) / SCALE - 0.5
            val q = inv.m[6] * xc + inv.m[7] * yc + inv.m[8]
            val (sx, sy) = toSource(frame, (inv.m[0] * xc + inv.m[1] * yc + inv.m[2]) / q, (inv.m[3] * xc + inv.m[4] * yc + inv.m[5]) / q)
            xs[y * w + x] = sx.coerceIn(0.0, frame.width - 1.001).toFloat(); ys[y * w + x] = sy.coerceIn(0.0, frame.height - 1.001).toFloat()
        }
        val fx = Mat(h, w, CvType.CV_32F).also { it.put(0, 0, xs) }; val fy = Mat(h, w, CvType.CV_32F).also { it.put(0, 0, ys) }
        Imgproc.convertMaps(fx, fy, map1, map2, CvType.CV_16SC2, false)
        fx.release(); fy.release()
    }

    fun isClean(frame: YuvFrame): Boolean {
        val g = prep(frame)
        val l = last
        if (l == null) { last = g; prev = g; return true }
        static = if (biggestBlob(g, prev!!) < 0.5) static + 1 else 0
        if (prev !== last) prev?.release()
        prev = g
        lastBlob = biggestBlob(g, l)
        // A scene static long enough has no moving hand, so it becomes the new reference (cut, title card)
        if (lastBlob > maxBlobCells && static < staticFrames) return false
        if (l !== prev) l.release()
        last = g
        return true
    }

    // Board warped to 1/4 canonical size, limited-range luma to full-range gray, Gaussian sigma 1
    private fun prep(frame: YuvFrame): Mat {
        val src = Mat(frame.height, stride, CvType.CV_8UC1)
        src.put(0, 0, if (frame.y.size >= frame.height * stride) frame.y else frame.y.copyOf(frame.height * stride))
        val warped = Mat(); Imgproc.remap(src, warped, map1, map2, Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
        val g = Mat(); warped.convertTo(g, CvType.CV_32F, 1.164, -16 * 1.164)
        Imgproc.threshold(g, g, 255.0, 255.0, Imgproc.THRESH_TRUNC); Imgproc.threshold(g, g, 0.0, 0.0, Imgproc.THRESH_TOZERO)
        Imgproc.GaussianBlur(g, g, Size(7.0, 7.0), 1.0, 1.0, Core.BORDER_REPLICATE)
        src.release(); warped.release()
        return g
    }

    // Largest 8-connected blob of |a-b| > thresh after a 3x3 dilation, in cell areas
    private fun biggestBlob(a: Mat, b: Mat): Double {
        val d = Mat(); Core.absdiff(a, b, d)
        val m = Mat(); Imgproc.threshold(d, m, thresh.toDouble(), 255.0, Imgproc.THRESH_BINARY)
        val m8 = Mat(); m.convertTo(m8, CvType.CV_8U)
        Imgproc.dilate(m8, m8, Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(3.0, 3.0)))
        val labels = Mat(); val stats = Mat(); val cents = Mat()
        val n = Imgproc.connectedComponentsWithStats(m8, labels, stats, cents, 8, CvType.CV_32S)
        var best = 0
        for (k in 1 until n) best = maxOf(best, stats.get(k, Imgproc.CC_STAT_AREA)[0].toInt())
        listOf(d, m, m8, labels, stats, cents).forEach { it.release() }
        return best / CELL_AREA
    }

    companion object {
        private const val SCALE = 0.25
        private const val CELL_AREA = (Grid.STEP * SCALE) * (Grid.STEP * SCALE)
    }
}
