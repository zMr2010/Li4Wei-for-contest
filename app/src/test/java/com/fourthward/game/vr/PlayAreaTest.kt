package com.fourthward.game.vr

import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.Vec3
import org.junit.Assert.*
import org.junit.Test

class PlayAreaTest {
    private fun pose(x: Double = 0.0, z: Double = 0.0) = Vec3(x, 1.65, z)

    @Test fun physicalBoundaryPulsesOnceUntilThePlayerRetreatsOrLosesTracking() {
        val area = PlayArea()
        assertFalse(area.feedback(.28).pulse)
        assertTrue(area.feedback(.20).pulse)
        repeat(12) {
            assertFalse(area.feedback(.23).pulse)
            assertFalse(area.feedback(.19).pulse)
        }
        assertFalse(area.feedback(.34).pulse)
        assertTrue(area.feedback(.20).pulse)
        assertEquals(PlayArea.Feedback(0f, false), area.feedback(null))
        assertTrue(area.feedback(.17).pulse)
        assertFalse(area.feedback(-.2).pulse)
        assertEquals(PlayArea.Feedback(0f, false), area.feedback(Double.POSITIVE_INFINITY))
    }

    @Test fun reachingTheEdgeShowsTheFenceAndPulsesWithTheHeadStillInside() {
        val room = RoomContour()
        val area = PlayArea()
        val head = pose()
        room.begin(0.0)
        listOf(pose(-1.0, -1.0), pose(1.0, -1.0), pose(1.0, 1.0), pose(-1.0, 1.0), pose(-1.0, -1.0))
            .forEach { room.add(it) }
        assertTrue(room.finish(head))
        val reachedEdge = room.clearance(pose(.85))
        assertTrue(room.clearance(head) > 0.0)
        val fence = room.mesh(head, closestEdge = reachedEdge)!!
        assertTrue(fence.indices.step(7).any { fence[it + 1] > 1.5f })
        assertTrue(area.feedback(reachedEdge).pulse)
        assertFalse(area.feedback(reachedEdge).pulse)
        assertEquals(0f, area.feedback(room.clearance(head)).strength, 0f)
    }

    @Test fun confirmingAcrossTheRoomWhileCrouchedPreservesFeetHeadingAndLevel() {
        val entry = VrTrackingMath.head(floatArrayOf(1f, 1.65f, 2f, 0f, .7071068f, 0f, .7071068f))!!
        val space = VrTrackingMath.levelSpace(entry)
        val game = FourthwardGame()
        game.updateTrackedHead(space.localPosition(entry.position))
        game.move(Vec3(.23, 0.0, -.4))
        game.rotate(.43)
        val before = game.playerFootWorld()
        val angle = game.rotationDegrees
        val index = game.levelIndex
        // A different corner of the room, also exiting while crouched.
        val returned = Vec3(-2.4, .94, 4.2)
        val rebased = space.reanchored(returned, game.trackedHead)
        game.updateTrackedHead(rebased.localPosition(returned))
        assertEquals(0.0, (game.playerFootWorld() - before).length(), 1e-8)
        assertEquals(angle, game.rotationDegrees, 1e-9)
        assertEquals(index, game.levelIndex)
        assertFalse(game.completed)
        val subsequentStep = Vec3(-.05, .03, .01)
        assertEquals(space.localVector(subsequentStep), rebased.localVector(subsequentStep))
        assertEquals(0.0, (rebased.trackingPosition(game.trackedHead) - returned).length(), 1e-8)
        assertEquals(0f, rebased.worldModel[13], 0f)
        assertEquals(returned.y, game.playerWorld().z, 1e-8)
        val standing = returned.copy(y = 1.65)
        game.updateTrackedHead(rebased.localPosition(standing))
        assertEquals(standing.y, game.playerWorld().z, 1e-8)
        assertEquals(0.0, (game.playerFootWorld() - before).length(), 1e-8)
        game.updateTrackedHead(rebased.localPosition(standing + subsequentStep))
        assertEquals(subsequentStep.copy(y = 0.0).length(), (game.playerFootWorld() - before).length(), 1e-8)
        assertEquals(before.z, game.playerFootWorld().z, 1e-8)
    }
}
