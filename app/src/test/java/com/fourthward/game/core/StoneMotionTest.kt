package com.fourthward.game.core

import kotlin.math.PI
import org.junit.Assert.*
import org.junit.Test

class StoneMotionTest {
    private val swipe = StoneSwipe()
    private var angle = .0

    private fun turn(degrees: Double) {
        val hand = HandSwipeRotationState(active = true, deltaRadians = Math.toRadians(degrees))
        angle += swipe.step(angle, hand, .012)
    }
    private fun lift(seconds: Double) {
        assertEquals(.0, swipe.step(angle, HandSwipeRotationState(), seconds), .0)
    }

    @Test fun aWindUpCannotLockTheStartingCutAndNoMotionIsSuppliedForAPlayer() {
        turn(22.0)
        turn(-25.0)
        assertEquals(-3.0, Math.toDegrees(angle), 1e-8)
        repeat(5) { turn(-21.0) }
        assertEquals(-90.0, Math.toDegrees(angle), 1e-8)
        lift(.3)
        turn(10.7) // trailing swing of a lowering hand
        assertEquals(-90.0, Math.toDegrees(angle), 1e-8)
        lift(.6)
        turn(8.0)
        assertEquals(-82.0, Math.toDegrees(angle), 1e-8)
        lift(.7)
        assertEquals(-82.0, Math.toDegrees(angle), 1e-8)
    }

    @Test fun consecutiveStrokesContinueInEitherDirectionAndReversalsReleaseTheStop() {
        repeat(4) {
            repeat(8) { turn(20.0) }
            assertEquals((it + 1) * 90.0, Math.toDegrees(angle), 1e-8)
            lift(.2)
        }
        turn(-26.0)
        assertTrue(Math.toDegrees(angle) in 340.0..355.0)
        swipe.reset()
        turn(-18.0)
        assertTrue(Math.toDegrees(angle) in 322.0..337.0)
    }

    @Test fun anOffAxisWalkAndOffCentreApproachCanStillTakeTheFlank() {
        for (offset in listOf(-.45, .45)) for (error in listOf(-6.0, 6.0)) {
            val game = FourthwardGame(StoneCourses.levels())
            val run = checkNotNull(game.stoneRun)
            fun move(x: Double = .0, w: Double = .0) {
                val r = game.movePlanar(Vec3(x, .0, w))
                assertFalse("offset=$offset angle=$error feet=${game.playerFootWorld()}", r.blocked)
            }
            move(offset, -3.0)
            val angle = Math.toRadians(90 + error)
            game.rotate(angle)
            move(3.2)
            move(.0, -3.6)
            move(-2.2, .12)
            assertEquals(1, run.pushes)
            val start = game.playerFootWorld()
            val s = checkNotNull(run.slide)
            assertTrue(run.blocks(s.destination.center, s.destination.center, game.playerRadius))
            assertTrue(run.advance(.09))
            assertTrue(run.slide!!.center.y < s.center.y)
            repeat(8) { run.advance(.1) }
            assertEquals(start, game.playerFootWorld())
            assertFalse(run.blocks(s.from.center, s.from.center, game.playerRadius))
            assertTrue(run.blocks(s.destination.center, s.destination.center, game.playerRadius))
            move(-game.playerFootWorld().y / game.frame.right.y)
            game.rotate(-angle)
            move(w = -3.12)
            move(3.80)
            assertTrue(game.completed)
        }
    }

    @Test fun blockedTrackHasItsOwnReadingAndDoesNotMoveEitherNeighbour() {
        val run = StoneRun(testTrack(jammed = true))
        val at = run.course.stones.first()
        val center = at.center
        assertEquals(StoneRun.Face.JAMMED, run.face(at, Passage.FAR))
        assertFalse(run.contact(center + Vec4.W * 1.77, center + Vec4.W * 1.75, .22))
        assertTrue(run.contact!!.contains("另一块"))
        assertNull(run.slide)
        assertEquals(run.course.stones, run.stones)
        assertEquals(0, run.pushes)
    }

    @Test fun aControlledSweepCannotClipThroughACornerOrReachTheGoalWithoutChangingCut() {
        val game = FourthwardGame(StoneCourses.levels())
        game.rotate(PI / 4)
        game.movePlanar(Vec3(.0, .0, -3.2))
        val stopped = game.movePlanar(Vec3(8.0, .0, .0))
        assertTrue(stopped.blocked)
        val at = game.playerFootWorld()
        assertTrue(at.x < 1.3 && at.y < 1.3)
        assertFalse(game.completed)
        assertEquals(0, game.stoneRun!!.pushes)
        assertTrue(game.rotate(-PI / 4))
        assertEquals(.0, (game.playerFootWorld() - at).length(), 1e-7)
    }
}
