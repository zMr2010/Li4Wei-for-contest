package com.fourthward.game.vr

import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.TutorialLevels
import com.fourthward.game.core.Vec3
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class StalledGuidanceTest {
    private fun game(id: String) = FourthwardGame(listOf(TutorialLevels.all().single { it.id == id }))

    private fun pace(game: FourthwardGame, samples: Int, sample: (Int) -> Unit) {
        var offset = 0.0
        repeat(samples) { index ->
            val next = .36 * sin(2.0 * PI * (index + 1) / 30.0)
            val movement = game.movePlanar(Vec3(next - offset, 0.0, 0.0))
            assertFalse(movement.blocked)
            offset = next
            sample(index)
        }
    }

    @Test fun idleAndTinyTrackingMovementsDoNotTriggerHelp() {
        val game = game("walk")
        val guide = StalledGuidance()
        repeat(600) { assertNull(guide.update(game, .1, true)) }
        repeat(600) { frame ->
            game.movePlanar(Vec3(if (frame % 2 == 0) .01 else -.01, 0.0, 0.0))
            assertNull(guide.update(game, .1, true))
        }
    }

    @Test fun pacingNeedsFortyFiveActiveSecondsAndDotsRemainUntilLeavingTheArea() {
        val game = game("walk")
        val guide = StalledGuidance()
        pace(game, 300) { assertNull(guide.update(game, .1, true)) }
        repeat(600) { assertNull(guide.update(game, .1, false)) }
        pace(game, 145) { assertNull(guide.update(game, .1, true)) }
        pace(game, 10) { guide.update(game, .1, true) }

        val hint = guide.update(game, .1, true) as GuidanceCue.Walk
        assertTrue(hint.delta.z < 0)
        repeat(100) { assertTrue(guide.update(game, .1, true) is GuidanceCue.Walk) }
        game.movePlanar(Vec3(0.0, 0.0, -.4))
        repeat(3) { assertTrue(guide.update(game, .1, true) is GuidanceCue.Walk) }

        game.movePlanar(Vec3(0.0, 0.0, -.55))
        repeat(3) { guide.update(game, .1, true) }
        assertNull(guide.update(game, .1, true))
        assertFalse(game.completed)
    }

    @Test fun meaningfulNewProgressRestartsThePacingTimer() {
        val game = game("walk")
        val guide = StalledGuidance()
        pace(game, 300) { assertNull(guide.update(game, .1, true)) }
        game.movePlanar(Vec3(0.0, 0.0, -.55))
        pace(game, 449) { assertNull(guide.update(game, .1, true)) }
        pace(game, 10) { guide.update(game, .1, true) }
        assertTrue(guide.update(game, .1, true) is GuidanceCue.Walk)
    }

    @Test fun hiddenObjectiveSendsOneRotationCueThenShowsWalkingDirections() {
        val game = game("turn")
        val guide = StalledGuidance()
        var prompts = 0
        var cue: GuidanceCue? = null
        pace(game, 480) {
            cue = guide.update(game, .1, true)
            if (guide.rotationHintStarted) prompts++
        }
        assertEquals(1, prompts)
        assertEquals(1.0, (cue as GuidanceCue.Turn).direction, 0.0)
        game.rotate(PI / 2)
        repeat(3) { guide.update(game, .1, true) }
        val walk = guide.update(game, .1, true) as GuidanceCue.Walk
        assertTrue(walk.delta.x > 0 && walk.delta.z < 0)
    }

    @Test fun crossingIntoTheNextCheckpointClearsThePreviousPrompt() {
        val game = game("crossed-portals")
        val guide = StalledGuidance()
        game.rotate(PI / 2)
        game.movePlanar(Vec3(1.4, 0.0, -1.3))
        pace(game, 480) { guide.update(game, .1, true) }
        val walk = guide.update(game, .1, true) as GuidanceCue.Walk
        assertTrue(walk.delta.z < 0)
        assertFalse(game.movePlanar(Vec3(0.0, 0.0, -1.5)).blocked)
        assertEquals(setOf("amber-door"), game.completedCheckpointIds)
        assertNull(guide.update(game, .1, true))
    }

    @Test fun retryAtTheSameMovingGateRetainsTheWanderingTime() {
        val game = game("motion-drift")
        val effects = VrWorldEffects()
        repeat(20) { effects.frame(game, .1, true, true) }
        val baseline = effects.frame(game, .1, true, true).size
        pace(game, 330) { effects.frame(game, .1, true, true) }
        game.movePlanar(Vec3(0.0, 0.0, -3.0))
        assertEquals(1L, game.deathCount)
        pace(game, 150) { effects.frame(game, .1, true, true, sceneRevision = 1L) }
        assertTrue(effects.frame(game, .1, true, true, sceneRevision = 1L).size > baseline)
    }

    @Test fun yellowDotsDescribeAHiddenObjectiveAndClearOnSceneRestart() {
        val game = game("turn")
        val effects = VrWorldEffects()
        pace(game, 440) { assertTrue(effects.frame(game, .1, true, true).isEmpty()) }
        pace(game, 40) { effects.frame(game, .1, true, true) }
        val dots = effects.frame(game, .1, true, true)
        assertEquals(7 * 10 * 3 * 7, dots.size)
        assertTrue(dots.indices.step(7).all { dots[it + 3] == 1f && dots[it + 4] > dots[it + 5] })
        assertTrue(dots.indices.step(7).any { dots[it + 6] >= .7f })
        assertTrue(dots.indices.step(7).all { abs(dots[it + 1] - .045f) < .0001f })
        assertTrue(effects.frame(game, .1, true, true, sceneRevision = 1L).isEmpty())
    }
}
