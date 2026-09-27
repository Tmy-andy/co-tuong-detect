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

// Displayed coords -> source coords (undo rotation metadata)
internal fun toSource(fr: YuvFrame, x: Double, y: Double): Pair<Double, Double> = when (fr.rotation) {
    90 -> y to (fr.height - 1 - x)
    180 -> (fr.width - 1 - x) to (fr.height - 1 - y)
    270 -> (fr.width - 1 - y) to x
    else -> x to y
}

// Bilinear read of an 8-bit plane; fx/fy are 0..256 weights toward the +dx/+dy neighbour
internal fun lerp(b: ByteArray, i: Int, dx: Int, dy: Int, fx: Int, fy: Int): Int {
    val a = (b[i].toInt() and 0xff) * (256 - fx) + (b[i + dx].toInt() and 0xff) * fx
    val c = (b[i + dy].toInt() and 0xff) * (256 - fx) + (b[i + dy + dx].toInt() and 0xff) * fx
    return (a * (256 - fy) + c * fy) shr 16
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
    // Bilinear weights (0..256) toward the right/lower neighbour, for luma and chroma
    private val yFx = ShortArray(n * perCell); private val yFy = ShortArray(n * perCell)
    private val uvFx = ShortArray(n * perCell); private val uvFy = ShortArray(n * perCell)
    private val yStride = frame.yStride
    private val uvStride = frame.uvStride
    private val uvPs = frame.uvPixelStride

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
                    val o = base + j * out + i
                    val lx = sx.coerceIn(0.0, frame.width - 1.001); val ly = sy.coerceIn(0.0, frame.height - 1.001)
                    val x0 = lx.toInt(); val y0 = ly.toInt()
                    yIdx[o] = y0 * frame.yStride + x0
                    yFx[o] = ((lx - x0) * 256).toInt().toShort(); yFy[o] = ((ly - y0) * 256).toInt().toShort()
                    // Chroma sample centres sit between luma pairs
                    val cw = frame.width / 2; val ch = frame.height / 2
                    val cx2 = (lx / 2 - 0.25).coerceIn(0.0, cw - 1.001); val cy2 = (ly / 2 - 0.25).coerceIn(0.0, ch - 1.001)
                    val u0 = cx2.toInt(); val v0 = cy2.toInt()
                    uvIdx[o] = v0 * frame.uvStride + u0 * frame.uvPixelStride
                    uvFx[o] = ((cx2 - u0) * 256).toInt().toShort(); uvFy[o] = ((cy2 - v0) * 256).toInt().toShort()
                }
            }
            k++
        }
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
                val s = base + o
                val yv = lerp(yb, yIdx[s], 1, yStride, yFx[s].toInt(), yFy[s].toInt()) - 16
                val ci = uvIdx[s]
                val ufx = uvFx[s].toInt(); val ufy = uvFy[s].toInt()
                val uu = lerp(ub, ci, uvPs, uvStride, ufx, ufy) - 128
                val vv = lerp(vb, ci, uvPs, uvStride, ufx, ufy) - 128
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
