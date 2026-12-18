package com.fourthward.game.vr

import com.fourthward.game.core.Vec3
import org.junit.Assert.*
import org.junit.Test

class RoomContourTest {
    private fun floor(x: Double, z: Double) = Vec3(x, 0.0, z)
    private val square = listOf(floor(-1.0, -1.0), floor(1.0, -1.0), floor(1.0, 1.0), floor(-1.0, 1.0))

    private fun stroke(contour: RoomContour, points: List<Vec3>, close: Boolean = true) {
        contour.begin(.08)
        points.forEach { assertTrue(contour.add(it)) }
        if (close) assertTrue(contour.add(points.first()))
    }

    @Test fun manualInkHasTheOriginalCyanStrokeAndNoFilledReferenceOrOutlineUntilDrawing() {
        val room = RoomContour()
        assertTrue(room.mesh(Vec3.ZERO)!!.isEmpty())
        room.begin(0.0)
        assertTrue(room.mesh(Vec3.ZERO)!!.isEmpty())
        room.add(square.first())
        room.add(square[1])
        val mesh = room.mesh(Vec3.ZERO, square[1])!!
        // One straight segment and two 20-segment rings. Nothing inside the loop is filled.
        assertEquals(41 * 6 * 7, mesh.size)
        for (i in mesh.indices step 7) {
            assertEquals(.60f, mesh[i+3], .001f)
            assertEquals(.91f, mesh[i+4], .001f)
            assertEquals(.96f, mesh[i+5], .001f)
        }
        room.cancel()
        assertTrue(room.mesh(Vec3.ZERO)!!.isEmpty())
    }

    @Test fun closedOutlineRequiresSpaceAroundHeadAndProjectsToTheFloor() {
        val contour = RoomContour()
        stroke(contour, square, close = false)
        assertFalse(contour.finish(Vec3.ZERO))
        assertNotNull(contour.error)
        assertTrue(contour.add(square.first().copy(y = 1.5)))
        assertFalse(contour.finish(floor(2.0, 0.0)))
        assertTrue(contour.finish(Vec3(0.0, 1.6, 0.0)))
        assertTrue(contour.ready)
        assertFalse(contour.drawing)
        assertEquals(1.0, contour.clearance(Vec3.ZERO), 1e-9)
        assertEquals(-.3, contour.clearance(floor(1.3, .8)), 1e-8)
        assertEquals(0.0, contour.clearance(floor(1.0, .8)), 1e-8)
        val mesh = contour.mesh(Vec3.ZERO)!!
        assertTrue(mesh.indices.step(7).all { kotlin.math.abs(mesh[it + 1] - .115) < .001 })
    }

    @Test fun crossingAndTinyLoopsCannotReplaceAConfirmedArea() {
        val contour = RoomContour()
        stroke(contour, square.map { it * 2.0 })
        assertTrue(contour.finish(Vec3.ZERO))
        stroke(contour, listOf(square[0], square[2], square[1], square[3]))
        assertFalse(contour.finish(Vec3.ZERO))
        assertTrue(contour.error!!.contains("交叉"))
        contour.cancel()
        assertEquals(2.0, contour.clearance(Vec3.ZERO), 1e-9)
        stroke(contour, square.map { it * .1 })
        assertFalse(contour.finish(Vec3.ZERO))
    }

    @Test fun crossingRepairsOnlyTheConcaveLobeContainingTheUserAndRequiresConfirmation() {
        val contour = RoomContour()
        val crossing = listOf(floor(-2.0, -2.0), floor(2.0, 2.0), floor(.5, 2.0), floor(0.0, 1.0),
            floor(-.5, 2.0), floor(-2.0, 2.0), floor(2.0, -2.0))
        val head = floor(-.7, 1.5)
        stroke(contour, square.map { it * 3.0 })
        assertTrue(contour.finish(Vec3.ZERO))
        stroke(contour, crossing)
        assertFalse(contour.finish(head))
        assertTrue(contour.hasRepairPreview)
        assertEquals(3.0, contour.clearance(Vec3.ZERO), 1e-9)
        assertFalse(contour.confirmRepair(floor(0.0, -1.0)))
        assertTrue(contour.confirmRepair(head))
        assertTrue(contour.clearance(head) > 0.0)
        assertTrue(contour.clearance(floor(0.0, 1.5)) < 0.0)
        assertTrue(contour.clearance(floor(0.0, -1.0)) < 0.0)
    }

    @Test fun systemOuterContourKeepsConcavityAndAcceptsAnOptionalClosingPoint() {
        val raw = floatArrayOf(-2f,.1f,-2f, 2f,.1f,-2f, 2f,.1f,2f, 1f,.1f,2f,
            1f,.1f,0f, -1f,.1f,0f, -1f,.1f,2f, -2f,.1f,2f, -2f,.1f,-2f)
        val points = RoomContour.systemOutline(raw)!!
        assertEquals(8, points.size)
        assertEquals(-1.0, RoomContour.signedDistance(points, floor(0.0, 1.0)), 1e-6)
        assertEquals(1.0, RoomContour.signedDistance(points, floor(0.0, -1.0)), 1e-6)
        assertEquals(.1, points.first().y, 1e-6)
    }

    @Test fun invalidOrUnavailableSystemGeometryCannotBecomeAnActivityArea() {
        val good = floatArrayOf(0f,0f,0f, 1f,0f,0f, 1f,0f,1f, 0f,0f,1f)
        assertNull(RoomContour.systemOutline(null))
        assertNull(RoomContour.systemOutline(good.copyOf(10)))
        assertNull(RoomContour.systemOutline(good.clone().apply { this[5] = Float.NaN }))
        assertNull(RoomContour.systemOutline(good.clone().apply { this[4] = 2f }))
        assertNull(RoomContour.systemOutline(floatArrayOf(0f,0f,0f, 1f,0f,1f, 0f,0f,1f, 1f,0f,0f)))
        assertNull(RoomContour.systemOutline(floatArrayOf(0f,0f,0f, 1f,0f,1f, 2f,0f,2f)))
        assertEquals(4, RoomContour.systemOutline(good.copyOfRange(0,3) + good)!!.size)
    }

    @Test fun slightOvershootAfterReturningToTheStartStillClosesTheRealTrace() {
        val contour = RoomContour()
        stroke(contour, square, close = false)
        assertTrue(contour.add(square.first() + floor(.04, .01)))
        assertFalse(contour.add(square.first() + floor(.25, -.05)))
        assertTrue(contour.finish(Vec3.ZERO))
        assertEquals(1.0, contour.clearance(Vec3.ZERO), 1e-9)
    }

    @Test fun slowReturnAcrossTheStartRingClosesEvenBelowTheNormalSamplingDistance() {
        val contour = RoomContour()
        stroke(contour, square, close = false)
        val start = square.first()
        assertTrue(contour.add(start + floor(0.0, FloorInk.SNAP + .006)))
        assertFalse(contour.draftClosed)
        assertTrue(contour.add(start + floor(0.0, FloorInk.SNAP - .006)))
        assertTrue(contour.draftClosed)
        assertTrue(contour.finish(Vec3.ZERO))
    }

    @Test fun concaveNotchIsOutsideAndOnlyInteriorTravelCounts() {
        val contour = RoomContour()
        val u = listOf(floor(-2.0, -2.0), floor(2.0, -2.0), floor(2.0, 2.0), floor(.5, 2.0),
            floor(.5, 0.0), floor(-.5, 0.0), floor(-.5, 2.0), floor(-2.0, 2.0))
        stroke(contour, u)
        assertTrue(contour.finish(floor(0.0, -1.0)))
        assertEquals(-.5, contour.clearance(floor(0.0, 1.0)), 1e-9)
        assertEquals(.5, contour.clearance(floor(-1.0, 1.0)), 1e-9)
        val acrossNotch = contour.allowedMotion(floor(-1.0, 1.0), floor(1.0, 1.0))
        assertEquals(1.0, acrossNotch.x, 1e-9)
        assertEquals(Vec3.ZERO.lengthSquared(), contour.allowedMotion(floor(0.0, .5), floor(0.0, 1.5)).lengthSquared(), 1e-9)
        assertEquals(-.5, contour.allowedMotion(floor(0.0, 1.0), floor(-1.0, 1.0)).x, 1e-9)
    }

    @Test fun approachingMakesAnEyeLevelFenceAndLosingTrackingClearsTheGpuCopy() {
        val contour = RoomContour()
        stroke(contour, square.map { it * 1.5 })
        assertTrue(contour.finish(Vec3.ZERO))
        fun maxHeight(mesh: FloatArray) = mesh.indices.step(7).maxOf { mesh[it + 1] }
        assertTrue(maxHeight(contour.mesh(Vec3.ZERO)!!) < .12f)
        assertNull(contour.mesh(Vec3.ZERO))
        assertTrue(maxHeight(contour.mesh(floor(1.0, 0.0))!!) > .85f)
        assertTrue(maxHeight(contour.mesh(floor(1.3, 0.0))!!) > 1.50f)
        assertTrue(maxHeight(contour.mesh(floor(2.1, 0.0))!!) > 1.50f)
        assertTrue(contour.mesh(null)!!.isEmpty())
        assertNotNull(contour.mesh(floor(2.1, 0.0)))
        contour.clear()
        assertTrue(contour.mesh(Vec3.ZERO)!!.isEmpty())
        assertFalse(contour.ready)
    }

    @Test fun knownOriginChangePreservesRoomCoordinatesAndInvalidOneDropsMarks() {
        val contour = RoomContour()
        stroke(contour, square.map { it.copy(x = it.x * 2.0) })
        assertTrue(contour.finish(Vec3.ZERO))
        val head = floor(1.6, .1)
        assertEquals(.4, contour.clearance(head), 1e-9)
        val right = floor(0.0, -1.0)
        val back = floor(1.0, 0.0)
        val origin = Vec3(.5, -.2, -.3)
        val relative = head - origin
        contour.begin(0.0)
        contour.add(Vec3.ZERO)
        contour.rebase(origin, right, Vec3(0.0, 1.0, 0.0), back)
        assertFalse(contour.drawing)
        assertEquals(.4, contour.clearance(Vec3(relative.dot(right), relative.y, relative.dot(back))), 1e-9)
        contour.rebase(Vec3.ZERO, right, Vec3(1.0, 0.0, 0.0), back)
        assertFalse(contour.ready)
    }

    @Test fun handAndControllerRaysUseOnlyFiniteForwardFloorIntersections() {
        val origin = Vec3(.2, 1.0, 0.0)
        assertEquals(Vec3(.2, -.2, -1.2), RoomContour.floorTarget(origin, Vec3(0.0, -1.0, -1.0), -.2))
        assertNull(RoomContour.floorTarget(origin, Vec3(0.0, -.01, -1.0), 0.0))
        assertNull(RoomContour.floorTarget(origin, Vec3(0.0, 1.0, 0.0), 0.0))
        assertNull(RoomContour.floorTarget(origin, Vec3(Double.NaN, -1.0, 0.0), 0.0))
    }
}
