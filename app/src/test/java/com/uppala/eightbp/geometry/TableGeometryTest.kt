package com.uppala.eightbp.geometry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class TableGeometryTest {
    private val imageCorners = doubleArrayOf(
        120.0, 80.0,
        1080.0, 95.0,
        1060.0, 660.0,
        135.0, 645.0
    )

    @Test
    fun cornersMapToTableCornersAndInverseRoundTrips() {
        val h = TableGeometry.homography(TableGeometry.tableCorners, imageCorners)
        val inv = TableGeometry.invert(h)
        val expected = doubleArrayOf(0.0, 0.0, 2000.0, 0.0, 2000.0, 1000.0, 0.0, 1000.0)
        for (i in 0 until 4) {
            val p = TableGeometry.apply(inv, imageCorners[i * 2], imageCorners[i * 2 + 1])
            assertEquals(expected[i * 2], p.x, 0.5)
            assertEquals(expected[i * 2 + 1], p.y, 0.5)
        }
        val p = TableGeometry.apply(h, 777.0, 456.0)
        val back = TableGeometry.apply(inv, p.x, p.y)
        assertTrue(hypot(back.x - 777.0, back.y - 456.0) < 1e-6)
        val center = TableGeometry.apply(h, 1000.0, 500.0)
        val centerBack = TableGeometry.apply(inv, center.x, center.y)
        assertEquals(1000.0, centerBack.x, 1e-6)
        assertEquals(500.0, centerBack.y, 1e-6)
    }

    @Test
    fun pointInQuadWorksForInsideAndOutside() {
        val quad = doubleArrayOf(0.0, 0.0, 10.0, 0.0, 10.0, 10.0, 0.0, 10.0)
        assertTrue(TableGeometry.pointInQuad(5.0, 5.0, quad))
        assertTrue(!TableGeometry.pointInQuad(15.0, 5.0, quad))
        assertTrue(!TableGeometry.pointInQuad(-1.0, 5.0, quad))
    }

    @Test
    fun pocketsSitAtTheSixFixedTablePositions() {
        val pockets = TableGeometry.pockets
        assertEquals(6, pockets.size)
        val expected = listOf(
            Pt(0.0, 0.0), Pt(1000.0, 0.0), Pt(2000.0, 0.0),
            Pt(0.0, 1000.0), Pt(1000.0, 1000.0), Pt(2000.0, 1000.0)
        )
        for (i in expected.indices) {
            assertEquals("pocket $i x", expected[i].x, pockets[i].x, 1e-9)
            assertEquals("pocket $i y", expected[i].y, pockets[i].y, 1e-9)
        }
    }

    @Test
    fun tableCornersRunClockwiseFromTopLeft() {
        val c = TableGeometry.tableCorners
        // TL, TR, BR, BL on a 2000x1000 table.
        assertEquals(0.0, c[0], 1e-9)
        assertEquals(0.0, c[1], 1e-9)
        assertEquals(2000.0, c[2], 1e-9)
        assertEquals(0.0, c[3], 1e-9)
        assertEquals(2000.0, c[4], 1e-9)
        assertEquals(1000.0, c[5], 1e-9)
        assertEquals(0.0, c[6], 1e-9)
        assertEquals(1000.0, c[7], 1e-9)
    }
}
