package cotuong.app

import cotuong.core.Grid
import cotuong.core.Homography
import kotlin.math.abs
import kotlin.math.exp

// Occluded-frame gate (hand, object, title card): large blob differing from the last clean board; port of proto/occlusion.py
class CleanGate(
    frame: YuvFrame, corners: DoubleArray,
    private val thresh: Float = 40f, private val maxBlobCells: Double = 6.0, private val staticFrames: Int = 3,
) {
    private val w = (Grid.CANON_W * SCALE).toInt()
    private val h = (Grid.CANON_H * SCALE).toInt()
    private val idx = IntArray(w * h)
    private val fx = ShortArray(w * h)
    private val fy = ShortArray(w * h)
    private val stride = frame.yStride
    private val kernel = FloatArray(7) { exp(-((it - 3) * (it - 3)) / 2.0).toFloat() }.let { k -> val s = k.sum(); FloatArray(7) { k[it] / s } }
    private var last: FloatArray? = null
    private var prev: FloatArray? = null
    private var static = 0
    var lastBlob = 0.0; private set

    init {
        val inv = Homography.fromCorners(corners).inverse()
        for (y in 0 until h) for (x in 0 until w) {
            val xc = (x + 0.5) / SCALE - 0.5; val yc = (y + 0.5) / SCALE - 0.5
            val q = inv.m[6] * xc + inv.m[7] * yc + inv.m[8]
            val (sx, sy) = toSource(frame, (inv.m[0] * xc + inv.m[1] * yc + inv.m[2]) / q, (inv.m[3] * xc + inv.m[4] * yc + inv.m[5]) / q)
            val lx = sx.coerceIn(0.0, frame.width - 1.001); val ly = sy.coerceIn(0.0, frame.height - 1.001)
            val x0 = lx.toInt(); val y0 = ly.toInt()
            val o = y * w + x
            idx[o] = y0 * stride + x0
            fx[o] = ((lx - x0) * 256).toInt().toShort(); fy[o] = ((ly - y0) * 256).toInt().toShort()
        }
    }

    fun isClean(frame: YuvFrame): Boolean {
        val g = prep(frame)
        val l = last
        if (l == null) { last = g; prev = g; return true }
        static = if (biggestBlob(g, prev!!) < 0.5) static + 1 else 0
        prev = g
        lastBlob = biggestBlob(g, l)
        // A scene static long enough has no moving hand, so it becomes the new reference (cut, title card)
        if (lastBlob > maxBlobCells && static < staticFrames) return false
        last = g
        return true
    }

    // Board warped to 1/4 canonical size, limited-range luma to full-range gray, Gaussian sigma 1
    private fun prep(frame: YuvFrame): FloatArray {
        val g = FloatArray(w * h) { ((lerp(frame.y, idx[it], 1, stride, fx[it].toInt(), fy[it].toInt()) - 16) * 1.164f).coerceIn(0f, 255f) }
        val t = FloatArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (k in -3..3) s += kernel[k + 3] * g[y * w + (x + k).coerceIn(0, w - 1)]
            t[y * w + x] = s
        }
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0f
            for (k in -3..3) s += kernel[k + 3] * t[(y + k).coerceIn(0, h - 1) * w + x]
            g[y * w + x] = s
        }
        return g
    }

    // Largest 8-connected blob of |a-b| > thresh after a 3x3 dilation, in cell areas
    private fun biggestBlob(a: FloatArray, b: FloatArray): Double {
        val m = BooleanArray(w * h) { abs(a[it] - b[it]) > thresh }
        val d = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            if (!m[y * w + x]) continue
            for (dy in -1..1) for (dx in -1..1) {
                val yy = y + dy; val xx = x + dx
                if (yy in 0 until h && xx in 0 until w) d[yy * w + xx] = true
            }
        }
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        var best = 0
        for (s in d.indices) {
            if (!d[s] || seen[s]) continue
            var top = 0; var area = 0
            stack[top++] = s; seen[s] = true
            while (top > 0) {
                val p = stack[--top]; area++
                val py = p / w; val px = p % w
                for (dy in -1..1) for (dx in -1..1) {
                    val yy = py + dy; val xx = px + dx
                    if (yy !in 0 until h || xx !in 0 until w) continue
                    val q = yy * w + xx
                    if (d[q] && !seen[q]) { seen[q] = true; stack[top++] = q }
                }
            }
            if (area > best) best = area
        }
        return best / CELL_AREA
    }

    companion object {
        private const val SCALE = 0.25
        private const val CELL_AREA = (Grid.STEP * SCALE) * (Grid.STEP * SCALE)
    }
}
