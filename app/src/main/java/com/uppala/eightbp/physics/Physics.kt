package com.uppala.eightbp.physics

import com.uppala.eightbp.geometry.Pt
import com.uppala.eightbp.geometry.TableGeometry
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class Ball(
    val id: Int,
    val x: Double,
    val y: Double,
    val vx: Double,
    val vy: Double,
    val r: Double,
    val alive: Boolean
)

data class Shot(
    val dirX: Double,
    val dirY: Double,
    val power: Double, // 0..1
    val sideSpin: Double = 0.0, // -1..1
    val topSpin: Double = 0.0 // -1..1
)

/**
 * Every physical constant and safety limit lives here with a default, so the solver never
 * hardcodes a number and tuning means editing one place. Units: table space is 2000 x 1000
 * (TableGeometry), speeds in table units/second, decelerations in table units/s^2.
 */
data class Params(
    /** Peak cue speed at power 1.0 (table units/s). Raising = faster, longer shots. */
    val maxSpeed: Double = 9000.0,
    /** Sliding deceleration while the cue ball has no natural roll yet (table units/s^2). */
    val slideDecel: Double = 6000.0,
    /** Deceleration after natural roll is acquired (table units/s^2). Lower = balls run farther. */
    val rollDecel: Double = 4200.0,
    /** Ball-ball restitution (0..1): share of closing speed returned along the contact normal. */
    val ballRestitution: Double = 0.95,
    /** Ball-ball Coulomb friction (0..1): tangential impulse = this x normal impulse (throw effect). */
    val ballFriction: Double = 0.06,
    /** Cushion restitution (0..1): share of normal speed returned at a cushion bounce. Lower = dead cushions. 0.80 matches reference pool engines. */
    val cushionRestitution: Double = 0.80,
    /** Cushion friction (0..1): share of tangential speed lost at a cushion bounce. */
    val cushionFriction: Double = 0.12,
    /**
     * Pocket mouth half-width (table units): a rail crossing within this distance of a pocket
     * centre is swallowed by the mouth (POCKET capture) instead of bouncing off a full-length
     * cushion, so there is no invisible wall across the pocket jaws. Reference engines use
     * ~130 mm corner / ~128 mm side mouths on a 2540 mm table -> ~50 units on our 2000-unit
     * table; 60 keeps the capture circle (POCKET_R) comfortably inside the mouth.
     */
    val pocketMouthR: Double = 60.0,
    /** Spin multiplier: scales shot spin at first ball contact and decays a ball's side spin per cushion hit. */
    val spinDecay: Double = 0.85,
    /** Cushion spin kick: tangential dV = spin x cushionSpin x impact speed. Raising = more english off rails. */
    val cushionSpin: Double = 0.30,
    /** Speed (table units/s) below which a ball counts as at rest. */
    val stopSpeed: Double = 8.0,
    // Extra tunables kept in Params so nothing is hardcoded in the solver.
    /**
     * Natural-roll ratio: sliding converts to rolling at slideToRollRatio x launch speed.
     * 5/7 is the exact value implied by the classic slip model (slip decays 7/2 times faster
     * than velocity, so rolling begins at v = (1 - 1/3.5) v0 = 5/7 v0).
     */
    val slideToRollRatio: Double = 5.0 / 7.0,
    /** Follow/draw and side-spin impulse strength applied at the cue ball's first ball contact. */
    val spinStrength: Double = 0.20,
    /** Simulation horizon in seconds; balls still moving when it expires are frozen where they are. */
    val maxSimTime: Double = 20.0,
    /** Maximum contact events per shot before the solver gives up (safety against infinite loops). */
    val maxEvents: Int = 200
) {
    companion object {
        val DEFAULT = Params()
    }
}

data class Event(
    val t: Double,
    val kind: Kind,
    val a: Int,
    val b: Int,
    val x: Double,
    val y: Double
) {
    enum class Kind { BALL, CUSHION, POCKET }
}

data class Trajectory(val ballId: Int, val points: List<Pt>)

data class SimResult(
    val finalBalls: List<Ball>,
    val events: List<Event>,
    val paths: List<Trajectory>
)

/**
 * Event-driven billiard simulator. Between events each ball moves along a fixed direction with
 * constant deceleration (sliding first, then rolling once natural roll is acquired). The next
 * contact time is solved analytically/with polynomial root isolation, we jump straight there,
 * resolve the contact, and repeat until all balls are at rest.
 */
object Physics {

    private class Body(
        val id: Int,
        var x: Double,
        var y: Double,
        val r: Double,
        var alive: Boolean
    ) {
        var speed: Double = 0.0
        var dirX: Double = 1.0
        var dirY: Double = 0.0
        var decel: Double = 0.0
        var sliding: Boolean = false
        var slideEndT: Double = 0.0
        var stopT: Double = 0.0
        var phaseEndT: Double = 0.0

        /** Side spin (-1..1-ish): kicks the rebound tangentially at cushions, decays by spinDecay per hit. */
        var spin: Double = 0.0
        val path = ArrayList<Pt>()

        val vx: Double get() = dirX * speed
        val vy: Double get() = dirY * speed
    }

    private class Candidate(
        val t: Double,
        val kind: Event.Kind,
        val a: Int,
        val b: Int,
        val wallVertical: Boolean = false,
        val wallValue: Double = 0.0,
        val pocketIndex: Int = -1
    )

    /**
     * Simulates a shot. Ball with id == cueId is launched at maxSpeed * power along shot.dir;
     * all other balls start at rest. Returns final balls, contact events and per-ball paths.
     */
    fun simulate(
        balls: List<Ball>,
        shot: Shot,
        params: Params = Params.DEFAULT,
        cueId: Int = 0
    ): SimResult {
        val dirLen = hypot(shot.dirX, shot.dirY)
        val dirX = if (dirLen > 1e-12) shot.dirX / dirLen else 1.0
        val dirY = if (dirLen > 1e-12) shot.dirY / dirLen else 0.0
        val power = shot.power.coerceIn(0.0, 1.0)

        val bodies = balls.map { b ->
            val r = b.r
            Body(
                id = b.id,
                x = b.x.coerceIn(r, TableGeometry.TABLE_W - r),
                y = b.y.coerceIn(r, TableGeometry.TABLE_H - r),
                r = r,
                alive = b.alive
            ).also { it.path.add(Pt(it.x, it.y)) }
        }
        val cue = bodies.firstOrNull { it.id == cueId && it.alive }
        if (cue != null) {
            // The cue ball starts with the shot's side spin; object balls start spin-free.
            launch(cue, params.maxSpeed * power, dirX, dirY, 0.0, params, shot.sideSpin)
        }

        val events = ArrayList<Event>()
        val maxSteps = params.maxEvents * 4
        var now = 0.0
        var steps = 0
        var cueFirstBallHit = false

        while (now < params.maxSimTime - 1e-12 && steps < maxSteps) {
            // Stop balls that have fallen below the stop threshold.
            var anyMoving = false
            for (b in bodies) {
                if (!b.alive) continue
                if (b.speed > 0.0 && b.speed <= params.stopSpeed) stopBody(b, now)
                if (b.speed > 0.0) anyMoving = true
            }
            if (!anyMoving) break

            // Time until the next phase change (slide->roll or stop).
            var tPhase = params.maxSimTime - now
            for (b in bodies) {
                if (!b.alive || b.speed <= 0.0) continue
                val rem = b.phaseEndT - now
                if (rem <= 1e-9) {
                    updatePhase(b, now, params)
                } else if (rem < tPhase) {
                    tPhase = rem
                }
            }
            if (tPhase <= 1e-9) {
                steps++
                continue
            }

            // Solve for the earliest contact within the current constant-deceleration phase.
            var best: Candidate? = null
            for (b in bodies) {
                if (!b.alive || b.speed <= 0.0) continue
                val c = singleBallContact(b, now, tPhase, params)
                if (c != null && (best == null || c.t < best.t)) best = c
            }
            for (i in bodies.indices) {
                val a = bodies[i]
                if (!a.alive) continue
                for (j in i + 1 until bodies.size) {
                    val b = bodies[j]
                    if (!b.alive) continue
                    if (a.speed <= 0.0 && b.speed <= 0.0) continue
                    val t = ballBallTime(a, b, tPhase, params)
                    if (t != null && (best == null || t < best.t)) {
                        best = Candidate(t, Event.Kind.BALL, a.id, b.id)
                    }
                }
            }

            if (best != null && best.t <= tPhase + 1e-9) {
                val dt = best.t.coerceAtLeast(0.0)
                advanceAll(bodies, dt, now, params)
                now += dt
                // Resolve the contact.
                when (best.kind) {
                    Event.Kind.POCKET -> resolvePocket(bodies, best, now, params, events)
                    Event.Kind.CUSHION -> resolveCushion(bodies, best, now, params, events)
                    Event.Kind.BALL -> {
                        val applied = resolveBallBall(
                            bodies, best, now, params, events, shot, dirX, dirY,
                            cueId, cueFirstBallHit
                        )
                        if (applied && (best.a == cueId || best.b == cueId)) cueFirstBallHit = true
                    }
                }
                steps++
                if (events.size >= params.maxEvents) break
            } else {
                advanceAll(bodies, tPhase, now, params)
                now += tPhase
                for (b in bodies) {
                    if (b.alive && b.speed > 0.0 && now >= b.phaseEndT - 1e-9) {
                        updatePhase(b, now, params)
                    }
                }
                steps++
            }
        }

        // Final paths and balls.
        val paths = ArrayList<Trajectory>(bodies.size)
        val finalBalls = ArrayList<Ball>(bodies.size)
        for (b in bodies) {
            appendPath(b, b.x, b.y)
            paths.add(Trajectory(b.id, b.path.toList()))
            finalBalls.add(
                Ball(
                    id = b.id,
                    x = b.x,
                    y = b.y,
                    vx = if (b.alive) b.vx else 0.0,
                    vy = if (b.alive) b.vy else 0.0,
                    r = b.r,
                    alive = b.alive
                )
            )
        }
        return SimResult(finalBalls, events, paths)
    }

    // ---------------------------------------------------------------------------------------
    // Motion primitives

    /**
     * Sets up a fresh sliding phase for [speed] along (dirX,dirY), with phase end times.
     * [spin] is the ball's side spin carried into the next phase (0 = no english).
     */
    private fun launch(
        b: Body,
        speed: Double,
        dirX: Double,
        dirY: Double,
        now: Double,
        params: Params,
        spin: Double = 0.0
    ) {
        val len = hypot(dirX, dirY)
        if (len < 1e-12 || speed <= params.stopSpeed) {
            stopBody(b, now)
            return
        }
        b.dirX = dirX / len
        b.dirY = dirY / len
        b.speed = speed
        b.spin = spin
        b.sliding = true
        b.decel = max(params.slideDecel, 1e-9)
        val vRoll = speed * params.slideToRollRatio
        if (vRoll > params.stopSpeed) {
            b.slideEndT = now + (speed - vRoll) / b.decel
            b.stopT = b.slideEndT + (vRoll - params.stopSpeed) / max(params.rollDecel, 1e-9)
            b.phaseEndT = b.slideEndT
        } else {
            b.slideEndT = now + (speed - params.stopSpeed) / b.decel
            b.stopT = b.slideEndT
            b.phaseEndT = b.slideEndT
        }
    }

    private fun stopBody(b: Body, now: Double) {
        b.speed = 0.0
        b.decel = 0.0
        b.sliding = false
        b.phaseEndT = now
    }

    /** Transitions slide->roll or stops the ball when its phase boundary is reached. */
    private fun updatePhase(b: Body, now: Double, params: Params) {
        if (b.speed <= 0.0) return
        if (b.sliding && b.stopT > b.slideEndT + 1e-9 && b.speed > params.stopSpeed) {
            b.sliding = false
            b.decel = max(params.rollDecel, 1e-9)
            b.stopT = now + (b.speed - params.stopSpeed) / b.decel
            b.phaseEndT = b.stopT
        } else {
            stopBody(b, now)
        }
    }

    /** Advances every moving ball by dt <= its current phase remaining time. */
    private fun advanceAll(bodies: List<Body>, dt: Double, now: Double, params: Params) {
        if (dt <= 0.0) return
        for (b in bodies) {
            if (!b.alive || b.speed <= 0.0) continue
            val phaseRemaining = max(0.0, b.phaseEndT - now)
            val step = min(dt, phaseRemaining)
            val dist = b.speed * step - 0.5 * b.decel * step * step
            b.x += b.dirX * dist
            b.y += b.dirY * dist
            b.speed = max(0.0, b.speed - b.decel * step)
            if (step >= phaseRemaining - 1e-9) {
                if (b.sliding && b.stopT > b.slideEndT + 1e-9 && b.speed > params.stopSpeed) {
                    b.sliding = false
                    b.decel = max(params.rollDecel, 1e-9)
                    b.stopT = (now + step) + (b.speed - params.stopSpeed) / b.decel
                    b.phaseEndT = b.stopT
                } else {
                    stopBody(b, now + step)
                }
            } else if (b.speed <= params.stopSpeed) {
                stopBody(b, now + step)
            }
        }
    }

    /**
     * Solves v0*t - 0.5*a*t^2 = s for the smallest positive t (0 if s<=0 or unreachable).
     */
    private fun timeForDistance(s: Double, v0: Double, a: Double): Double? {
        if (s <= 1e-9) return 0.0
        if (v0 <= 0.0) return null
        if (a <= 1e-9) return s / v0
        val disc = v0 * v0 - 2.0 * a * s
        if (disc < -1e-6) return null
        val root = sqrt(max(0.0, disc))
        return if (v0 + root > 1e-12) 2.0 * s / (v0 + root) else null
    }

    // ---------------------------------------------------------------------------------------
    // Contact time solvers

    /** Earliest of pocket capture and cushion hit for one ball within tLimit. */
    private fun singleBallContact(b: Body, now: Double, tLimit: Double, params: Params): Candidate? {
        val v0 = b.speed
        val a = b.decel
        val sMax = v0 * tLimit - 0.5 * a * tLimit * tLimit
        if (sMax <= 0.0) return null
        var best: Candidate? = null

        // Pocket capture: circle intersection |p0 + u*s - P|^2 = POCKET_R^2.
        for (pi in TableGeometry.pockets.indices) {
            val p = TableGeometry.pockets[pi]
            val ox = b.x - p.x
            val oy = b.y - p.y
            val c = ox * ox + oy * oy - TableGeometry.POCKET_R * TableGeometry.POCKET_R
            if (c <= 0.0) {
                return Candidate(0.0, Event.Kind.POCKET, b.id, -1, pocketIndex = pi)
            }
            val bq = b.dirX * ox + b.dirY * oy
            val disc = bq * bq - c
            if (disc < 0.0) continue
            val s = -bq - sqrt(disc)
            if (s <= 1e-9 || s > sMax + 1e-6) continue
            val t = timeForDistance(s, v0, a) ?: continue
            if (t <= tLimit + 1e-9 && (best == null || t < best.t)) {
                best = Candidate(t, Event.Kind.POCKET, b.id, -1, pocketIndex = pi)
            }
        }

        // Cushion hit: distance along the straight line to each wall offset by the radius.
        var bestS = Double.POSITIVE_INFINITY
        var vertical = false
        var wallValue = 0.0
        val minX = b.r
        val maxX = TableGeometry.TABLE_W - b.r
        val minY = b.r
        val maxY = TableGeometry.TABLE_H - b.r
        // A ball resting against a wall and moving into it needs an immediate bounce.
        // Near a pocket the rail has a mouth: the crossing is swallowed by the pocket
        // instead of bouncing off a full-length cushion (no invisible wall across the jaws).
        if (b.dirX < -1e-12 && b.x <= minX + 1e-7) {
            val mouth = mouthPocketIndex(minX, b.y, params)
            val c = if (mouth >= 0) Candidate(0.0, Event.Kind.POCKET, b.id, -1, pocketIndex = mouth)
            else Candidate(0.0, Event.Kind.CUSHION, b.id, -1, true, minX)
            if (best == null || c.t < best.t) best = c
        } else if (b.dirX > 1e-12 && b.x >= maxX - 1e-7) {
            val mouth = mouthPocketIndex(maxX, b.y, params)
            val c = if (mouth >= 0) Candidate(0.0, Event.Kind.POCKET, b.id, -1, pocketIndex = mouth)
            else Candidate(0.0, Event.Kind.CUSHION, b.id, -1, true, maxX)
            if (best == null || c.t < best.t) best = c
        }
        if (b.dirY < -1e-12 && b.y <= minY + 1e-7) {
            val mouth = mouthPocketIndex(b.x, minY, params)
            val c = if (mouth >= 0) Candidate(0.0, Event.Kind.POCKET, b.id, -1, pocketIndex = mouth)
            else Candidate(0.0, Event.Kind.CUSHION, b.id, -1, false, minY)
            if (best == null || c.t < best.t) best = c
        } else if (b.dirY > 1e-12 && b.y >= maxY - 1e-7) {
            val mouth = mouthPocketIndex(b.x, maxY, params)
            val c = if (mouth >= 0) Candidate(0.0, Event.Kind.POCKET, b.id, -1, pocketIndex = mouth)
            else Candidate(0.0, Event.Kind.CUSHION, b.id, -1, false, maxY)
            if (best == null || c.t < best.t) best = c
        }
        if (b.dirX < -1e-12) {
            val s = (b.x - minX) / -b.dirX
            if (s > 1e-9 && s < bestS) {
                bestS = s; vertical = true; wallValue = minX
            }
        } else if (b.dirX > 1e-12) {
            val s = (maxX - b.x) / b.dirX
            if (s > 1e-9 && s < bestS) {
                bestS = s; vertical = true; wallValue = maxX
            }
        }
        if (b.dirY < -1e-12) {
            val s = (b.y - minY) / -b.dirY
            if (s > 1e-9 && s < bestS) {
                bestS = s; vertical = false; wallValue = minY
            }
        } else if (b.dirY > 1e-12) {
            val s = (maxY - b.y) / b.dirY
            if (s > 1e-9 && s < bestS) {
                bestS = s; vertical = false; wallValue = maxY
            }
        }
        if (bestS.isFinite() && bestS <= sMax + 1e-6) {
            val t = timeForDistance(bestS, v0, a)
            if (t != null && t <= tLimit + 1e-9 && (best == null || t < best.t)) {
                // Rail crossing point -> pocket mouth swallows near-pocket crossings.
                val cx = if (vertical) wallValue else b.x + b.dirX * bestS
                val cy = if (vertical) b.y + b.dirY * bestS else wallValue
                val mouth = mouthPocketIndex(cx, cy, params)
                best = if (mouth >= 0) {
                    Candidate(t, Event.Kind.POCKET, b.id, -1, pocketIndex = mouth)
                } else {
                    Candidate(t, Event.Kind.CUSHION, b.id, -1, vertical, wallValue)
                }
            }
        }
        return best
    }

    /** Index of the nearest pocket within [Params.pocketMouthR] of (cx,cy), or -1 when none. */
    private fun mouthPocketIndex(cx: Double, cy: Double, params: Params): Int {
        var best = -1
        var bestD = Double.POSITIVE_INFINITY
        for (pi in TableGeometry.pockets.indices) {
            val p = TableGeometry.pockets[pi]
            val d = hypot(cx - p.x, cy - p.y)
            if (d <= params.pocketMouthR && d < bestD) {
                bestD = d
                best = pi
            }
        }
        return best
    }

    /**
     * Earliest t in (0, tLimit] where |d + dv*t + 0.5*da*t^2|^2 = (rA+rB)^2.
     * Expands to the quartic c4 t^4 + c3 t^3 + c2 t^2 + c1 t + c0 = 0 and isolates its
     * positive roots via recursive derivative splitting and bisection.
     */
    private fun ballBallTime(a: Body, b: Body, tLimit: Double, params: Params): Double? {
        if (tLimit <= 1e-9) return null
        val dx = a.x - b.x
        val dy = a.y - b.y
        val rad = a.r + b.r
        val d2 = dx * dx + dy * dy

        // Broad phase: swept bounding boxes of both straight-line paths expanded by radius.
        val sa = a.speed * tLimit - 0.5 * a.decel * tLimit * tLimit
        val sb = b.speed * tLimit - 0.5 * b.decel * tLimit * tLimit
        val aex = a.x + a.dirX * sa
        val aey = a.y + a.dirY * sa
        val bex = b.x + b.dirX * sb
        val bey = b.y + b.dirY * sb
        if (max(a.x, aex) + a.r < min(b.x, bex) - b.r || max(b.x, bex) + b.r < min(a.x, aex) - a.r ||
            max(a.y, aey) + a.r < min(b.y, bey) - b.r || max(b.y, bey) + b.r < min(a.y, aey) - a.r
        ) {
            return null
        }

        val avx = a.vx
        val avy = a.vy
        val bvx = b.vx
        val bvy = b.vy
        val dvx = avx - bvx
        val dvy = avy - bvy
        val dax = -a.dirX * a.decel + b.dirX * b.decel
        val day = -a.dirY * a.decel + b.dirY * b.decel

        val c0 = d2 - rad * rad
        val c1 = 2.0 * (dx * dvx + dy * dvy)
        if (c0 <= 1e-7) {
            // Already touching/overlapping: contact only if closing.
            return if (c1 < -1e-7) 0.0 else null
        }
        val c2 = dvx * dvx + dvy * dvy + dx * dax + dy * day
        val c3 = dvx * dax + dvy * day
        val c4 = 0.25 * (dax * dax + day * day)
        val coeff = doubleArrayOf(c0, c1, c2, c3, c4)
        val root = earliestRoot(coeff, 0.0, tLimit)
        return root?.let { if (it <= tLimit + 1e-7) it.coerceIn(0.0, tLimit) else null }
    }

    // ---------------------------------------------------------------------------------------
    // Polynomial root isolation

    private fun evalPoly(c: DoubleArray, deg: Int, t: Double): Double {
        var r = c[deg]
        for (i in deg - 1 downTo 0) r = r * t + c[i]
        return r
    }

    /** Smallest real root of polynomial c within [lo, hi], or null. */
    private fun earliestRoot(c: DoubleArray, lo: Double, hi: Double): Double? {
        var deg = c.size - 1
        while (deg > 0 && abs(c[deg]) < 1e-14) deg--
        if (deg <= 0) return null
        val out = ArrayList<Double>()
        isolateRoots(c, deg, lo, hi, out)
        var best: Double? = null
        for (r in out) {
            if (r > 1e-9 && r <= hi + 1e-9 && (best == null || r < best)) best = r
        }
        return best
    }

    /**
     * Finds all real roots of c[0..deg] in [lo, hi] by recursively locating the roots of the
     * derivative, which split the domain into monotonic intervals; each sign change is then
     * tightened by bisection.
     */
    private fun isolateRoots(c: DoubleArray, deg: Int, lo: Double, hi: Double, out: MutableList<Double>) {
        if (deg <= 0 || hi < lo) return
        if (deg == 1) {
            if (abs(c[1]) > 1e-18) {
                val r = -c[0] / c[1]
                if (r >= lo - 1e-9 && r <= hi + 1e-9) out.add(r.coerceIn(lo, hi))
            }
            return
        }
        val d = DoubleArray(deg) { c[it + 1] * (it + 1) }
        val crit = ArrayList<Double>()
        isolateRoots(d, deg - 1, lo, hi, crit)
        crit.sort()
        val points = ArrayList<Double>(crit.size + 2)
        points.add(lo)
        var last = lo
        for (v in crit) {
            if (v > last + 1e-8 && v < hi - 1e-8) {
                points.add(v)
                last = v
            }
        }
        points.add(hi)
        for (i in 0 until points.size - 1) {
            val x0 = points[i]
            val x1 = points[i + 1]
            if (x1 <= x0) continue
            var f0 = evalPoly(c, deg, x0)
            val f1 = evalPoly(c, deg, x1)
            if (abs(f0) < 1e-12) {
                out.add(x0)
                continue
            }
            if (abs(f1) < 1e-12) {
                out.add(x1)
                continue
            }
            if (f0 * f1 > 0.0) continue
            var a = x0
            var b = x1
            for (iter in 0 until 60) {
                val m = 0.5 * (a + b)
                val fm = evalPoly(c, deg, m)
                if (abs(fm) < 1e-12) {
                    a = m; b = m
                    break
                }
                if (f0 * fm <= 0.0) {
                    b = m
                } else {
                    a = m
                    f0 = fm
                }
            }
            out.add(0.5 * (a + b))
        }
    }

    // ---------------------------------------------------------------------------------------
    // Event resolution

    private fun resolvePocket(
        bodies: List<Body>,
        cand: Candidate,
        now: Double,
        params: Params,
        events: MutableList<Event>
    ) {
        val b = bodies.first { it.id == cand.a }
        val pocket = TableGeometry.pockets[cand.pocketIndex]
        val px = b.x
        val py = b.y
        b.alive = false
        stopBody(b, now)
        appendPath(b, px, py)
        events.add(Event(now, Event.Kind.POCKET, b.id, -1, pocket.x, pocket.y))
    }

    private fun resolveCushion(
        bodies: List<Body>,
        cand: Candidate,
        now: Double,
        params: Params,
        events: MutableList<Event>
    ) {
        val b = bodies.first { it.id == cand.a }
        if (cand.wallVertical) {
            b.x = cand.wallValue
        } else {
            b.y = cand.wallValue
        }
        var vx = b.vx
        var vy = b.vy
        val impactSpeed = hypot(vx, vy)
        if (cand.wallVertical) {
            vx = -vx * params.cushionRestitution
            vy *= (1.0 - params.cushionFriction)
            // Side spin kicks the rebound along the wall: positive spin -> +y tangent.
            vy += b.spin * params.cushionSpin * impactSpeed
        } else {
            vy = -vy * params.cushionRestitution
            vx *= (1.0 - params.cushionFriction)
            // Side spin kicks the rebound along the wall: positive spin -> +x tangent.
            vx += b.spin * params.cushionSpin * impactSpeed
        }
        // English dies out at every rail.
        b.spin *= params.spinDecay
        val speed = hypot(vx, vy)
        if (speed > 1e-12) {
            launch(b, speed, vx / speed, vy / speed, now, params, b.spin)
        } else {
            stopBody(b, now)
        }
        appendPath(b, b.x, b.y)
        events.add(Event(now, Event.Kind.CUSHION, b.id, -1, b.x, b.y))
        separateAndClamp(bodies)
    }

    private fun resolveBallBall(
        bodies: List<Body>,
        cand: Candidate,
        now: Double,
        params: Params,
        events: MutableList<Event>,
        shot: Shot,
        shotDirX: Double,
        shotDirY: Double,
        cueId: Int,
        cueFirstBallHit: Boolean
    ): Boolean {
        val a = bodies.first { it.id == cand.a }
        val b = bodies.first { it.id == cand.b }
        val dx = b.x - a.x
        val dy = b.y - a.y
        var dist = hypot(dx, dy)
        var nx: Double
        var ny: Double
        if (dist > 1e-12) {
            nx = dx / dist
            ny = dy / dist
        } else {
            val rs = max(1e-9, hypot(a.vx - b.vx, a.vy - b.vy))
            nx = (a.vx - b.vx) / rs
            ny = (a.vy - b.vy) / rs
            dist = 0.0
        }
        val relN = (b.vx - a.vx) * nx + (b.vy - a.vy) * ny
        if (relN >= -1e-9) return false // separating already

        val rSum = a.r + b.r
        // Push apart if numerically overlapping so no two balls are ever left overlapping.
        if (dist < rSum) {
            val push = 0.5 * (rSum - dist + 1e-9)
            a.x -= nx * push
            a.y -= ny * push
            b.x += nx * push
            b.y += ny * push
        }

        val impulseN = -(1.0 + params.ballRestitution) * relN / 2.0
        var avx = a.vx - impulseN * nx
        var avy = a.vy - impulseN * ny
        var bvx = b.vx + impulseN * nx
        var bvy = b.vy + impulseN * ny

        // Tangential friction for throw (Coulomb-clamped equal-mass impulse).
        val relVx = bvx - avx
        val relVy = bvy - avy
        val relN2 = relVx * nx + relVy * ny
        val tx = relVx - relN2 * nx
        val ty = relVy - relN2 * ny
        val vt = hypot(tx, ty)
        if (vt > 1e-9) {
            val jt = min(params.ballFriction * impulseN, 0.5 * vt)
            val ux = tx / vt
            val uy = ty / vt
            // Friction opposes B's tangential motion relative to A.
            bvx -= jt * ux
            bvy -= jt * uy
            avx += jt * ux
            avy += jt * uy
        }

        // Optional spin: follow/draw and side spin applied to the cue ball at its first contact.
        if ((a.id == cueId || b.id == cueId) && !cueFirstBallHit &&
            (abs(shot.topSpin) > 1e-9 || abs(shot.sideSpin) > 1e-9)
        ) {
            val cue = if (a.id == cueId) a else b
            val preSpeed = cue.speed
            if (a.id == cueId) {
                val boost = shot.topSpin * params.spinStrength * params.spinDecay * preSpeed
                avx += shotDirX * boost
                avy += shotDirY * boost
                val lateral = shot.sideSpin * params.spinStrength * params.spinDecay * preSpeed * 0.5
                avx += -shotDirY * lateral
                avy += shotDirX * lateral
            } else {
                val boost = shot.topSpin * params.spinStrength * params.spinDecay * preSpeed
                bvx += shotDirX * boost
                bvy += shotDirY * boost
                val lateral = shot.sideSpin * params.spinStrength * params.spinDecay * preSpeed * 0.5
                bvx += -shotDirY * lateral
                bvy += shotDirX * lateral
            }
        }

        val aspeed = hypot(avx, avy)
        val bspeed = hypot(bvx, bvy)
        // Each ball keeps its own side spin across the collision (object balls carry 0).
        if (aspeed > 0.0) launch(a, aspeed, avx / aspeed, avy / aspeed, now, params, a.spin) else stopBody(a, now)
        if (bspeed > 0.0) launch(b, bspeed, bvx / bspeed, bvy / bspeed, now, params, b.spin) else stopBody(b, now)

        appendPath(a, a.x, a.y)
        appendPath(b, b.x, b.y)
        val midX = 0.5 * (a.x + b.x)
        val midY = 0.5 * (a.y + b.y)
        events.add(Event(now, Event.Kind.BALL, a.id, b.id, midX, midY))
        separateAndClamp(bodies)
        return true
    }

    /**
     * Small sanity pass after each event: keep living balls inside the cushion rectangle and
     * push apart any accidental overlaps. Cost is O(n^2) with n <= 16.
     */
    private fun separateAndClamp(bodies: List<Body>) {
        val alive = bodies.filter { it.alive }
        for (iter in 0 until 3) {
            var changed = false
            for (b in alive) {
                val cx = b.x.coerceIn(b.r, TableGeometry.TABLE_W - b.r)
                val cy = b.y.coerceIn(b.r, TableGeometry.TABLE_H - b.r)
                if (cx != b.x || cy != b.y) {
                    b.x = cx
                    b.y = cy
                    changed = true
                }
            }
            for (i in alive.indices) {
                val a = alive[i]
                for (j in i + 1 until alive.size) {
                    val b = alive[j]
                    val dx = b.x - a.x
                    val dy = b.y - a.y
                    var dist = hypot(dx, dy)
                    val rSum = a.r + b.r
                    if (dist < rSum - 1e-9) {
                        var nx: Double
                        var ny: Double
                        if (dist > 1e-12) {
                            nx = dx / dist
                            ny = dy / dist
                        } else {
                            nx = 1.0
                            ny = 0.0
                        }
                        val push = 0.5 * (rSum - dist + 1e-7)
                        a.x -= nx * push
                        a.y -= ny * push
                        b.x += nx * push
                        b.y += ny * push
                        dist = rSum
                        changed = true
                    }
                }
            }
            if (!changed) break
        }
    }

    private fun appendPath(b: Body, x: Double, y: Double) {
        val last = b.path.lastOrNull()
        if (last == null || hypot(last.x - x, last.y - y) > 1e-6) {
            b.path.add(Pt(x, y))
        }
    }
}
