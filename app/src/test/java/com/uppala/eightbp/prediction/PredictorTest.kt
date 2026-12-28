package com.uppala.eightbp.prediction

import com.uppala.eightbp.detection.DetectedBall
import com.uppala.eightbp.geometry.TableGeometry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class PredictorTest {
    @Test
    fun straightShotPredictionHasGhostPathsAndRestMarkers() {
        val balls = listOf(
            DetectedBall(500.0, 500.0, TableGeometry.BALL_R),
            DetectedBall(800.0, 500.0, TableGeometry.BALL_R)
        )
        val pred = Predictor.predict(balls, 0, 0.0, 0.35)
        assertNotNull(pred)
        pred!!
        assertEquals(0, pred.cueId)
        assertNotNull(pred.ghost)
        val ghost = pred.ghost!!
        assertEquals(800.0 - 2 * TableGeometry.BALL_R, ghost.x, 2.0)
        assertEquals(500.0, ghost.y, 1.0)
        assertTrue(pred.ghostIsBall)
        assertTrue(pred.cuePath.size >= 2)
        assertEquals(500.0, pred.cuePath[0].x, 0.1)
        assertEquals(1, pred.objectPaths.size)
        assertEquals(1, pred.objectPaths[0].ballId)
        assertTrue(pred.objectPaths[0].points.size >= 2)
        assertEquals(2, pred.finalBalls.size)
        assertTrue(pred.finalBalls.all { it.alive })
        assertTrue(pred.chainContacts.isNotEmpty())
        assertEquals(1, pred.chainContacts[0].order)
    }

    @Test
    fun powerSweepHasTenIncreasingPowerTicks() {
        val balls = listOf(
            DetectedBall(500.0, 500.0, TableGeometry.BALL_R),
            DetectedBall(800.0, 500.0, TableGeometry.BALL_R)
        )
        val sweep = Predictor.powerSweep(balls, 0, 0.0)
        assertEquals(10, sweep.size)
        for (i in sweep.indices) {
            assertEquals((i + 1) / 10.0, sweep[i].power, 1e-9)
            assertEquals(1.0, hypot(sweep[i].dirX, sweep[i].dirY), 1e-6)
        }
        // Straight full-ball hit: object ball leaves along +x for all powers that reach it.
        assertTrue(sweep.last().dirX > 0.9)

        val pred = Predictor.predict(balls, 0, 0.0, 0.35, sweep = sweep)
        assertNotNull(pred)
        assertEquals(10, pred!!.sweep.size)
        assertEquals(10, pred.sweep.size)
    }

    @Test
    fun bankShotPredictionRecordsBounceContacts() {
        val balls = listOf(DetectedBall(500.0, 600.0, TableGeometry.BALL_R))
        val dirDeg = -45.0
        val pred = Predictor.predict(balls, 0, dirDeg, 0.5)
        assertNotNull(pred)
        pred!!
        assertTrue("expected cushion bounce points", pred.bouncePoints.isNotEmpty())
        assertNotNull(pred.ghost)
        assertTrue(pred.cuePath.size >= 3)
    }

    @Test
    fun powerSweepMarksThePottingPowers() {
        // Cue straight above the bottom side pocket with an object ball between them:
        // soft strokes fall short, firmer ones sink the object ball into the pocket.
        val balls = listOf(
            DetectedBall(1000.0, 500.0, TableGeometry.BALL_R),
            DetectedBall(1000.0, 850.0, TableGeometry.BALL_R)
        )
        val sweep = Predictor.powerSweep(balls, 0, 90.0)
        assertEquals(10, sweep.size)
        for (i in sweep.indices) {
            assertEquals((i + 1) / 10.0, sweep[i].power, 1e-9)
        }
        assertTrue("at least one sweep power should pot the object ball", sweep.any { it.pots })
        assertTrue("not every power should pot", sweep.any { !it.pots })
        // The first potting power must not sit at the very top of the sweep.
        val firstPot = sweep.indexOfFirst { it.pots }
        assertTrue("first potting power too high: ${sweep[firstPot].power}", firstPot in 0..5)
        // Potting powers must form a contiguous upper band (more power -> still pots).
        for (i in firstPot until sweep.size) {
            assertTrue("power ${sweep[i].power} stopped potting after ${sweep[firstPot].power}", sweep[i].pots)
        }
    }
}
