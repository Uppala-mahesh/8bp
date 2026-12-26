package com.uppala.eightbp.detection

import com.uppala.eightbp.geometry.Pt
import com.uppala.eightbp.geometry.TableGeometry
import java.util.ArrayDeque
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * All detection tuning knobs live here.
 *
 * - feltTolerance: maximum |dr|+|dg|+|db| from the median felt colour still treated as felt.
 *   Raising it treats more highlights/shadows as felt (fewer false blobs, may hide dim balls);
 *   lowering it makes more of the table a candidate blob (slower, more noise).
 * - minCircularity: minimum 4*pi*area/perimeter^2 for a blob to be kept. Raising it rejects
 *   more irregular blobs (and may drop partially occluded balls); lowering it accepts more
 *   noise such as pocket rims or overlay remnants.
 * - ballAreaScaleMin / ballAreaScaleMax: allowed range of the blob radius relative to the
 *   expected ball radius derived from the calibrated quad. Raising the min ignores small
 *   specks; lowering it lets small fragments through. Raising the max tolerates bigger blobs;
 *   lowering it rejects pockets and merged blobs.
 * - overlayRMin / overlayBMin / overlayGMax: own-overlay mask for near-magenta pixels.
 *   Raising R/B or lowering G makes the mask tighter (fewer real pixels erased but overlay
 *   remnants may leak into detection); lowering R/B or raising G masks more aggressively.
 * - targetWidth: downsampled working-buffer width. Raising it improves accuracy and costs CPU;
 *   lowering it speeds processing up and loses small balls.
 * - pocketExclusionScale: blobs whose centroid is within POCKET_R * this of a pocket centre
 *   are rejected as pocket/rim noise. Raising it rejects more near-pocket noise but can hide
 *   balls hanging in the jaws; lowering it risks detecting pocket circles as balls.
 * - temporalWindow / temporalMatchDist: 3-frame median and proximity gate in table units.
 *   Raising the window smooths jitter more but adds latency; raising match distance risks
 *   mixing two nearby balls into one track.
 */
object DetectorParams {
    const val feltTolerance: Int = 45
    const val minCircularity: Double = 0.72
    const val ballAreaScaleMin: Double = 0.25
    const val ballAreaScaleMax: Double = 3.0
    const val overlayRMin: Int = 200
    const val overlayBMin: Int = 200
    const val overlayGMax: Int = 100
    const val targetWidth: Int = 480
    const val pocketExclusionScale: Double = 1.25
    const val temporalWindow: Int = 3
    const val temporalMatchDist: Double = 40.0
}

/** Ball centre in table space (0..2000 x 0..1000) and estimated radius in table units. */
data class DetectedBall(val x: Double, val y: Double, val radius: Double)

/** Blob annotation in full-frame fractions (x and y relative to width/height, radius relative to width). */
data class BlobDebug(val xFrac: Double, val yFrac: Double, val radiusFrac: Double, val kept: Boolean)

data class DetectionResult(
    val balls: List<DetectedBall>,
    val cue: DetectedBall?,
    val debug: List<BlobDebug>,
    val workWidth: Int,
    val workHeight: Int,
    val aimAngleDeg: Double
)

/**
 * Pure-Kotlin screen-vision detector. Operates on an ARGB IntArray and an immutable calibrated
 * table quad (corners as fractions of full-frame width/height, in TL,TR,BR,BL order).
 */
class Detector {
    private var work = IntArray(0)
    private var state = ByteArray(0)
    private var stack = IntArray(0)
    private var dw = 0
    private var dh = 0
    private var tracks = ArrayList<Track>()
    private val aimHistory = ArrayDeque<Double>()
    private var lastAimDeg = 0.0

    private class RawBlob(
        val x: Double,
        val y: Double,
        val radius: Double,
        val saturation: Double,
        val brightness: Double
    )

    private class Track(
        val xs: ArrayDeque<Double>,
        val ys: ArrayDeque<Double>,
        var lastX: Double,
        var lastY: Double,
        var missed: Int
    )

    fun reset() {
        tracks.clear()
        aimHistory.clear()
        lastAimDeg = 0.0
    }

    /**
     * Detects balls in a full ARGB frame. [cornersFrac] holds x0,y0 ... x3,y3 as fractions of
     * frame width/height for TL, TR, BR, BL. [nowMs] is only used for interface symmetry.
     */
    fun detect(frame: IntArray, width: Int, height: Int, cornersFrac: DoubleArray, nowMs: Long): DetectionResult {
        require(frame.size >= width * height) { "frame buffer smaller than width*height" }
        require(cornersFrac.size == 8) { "corners need 8 values" }

        // 1. Downsample so work width is ~480 px (nearest sampling), masking our overlay to black.
        dw = if (width > DetectorParams.targetWidth) DetectorParams.targetWidth else width
        val scale = width.toDouble() / dw
        dh = max(1, Math.round(height / scale).toInt())
        ensureBuffers()
        val rMin = DetectorParams.overlayRMin
        val bMin = DetectorParams.overlayBMin
        val gMax = DetectorParams.overlayGMax
        for (jy in 0 until dh) {
            val sy = min(height - 1, ((jy + 0.5) * height / dh).toInt())
            val srcRow = sy * width
            val dstRow = jy * dw
            for (jx in 0 until dw) {
                val sx = min(width - 1, ((jx + 0.5) * width / dw).toInt())
                val p = frame[srcRow + sx]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                work[dstRow + jx] = if (r >= rMin && b >= bMin && g <= gMax) BLACK else p
            }
        }

        // Build table <-> frame-fraction homographies (table -> fraction and its inverse).
        val hTableToFrac = TableGeometry.homography(TableGeometry.tableCorners, cornersFrac)
        val hFracToTable = TableGeometry.invert(hTableToFrac)

        // 2. Felt colour: median of a small patch at table-space (1000,500).
        val centerFrac = TableGeometry.apply(hTableToFrac, 1000.0, 500.0)
        val pcx = (centerFrac.x * dw).toInt().coerceIn(0, dw - 1)
        val pcy = (centerFrac.y * dh).toInt().coerceIn(0, dh - 1)
        val patchR = 3
        val maxSamples = (patchR * 2 + 1) * (patchR * 2 + 1)
        val rs = IntArray(maxSamples)
        val gs = IntArray(maxSamples)
        val bs = IntArray(maxSamples)
        var sampleCount = 0
        for (dy in -patchR..patchR) {
            val yy = (pcy + dy).coerceIn(0, dh - 1)
            for (dx in -patchR..patchR) {
                val xx = (pcx + dx).coerceIn(0, dw - 1)
                val p = work[yy * dw + xx]
                if (p == BLACK) continue
                rs[sampleCount] = (p ushr 16) and 0xFF
                gs[sampleCount] = (p ushr 8) and 0xFF
                bs[sampleCount] = p and 0xFF
                sampleCount++
            }
        }
        if (sampleCount == 0) sampleCount = 1
        val feltR = median(rs, sampleCount)
        val feltG = median(gs, sampleCount)
        val feltB = median(bs, sampleCount)

        // Quad corners in work-buffer coordinates.
        val quad = DoubleArray(8)
        for (i in 0 until 4) {
            quad[i * 2] = cornersFrac[i * 2] * dw
            quad[i * 2 + 1] = cornersFrac[i * 2 + 1] * dh
        }
        // Expected ball radius in work pixels from the quad geometry.
        val qw = 0.5 * (hypot(quad[2] - quad[0], quad[3] - quad[1]) +
            hypot(quad[4] - quad[6], quad[5] - quad[7]))
        val qh = 0.5 * (hypot(quad[6] - quad[0], quad[7] - quad[1]) +
            hypot(quad[4] - quad[2], quad[5] - quad[3]))
        val pxPerUnit = 0.5 * (qw / TableGeometry.TABLE_W + qh / TableGeometry.TABLE_H)
        val expectedR = TableGeometry.BALL_R * pxPerUnit

        // 3. Felt mask + inside-quad candidates: state 2 = candidate, 3 = visited, 0/1 = blocked.
        val tol = DetectorParams.feltTolerance
        for (iy in 0 until dh) {
            val cy = iy + 0.5
            val row = iy * dw
            for (ix in 0 until dw) {
                val idx = row + ix
                if (!TableGeometry.pointInQuad(ix + 0.5, cy, quad)) {
                    state[idx] = 0
                    continue
                }
                val p = work[idx]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                val diff = abs(r - feltR) + abs(g - feltG) + abs(b - feltB)
                state[idx] = if (diff <= tol) 1 else 2
            }
        }

        // 4. Connected components (4-connected flood fill with explicit stack) + filters.
        val raws = ArrayList<RawBlob>()
        val debug = ArrayList<BlobDebug>()
        val minCirc = DetectorParams.minCircularity
        val areaMin = DetectorParams.ballAreaScaleMin
        val areaMax = DetectorParams.ballAreaScaleMax
        val total = dw * dh
        for (start in 0 until total) {
            if (state[start].toInt() != 2) continue
            state[start] = 3
            var sp = 0
            stack[sp++] = start
            var area = 0
            var sumX = 0.0
            var sumY = 0.0
            var perimeter = 0
            var sumSat = 0.0
            var sumBright = 0.0
            while (sp > 0) {
                val idx = stack[--sp]
                val py = idx / dw
                val px = idx - py * dw
                area++
                sumX += px + 0.5
                sumY += py + 0.5
                val p = work[idx]
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                val hi = max(r, max(g, b))
                val lo = min(r, min(g, b))
                sumSat += if (hi == 0) 0.0 else (hi - lo).toDouble() / hi
                sumBright += hi / 255.0

                // left
                if (px > 0) {
                    val n = idx - 1
                    val s = state[n].toInt()
                    if (s == 2) { state[n] = 3; stack[sp++] = n } else if (s != 3) perimeter++
                } else perimeter++
                // right
                if (px < dw - 1) {
                    val n = idx + 1
                    val s = state[n].toInt()
                    if (s == 2) { state[n] = 3; stack[sp++] = n } else if (s != 3) perimeter++
                } else perimeter++
                // up
                if (py > 0) {
                    val n = idx - dw
                    val s = state[n].toInt()
                    if (s == 2) { state[n] = 3; stack[sp++] = n } else if (s != 3) perimeter++
                } else perimeter++
                // down
                if (py < dh - 1) {
                    val n = idx + dw
                    val s = state[n].toInt()
                    if (s == 2) { state[n] = 3; stack[sp++] = n } else if (s != 3) perimeter++
                } else perimeter++
            }
            if (area < 3 || perimeter <= 0) continue
            val radiusWork = sqrt(area / PI)
            // A 4-connected raster boundary is a Manhattan staircase: on a smooth digitised
            // circle its exposed-edge count overestimates the true perimeter by about 4/pi.
            // Correcting by pi/4 keeps the circularity formula meaningful for balls that are
            // only ~5 px in radius in the 480 px work buffer.
            val perimeterCorrected = perimeter * (PI / 4.0)
            val circularity = 4.0 * PI * area / (perimeterCorrected * perimeterCorrected)
            val cx = sumX / area
            val cy = sumY / area
            val fracX = cx / dw
            val fracY = cy / dh
            val tablePt = TableGeometry.apply(hFracToTable, fracX, fracY)
            val pocketDist = TableGeometry.pockets.minOf { hypot(tablePt.x - it.x, tablePt.y - it.y) }
            val kept = circularity >= minCirc &&
                radiusWork >= areaMin * expectedR &&
                radiusWork <= areaMax * expectedR &&
                pocketDist >= TableGeometry.POCKET_R * DetectorParams.pocketExclusionScale
            debug.add(BlobDebug(fracX, fracY, radiusWork / dw, kept))
            if (kept) {
                raws.add(
                    RawBlob(
                        x = tablePt.x,
                        y = tablePt.y,
                        radius = radiusWork / pxPerUnit,
                        saturation = sumSat / area,
                        brightness = sumBright / area
                    )
                )
            }
        }

        // 5. Cue ball = lowest mean saturation, tie-break (within tolerance) highest brightness.
        var cueIndex = -1
        if (raws.isNotEmpty()) {
            cueIndex = 0
            for (i in 1 until raws.size) {
                val cur = raws[i]
                val best = raws[cueIndex]
                if (cur.saturation < best.saturation - 0.10) {
                    cueIndex = i
                } else if (abs(cur.saturation - best.saturation) <= 0.10 && cur.brightness > best.brightness) {
                    cueIndex = i
                }
            }
        }

        // 6. Temporal 3-frame median smoothing keyed by proximity (40 table units).
        val smoothed = smooth(raws)

        val balls = ArrayList<DetectedBall>(smoothed.size)
        for (i in smoothed.indices) balls.add(smoothed[i])
        var cue: DetectedBall? = null
        if (cueIndex >= 0 && cueIndex < smoothed.size) cue = smoothed[cueIndex]
        val aimDeg = estimateAim(cue, hTableToFrac, feltR, feltG, feltB, nowMs)
        return DetectionResult(balls, cue, debug, dw, dh, aimDeg)
    }

    /**
     * Estimates the shot direction from the game's aim UI line passing through the cue ball.
     * Rays are cast in table space and scored by white/grey non-felt pixels in the downsampled
     * frame; the best direction is smoothed as a circular mean over the last 5 frames. If no
     * line is visible it falls back to the last known line, or the cue->table-centre direction.
     */
    private fun estimateAim(
        cue: DetectedBall?,
        hTableToFrac: DoubleArray,
        feltR: Int,
        feltG: Int,
        feltB: Int,
        nowMs: Long
    ): Double {
        if (cue == null) return lastAimDeg
        var bestScore = 0.0
        var bestRad = 0.0
        val prevRad = if (aimHistory.isNotEmpty()) circularMean(aimHistory) else atan2(500.0 - cue.y, 1000.0 - cue.x)
        var deg = 0
        while (deg < 360) {
            val rad = Math.toRadians(deg.toDouble())
            val dx = cos(rad)
            val dy = sin(rad)
            var hits = 0
            var samples = 0
            var dist = 60.0
            while (dist <= 260.0) {
                val tx = cue.x + dx * dist
                val ty = cue.y + dy * dist
                if (tx < 0.0 || tx > TableGeometry.TABLE_W || ty < 0.0 || ty > TableGeometry.TABLE_H) break
                val frac = TableGeometry.apply(hTableToFrac, tx, ty)
                val wx = (frac.x * dw).toInt()
                val wy = (frac.y * dh).toInt()
                samples++
                if (isAimLinePixel(wx, wy)) hits++
                dist += 8.0
            }
            if (samples >= 8) {
                val score = hits.toDouble() / samples
                if (score > bestScore + 1e-9) {
                    bestScore = score
                    bestRad = rad
                } else if (abs(score - bestScore) <= 1e-9 && score > 0.0) {
                    // Symmetric tie: prefer the direction closer to the previous aim.
                    if (angularDiff(rad, prevRad) < angularDiff(bestRad, prevRad)) bestRad = rad
                }
            }
            deg += 2
        }
        if (bestScore >= 0.30) {
            aimHistory.addLast(bestRad)
            while (aimHistory.size > 5) aimHistory.removeFirst()
            lastAimDeg = Math.toDegrees(circularMean(aimHistory))
        } else if (aimHistory.isEmpty()) {
            lastAimDeg = Math.toDegrees(prevRad)
        } else {
            lastAimDeg = Math.toDegrees(circularMean(aimHistory))
        }
        // Normalise to 0..360 for logging.
        lastAimDeg = ((lastAimDeg % 360.0) + 360.0) % 360.0
        return lastAimDeg
    }

    private fun isAimLinePixel(wx: Int, wy: Int): Boolean {
        for (oy in -1..1) {
            val y = wy + oy
            if (y < 0 || y >= dh) continue
            for (ox in -1..1) {
                val x = wx + ox
                if (x < 0 || x >= dw) continue
                val p = work[y * dw + x]
                if (p == BLACK) continue // masked own overlay
                val r = (p ushr 16) and 0xFF
                val g = (p ushr 8) and 0xFF
                val b = p and 0xFF
                val hi = max(r, max(g, b))
                if (hi < 120) continue
                val lo = min(r, min(g, b))
                val sat = (hi - lo).toDouble() / hi
                if (sat < 0.35) return true
            }
        }
        return false
    }

    private fun circularMean(values: ArrayDeque<Double>): Double {
        var sx = 0.0
        var sy = 0.0
        for (a in values) {
            sx += cos(a)
            sy += sin(a)
        }
        return atan2(sy, sx)
    }

    private fun angularDiff(a: Double, b: Double): Double {
        var d = a - b
        while (d > PI) d -= 2 * PI
        while (d < -PI) d += 2 * PI
        return abs(d)
    }

    private fun smooth(raws: List<RawBlob>): List<DetectedBall> {
        val out = ArrayList<DetectedBall>(raws.size)
        val existingCount = tracks.size
        val used = BooleanArray(existingCount)
        val matched = ArrayList<Track>(raws.size)
        val window = DetectorParams.temporalWindow
        val matchDist = DetectorParams.temporalMatchDist
        for (raw in raws) {
            var bestIdx = -1
            var bestDist = matchDist
            for (ti in 0 until existingCount) {
                if (used[ti]) continue
                val tr = tracks[ti]
                val d = hypot(tr.lastX - raw.x, tr.lastY - raw.y)
                if (d <= bestDist) {
                    bestDist = d
                    bestIdx = ti
                }
            }
            val track: Track
            if (bestIdx >= 0) {
                used[bestIdx] = true
                track = tracks[bestIdx]
                track.xs.addLast(raw.x)
                track.ys.addLast(raw.y)
                while (track.xs.size > window) track.xs.removeFirst()
                while (track.ys.size > window) track.ys.removeFirst()
                track.lastX = raw.x
                track.lastY = raw.y
                track.missed = 0
            } else {
                val xs = ArrayDeque<Double>()
                val ys = ArrayDeque<Double>()
                xs.addLast(raw.x)
                ys.addLast(raw.y)
                track = Track(xs, ys, raw.x, raw.y, 0)
                tracks.add(track)
            }
            matched.add(track)
            out.add(DetectedBall(medianDeque(track.xs), medianDeque(track.ys), raw.radius))
        }
        // Age out tracks not seen in this frame.
        val it = tracks.iterator()
        while (it.hasNext()) {
            val tr = it.next()
            var seen = false
            for (m in matched) {
                if (m === tr) {
                    seen = true
                    break
                }
            }
            if (!seen) {
                tr.missed++
                if (tr.missed >= 2) it.remove()
            }
        }
        return out
    }

    private fun medianDeque(d: ArrayDeque<Double>): Double {
        val n = d.size
        if (n == 0) return 0.0
        val arr = DoubleArray(n)
        var i = 0
        for (v in d) arr[i++] = v
        arr.sort()
        return if (n % 2 == 1) arr[n / 2] else 0.5 * (arr[n / 2 - 1] + arr[n / 2])
    }

    private fun median(values: IntArray, count: Int): Int {
        values.sort(0, count)
        return values[count / 2]
    }

    private fun ensureBuffers() {
        val size = dw * dh
        if (work.size != size) {
            work = IntArray(size)
            state = ByteArray(size)
            stack = IntArray(size)
        }
    }

    companion object {
        private const val BLACK = 0xFF000000.toInt()
    }
}
