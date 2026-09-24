package cotuong.app

import android.media.Image
import cotuong.core.Board
import cotuong.core.Grid
import cotuong.core.Homography

// Decoded frame kept as YUV planes (no RGB conversion of the whole frame)
class YuvFrame(
    val width: Int, val height: Int, val rotation: Int,
    val y: ByteArray, val yStride: Int,
    val u: ByteArray, val v: ByteArray, val uvStride: Int, val uvPixelStride: Int,
) {
    companion object {
        fun from(img: Image, rotation: Int): YuvFrame {
            val p = img.planes
            fun copy(b: java.nio.ByteBuffer): ByteArray { b.rewind(); return ByteArray(b.remaining()).also { b.get(it) } }
            return YuvFrame(img.width, img.height, rotation, copy(p[0].buffer), p[0].rowStride,
                copy(p[1].buffer), copy(p[2].buffer), p[1].rowStride, p[1].pixelStride)
        }
    }
}

// Cell sampler with a precomputed pixel map: corners are fixed, so source indices are built once
class CellSampler(
    frame: YuvFrame, corners: DoubleArray, offsetX: Int, offsetY: Int,
    private val out: Int = 64, private val cropScale: Double = 1.0,
) {
    private val n = Board.FILES * Board.RANKS
    private val perCell = out * out
    private val yIdx = IntArray(n * perCell)
    private val uvIdx = IntArray(n * perCell)

    init {
        val inv = Homography.fromCorners(corners).inverse()
        val crop = Grid.STEP * cropScale
        var k = 0
        for (r in 0 until Board.RANKS) for (f in 0 until Board.FILES) {
            val cx = Grid.canonX(f) + offsetX; val cy = Grid.canonY(r) + offsetY
            val base = k * perCell
            for (j in 0 until out) {
                val yc = cy - crop / 2 + (j + 0.5) * crop / out
                for (i in 0 until out) {
                    val xc = cx - crop / 2 + (i + 0.5) * crop / out
                    val w = inv.m[6] * xc + inv.m[7] * yc + inv.m[8]
                    val dx = (inv.m[0] * xc + inv.m[1] * yc + inv.m[2]) / w
                    val dy = (inv.m[3] * xc + inv.m[4] * yc + inv.m[5]) / w
                    val (sx, sy) = toSource(frame, dx, dy)
                    val xx = sx.coerceIn(0, frame.width - 1); val yy = sy.coerceIn(0, frame.height - 1)
                    val o = base + j * out + i
                    yIdx[o] = yy * frame.yStride + xx
                    uvIdx[o] = (yy / 2) * frame.uvStride + (xx / 2) * frame.uvPixelStride
                }
            }
            k++
        }
    }

    // Displayed coords -> source coords (undo rotation metadata)
    private fun toSource(fr: YuvFrame, x: Double, y: Double): Pair<Int, Int> = when (fr.rotation) {
        90 -> y.toInt() to (fr.height - 1 - x.toInt())
        180 -> (fr.width - 1 - x.toInt()) to (fr.height - 1 - y.toInt())
        270 -> (fr.width - 1 - y.toInt()) to x.toInt()
        else -> x.toInt() to y.toInt()
    }

    // Fill NCHW float tensor for all 90 cells from this frame
    fun fill(frame: YuvFrame, mean: FloatArray, std: FloatArray, rgb: FloatArray) {
        val yb = frame.y; val ub = frame.u; val vb = frame.v
        val plane = perCell
        val rInv = 1f / (255f * std[0]); val gInv = 1f / (255f * std[1]); val bInv = 1f / (255f * std[2])
        for (k in 0 until n) {
            val base = k * plane
            val dst = k * 3 * plane
            for (o in 0 until plane) {
                val yv = (yb[yIdx[base + o]].toInt() and 0xff) - 16
                val ci = uvIdx[base + o]
                val uu = (ub[ci].toInt() and 0xff) - 128
                val vv = (vb[ci].toInt() and 0xff) - 128
                val yy = 1192 * if (yv < 0) 0 else yv
                val r = ((yy + 1634 * vv) shr 10).coerceIn(0, 255)
                val g = ((yy - 833 * vv - 400 * uu) shr 10).coerceIn(0, 255)
                val b = ((yy + 2066 * uu) shr 10).coerceIn(0, 255)
                rgb[dst + o] = r * rInv - mean[0] / std[0]
                rgb[dst + plane + o] = g * gInv - mean[1] / std[1]
                rgb[dst + 2 * plane + o] = b * bInv - mean[2] / std[2]
            }
        }
    }
}
