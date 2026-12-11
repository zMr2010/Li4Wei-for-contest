package com.fourthward.game.vr

import com.fourthward.game.core.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI

class StalledGuidanceTest {
    private fun game(id: String) = FourthwardGame(listOf(TutorialLevels.all().single { it.id == id }))

    private fun waitForHint(guide: StalledGuidance, game: FourthwardGame): GuidanceCue? {
        repeat(1810) { guide.update(game, .1, true) }
        return guide.update(game, .1, true)
    }

    @Test fun countsOnlyActiveTimeAndNewGroundPostponesTheCue() {
        val game = game("walk")
        val guide = StalledGuidance()
        repeat(1700) { assertNull(guide.update(game, .1, true)) }
        repeat(1000) { assertNull(guide.update(game, .1, false)) }
        game.movePlanar(Vec3(0.0, 0.0, -.55))
        repeat(1790) { assertNull(guide.update(game, .1, true)) }
        repeat(20) { guide.update(game, .1, true) }
        val cue = guide.update(game, .1, true) as GuidanceCue.Walk
        assertTrue(cue.delta.z < 0)
        game.movePlanar(Vec3(0.0, 0.0, -2.0))
        assertTrue(game.completed)
        assertNull(guide.update(game, .1, true))
    }

    @Test fun hiddenObjectiveIndicatesTurningBeforeItSuggestsWalking() {
        val game = game("turn")
        val guide = StalledGuidance()
        val turn = waitForHint(guide, game) as GuidanceCue.Turn
        assertEquals(1.0, turn.direction, 0.0)
        game.rotate(PI / 2)
        repeat(3) { guide.update(game, .1, true) }
        val walk = guide.update(game, .1, true) as GuidanceCue.Walk
        assertTrue(walk.delta.x > 0 && walk.delta.z < 0)
    }

    @Test fun observationProgressHidesTheRotationCueAndRestartsTheClock() {
        val game = game("hypersphere")
        game.rotate(PI / 2)
        val guide = StalledGuidance()
        val turn = waitForHint(guide, game) as GuidanceCue.Turn
        assertEquals(-1.0, turn.direction, 0.0)
        game.rotate(-PI / 2)
        repeat(9) { game.tickObservation(.1) }
        assertEquals(1, game.observationStep)
        assertNull(guide.update(game, .1, true))
    }

    @Test fun authoredBendsLeadThroughOpeningsAndCheckpointsUsingOnlyLegalMoves() {
        for (id in listOf("around", "crossed-portals", "hidden-gallery", "beacon-home", "motion-follow")) {
            val game = game(id)
            val guide = StalledGuidance()
            repeat(4) {
                waitForHint(guide, game)
                for (i in 0..180) {
                    when (val cue = guide.update(game, .25, true)) {
                        null -> break
                        is GuidanceCue.Turn -> game.rotate(cue.direction * PI / 36)
                        is GuidanceCue.Walk -> {
                            val result = game.move(cue.delta * .7)
                            assertFalse("Blocked in ${id} at ${game.playerFootWorld()}", result.blocked)
                        }
                    }
                    if (game.completed) break
                }
            }
            assertTrue("Unfinished ${id} at ${game.playerFootWorld()} (${game.completedCheckpointIds})", game.completed)
        }
    }

    @Test fun respawningAtTheSameGateDoesNotRestartTheThreeMinutes() {
        val game = game("motion-drift")
        val effects = VrWorldEffects()
        repeat(1700) { effects.frame(game, .1, true, true) }
        val baseline = effects.frame(game, .1, true, true).size
        game.movePlanar(Vec3(0.0, 0.0, -3.0))
        assertEquals(1L, game.deathCount)
        repeat(120) { effects.frame(game, .1, true, true, sceneRevision = 1L) }
        assertTrue(effects.frame(game, .1, true, true, sceneRevision = 1L).size > baseline)
    }

    @Test fun worldBufferContainsFaintStrokesEvenWhenExitIsOutsideTheSlice() {
        val game = game("turn")
        val effects = VrWorldEffects()
        repeat(1790) { assertTrue(effects.frame(game, .1, true, true).isEmpty()) }
        repeat(40) { effects.frame(game, .1, true, true) }
        val strokes = effects.frame(game, .1, true, true)
        assertTrue(strokes.isNotEmpty())
        assertEquals(5 * 6 * 7, strokes.size) // Five single-sheet dashes, each with two triangles.
        assertTrue(strokes.indices.step(7).all { strokes[it + 6] in .01f.. .18f })
        assertTrue(strokes.indices.step(7).all { kotlin.math.abs(strokes[it + 1] - .045f) < .0001f })
        assertTrue(effects.frame(game, .1, true, true, sceneRevision = 1L).isEmpty())
    }
}
