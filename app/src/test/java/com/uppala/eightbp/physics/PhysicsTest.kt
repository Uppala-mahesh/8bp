package com.uppala.eightbp.physics

import com.uppala.eightbp.geometry.TableGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class PhysicsTest {
    private val p = Params.DEFAULT

    private fun ball(id: Int, x: Double, y: Double) =
        Ball(id, x, y, 0.0, 0.0, TableGeometry.BALL_R, true)

    private fun finalBall(res: SimResult, id: Int) = res.finalBalls.first { it.id == id }

    private fun expectedStopDistance(v0: Double, params: Params): Double {
        val vRoll = v0 * params.slideToRollRatio
        return if (vRoll > params.stopSpeed) {
            (v0 * v0 - vRoll * vRoll) / (2 * params.slideDecel) +
                (vRoll * vRoll - params.stopSpeed * params.stopSpeed) / (2 * params.rollDecel)
        } else {
            (v0 * v0 - params.stopSpeed * params.stopSpeed) / (2 * params.slideDecel)
        }
    }

    @Test
    fun straightShotStopsAtPredictedDistance() {
        val power = 0.2
        val shot = Shot(1.0, 0.0, power)
        val res = Physics.simulate(listOf(ball(0, 500.0, 500.0)), shot)
        val cue = finalBall(res, 0)
        val expected = 500.0 + expectedStopDistance(p.maxSpeed * power, p)
        assertEquals(expected, cue.x, 0.5)
        assertEquals(500.0, cue.y, 0.01)
        assertEquals(0.0, hypot(cue.vx, cue.vy), 1e-6)
        assertTrue(cue.alive)
        assertTrue(res.events.isEmpty())
    }

    @Test
    fun fortyFiveDegreeCutLeavesAtNinetyDegrees() {
        val r = TableGeometry.BALL_R
        val offset = 2 * r / kotlin.math.sqrt(2.0) // 45 degree line of centres
        val objectBall = ball(1, 700.0, 500.0 + offset)
        val shot = Shot(1.0, 0.0, 0.25)
        val res = Physics.simulate(listOf(ball(0, 400.0, 500.0), objectBall), shot)
        val hit = res.events.firstOrNull { it.kind == Event.Kind.BALL }
        assertNotNull("cue must hit object ball", hit)
        assertTrue(hit!!.a == 0 || hit.b == 0)

        val cuePath = res.paths.first { it.ballId == 0 }.points
        val objPath = res.paths.first { it.ballId == 1 }.points
        assertTrue("cue path needs post-contact segment: $cuePath", cuePath.size >= 3)
        assertTrue("object path needs movement: $objPath", objPath.size >= 2)

        // Cue post-contact direction = from its contact point to its next point.
        val cueContact = cuePath[1]
        val cueNext = cuePath[2]
        val cdx = cueNext.x - cueContact.x
        val cdy = cueNext.y - cueContact.y
        // Object direction = from its initial position along its path (it starts at rest).
        val odx = objPath.last().x - objPath.first().x
        val ody = objPath.last().y - objPath.first().y
        val clen = hypot(cdx, cdy)
        val olen = hypot(odx, ody)
        assertTrue(clen > 1.0 && olen > 1.0)
        val dot = (cdx * odx + cdy * ody) / (clen * olen)
        assertEquals("cue and object ball should separate at ~90 degrees", 0.0, dot, 0.12)
    }

    @Test
    fun threeBallChainReachesThirdBall() {
        val balls = listOf(
            ball(0, 400.0, 500.0),
            ball(1, 700.0, 500.0),
            ball(2, 900.0, 500.0)
        )
        val res = Physics.simulate(balls, Shot(1.0, 0.0, 0.5))
        val first = res.events.first { it.kind == Event.Kind.BALL }
        val chain = res.events.filter { it.kind == Event.Kind.BALL }
        assertTrue(chain.any { (it.a == 0 && it.b == 1) || (it.a == 1 && it.b == 0) })
        assertTrue("third ball must be hit: ${res.events}", chain.any { (it.a == 1 && it.b == 2) || (it.a == 2 && it.b == 1) })
        assertTrue(first.t > 0.0)
        val third = finalBall(res, 2)
        assertTrue("third ball moved: ${third.x}", third.x > 930.0)
        // Cue ball should be left near the first contact point, not travelling with the chain.
        assertTrue(finalBall(res, 0).x < 760.0)
    }

    @Test
    fun bankShotBouncesOffOneRail() {
        val dir = 1.0 / kotlin.math.sqrt(2.0)
        val res = Physics.simulate(
            listOf(ball(0, 500.0, 600.0)),
            Shot(dir, -dir, 0.5)
        )
        val cushion = res.events.firstOrNull { it.kind == Event.Kind.CUSHION && it.a == 0 }
        assertNotNull("cue must hit a cushion", cushion)
        assertEquals(TableGeometry.BALL_R, cushion!!.y, 0.5)
        val cue = finalBall(res, 0)
        assertTrue("after top-rail bounce the ball should come back down: y=${cue.y}", cue.y > TableGeometry.BALL_R)
        val path = res.paths.first { it.ballId == 0 }.points
        assertTrue("bounce path should have a bend: $path", path.size >= 3)
    }

    @Test
    fun pocketedBallIsCapturedAndNoOtherBallIs() {
        val balls = listOf(
            ball(0, 1000.0, 500.0),
            ball(1, 400.0, 500.0)
        )
        val res = Physics.simulate(balls, Shot(0.0, -1.0, 0.3))
        val pockets = res.events.filter { it.kind == Event.Kind.POCKET }
        assertTrue("cue should be pocketed: ${res.events}", pockets.any { it.a == 0 })
        assertTrue("no other ball should be pocketed", pockets.none { it.a == 1 })
        assertFalse(finalBall(res, 0).alive)
        assertTrue(finalBall(res, 1).alive)
        assertEquals(400.0, finalBall(res, 1).x, 1e-6)
        assertEquals(500.0, finalBall(res, 1).y, 1e-6)
    }

    @Test
    fun ballsNeverOverlapOrLeaveTable() {
        val balls = ArrayList<Ball>()
        balls.add(ball(0, 500.0, 500.0))
        // Rack of 15 balls as a triangle.
        var id = 1
        val startX = 1250.0
        val spacing = 2 * TableGeometry.BALL_R + 1.0
        for (row in 0 until 5) {
            for (col in 0..row) {
                val x = startX + row * spacing * 0.866
                val y = 500.0 + (col - row / 2.0) * spacing
                balls.add(ball(id++, x, y))
            }
        }
        val res = Physics.simulate(balls, Shot(1.0, 0.03, 1.0), Params.DEFAULT.copy(ballRestitution = 0.95))
        val alive = res.finalBalls.filter { it.alive }
        for (b in alive) {
            assertTrue("ball ${b.id} out on x=${b.x}", b.x >= b.r - 1e-4 && b.x <= TableGeometry.TABLE_W - b.r + 1e-4)
            assertTrue("ball ${b.id} out on y=${b.y}", b.y >= b.r - 1e-4 && b.y <= TableGeometry.TABLE_H - b.r + 1e-4)
        }
        for (i in alive.indices) {
            for (j in i + 1 until alive.size) {
                val a = alive[i]
                val b = alive[j]
                val d = hypot(a.x - b.x, a.y - b.y)
                val minD = a.r + b.r
                assertTrue("balls ${a.id}/${b.id} overlap: $d < $minD", d >= minD - 0.05)
            }
        }
    }

    @Test
    fun simulationAlwaysTerminatesWithinCaps() {
        val balls = ArrayList<Ball>()
        balls.add(ball(0, 450.0, 500.0))
        var id = 1
        val spacing = 2 * TableGeometry.BALL_R + 1.0
        for (row in 0 until 4) {
            for (col in 0..row) {
                balls.add(ball(id++, 1000.0 + row * spacing * 0.866, 500.0 + (col - row / 2.0) * spacing))
            }
        }
        val t0 = System.nanoTime()
        val res = Physics.simulate(balls, Shot(1.0, 0.1, 1.0))
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000
        assertTrue("events cap exceeded: ${res.events.size}", res.events.size <= p.maxEvents)
        assertTrue("sim time cap exceeded", (res.events.lastOrNull()?.t ?: 0.0) <= p.maxSimTime + 1e-6)
        assertTrue("simulation took too long: ${elapsedMs}ms", elapsedMs < 5000)
    }

    @Test
    fun zeroSpinIsDefaultAndSpinPerturbsCue() {
        val balls = listOf(ball(0, 400.0, 500.0), ball(1, 700.0, 500.0))
        val plain = Physics.simulate(balls, Shot(1.0, 0.0, 0.4, 0.0, 0.0))
        val follow = Physics.simulate(balls, Shot(1.0, 0.0, 0.4, 0.0, 1.0))
        val draw = Physics.simulate(balls, Shot(1.0, 0.0, 0.4, 0.0, -1.0))
        // With straight full-ball hit, plain cue stops near contact; follow goes forward, draw comes back.
        val plainX = finalBall(plain, 0).x
        assertTrue(finalBall(follow, 0).x > plainX + 10.0)
        assertTrue(finalBall(draw, 0).x < plainX - 10.0)
        val side = Physics.simulate(balls, Shot(1.0, 0.0, 0.4, 1.0, 0.0))
        assertTrue(abs(finalBall(side, 0).y - 500.0) > 1.0)
    }

    @Test
    fun cornerPotSinksTheBallIntoTheCornerPocket() {
        // Cue ball from mid-table straight into the top-left corner pocket (0,0).
        val balls = listOf(ball(0, 400.0, 400.0))
        val d = 1.0 / kotlin.math.sqrt(2.0)
        val res = Physics.simulate(balls, Shot(-d, -d, 0.35))
        val pockets = res.events.filter { it.kind == Event.Kind.POCKET }
        assertTrue("corner pocket should capture the ball: ${res.events}", pockets.any { it.a == 0 })
        assertFalse(finalBall(res, 0).alive)
    }

    @Test
    fun maxPowerShotsNeverTunnelOffTheTable() {
        // Full-power shots in seven directions: the analytic solver must keep every
        // ball centre on the table (no tunnelling through cushions or pocket jaws).
        for (deg in doubleArrayOf(0.0, 25.0, 45.0, -35.0, 90.0, -90.0, 160.0)) {
            val rad = Math.toRadians(deg)
            val balls = listOf(ball(0, 1000.0, 500.0))
            val res = Physics.simulate(balls, Shot(kotlin.math.cos(rad), kotlin.math.sin(rad), 1.0))
            for (p in res.paths.flatMap { it.points }) {
                assertTrue("shot $deg deg left the table on x=${p.x}", p.x >= -1e-3 && p.x <= TableGeometry.TABLE_W + 1e-3)
                assertTrue("shot $deg deg left the table on y=${p.y}", p.y >= -1e-3 && p.y <= TableGeometry.TABLE_H + 1e-3)
            }
            val b = finalBall(res, 0)
            if (b.alive) {
                assertTrue("shot $deg deg ended off-table: (${b.x},${b.y})",
                    b.x >= b.r - 1e-4 && b.x <= TableGeometry.TABLE_W - b.r + 1e-4)
                assertTrue("shot $deg deg ended off-table: (${b.x},${b.y})",
                    b.y >= b.r - 1e-4 && b.y <= TableGeometry.TABLE_H - b.r + 1e-4)
            }
        }
    }

    @Test
    fun pocketMouthSwallowsNearPocketRailCrossings() {
        // Ball rolling straight down at x=55: it misses the 42-unit capture circle around
        // the (0,0) pocket but crosses the top rail inside the 60-unit mouth -> pocketed,
        // not bounced off an invisible full-length cushion.
        val near = Physics.simulate(listOf(ball(0, 55.0, 300.0)), Shot(0.0, -1.0, 0.5))
        val nearPots = near.events.filter { it.kind == Event.Kind.POCKET }
        assertTrue("mouth should swallow the near-pocket crossing: ${near.events}", nearPots.any { it.a == 0 })
        // Far from every pocket the same shot must bounce off the cushion instead.
        val far = Physics.simulate(listOf(ball(0, 500.0, 300.0)), Shot(0.0, -1.0, 0.5))
        val farCushions = far.events.filter { it.kind == Event.Kind.CUSHION }
        assertTrue("mid-rail crossing should bounce: ${far.events}", farCushions.isNotEmpty())
        assertTrue(far.events.none { it.kind == Event.Kind.POCKET && it.a == 0 })
    }
}
