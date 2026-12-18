package com.fourthward.game.core

import kotlin.math.PI
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class StoneTraversalTest {
    private val levels = StoneCourses.levels()
    // Independent walks, not commands in the application. X/x and Y/y are opposite sidesteps.
    private val route = "FYFyFX"

    private fun walk(game: FourthwardGame, route: String, tracked: Boolean = false, otherWay: Boolean = false) {
        fun advance(delta: Vec3) {
            if (tracked) game.updateTrackedHead(game.trackedHead + delta) else game.movePlanar(delta)
        }
        for ((i, key) in route.withIndex()) {
            val where = "${game.level.id} step $i $key from ${game.playerFootWorld()}"
            val run = checkNotNull(game.stoneRun)
            val d = Passage.entries.single { it.mark == key }
            val origin = game.playerFootWorld()
            val to = origin + d.unit * StoneWorld.SPAN
            assertFalse(where, game.completed)
            if (d.axis != 2) {
                val angle = d.axis * PI / 2 + if (otherWay) PI else .0
                game.rotate(Math.IEEEremainder(angle - game.frame.angleRadians, PI * 2))
                assertFalse(where, game.lastMotionBlocked)
                assertEquals(where, .0, (game.playerFootWorld() - origin).length(), 1e-7)
            }
            val delta = Vec3(d.unit.dot(game.frame.right), 0.0, d.unit.w)
            val pushes = run.pushes
            advance(delta * StoneWorld.SPAN)
            if (run.slide != null) {
                val atContact = game.playerFootWorld()
                assertEquals(where, pushes + 1, run.pushes)
                assertTrue(where, (to - atContact).length() in 1.75..1.81)
                assertFalse(game.advanceStones(.1, active = false))
                assertEquals(.0, run.slide!!.progress, .0)
                repeat(20) { game.advanceStones(.05) }
                assertNull(where, run.slide)
                assertEquals(where, atContact, game.playerFootWorld())
                advance(delta * (to - atContact).length())
            }
            if (!game.completed) assertEquals(where, .0, (game.playerFootWorld() - to).length(), 1e-6)
        }
    }

    @Test fun actualVirtualAndTrackedWalksReachEveryExitWithOneSave() {
        for (tracked in listOf(false, true)) {
            var saves = 0
            val game = FourthwardGame(listOf(levels.single())) { saves++ }
            game.updateTrackedHead(Vec3(.25, if (tracked) 1.26 else 1.85, -.13))
            assertFalse(game.locomotionLocked)
            assertNull(game.foldRun)
            walk(game, route, tracked, otherWay = tracked)
            val run = checkNotNull(game.stoneRun)
            assertTrue(game.level.id, game.completed)
            assertEquals(1, run.pushes)
            assertTrue((game.playerFootWorld() - game.level.goal.center).length() <= .841)
            assertEquals(1, saves)
            game.restartLevel()
            assertEquals(run.course.stones, game.stoneRun!!.stones)
            assertEquals(Vec4.ZERO, game.playerFootWorld())
            assertFalse(game.completed)
            assertEquals(1, saves)
        }
    }

    @Test fun rotationsTimePassageAndAllHintTiersCannotShiftAStoneOrFinish() {
        for (level in levels) {
            val game = FourthwardGame(listOf(level))
            val run = checkNotNull(game.stoneRun)
            repeat(24) {
                game.rotate(PI / 12)
                game.requestHint()
                assertFalse(game.advanceStones(2.0))
                assertFalse(game.flipFold())
                assertEquals(.0, game.playerFootWorld().length(), 1e-8)
                assertFalse(game.completed)
                assertEquals(0, run.pushes)
                assertEquals(level.stone!!.stones, run.stones)
            }
        }
    }

    @Test fun blockedFaceAndDistantTrackedSampleCannotMoveAStoneThroughAWall() {
        val g = FourthwardGame(listOf(levels[0]))
        g.updateTrackedHead(g.trackedHead)
        g.updateTrackedHead(g.trackedHead + Vec3(.0, .0, -12.0))
        assertTrue(g.physicalContact)
        assertEquals(0, g.stoneRun!!.pushes)
        assertEquals(-4.64, g.playerFootWorld().w, .01)
        assertFalse(g.completed)
        assertTrue(g.updateTrackedHead(g.trackedHead + Vec3(0.0, 0.0, .3)).changed)
        assertFalse(g.physicalContact)
        g.restartLevel()
        g.movePlanar(Vec3(0.0, 0.0, -20.0))
        assertTrue(g.lastMotionBlocked)
        assertEquals(0, g.stoneRun!!.pushes)
        assertTrue(abs(g.playerFootWorld().w) < 4.65)
    }
}
