package com.uppala.eightbp.geometry

import kotlin.math.abs

data class Pt(val x: Double, val y: Double)

/**
 * Pure-Kotlin table model. Table space is the rectangle 0..2000 x 0..1000 with the origin at
 * the top-left cushion corner. No Android imports so it is JVM-testable.
 */
object TableGeometry {
    const val TABLE_W = 2000.0
    const val TABLE_H = 1000.0
    const val BALL_R = 22.5
    const val POCKET_R = 42.0

    /** Table-space corners in calibration order: TL, TR, BR, BL. */
    val tableCorners: DoubleArray = doubleArrayOf(
        0.0, 0.0,
        TABLE_W, 0.0,
        TABLE_W, TABLE_H,
        0.0, TABLE_H
    )

    /** Four corner pockets plus the two side pockets. */
    val pockets: List<Pt> = listOf(
        Pt(0.0, 0.0),
        Pt(1000.0, 0.0),
        Pt(2000.0, 0.0),
        Pt(0.0, 1000.0),
        Pt(1000.0, 1000.0),
        Pt(2000.0, 1000.0)
    )

    /**
     * Computes the 3x3 homography H mapping src[i] -> dst[i] (four point pairs, arrays of
     * 8 doubles x0,y0,x1,y1,...). Solves the 8x8 linear system with Gaussian elimination and
     * partial pivoting and returns H row-major with h[8] = 1.
     *
     * For each pair:
     *   h0*x + h1*y + h2 - u*(h6*x + h7*y) = u
     *   h3*x + h4*y + h5 - v*(h6*x + h7*y) = v
     */
    fun homography(src: DoubleArray, dst: DoubleArray): DoubleArray {
        require(src.size == 8 && dst.size == 8) { "homography needs 4 point pairs" }
        val a = Array(8) { DoubleArray(9) }
        for (i in 0 until 4) {
            val x = src[i * 2]
            val y = src[i * 2 + 1]
            val u = dst[i * 2]
            val v = dst[i * 2 + 1]
            val r0 = i * 2
            val r1 = r0 + 1
            a[r0][0] = x; a[r0][1] = y; a[r0][2] = 1.0
            a[r0][6] = -u * x; a[r0][7] = -u * y; a[r0][8] = u
            a[r1][3] = x; a[r1][4] = y; a[r1][5] = 1.0
            a[r1][6] = -v * x; a[r1][7] = -v * y; a[r1][8] = v
        }
        for (col in 0 until 8) {
            var pivot = col
            var best = abs(a[col][col])
            for (row in col + 1 until 8) {
                val value = abs(a[row][col])
                if (value > best) {
                    best = value
                    pivot = row
                }
            }
            require(best > 1e-12) { "degenerate point configuration for homography" }
            if (pivot != col) {
                val tmp = a[col]
                a[col] = a[pivot]
                a[pivot] = tmp
            }
            val diag = a[col][col]
            for (j in col until 9) a[col][j] /= diag
            for (row in 0 until 8) {
                if (row == col) continue
                val factor = a[row][col]
                if (factor == 0.0) continue
                for (j in col until 9) a[row][j] -= factor * a[col][j]
            }
        }
        return DoubleArray(8) { a[it][8] } + 1.0
    }

    /** Maps (x,y) through a 3x3 homography stored row-major as 9 doubles. */
    fun apply(h: DoubleArray, x: Double, y: Double): Pt {
        val w = h[6] * x + h[7] * y + h[8]
        if (abs(w) < 1e-12) return Pt(Double.NaN, Double.NaN)
        return Pt((h[0] * x + h[1] * y + h[2]) / w, (h[3] * x + h[4] * y + h[5]) / w)
    }

    /** Analytic 3x3 inverse of a row-major homography. */
    fun invert(h: DoubleArray): DoubleArray {
        require(h.size == 9) { "matrix must have 9 entries" }
        val a = h[0]; val b = h[1]; val c = h[2]
        val d = h[3]; val e = h[4]; val f = h[5]
        val g = h[6]; val i = h[7]; val j = h[8]
        val det = a * (e * j - f * i) - b * (d * j - f * g) + c * (d * i - e * g)
        require(abs(det) > 1e-15) { "homography is singular" }
        val inv = 1.0 / det
        return doubleArrayOf(
            (e * j - f * i) * inv,
            (c * i - b * j) * inv,
            (b * f - c * e) * inv,
            (f * g - d * j) * inv,
            (a * j - c * g) * inv,
            (c * d - a * f) * inv,
            (d * i - e * g) * inv,
            (b * g - a * i) * inv,
            (a * e - b * d) * inv
        )
    }

    /** True if (x,y) lies inside the convex quad given as x0,y0,x1,y1,x2,y2,x3,y3. */
    fun pointInQuad(px: Double, py: Double, quad: DoubleArray): Boolean {
        var hasPos = false
        var hasNeg = false
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            val ax = quad[i * 2]
            val ay = quad[i * 2 + 1]
            val bx = quad[j * 2]
            val by = quad[j * 2 + 1]
            val cross = (bx - ax) * (py - ay) - (by - ay) * (px - ax)
            if (cross > 1e-9) hasPos = true
            if (cross < -1e-9) hasNeg = true
            if (hasPos && hasNeg) return false
        }
        return true
    }
}
