package cotuong.core

// Hình học bàn cờ chuẩn (port từ proto/grid.py) + homography 4 điểm (DLT) không phụ thuộc Android
object Grid {
    const val STEP = 100
    const val MARGIN = 100
    const val CANON_W = (Board.FILES - 1) * STEP + 2 * MARGIN   // 1000
    const val CANON_H = (Board.RANKS - 1) * STEP + 2 * MARGIN   // 1100

    fun canonX(f: Int) = (MARGIN + f * STEP).toDouble()
    fun canonY(r: Int) = (MARGIN + r * STEP).toDouble()

    // TL, TR, BR, BL của lưới trong ảnh chuẩn
    val canonCorners: DoubleArray = doubleArrayOf(
        canonX(0), canonY(0), canonX(Board.FILES - 1), canonY(0),
        canonX(Board.FILES - 1), canonY(Board.RANKS - 1), canonX(0), canonY(Board.RANKS - 1),
    )
}

// Ma trận 3x3 hàng-major; map (x, y) -> (x', y')
class Homography(val m: DoubleArray) {
    fun map(x: Double, y: Double): DoubleArray {
        val w = m[6] * x + m[7] * y + m[8]
        return doubleArrayOf((m[0] * x + m[1] * y + m[2]) / w, (m[3] * x + m[4] * y + m[5]) / w)
    }

    fun inverse(): Homography {
        val (a, b, c, d, e, f, g, h, i) = m.toList()
        val det = a * (e * i - f * h) - b * (d * i - f * g) + c * (d * h - e * g)
        val inv = doubleArrayOf(
            (e * i - f * h), -(b * i - c * h), (b * f - c * e),
            -(d * i - f * g), (a * i - c * g), -(a * f - c * d),
            (d * h - e * g), -(a * h - b * g), (a * e - b * d),
        )
        for (k in inv.indices) inv[k] /= det
        return Homography(inv)
    }

    companion object {
        // src/dst: 4 điểm [x0,y0,x1,y1,x2,y2,x3,y3]; giải hệ 8 ẩn bằng khử Gauss
        fun solve(src: DoubleArray, dst: DoubleArray): Homography {
            val a = Array(8) { DoubleArray(9) }
            for (k in 0 until 4) {
                val x = src[2 * k]; val y = src[2 * k + 1]; val u = dst[2 * k]; val v = dst[2 * k + 1]
                a[2 * k] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
                a[2 * k + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
            }
            for (col in 0 until 8) {
                var piv = col
                for (r in col + 1 until 8) if (Math.abs(a[r][col]) > Math.abs(a[piv][col])) piv = r
                val tmp = a[col]; a[col] = a[piv]; a[piv] = tmp
                val p = a[col][col]
                for (j in col until 9) a[col][j] /= p
                for (r in 0 until 8) if (r != col) {
                    val fct = a[r][col]
                    if (fct != 0.0) for (j in col until 9) a[r][j] -= fct * a[col][j]
                }
            }
            return Homography(doubleArrayOf(a[0][8], a[1][8], a[2][8], a[3][8], a[4][8], a[5][8], a[6][8], a[7][8], 1.0))
        }

        // Ảnh gốc -> ảnh chuẩn từ 4 góc lưới (TL, TR, BR, BL)
        fun fromCorners(corners: DoubleArray) = solve(corners, Grid.canonCorners)
    }
}

private operator fun List<Double>.component6() = this[5]
private operator fun List<Double>.component7() = this[6]
private operator fun List<Double>.component8() = this[7]
private operator fun List<Double>.component9() = this[8]
