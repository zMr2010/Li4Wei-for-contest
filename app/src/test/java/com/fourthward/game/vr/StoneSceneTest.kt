package com.fourthward.game.vr

import com.fourthward.game.core.*
import kotlin.math.PI
import org.junit.Assert.*
import org.junit.Test

class StoneSceneTest {
    private val ahead = Vec3(.0, .0, -1.0)

    @Test fun theMovingRockRebuildsGeometryAndWalkingOnlyTranslatesTheSettledScene() {
        val game = FourthwardGame(listOf(trackLevel()))
        val cache = GameplayWorldMeshCache()
        val atStart = checkNotNull(cache.update(game).mesh)
        assertTrue(atStart.vertices.all { it.isFinite() })
        assertNull(cache.update(game).mesh)
        game.movePlanar(ahead * 1.9)
        val feet = game.playerFootWorld()
        val run = checkNotNull(game.stoneRun)
        assertNotNull(run.slide)
        repeat(8) {
            assertTrue(game.advanceStones(.1))
            val change = cache.update(game)
            assertEquals(Vec3.ZERO, change.translation)
            assertFalse(atStart.vertices.contentEquals(checkNotNull(change.mesh).vertices))
            assertEquals(feet, game.playerFootWorld())
        }
        assertNull(run.slide)
        game.movePlanar(ahead * .45)
        assertNull(cache.update(game).mesh)
        assertEquals(.45, cache.update(game).translation.z, 1e-8)
        game.restartLevel()
        assertArrayEquals(atStart.vertices, checkNotNull(cache.update(game).mesh).vertices, 0f)
    }

    @Test fun theThirdRequestedHintDrawsALocalTrailWithoutSolvingOrMoving() {
        val game = FourthwardGame(StoneCourses.levels())
        val cues = StalledGuidance()
        repeat(2) {
            game.requestHint()
            assertNull(cues.update(game, .08, true))
        }
        game.requestHint()
        val cue = cues.update(game, .08, true) as GuidanceCue.Walk
        assertEquals(ahead * 1.35, cue.delta)
        assertTrue(cues.reveal > 0.0)
        game.movePlanar(ahead * 3.2)
        assertTrue(cues.update(game, .08, true) is GuidanceCue.Turn)
        assertFalse(cues.rotationHintStarted)
        assertNull(cues.update(game, .08, false))
        game.rotate(PI / 2)
        val feet = game.playerFootWorld()
        val frame = game.frame
        val run = checkNotNull(game.stoneRun)
        assertTrue(run.hint(2, feet, frame, ahead)!!.startsWith("向右"))
        assertTrue(run.hint(2, feet, frame, ahead * -1.0)!!.startsWith("向左"))
        assertTrue(run.hint(2, feet, frame, Vec3(1.0, .0, .0))!!.startsWith("向前"))
        assertTrue((cues.update(game, .08, true) as GuidanceCue.Walk).delta.x > 1.0)
        game.requestHint()
        assertNull(cues.update(game, .08, true))
        assertEquals(feet, game.playerFootWorld())
        assertEquals(0, run.pushes)
        assertFalse(game.completed)
    }

    @Test fun captionsExpirePauseAndRestartWithoutAStationaryDesk() {
        val game = FourthwardGame(StoneCourses.levels())
        val caption = StoneCaption()
        fun read(shown: Boolean = true) = caption.update(game, .1, shown, ahead)
        assertEquals(game.level.stone!!.arrival,read())
        assertTrue(read()!!.contains("转动"))
        repeat(100) { assertNull(read(false)) }
        assertNotNull(read())
        repeat(62) { read() }
        assertNull(read())
        game.restartLevel()
        repeat(22) {
            game.movePlanar(ahead * .1)
            assertEquals("No misleading correction while approaching",game.level.stone!!.arrival,read())
        }
        game.movePlanar(ahead * 1.0)
        assertTrue(read()!!.contains("右手"))
        assertTrue(caption.update(game, .1, true, ahead, controller = true)!!.contains("右摇杆"))
        game.rotate(PI / 3)
        assertFalse(read()!!.contains("出现"))
        game.rotate(PI / 6)
        assertTrue(read()!!.contains("侧廊出现"))
        game.movePlanar(Vec3(3.2,.0,.0))
        assertTrue(read()!!.contains("绕到"))
        game.movePlanar(ahead * 3.2)
        assertTrue(read()!!.contains("推动"))
        game.movePlanar(Vec3(-2.0,.0,.0))
        assertTrue(game.stoneRun!!.slide != null)
        assertTrue(read()!!.contains("移开"))
        repeat(22) { game.advanceStones(.1); read() }
        assertTrue(read()!!.contains("回到"))
        game.movePlanar(Vec3(-game.playerFootWorld().y,.0,.0))
        assertTrue(read()!!.contains("往前走"))
        game.movePlanar(ahead*2.95)
        assertTrue(read()!!.contains("转动切片"))
        game.rotate(-PI/2)
        assertTrue(read()!!.contains("金旗"))
        game.requestHint()
        assertNotNull(read())
        game.restartLevel()
        assertEquals(game.level.stone!!.arrival, read())
        val sharedGround = VrSceneBuilder.buildReferences(game, false, UiThemeMode.LIGHT)
        assertTrue(sharedGround.planeFirstVertex > 0)
    }

    @Test fun backingAwayFromTheStoneClearsBlockedAdviceBeforeTheTimerExpires() {
        val game = FourthwardGame(StoneCourses.levels())
        val caption = StoneCaption()
        game.movePlanar(ahead * 8.0)
        assertTrue(caption.update(game, .01, true, ahead)!!.contains("推不动"))
        game.movePlanar(ahead * -1.45)
        game.rotate(PI / 2)
        assertTrue(caption.update(game, .01, true, ahead)!!.contains("出现"))
    }

    @Test fun obliqueCutsStayFiniteAcrossTheStoneGate() {
        for (level in StoneCourses.levels()) {
            val g = FourthwardGame(listOf(level))
            for (angle in listOf(0.0, 13.0, 41.0, 45.0, 76.0, 89.999, 90.0, 135.0, 270.0)) {
                g.rotate(Math.toRadians(angle) - g.frame.angleRadians)
                val mesh = VrSceneBuilder.buildWorld(g)
                assertTrue(level.id, mesh.vertices.size % 21 == 0 && mesh.vertices.all { it.isFinite() })
                assertTrue(mesh.annotationFirstVertex in 0..(mesh.vertices.size / 7))
                assertFalse(g.completed)
            }
        }
    }
}
