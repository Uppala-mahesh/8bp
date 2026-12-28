package com.uppala.eightbp.prediction

import com.uppala.eightbp.detection.DetectedBall
import com.uppala.eightbp.geometry.Pt
import com.uppala.eightbp.geometry.TableGeometry
import com.uppala.eightbp.physics.Ball
import com.uppala.eightbp.physics.Event
import com.uppala.eightbp.physics.Params
import com.uppala.eightbp.physics.Physics
import com.uppala.eightbp.physics.Shot
import com.uppala.eightbp.physics.SimResult
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

data class ObjectPath(val ballId: Int, val points: List<Pt>)

data class FinalMarker(val id: Int, val x: Double, val y: Double, val alive: Boolean, val isCue: Boolean)

data class ChainContact(val order: Int, val a: Int, val b: Int, val x: Double, val y: Double)

/**
 * Unit direction for one power-sweep tick; overlay picks a length that grows with power.
 * [pots] is true when the simulated shot pockets at least one object ball at this power.
 */
data class SweepLine(val power: Double, val dirX: Double, val dirY: Double, val pots: Boolean = false)

data class Prediction(
    val cueId: Int,
    val ghost: Pt?,
    val ghostIsBall: Boolean,
    val cuePath: List<Pt>,
    val objectPaths: List<ObjectPath>,
    val finalBalls: List<FinalMarker>,
    val chainContacts: List<ChainContact>,
    val bouncePoints: List<Pt>,
    val sweepOrigin: Pt,
    val sweep: List<SweepLine>,
    val power: Double,
    val powerExact: Boolean,
    val potLabel: String,
    val totalDistanceL: Double,
    val aimAngleDeg: Double
)

/** Turns detected balls + aim/power into an immutable prediction snapshot for the overlay. */
object Predictor {
    val SWEEP_POWERS: List<Double> = (1..10).map { it / 10.0 }

    fun predict(
        balls: List<DetectedBall>,
        cueIndex: Int,
        aimAngleDeg: Double,
        power: Double,
        params: Params = Params.DEFAULT,
        sideSpin: Double = 0.0,
        topSpin: Double = 0.0,
        sweep: List<SweepLine> = emptyList(),
        powerExact: Boolean = true
    ): Prediction? {
        if (cueIndex !in balls.indices) return null
        val ids = IntArray(balls.size)
        var nextId = 1
        for (i in balls.indices) {
            ids[i] = if (i == cueIndex) 0 else nextId++
        }
        val physBalls = balls.mapIndexed { i, b ->
            Ball(ids[i], b.x, b.y, 0.0, 0.0, TableGeometry.BALL_R, true)
        }
        val aimRad = Math.toRadians(aimAngleDeg)
        val dirX = cos(aimRad)
        val dirY = sin(aimRad)
        val clampedPower = power.coerceIn(0.0, 1.0)
        val sim = Physics.simulate(
            physBalls,
            Shot(dirX, dirY, clampedPower, sideSpin.coerceIn(-1.0, 1.0), topSpin.coerceIn(-1.0, 1.0)),
            params,
            cueId = 0
        )
        return buildPrediction(sim, ids, balls, clampedPower, aimAngleDeg, sweep, powerExact)
    }

    private fun buildPrediction(
        sim: SimResult,
        ids: IntArray,
        balls: List<DetectedBall>,
        power: Double,
        aimAngleDeg: Double,
        sweep: List<SweepLine>,
        powerExact: Boolean
    ): Prediction? {
        val cueTraj = sim.paths.firstOrNull { it.ballId == 0 } ?: return null
        val firstCueEvent = sim.events.firstOrNull { it.a == 0 || it.b == 0 }
        val ghost: Pt? = if (firstCueEvent != null) {
            cueTraj.points.getOrNull(1) ?: cueTraj.points.firstOrNull()
        } else {
            null
        }
        val ghostIsBall = firstCueEvent?.kind == Event.Kind.BALL
        val cuePath = cueTraj.points.toList()

        val objectPaths = ArrayList<ObjectPath>()
        for (id in ids) {
            if (id == 0) continue
            val traj = sim.paths.firstOrNull { it.ballId == id } ?: continue
            val pts = traj.points
            if (pts.size < 2) continue
            val moved = pts.any { hypot(it.x - pts[0].x, it.y - pts[0].y) > 1e-6 }
            if (moved) objectPaths.add(ObjectPath(id, pts.toList()))
        }

        val finalBalls = sim.finalBalls.map {
            FinalMarker(it.id, it.x, it.y, it.alive, it.id == 0)
        }
        val chain = ArrayList<ChainContact>()
        val bounces = ArrayList<Pt>()
        for (ev in sim.events) {
            when (ev.kind) {
                Event.Kind.BALL -> chain.add(ChainContact(chain.size + 1, ev.a, ev.b, ev.x, ev.y))
                Event.Kind.CUSHION -> bounces.add(Pt(ev.x, ev.y))
                else -> {}
            }
        }
        val origin = ghost ?: cuePath.firstOrNull() ?: return null

        // Total cue-path travel in table lengths (1.0 L = 1000 table units).
        var dist = 0.0
        for (i in 1 until cuePath.size) {
            dist += hypot(cuePath[i].x - cuePath[i - 1].x, cuePath[i].y - cuePath[i - 1].y)
        }
        // First non-cue ball that ends up pocketed decides the "pot=" label.
        var potLabel = "none"
        for (fb in finalBalls) {
            if (fb.alive || fb.isCue) continue
            val idx = ids.indexOf(fb.id)
            if (idx >= 0) {
                potLabel = balls[idx].label
                break
            }
        }
        return Prediction(
            cueId = 0,
            ghost = ghost,
            ghostIsBall = ghostIsBall,
            cuePath = cuePath,
            objectPaths = objectPaths,
            finalBalls = finalBalls,
            chainContacts = chain,
            bouncePoints = bounces,
            sweepOrigin = origin,
            sweep = sweep,
            power = power,
            powerExact = powerExact,
            potLabel = potLabel,
            totalDistanceL = dist / TableGeometry.TABLE_H,
            aimAngleDeg = aimAngleDeg
        )
    }

    /**
     * Computes the ten power-sweep directions (0.1..1.0). For each power the cue ball is
     * simulated and the direction of the first object ball it contacts is returned; if the cue
     * hits no object ball at that power, the aim direction is used.
     */
    fun powerSweep(
        balls: List<DetectedBall>,
        cueIndex: Int,
        aimAngleDeg: Double,
        params: Params = Params.DEFAULT,
        sideSpin: Double = 0.0,
        topSpin: Double = 0.0
    ): List<SweepLine> {
        if (cueIndex !in balls.indices) return emptyList()
        val ids = IntArray(balls.size)
        var nextId = 1
        for (i in balls.indices) ids[i] = if (i == cueIndex) 0 else nextId++
        val physBalls = balls.mapIndexed { i, b ->
            Ball(ids[i], b.x, b.y, 0.0, 0.0, TableGeometry.BALL_R, true)
        }
        val aimRad = Math.toRadians(aimAngleDeg)
        val aimDirX = cos(aimRad)
        val aimDirY = sin(aimRad)
        val out = ArrayList<SweepLine>(SWEEP_POWERS.size)
        for (power in SWEEP_POWERS) {
            val sim = Physics.simulate(
                physBalls,
                Shot(aimDirX, aimDirY, power, sideSpin.coerceIn(-1.0, 1.0), topSpin.coerceIn(-1.0, 1.0)),
                params,
                cueId = 0
            )
            val firstHit = sim.events.firstOrNull { it.kind == Event.Kind.BALL && (it.a == 0 || it.b == 0) }
            var dirX = aimDirX
            var dirY = aimDirY
            if (firstHit != null) {
                val objId = if (firstHit.a == 0) firstHit.b else firstHit.a
                val objPath = sim.paths.firstOrNull { it.ballId == objId }?.points
                if (objPath != null && objPath.size >= 2) {
                    val dx = objPath[1].x - objPath[0].x
                    val dy = objPath[1].y - objPath[0].y
                    val len = hypot(dx, dy)
                    if (len > 1e-6) {
                        dirX = dx / len
                        dirY = dy / len
                    }
                }
            }
            val pots = sim.finalBalls.any { !it.alive && it.id != 0 }
            out.add(SweepLine(power, dirX, dirY, pots))
        }
        return out
    }
}
