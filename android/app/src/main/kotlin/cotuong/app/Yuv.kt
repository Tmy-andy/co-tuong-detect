package cotuong.app

import android.media.Image
import cotuong.core.Board
import cotuong.core.Grid
import cotuong.core.Homography
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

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

        // Bitmap (already upright) -> BT.601 limited-range I420, so retriever frames share the decoder's cell sampling
        fun from(bmp: android.graphics.Bitmap): YuvFrame {
            val w = bmp.width; val h = bmp.height
            val cw = (w + 1) / 2; val ch = (h + 1) / 2
            val px = IntArray(w * h); bmp.getPixels(px, 0, w, 0, 0, w, h)
            val y = ByteArray(w * h); val u = ByteArray(cw * ch); val v = ByteArray(cw * ch)
            for (j in 0 until h) for (i in 0 until w) {
                val c = px[j * w + i]
                val r = (c shr 16) and 0xFF; val g = (c shr 8) and 0xFF; val b = c and 0xFF
                y[j * w + i] = (((66 * r + 129 * g + 25 * b + 128) shr 8) + 16).toByte()
                if (j and 1 == 0 && i and 1 == 0) {
                    val k = (j / 2) * cw + i / 2
                    u[k] = (((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128).toByte()
                    v[k] = (((112 * r - 94 * g - 18 * b + 128) shr 8) + 128).toByte()
                }
            }
            return YuvFrame(w, h, 0, y, w, u, v, cw, 1)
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

// Native bilinear sampling of a YUV frame at fixed source points (rows x cols grid), converted to BT.601 RGB
class YuvRemap(frame: YuvFrame, private val rows: Int, private val cols: Int, point: (Int, Int) -> Pair<Double, Double>) {
    private val yStride = frame.yStride; private val uvStride = frame.uvStride; private val uvPs = frame.uvPixelStride
    private val yMap1 = Mat(); private val yMap2 = Mat(); private val cMap1 = Mat(); private val cMap2 = Mat()

    init {
        // Source coordinates of every output pixel in the luma and chroma planes, as OpenCV fixed-point remap tables
        val cw = frame.width / 2; val ch = frame.height / 2
        val yx = FloatArray(rows * cols); val yy = FloatArray(rows * cols); val cx = FloatArray(rows * cols); val cy = FloatArray(rows * cols)
        for (j in 0 until rows) for (i in 0 until cols) {
            val (sx, sy) = point(j, i)
            val o = j * cols + i
            val lx = sx.coerceIn(0.0, frame.width - 1.001); val ly = sy.coerceIn(0.0, frame.height - 1.001)
            yx[o] = lx.toFloat(); yy[o] = ly.toFloat()
            // Chroma sample centres sit between luma pairs
            cx[o] = (lx / 2 - 0.25).coerceIn(0.0, cw - 1.001).toFloat(); cy[o] = (ly / 2 - 0.25).coerceIn(0.0, ch - 1.001).toFloat()
        }
        fun table(xs: FloatArray, ys: FloatArray, m1: Mat, m2: Mat) {
            val fx = Mat(rows, cols, CvType.CV_32F).also { it.put(0, 0, xs) }; val fy = Mat(rows, cols, CvType.CV_32F).also { it.put(0, 0, ys) }
            Imgproc.convertMaps(fx, fy, m1, m2, CvType.CV_16SC2, false)
            fx.release(); fy.release()
        }
        table(yx, yy, yMap1, yMap2); table(cx, cy, cMap1, cMap2)
    }

    // Plane bytes as a Mat of `chans` interleaved channels per pixel
    private fun plane(b: ByteArray, rows: Int, stride: Int, chans: Int): Mat {
        val m = Mat(rows, stride / chans, CvType.CV_8UC(chans))
        m.put(0, 0, if (b.size >= rows * stride) b else b.copyOf(rows * stride))
        return m
    }

    // rows x cols RGB Mat (CV_8UC3)
    fun rgb(frame: YuvFrame): Mat {
        val ySrc = plane(frame.y, frame.height, yStride, 1)
        val ys = Mat(); Imgproc.remap(ySrc, ys, yMap1, yMap2, Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
        val chans = arrayListOf(ys)
        for (b in listOf(frame.u, frame.v)) {
            val src = plane(b, (frame.height + 1) / 2, uvStride, uvPs)
            val r = Mat(); Imgproc.remap(src, r, cMap1, cMap2, Imgproc.INTER_LINEAR, Core.BORDER_REPLICATE)
            if (uvPs > 1) { val c0 = Mat(); Core.extractChannel(r, c0, 0); r.release(); chans += c0 } else chans += r
            src.release()
        }
        val yuv = Mat(); Core.merge(chans, yuv)
        val out = Mat(); Core.transform(yuv, out, BT601)
        ySrc.release(); yuv.release(); chans.forEach { it.release() }
        return out
    }

    companion object {
        // Limited-range BT.601 YUV -> RGB with offsets
        private val BT601 = Mat(3, 4, CvType.CV_32F).also {
            it.put(0, 0, floatArrayOf(
                1.1641f, 0f, 1.5957f, -1.1641f * 16 - 1.5957f * 128,
                1.1641f, -0.3906f, -0.8135f, -1.1641f * 16 + (0.3906f + 0.8135f) * 128,
                1.1641f, 2.0176f, 0f, -1.1641f * 16 - 2.0176f * 128,
            ))
        }
    }
}

// Source point of canonical (xc, yc) through the inverse homography, in the frame's stored orientation
private fun sourceOf(frame: YuvFrame, inv: Homography, xc: Double, yc: Double): Pair<Double, Double> {
    val q = inv.m[6] * xc + inv.m[7] * yc + inv.m[8]
    return toSource(frame, (inv.m[0] * xc + inv.m[1] * yc + inv.m[2]) / q, (inv.m[3] * xc + inv.m[4] * yc + inv.m[5]) / q)
}

// Cell sampler: the 90 cell windows, stacked cell-major into one (90*out) x out image
class CellSampler(
    frame: YuvFrame, corners: DoubleArray, offsetX: Int, offsetY: Int,
    private val out: Int = 64, private val cropScale: Double = 1.0,
) {
    private val n = Board.FILES * Board.RANKS
    private val perCell = out * out
    private val remap = Homography.fromCorners(corners).inverse().let { inv ->
        val crop = Grid.STEP * cropScale
        YuvRemap(frame, n * out, out) { row, i ->
            val k = row / out; val j = row % out
            val cx = Grid.canonX(k % Board.FILES) + offsetX; val cy = Grid.canonY(k / Board.FILES) + offsetY
            sourceOf(frame, inv, cx - crop / 2 + (i + 0.5) * crop / out, cy - crop / 2 + (j + 0.5) * crop / out)
        }
    }
    private val planes = Array(3) { FloatArray(n * perCell) }

    // Fill NCHW float tensor for all 90 cells from this frame
    fun fill(frame: YuvFrame, mean: FloatArray, std: FloatArray, rgb: FloatArray) {
        val m = remap.rgb(frame)
        val ch = ArrayList<Mat>(); Core.split(m, ch)
        for (c in 0 until 3) {
            val f = Mat(); ch[c].convertTo(f, CvType.CV_32F, 1.0 / (255.0 * std[c]), (-mean[c] / std[c]).toDouble())
            f.get(0, 0, planes[c]); f.release()
        }
        for (k in 0 until n) for (c in 0 until 3) System.arraycopy(planes[c], k * perCell, rgb, (k * 3 + c) * perCell, perCell)
        m.release(); ch.forEach { it.release() }
    }

    // 90 cells as 8-bit RGB, cell-major then row-major HWC (for per-video templates)
    fun fillRgb(frame: YuvFrame, out: ByteArray) {
        val m = remap.rgb(frame)
        m.get(0, 0, out); m.release()
    }
}

// Whole canonical board (Grid.CANON_W x CANON_H, times scale) as an RGB Mat
class CanonSampler(frame: YuvFrame, corners: DoubleArray, val scale: Double = 1.0) {
    val w = (Grid.CANON_W * scale).toInt()
    val h = (Grid.CANON_H * scale).toInt()
    private val remap = Homography.fromCorners(corners).inverse().let { inv ->
        YuvRemap(frame, h, w) { j, i -> sourceOf(frame, inv, (i + 0.5) / scale - 0.5, (j + 0.5) / scale - 0.5) }
    }

    fun fill(frame: YuvFrame): Mat = remap.rgb(frame)
}
