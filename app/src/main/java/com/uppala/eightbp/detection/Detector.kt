package com.uppala.eightbp.detection

import com.uppala.eightbp.geometry.Pt
import com.uppala.eightbp.geometry.TableGeometry
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Every detection knob. Changing one changes the corresponding behaviour; nothing is
 * hardcoded anywhere else in the detector.
 */
object DetectorParams {
    /** Working-buffer width in px. Raising = more accurate but slower per frame. */
    const val targetWidth = 640

    /** Felt hue windows in degrees: green cloth (window 1) and blue/teal cloth (window 2). */
    val feltHueLow1 = 75.0
    val feltHueHigh1 = 165.0
    val feltHueLow2 = 165.0
    val feltHueHigh2 = 285.0

    /** Felt saturation lower bound. Raising = stricter cloth match, fewer false felt pixels. */
    const val feltSatMin = 0.12

    /** Felt saturation upper bound. Raising = accepts more saturated cloth (bright tables). */
    const val feltSatMax = 0.90

    /** Felt value lower bound. Raising = rejects dim cloth (dark themes) as felt less often. */
    const val feltValMin = 0.12

    /** Felt value upper bound. Raising = accepts brighter cloth highlights. */
    const val feltValMax = 0.98

    /** Largest felt region must cover this fraction of the frame, else no quad this frame. */
    const val feltMinAreaFrac = 0.04

    /** Hue tolerance around the dominant felt hue when refining the mask. Raising = looser cloth match. */
    const val feltRefHueTol = 45.0

    /** Saturation tolerance around the dominant felt saturation when refining the mask. */
    const val feltRefSatTol = 0.40

    /** Value tolerance around the dominant felt value when refining the mask. */
    const val feltRefValTol = 0.40

    /** Minimum 4*pi*area/boundaryPixels^2 for a blob to count as a ball. Raising = fewer false balls. */
    const val minCircularity = 0.72

    /** Minimum ball radius relative to expected (22.5 units scaled by quad height). */
    const val ballScaleMin = 0.5

    /** Maximum ball radius relative to expected. Raising = tolerates merged blobs. */
    const val ballScaleMax = 2.0

    /**
     * A blob whose centre is within this multiple of POCKET_R of a pocket centre is a pocket,
     * not a ball. 1.2x also rejects edge pockets whose visible disc is clipped by the table
     * edge, shifting their centroid ~45 units inward.
     */
    const val pocketRejectionR = 1.2

    /** Overlay pixels exactly this colour are erased to black before detection. */
    const val overlayExact = 0xFFFF00FF.toInt()

    /** Near-magenta erase bounds (catches alpha-blended overlay strokes). */
    const val overlayNearR = 180
    const val overlayNearG = 120
    const val overlayNearB = 180

    /** Cue tie-break: within this saturation difference the brighter ball wins. */
    const val cueSatTie = 0.05

    /** Ring mean saturation below this (with body saturation above stripeBodySatMin) marks a stripe. */
    const val stripeRingSatMax = 0.55

    /** Body mean saturation above this allows a ball to be a stripe candidate. */
    const val stripeBodySatMin = 0.15

    /** Aim ray angular step in degrees. Raising = faster, coarser aim. */
    const val aimStepDeg = 2

    /** How far along each aim ray we march, in table units. */
    const val aimMaxDist = 320.0

    /** Longest thin bright run (work px) that still counts as an aim line. */
    const val aimMinRun = 8

    /** A pixel is "aim-line bright" when its value exceeds this. */
    const val aimBrightVal = 0.55

    /** A pixel is "aim-line thin" when its saturation is below this. */
    const val aimThinSat = 0.35

    /** A ball counts as moved when it travels more than this in table units between frames. */
    const val movingDist = 30.0

    /** Balls must be still this long before predictions resume. */
    const val stillMs = 500.0

    /** A quad is reused for this long while the table is not visible (menu/popup). */
    const val staleQuadMs = 3000.0

    /** Power bar: fraction of quad height a vertical bar candidate must span. */
    const val barMinSpanFrac = 0.25

    /** Power bar: a pixel counts as filled when its value exceeds this. */
    const val barFilledVal = 0.5

    /** Power bar: a pixel counts as filled when its saturation exceeds this. */
    const val barFilledSat = 0.6

    /** Screen-edge power slider: a row counts as track when its brightest pixel >= this value. */
    const val barEdgeVal = 0.45

    /** Screen-edge power slider: a row counts as filled when bright or strongly coloured. */
    const val barEdgeFilledVal = 0.60
    const val barEdgeFilledSat = 0.70

    /** Screen-edge power slider: the bar must cover this fraction of the scanned height. */
    const val barEdgeMinFrac = 0.15

    /** Adaptive felt match: max sum of per-channel |RGB - central median| for any table theme. */
    const val feltAdaptiveL1 = 150
}

/** A ball in table space with its detected identity. */
data class DetectedBall(
    val x: Double,
    val y: Double,
    val radius: Double,
    val label: String = "?",
    val isCue: Boolean = false,
    val striped: Boolean = false,
    val hueDeg: Double = 0.0,
    val meanSat: Double = 0.0,
    val meanVal: Double = 0.0
)

/**
 * One frame of automatic detection. [quad] holds TL,TR,BR,BL as fractions of frame
 * width/height, or null when no table is visible (and none was seen in the last 3 s).
 */
data class DetectionResult(
    val quad: DoubleArray?,
    val balls: List<DetectedBall>,
    val cue: DetectedBall?,
    val aimAngleDeg: Double,
    val power: Double?,
    val moving: Boolean,
    val nowMs: Long
)

/**
 * Pure-Kotlin automatic table/ball detector. No calibration, no user input:
 * HSV felt mask -> largest region -> extreme points -> homography -> pockets computed ->
 * ball blobs -> cue pick -> colour labels -> aim line -> power bar -> movement gate.
 */
class Detector {
    private var work = IntArray(0)
    private var mask = ByteArray(0)
    private var erased = ByteArray(0)
    private var visited = ByteArray(0)
    private var member = ByteArray(0)
    private var stack = IntArray(0)
    private var comp = IntArray(0)
    private var hue = FloatArray(0)
    private var sat = FloatArray(0)
    private var valA = FloatArray(0)
    private var dw = 0
    private var dh = 0

    private var lastQuad: DoubleArray? = null
    private var lastQuadMs = 0L
    private var lastBalls: List<Pt> = emptyList()
    private var stillSinceMs = 0L
    private var moving = false
    private val aimHistory = ArrayDeque<Double>()
    private var lastAimDeg = 0.0

    fun reset() {
        lastQuad = null
        lastQuadMs = 0L
        lastBalls = emptyList()
        moving = false
        stillSinceMs = 0L
        aimHistory.clear()
        lastAimDeg = 0.0
    }

    fun detect(frame: IntArray, width: Int, height: Int, nowMs: Long): DetectionResult {
        require(frame.size >= width * height) { "frame buffer smaller than width*height" }
        prepare(width, height)

        // 1. Downsample + erase our own overlay drawing (exact and near magenta -> black).
        for (jy in 0 until dh) {
            val sy = min(height - 1, ((jy + 0.5) * height / dh).toInt())
            val srcRow = sy * width
            val dstRow = jy * dw
            for (jx in 0 until dw) {
                val sx = min(width - 1, ((jx + 0.5) * width / dw).toInt())
                val p = frame[srcRow + sx]
                var r = (p ushr 16) and 0xFF
                var g = (p ushr 8) and 0xFF
                var b = p and 0xFF
                if (p == DetectorParams.overlayExact ||
                    (r >= DetectorParams.overlayNearR && g <= DetectorParams.overlayNearG && b >= DetectorParams.overlayNearB)
                ) {
                    r = 0; g = 0; b = 0
                }
                val idx = dstRow + jx
                val mx = max(r, max(g, b))
                val mn = min(r, min(g, b))
                val d = mx - mn
                val overlay = p == DetectorParams.overlayExact ||
                    (r >= DetectorParams.overlayNearR && g <= DetectorParams.overlayNearG && b >= DetectorParams.overlayNearB)
                if (overlay) {
                    r = 0; g = 0; b = 0
                }
                work[idx] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                erased[idx] = if (overlay) 1 else 0
                valA[idx] = mx / 255.0f
                sat[idx] = if (mx == 0) 0.0f else d.toFloat() / mx
                hue[idx] = if (d == 0) 0.0f else hsvHue(r, g, b)
            }
        }

        // 2. Felt mask: HSV cloth windows (green/blue) OR an adaptive RGB match against the
        //    median colour of the central patch, so ANY table theme (orange, gold, purple,
        //    red) counts as felt. Overlay-erased pixels get their own value 2 so rings/strokes
        //    never become ball blobs but keep balls connected.
        val cx0 = (0.30 * dw).toInt()
        val cx1 = (0.70 * dw).toInt()
        val cy0 = (0.35 * dh).toInt()
        val cy1 = (0.65 * dh).toInt()
        val nSample = max(1, ((cx1 - cx0) / 4) * ((cy1 - cy0) / 4))
        val rs = IntArray(nSample)
        val gs = IntArray(nSample)
        val bs = IntArray(nSample)
        var n = 0
        var sy = cy0
        while (sy < cy1) {
            var sx = cx0
            while (sx < cx1) {
                if (n < nSample) {
                    val p = work[sy * dw + sx]
                    rs[n] = (p ushr 16) and 0xFF
                    gs[n] = (p ushr 8) and 0xFF
                    bs[n] = p and 0xFF
                    n++
                }
                sx += 4
            }
            sy += 4
        }
        rs.sort(0, n)
        gs.sort(0, n)
        bs.sort(0, n)
        val refR = rs[n / 2]
        val refG = gs[n / 2]
        val refB = bs[n / 2]
        for (i in 0 until dw * dh) {
            val h = hue[i].toDouble()
            val s = sat[i].toDouble()
            val v = valA[i].toDouble()
            val hsvFelt = ((h in DetectorParams.feltHueLow1..DetectorParams.feltHueHigh1) ||
                (h in DetectorParams.feltHueLow2..DetectorParams.feltHueHigh2)) &&
                s >= DetectorParams.feltSatMin && s <= DetectorParams.feltSatMax &&
                v >= DetectorParams.feltValMin && v <= DetectorParams.feltValMax
            val p = work[i]
            val rgbFelt = abs(((p ushr 16) and 0xFF) - refR) +
                abs(((p ushr 8) and 0xFF) - refG) +
                abs((p and 0xFF) - refB) <= DetectorParams.feltAdaptiveL1
            val felt = hsvFelt || rgbFelt
            mask[i] = if (erased[i] != 0.toByte()) 2 else if (felt) 1 else 0
        }

        // 3. Largest felt connected region -> dominant colour -> refine mask -> extreme points -> quad.
        java.util.Arrays.fill(visited, 0.toByte())
        var bestArea = 0
        var bestSumHue = 0.0
        var bestSumSat = 0.0
        var bestSumVal = 0.0
        for (start in 0 until dw * dh) {
            if (mask[start] != 1.toByte() || visited[start] != 0.toByte()) continue
            visited[start] = 1
            var sp = 0
            stack[sp++] = start
            var area = 0
            var sumHue = 0.0
            var sumSat = 0.0
            var sumVal = 0.0
            while (sp > 0) {
                val idx = stack[--sp]
                area++
                sumHue += hue[idx]
                sumSat += sat[idx]
                sumVal += valA[idx]
                val px = idx % dw
                if (px > 0 && mask[idx - 1] == 1.toByte() && visited[idx - 1] == 0.toByte()) {
                    visited[idx - 1] = 1; stack[sp++] = idx - 1
                }
                if (px < dw - 1 && mask[idx + 1] == 1.toByte() && visited[idx + 1] == 0.toByte()) {
                    visited[idx + 1] = 1; stack[sp++] = idx + 1
                }
                if (idx >= dw && mask[idx - dw] == 1.toByte() && visited[idx - dw] == 0.toByte()) {
                    visited[idx - dw] = 1; stack[sp++] = idx - dw
                }
                if (idx < dw * dh - dw && mask[idx + dw] == 1.toByte() && visited[idx + dw] == 0.toByte()) {
                    visited[idx + dw] = 1; stack[sp++] = idx + dw
                }
            }
            if (area > bestArea) {
                bestArea = area
                bestSumHue = sumHue
                bestSumSat = sumSat
                bestSumVal = sumVal
            }
        }

        var quadFrac: DoubleArray? = null
        if (bestArea >= DetectorParams.feltMinAreaFrac * dw * dh) {
            // Refine: keep only masked pixels near the dominant felt colour so same-hue-range
            // ball colours (e.g. blue balls on green felt) are not swallowed as cloth.
            val refHue = bestSumHue / bestArea
            val refSat = bestSumSat / bestArea
            val refVal = bestSumVal / bestArea
            for (i in 0 until dw * dh) {
                if (mask[i] != 1.toByte()) continue
                val hOk = abs(hue[i].toDouble() - refHue) <= DetectorParams.feltRefHueTol
                val sOk = abs(sat[i].toDouble() - refSat) <= DetectorParams.feltRefSatTol
                val vOk = abs(valA[i].toDouble() - refVal) <= DetectorParams.feltRefValTol
                if (!hOk || !sOk || !vOk) mask[i] = 0
            }

            // Extreme points of every felt region after refinement: TL min x+y, BR max x+y,
            // TR max x-y, BL min x-y. Using all regions keeps corner pockets from splitting
            // the quad even when a ball or pocket eats into the cloth.
            var cTlX = Double.MAX_VALUE; var cTlY = Double.MAX_VALUE
            var cBrX = -Double.MAX_VALUE; var cBrY = -Double.MAX_VALUE
            var cTrX = -Double.MAX_VALUE; var cTrY = Double.MAX_VALUE
            var cBlX = Double.MAX_VALUE; var cBlY = -Double.MAX_VALUE
            for (jy in 0 until dh) {
                for (jx in 0 until dw) {
                    if (mask[jy * dw + jx] != 1.toByte()) continue
                    val s = jx + jy
                    val df = jx - jy
                    if (s < cTlX + cTlY) { cTlX = jx.toDouble(); cTlY = jy.toDouble() }
                    if (s > cBrX + cBrY) { cBrX = jx.toDouble(); cBrY = jy.toDouble() }
                    if (df > cTrX - cTrY) { cTrX = jx.toDouble(); cTrY = jy.toDouble() }
                    if (df < cBlX - cBlY) { cBlX = jx.toDouble(); cBlY = jy.toDouble() }
                }
            }
            quadFrac = DoubleArray(8)
            quadFrac[0] = cTlX / dw; quadFrac[1] = cTlY / dh
            quadFrac[2] = cTrX / dw; quadFrac[3] = cTrY / dh
            quadFrac[4] = cBrX / dw; quadFrac[5] = cBrY / dh
            quadFrac[6] = cBlX / dw; quadFrac[7] = cBlY / dh
            lastQuad = quadFrac
            lastQuadMs = nowMs
        } else if (nowMs - lastQuadMs <= DetectorParams.staleQuadMs) {
            quadFrac = lastQuad // stale safety: keep the last quad for 3 s
        }
        if (quadFrac == null) {
            return DetectionResult(null, emptyList(), null, lastAimDeg, null, moving, nowMs)
        }

        // Quad in work pixels + homography table <-> work.
        val quadPx = DoubleArray(8)
        for (i in 0 until 4) {
            quadPx[i * 2] = quadFrac[i * 2] * dw
            quadPx[i * 2 + 1] = quadFrac[i * 2 + 1] * dh
        }
        val hTableToWork = TableGeometry.homography(TableGeometry.tableCorners, quadPx)
        val hWorkToTable = TableGeometry.invert(hTableToWork)
        val qh = 0.5 * (hypot(quadPx[6] - quadPx[0], quadPx[7] - quadPx[1]) +
            hypot(quadPx[2] - quadPx[4], quadPx[3] - quadPx[5]))
        val expectedR = TableGeometry.BALL_R * (qh / TableGeometry.TABLE_H)

        // 4. Balls: "not felt" inside the quad -> connected components -> circularity + size
        //    gate. Seeds are plain non-felt pixels (mask 0); overlay pixels (mask 2) are grown
        //    into but never seed, so overlay strokes keep balls whole without becoming blobs.
        java.util.Arrays.fill(visited, 0.toByte())
        val balls = ArrayList<DetectedBall>()
        val hueBuf = DoubleArray(4096)
        val satBuf = DoubleArray(4096)
        for (start in 0 until dw * dh) {
            if (mask[start] != 0.toByte() || visited[start] != 0.toByte()) continue
            val px0 = start % dw
            val py0 = start / dw
            if (!TableGeometry.pointInQuad(px0 + 0.5, py0 + 0.5, quadPx)) {
                visited[start] = 1
                continue
            }
            visited[start] = 1
            var sp = 0
            stack[sp++] = start
            var area = 0
            var sumX = 0.0
            var sumY = 0.0
            var perimeter = 0
            var sumSat = 0.0
            var sumVal = 0.0
            while (sp > 0) {
                val idx = stack[--sp]
                if (area < comp.size) comp[area] = idx
                area++
                val px = idx % dw
                val py = idx / dw
                sumX += px + 0.5
                sumY += py + 0.5
                sumSat += sat[idx]
                sumVal += valA[idx]
                // A pixel is boundary when any side faces felt (mask 1), out of bounds, or
                // outside the quad. In-quad mask 0/2 neighbours are component pixels (pushed
                // if new), so overlay strokes crossing a ball keep it in one component.
                var edge = false
                if (px > 0) {
                    val n = idx - 1
                    if (mask[n] == 1.toByte() || !TableGeometry.pointInQuad(px - 1 + 0.5, py + 0.5, quadPx)) {
                        edge = true
                    } else if (visited[n] == 0.toByte()) {
                        visited[n] = 1; stack[sp++] = n
                    }
                } else edge = true
                if (px < dw - 1) {
                    val n = idx + 1
                    if (mask[n] == 1.toByte() || !TableGeometry.pointInQuad(px + 1 + 0.5, py + 0.5, quadPx)) {
                        edge = true
                    } else if (visited[n] == 0.toByte()) {
                        visited[n] = 1; stack[sp++] = n
                    }
                } else edge = true
                if (py > 0) {
                    val n = idx - dw
                    if (mask[n] == 1.toByte() || !TableGeometry.pointInQuad(px + 0.5, py - 1 + 0.5, quadPx)) {
                        edge = true
                    } else if (visited[n] == 0.toByte()) {
                        visited[n] = 1; stack[sp++] = n
                    }
                } else edge = true
                if (py < dh - 1) {
                    val n = idx + dw
                    if (mask[n] == 1.toByte() || !TableGeometry.pointInQuad(px + 0.5, py + 1 + 0.5, quadPx)) {
                        edge = true
                    } else if (visited[n] == 0.toByte()) {
                        visited[n] = 1; stack[sp++] = n
                    }
                } else edge = true
                if (edge) perimeter++
            }
            if (area < 6 || perimeter <= 0) continue
            // Iterated 1 px erosion: accept the first core that is disk-like. Thin
            // structures attached to a ball (cue stick, white guide line) vanish in the
            // early passes while the ball core survives, so a stick touching a ball no
            // longer wrecks its circularity. `erased` is reused as the core mask - its
            // felt-mask job ended two steps ago; `member` holds the previous core.
            for (k in 0 until area) member[comp[k]] = 1
            var cx = 0.0
            var cy = 0.0
            var rWork = 0.0
            var accepted = false
            var pass = 0
            while (!accepted && pass < 5) {
                for (k in 0 until area) erased[comp[k]] = 0
                var coreArea = 0
                var coreX = 0.0
                var coreY = 0.0
                for (k in 0 until area) {
                    val idx = comp[k]
                    val px = idx % dw
                    val py = idx / dw
                    val inL = px > 0 && member[idx - 1] == 1.toByte()
                    val inR = px < dw - 1 && member[idx + 1] == 1.toByte()
                    val inU = py > 0 && member[idx - dw] == 1.toByte()
                    val inD = py < dh - 1 && member[idx + dw] == 1.toByte()
                    if (inL && inR && inU && inD) {
                        erased[idx] = 1
                        coreArea++
                        coreX += px + 0.5
                        coreY += py + 0.5
                    }
                }
                if (coreArea >= 4) {
                    var corePerim = 0
                    for (k in 0 until area) {
                        val idx = comp[k]
                        if (erased[idx] != 1.toByte()) continue
                        val px = idx % dw
                        val py = idx / dw
                        var edge = false
                        if (px == 0 || erased[idx - 1] != 1.toByte()) edge = true
                        if (px == dw - 1 || erased[idx + 1] != 1.toByte()) edge = true
                        if (py == 0 || erased[idx - dw] != 1.toByte()) edge = true
                        if (py == dh - 1 || erased[idx + dw] != 1.toByte()) edge = true
                        if (edge) corePerim++
                    }
                    if (corePerim > 0) {
                        val circ = 4.0 * PI * coreArea / (corePerim.toDouble() * corePerim)
                        if (circ >= DetectorParams.minCircularity) {
                            cx = coreX / coreArea
                            cy = coreY / coreArea
                            rWork = sqrt(coreArea / PI)
                            accepted = true
                        }
                    }
                }
                for (k in 0 until area) member[comp[k]] = erased[comp[k]]
                pass++
            }
            for (k in 0 until area) {
                member[comp[k]] = 0
                erased[comp[k]] = 0
            }
            if (!accepted) continue
            if (rWork < DetectorParams.ballScaleMin * expectedR || rWork > DetectorParams.ballScaleMax * expectedR) continue

            // Median hue inside the 0.6r disc; stripe check on the 0.7r..0.95r ring.
            var nh = 0
            var nr = 0
            var rs = 0.0
            for (k in 0 until area) {
                val idx = comp[k]
                val px = idx % dw
                val py = idx / dw
                val d = hypot(px + 0.5 - cx, py + 0.5 - cy)
                if (d <= 0.6 * rWork && nh < hueBuf.size) hueBuf[nh++] = hue[idx].toDouble()
                if (d in 0.7 * rWork..0.95 * rWork) {
                    if (nr < satBuf.size) {
                        satBuf[nr] = sat[idx].toDouble()
                        nr++
                    }
                    rs += sat[idx]
                }
            }
            val medHue = if (nh > 0) medianSorted(hueBuf, nh) else 0.0
            val ringMeanSat = if (nr > 0) rs / nr else 1.0
            val meanSat = sumSat / area
            val meanVal = sumVal / area
            val striped = ringMeanSat < DetectorParams.stripeRingSatMax && meanSat > DetectorParams.stripeBodySatMin

            // Centroid is in work-pixel coords (0..dw, 0..dh) — exactly what hWorkToTable expects.
            val t = TableGeometry.apply(hWorkToTable, cx, cy)
            // Reject pocket-shaped blobs sitting on a computed pocket centre.
            val nearPocket = TableGeometry.pockets.any {
                hypot(t.x - it.x, t.y - it.y) <= DetectorParams.pocketRejectionR * TableGeometry.POCKET_R
            }
            if (nearPocket) continue
            balls.add(
                DetectedBall(
                    x = t.x,
                    y = t.y,
                    radius = rWork / (qh / TableGeometry.TABLE_H),
                    label = "?",
                    isCue = false,
                    striped = striped,
                    hueDeg = medHue,
                    meanSat = meanSat,
                    meanVal = meanVal
                )
            )
        }
        if (balls.isEmpty()) {
            // Still read the power slider: the assistant should be prediction-ready even
            // before the first ball is recognised (e.g. ball-in-hand / menus over the felt).
            return DetectionResult(
                quadFrac, emptyList(), null,
                estimateAim(null, hTableToWork, hWorkToTable),
                readPowerBar(quadPx), updateMoving(emptyList(), nowMs), nowMs
            )
        }

        // 5. Cue ball = lowest mean saturation; within tie tolerance the brighter ball wins.
        var best = 0
        for (i in balls.indices) {
            val a = balls[i]
            val b = balls[best]
            if (a.meanSat < b.meanSat - DetectorParams.cueSatTie) best = i
            else if (abs(a.meanSat - b.meanSat) <= DetectorParams.cueSatTie && a.meanVal > b.meanVal) best = i
        }
        val labelled = balls.mapIndexed { i, b ->
            if (i == best) b.copy(label = "cue", isCue = true)
            else b.copy(label = classifyLabel(b.hueDeg, b.striped, b.meanVal, b.meanSat))
        }
        val cue = labelled[best]

        // 6. Aim from the cue ball (stick or white guide line).
        val aimDeg = estimateAim(cue, hTableToWork, hWorkToTable)

        // 7. Power bar on a table edge (right first, then left).
        val power = readPowerBar(quadPx)

        // 8. Movement gate: no predictions while balls move; resume 0.5 s after stillness.
        val still = updateMoving(labelled.map { Pt(it.x, it.y) }, nowMs)
        return DetectionResult(quadFrac, labelled, cue, aimDeg, power, still, nowMs)
    }

    private fun medianSorted(buf: DoubleArray, n: Int): Double {
        val arr = buf.copyOf(n)
        arr.sort()
        return if (n % 2 == 1) arr[n / 2] else 0.5 * (arr[n / 2 - 1] + arr[n / 2])
    }

    private fun hsvHue(r: Int, g: Int, b: Int): Float {
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = (mx - mn).toFloat()
        if (d == 0f) return 0f
        val h = when (mx) {
            r -> 60.0f * (((g - b).toFloat() / d) % 6.0f)
            g -> 60.0f * (((b - r).toFloat() / d) + 2.0f)
            else -> 60.0f * (((r - g).toFloat() / d) + 4.0f)
        }
        return if (h < 0) h + 360.0f else h
    }

    /** Solids 1-8 by hue; stripes 9-15 = same colour with a white ring; "?" when unsure. */
    private fun classifyLabel(hue: Double, striped: Boolean, value: Double, sat: Double): String {
        if (value < 0.22) return if (striped) "?" else "8"
        if (sat < 0.18 && value > 0.55) return "white"
        val base = when {
            hue < 20.0 || hue >= 340.0 -> if (value < 0.5) 7 else 3
            hue < 35.0 -> 5
            hue < 70.0 -> 1
            hue < 165.0 -> 6
            hue < 260.0 -> 2
            else -> 4
        }
        return if (striped) (base + 8).toString() else base.toString()
    }

    /**
     * Longest thin bright straight segment touching the cue ball: rays every [aimStepDeg]
     * degrees, each marched outward counting the longest run of bright low-saturation pixels.
     * The winning ray direction is reported in table space and smoothed over recent frames.
     */
    private fun estimateAim(cue: DetectedBall?, hTableToWork: DoubleArray, hWorkToTable: DoubleArray): Double {
        if (cue == null) return lastAimDeg
        // Work-px scale from the homography: distance between (0,0) and (100,0) in table space.
        val o = TableGeometry.apply(hTableToWork, 0.0, 0.0)
        val u = TableGeometry.apply(hTableToWork, 100.0, 0.0)
        val pxPerUnit = hypot(u.x - o.x, u.y - o.y) / 100.0
        if (pxPerUnit <= 1e-9) return lastAimDeg
        val c0 = TableGeometry.apply(hTableToWork, cue.x, cue.y)
        var bestRun = 0
        var bestRad = Double.NaN
        val maxDist = DetectorParams.aimMaxDist * pxPerUnit
        var deg = 0
        while (deg < 360) {
            val rad = Math.toRadians(deg.toDouble())
            val dx = cos(rad)
            val dy = sin(rad)
            var run = 0
            var best = 0
            var dist = TableGeometry.BALL_R * pxPerUnit
            while (dist <= maxDist) {
                val wx = (c0.x + dx * dist).toInt()
                val wy = (c0.y + dy * dist).toInt()
                if (wx !in 0 until dw || wy !in 0 until dh) break
                val i = wy * dw + wx
                if (valA[i] >= DetectorParams.aimBrightVal && sat[i] <= DetectorParams.aimThinSat) {
                    run++
                    if (run > best) best = run
                } else run = 0
                dist += 2.0
            }
            if (best > bestRun) {
                bestRun = best
                bestRad = rad
            }
            deg += DetectorParams.aimStepDeg
        }
        if (bestRun >= DetectorParams.aimMinRun && !bestRad.isNaN()) {
            val p0 = TableGeometry.apply(hWorkToTable, c0.x, c0.y)
            val p1 = TableGeometry.apply(
                hWorkToTable,
                c0.x + cos(bestRad) * 100.0,
                c0.y + sin(bestRad) * 100.0
            )
            val tRad = atan2(p1.y - p0.y, p1.x - p0.x)
            aimHistory.addLast(tRad)
            while (aimHistory.size > 5) aimHistory.removeFirst()
        } else if (aimHistory.isEmpty()) {
            // No stick/line seen yet: default to aiming at the table centre.
            aimHistory.addLast(atan2(500.0 - cue.y, 1000.0 - cue.x))
        }
        var sx = 0.0
        var sy = 0.0
        for (a in aimHistory) {
            sx += cos(a)
            sy += sin(a)
        }
        lastAimDeg = ((Math.toDegrees(atan2(sy, sx)) % 360.0) + 360.0) % 360.0
        return lastAimDeg
    }

    /**
     * Reads the vertical power bar just outside the table's right (then left) edge.
     * Fill fraction = filled rows / bar rows. Null when no bar-like column is found.
     */
    private fun readPowerBar(quadPx: DoubleArray): Double? {
        val qw = 0.5 * (hypot(quadPx[2] - quadPx[0], quadPx[3] - quadPx[1]) +
            hypot(quadPx[6] - quadPx[4], quadPx[7] - quadPx[5]))
        val band = max(4, (0.02 * qw).toInt())
        val yTop = (0.5 * (quadPx[1] + quadPx[3])).toInt()
        val yBot = (0.5 * (quadPx[5] + quadPx[7])).toInt()
        val rightX = (0.5 * (quadPx[2] + quadPx[4])).toInt()
        val leftX = (0.5 * (quadPx[0] + quadPx[6])).toInt()
        var best: Double? = null
        var bestSpan = 0
        for (side in listOf(rightX + band / 2, leftX - band / 2)) {
            var filledRows = 0
            var totalRows = 0
            var span = 0
            var run = 0
            for (y in yTop..yBot) {
                if (y !in 0 until dh) continue
                var any = false
                var filled = false
                val x0 = side - band / 2
                val x1 = side + band / 2
                for (x in x0 until x1) {
                    if (x !in 0 until dw) continue
                    val i = y * dw + x
                    if (mask[i] == 1.toByte()) continue // felt pixel: not part of the bar
                    any = true
                    if (valA[i] >= DetectorParams.barFilledVal || sat[i] >= DetectorParams.barFilledSat) filled = true
                }
                if (any) {
                    totalRows++
                    run++
                    if (run > span) span = run
                    if (filled) filledRows++
                } else run = 0
            }
            if (span >= DetectorParams.barMinSpanFrac * (yBot - yTop) && totalRows > 0 && filledRows >= 3) {
                val frac = (filledRows.toDouble() / totalRows).coerceIn(0.0, 1.0)
                if (span > bestSpan) {
                    bestSpan = span
                    best = frac
                }
            }
        }
        if (best != null) return best

        // 8 Ball Pool also draws a vertical power slider OUTSIDE the table near the screen
        // edge (the stroke the player drags for strength): find the tallest bright vertical
        // run and return its filled fraction (bright/coloured rows over track rows).
        val span = (yBot - yTop).coerceAtLeast(1)
        for (fx in doubleArrayOf(0.055, 0.945)) {
            val cx = (fx * dw).toInt()
            val eBand = max(6, (0.05 * dw).toInt())
            val y0 = max(0, yTop - (0.1 * span).toInt())
            val y1 = min(dh - 1, yBot + (0.1 * span).toInt())
            var run = 0
            var runStart = -1
            var bestRun = 0
            var bestStart = -1
            for (y in y0..y1) {
                var bright = false
                for (x in (cx - eBand / 2) until (cx + eBand / 2)) {
                    if (x !in 0 until dw) continue
                    if (valA[y * dw + x] >= DetectorParams.barEdgeVal) {
                        bright = true
                        break
                    }
                }
                if (bright) {
                    if (run == 0) runStart = y
                    run++
                    if (run > bestRun) {
                        bestRun = run
                        bestStart = runStart
                    }
                } else run = 0
            }
            if (bestRun >= DetectorParams.barEdgeMinFrac * (y1 - y0)) {
                var filled = 0
                for (y in bestStart until bestStart + bestRun) {
                    for (x in (cx - eBand / 2) until (cx + eBand / 2)) {
                        if (x !in 0 until dw) continue
                        val i = y * dw + x
                        if (valA[i] >= DetectorParams.barEdgeFilledVal || sat[i] >= DetectorParams.barEdgeFilledSat) {
                            filled++
                            break
                        }
                    }
                }
                val frac = (filled.toDouble() / bestRun).coerceIn(0.05, 1.0)
                if (bestRun > bestSpan) {
                    bestSpan = bestRun
                    best = frac
                }
            }
        }
        return best
    }

    /** True while any ball moved since the last frame; false 0.5 s after everything is still. */
    private fun updateMoving(current: List<Pt>, nowMs: Long): Boolean {
        var moved = false
        if (lastBalls.isNotEmpty()) {
            for (p in current) {
                var near = false
                for (q in lastBalls) {
                    if (hypot(p.x - q.x, p.y - q.y) <= DetectorParams.movingDist) {
                        near = true
                        break
                    }
                }
                if (!near) {
                    moved = true
                    break
                }
            }
        }
        if (moved) {
            moving = true
            stillSinceMs = nowMs
        } else if (moving) {
            if (stillSinceMs == 0L) stillSinceMs = nowMs
            if (nowMs - stillSinceMs >= DetectorParams.stillMs) moving = false
        }
        lastBalls = current
        return moving
    }

    private fun prepare(width: Int, height: Int) {
        dw = if (width > DetectorParams.targetWidth) DetectorParams.targetWidth else width
        val scale = width.toDouble() / dw
        dh = max(1, Math.round(height / scale).toInt())
        val size = dw * dh
        if (work.size != size) {
            work = IntArray(size)
            mask = ByteArray(size)
            erased = ByteArray(size)
            visited = ByteArray(size)
            member = ByteArray(size)
            stack = IntArray(size)
            comp = IntArray(size)
            hue = FloatArray(size)
            sat = FloatArray(size)
            valA = FloatArray(size)
        }
    }
}
