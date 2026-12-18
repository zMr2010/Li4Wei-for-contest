package com.fourthward.game.vr

import com.fourthward.game.core.FingerLandmarks
import com.fourthward.game.core.HandLandmarks
import com.fourthward.game.core.Vec3
import org.junit.Assert.*
import org.junit.Test

class BoundaryStrokeTest {
    private val room = RoomContour()
    private val stroke = BoundaryStroke(room)
    private val head = Vec3(0.0, 1.65, 0.0)
    private val corners = listOf(Vec3(-1.0, 0.0, -1.0), Vec3(1.0, 0.0, -1.0),
        Vec3(1.0, 0.0, 1.0), Vec3(-1.0, 0.0, 1.0))

    private fun controller(target: Vec3, pressed: Boolean, side: Int = 1): FloatArray {
        val data = FloatArray(24)
        val offset = 8 + side * 8
        val origin = Vec3(.12, 1.20, -.2)
        val direction = (target - origin) * (1.0 / (target - origin).length())
        data[side] = 1f
        data[offset] = 1f
        listOf(origin.x, origin.y, origin.z, direction.x, direction.y, direction.z).forEachIndexed { i, v ->
            data[offset + i + 1] = v.toFloat()
        }
        data[offset + 7] = if (pressed) 1f else 0f
        return data
    }

    /** Optical index tip lies on the eye-to-floor ray; thumb movement alone changes pinch. */
    private fun hand(target: Vec3, pinching: Boolean) = hand(target, if (pinching) .018 else .08)

    private fun hand(target: Vec3, aperture: Double): HandLandmarks {
        val tip = head + (target - head) * .28
        fun finger(x: Double): FingerLandmarks {
            val end = tip + Vec3(x, 0.0, 0.0)
            return FingerLandmarks(end + Vec3(0.0, -.066, 0.0), end + Vec3(0.0, -.033, 0.0), end)
        }
        val thumb = finger(-aperture)
        return HandLandmarks(tip + Vec3(.02, -.14, 0.0), tip + Vec3(.02, -.10, 0.0),
            thumb, finger(0.0), finger(.02), finger(.04), finger(.06))
    }

    private fun sample(data: FloatArray = FloatArray(24), right: HandLandmarks? = null): Boolean {
        val pointers = listOf(stroke.controller(data, 1, 0.0), stroke.pointer(right, 1, head, .015, 0.0),
            stroke.controller(data, 0, 0.0), stroke.pointer(null, 0, head, .015, 0.0))
        return stroke.update(pointers, head, 0.0, elapsedSeconds = .015)
    }

    @Test fun eitherPackedControllerCanCloseAStrokeOnlyOnRelease() {
        for (side in 0..1) {
            stroke.reset()
            room.clear()
            sample(controller(corners.first(), false, side))
            for (point in corners) assertFalse(sample(controller(point, true, side)))
            assertFalse(room.ready)
            assertTrue(stroke.captured)
            // Final floor point arrives on the trigger-up sample.
            assertTrue(sample(controller(corners.first(), false, side)))
            assertTrue(room.ready)
            assertFalse(stroke.captured)
            assertEquals(1.0, room.clearance(head), .00001)
            assertFalse(sample(controller(corners.first(), false, side)))
        }
    }

    @Test fun alreadyHeldOrNewlyTrackedSourcesMustReleaseBeforeDrawing() {
        repeat(4) { assertFalse(sample(controller(corners.first(), true))) }
        assertFalse(stroke.captured)
        sample(controller(corners.first(), false))
        // Optical tracking begins with an existing pinch while a controller is idle.
        repeat(4) { sample(controller(corners.first(), false), hand(corners[1], true)) }
        assertFalse(stroke.captured)
        sample(right = hand(corners[1], false))
        sample(right = hand(corners[1], true))
        assertTrue(stroke.captured)
    }

    @Test fun lostTrackingRetainsACompletedDraftButCannotCommitOrHandItOff() {
        sample(controller(corners.first(), false))
        for (point in corners + corners.first()) sample(controller(point, true))
        assertTrue(stroke.captured)
        // A malformed packet that looks released must not stand in for a valid release.
        val lost = controller(corners.first(), false).also { it[18] = Float.NaN }
        assertFalse(sample(lost, hand(corners.first(), true)))
        assertFalse(room.ready)
        assertFalse(stroke.captured)
        assertEquals(BoundaryStroke.Phase.REVIEW, stroke.phase)
        assertTrue(stroke.canConfirm)
        assertNotNull(stroke.message)
        sample(controller(corners.first(), true), hand(corners.first(), true))
        assertFalse(stroke.captured)
        sample(controller(corners.first(), false), hand(corners.first(), false))
        assertFalse(room.ready)
        assertTrue(stroke.confirm(head))
        assertTrue(room.ready)
        assertNull(stroke.message)
    }

    @Test fun capturedReleaseCanCloseTheDraftWithoutAValidFloorTarget() {
        fun update(target: Vec3?, pressed: Boolean) = stroke.update(listOf(BoundaryStroke.Pointer(target, pressed)), head, 0.0)
        update(corners.first(), false)
        (corners + corners.first()).forEach { update(it, true) }
        assertEquals(BoundaryStroke.Phase.CLOSED, stroke.phase)
        assertTrue(update(null, false))
        assertTrue(room.ready)
    }

    @Test fun openStrokeCanResumeNearItsTailButMayNotBridgeAnUntrackedJump() {
        fun update(target: Vec3?) = stroke.update(listOf(target?.let { BoundaryStroke.Pointer(it, true) }), head, 0.0, .02)
        stroke.update(listOf(BoundaryStroke.Pointer(corners.first(), false)), head, 0.0)
        update(corners.first())
        update(corners[1])
        update(null)
        assertEquals(BoundaryStroke.Phase.INTERRUPTED, stroke.phase)
        assertEquals(2, room.pointCount)
        update(corners[1] + Vec3(0.0, 0.0, .10))
        assertEquals(BoundaryStroke.Phase.DRAWING, stroke.phase)
        assertEquals(3, room.pointCount)
        update(null)
        update(corners[2])
        assertTrue(stroke.message!!.contains("末端接画"))
        assertEquals(3,room.pointCount)
        assertFalse(stroke.captured)
        assertFalse(stroke.canConfirm)
        assertFalse(room.ready)
    }

    @Test fun externalInterruptionPreservesClosedDraftAndIgnoresUnobservedRelease() {
        sample(controller(corners.first(), false))
        (corners + corners.first()).forEach { sample(controller(it, true)) }
        stroke.interrupt()
        repeat(10) { stroke.interrupt(.2) }
        assertTrue(stroke.canConfirm)
        assertFalse(sample(controller(corners.first(), false)))
        assertFalse(room.ready)
        assertFalse(stroke.confirm(Vec3(2.0, head.y, 0.0)))
        assertTrue(stroke.canConfirm)
        assertTrue(stroke.confirm(head))
    }

    @Test fun shortStrokeShowsAnErrorAndCanImmediatelyBeRedrawn() {
        val a = corners.first()
        sample(controller(a, false))
        sample(controller(a, true))
        assertFalse(sample(controller(a, false)))
        assertNotNull(stroke.message)
        for (point in corners) sample(controller(point, true))
        assertTrue(sample(controller(a, false)))
        assertNull(stroke.message)
    }

    @Test fun rightControllerWinsSimultaneousPinchAndOwnsItsEntireStroke() {
        sample(controller(corners[0], false), hand(corners[1], false))
        val preview = checkNotNull(stroke.cursor)
        assertEquals(corners[0].x, preview.x, .00001)
        sample(controller(corners[0], true), hand(corners[1], true))
        val chosen = checkNotNull(stroke.cursor)
        assertEquals(corners[0].x, chosen.x, .00001)
        for (point in corners.drop(1)) {
            assertFalse(sample(controller(point, true), hand(corners[1], false)))
            assertTrue(stroke.captured)
        }
        assertTrue(sample(controller(corners[0], false), hand(corners[1], true)))
    }

    @Test fun leftControllerAlsoHasPriorityOverAnOpticalRightHand() {
        sample(controller(corners[0], false, side = 0), hand(corners[1], false))
        assertEquals(corners[0].x, stroke.cursor!!.x, .00001)
        sample(controller(corners[0], true, side = 0), hand(corners[1], true))
        assertTrue(stroke.captured)
        assertEquals(corners[0].x, stroke.cursor!!.x, .00001)
    }

    @Test fun opticalPinchFreehandTraceUsesTheFloorAndIgnoresControllerChanges() {
        val a = corners.first()
        sample(right = hand(a, false))
        sample(right = hand(a, true))
        for (i in corners.indices) {
            val start = corners[i]
            val end = corners[(i + 1) % corners.size]
            for (step in 1..8) {
                val p = start + (end - start) * (step / 8.0)
                assertFalse(sample(controller(a, step % 2 == 0), hand(p, true)))
                assertTrue(stroke.captured)
                assertEquals(p.x, stroke.cursor!!.x, 1e-8)
                assertEquals(p.z, stroke.cursor!!.z, 1e-8)
            }
        }
        assertTrue(sample(right = hand(a, false)))
        assertEquals(1.0, room.clearance(head), .001)
    }

    @Test fun slowOpticalReleaseKeepsTheClosedDraftAndCommitsOnce() {
        val a = corners.first()
        sample(right = hand(a, false))
        sample(right = hand(a, true))
        for (i in corners.indices) {
            val start = corners[i]
            val end = corners[(i + 1) % corners.size]
            for (step in 1..12) sample(right = hand(start + (end - start) * (step / 12.0), true))
        }
        for (distance in listOf(.023, .031, .037, .041, .043, .045)) {
            assertFalse(sample(right = hand(a, distance)))
            assertEquals(BoundaryStroke.Phase.CLOSED, stroke.phase)
        }
        assertTrue(sample(right = hand(a, .057)))
        assertFalse(sample(right = hand(a, .080)))
        assertEquals(1.0, room.clearance(head), .001)
    }

    @Test fun longDropoutNeedsANewPressButPreservesTheTraceUntilReplaced() {
        fun step(point:Vec3?,down:Boolean=true,dt:Double=.014) =
            stroke.update(listOf(point?.let { BoundaryStroke.Pointer(it,down) }),head,.0,dt)
        step(corners[0],false)
        step(corners[0]); step(corners[1])
        step(null,dt=.41)
        assertFalse(stroke.captured)
        assertEquals(2,room.pointCount)
        step(corners[2])
        assertFalse(stroke.captured)
        step(corners[1],false); step(corners[1])
        assertEquals(2,room.pointCount)
        step(corners[2]); step(corners[2],false)
        assertTrue(room.canResume)
        step(corners[2]); step(corners[3])
        assertTrue(step(corners[0],false))
        assertEquals(1.0,room.clearance(head),.0001)
        room.clear()
        step(corners[0],false); step(corners[0]); step(corners[1]); step(corners[1],false)
        step(corners[3])
        assertEquals(1,room.pointCount)
        assertFalse(room.ready)
    }

    @Test fun visibleThumbAndIndexUpdateTheFloorTipOnTheFirstSmallMotion() {
        val hidden=Vec3(Double.NaN,Double.NaN,Double.NaN)
        val gone=FingerLandmarks(hidden,hidden,hidden)
        for (side in 0..1) for (hz in listOf(60,72,90,120)) {
            stroke.reset()
            val dt=1.0/hz
            fun tick(offset:Double,pressed:Boolean,missingThumb:Boolean=false) {
                val at=corners.first()+Vec3(offset,.0,.0)
                val h=hand(at,pressed)
                val partial=h.copy(palm=hidden,wrist=hidden,thumb=if(missingThumb) gone else h.thumb,
                    middle=gone,ring=gone,little=gone)
                val point=stroke.pointer(partial,side,head,dt,.0)
                stroke.update(listOf(point),head,.0,dt)
                if(missingThumb) assertNull(point) else assertEquals(at.x,stroke.cursor!!.x,1e-8)
            }
            tick(.0,false)
            tick(.0,true)
            tick(.008,true)
            assertTrue(stroke.captured)
            assertEquals(1,room.pointCount)
            tick(.022,true)
            assertEquals(2,room.pointCount)
            tick(.029,false,true)
            assertFalse(room.ready)
            tick(.039,true)
            assertTrue(stroke.captured)
            assertFalse(room.ready)
        }
    }
}
