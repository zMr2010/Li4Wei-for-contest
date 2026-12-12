package com.fourthward.game.vr

import com.fourthward.game.core.FingerLandmarks
import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.HandLandmarks
import com.fourthward.game.core.SliceGeometry
import com.fourthward.game.core.TutorialLevels
import com.fourthward.game.core.Vec3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class InLevelTutorialTest {
    @Test fun walkingCueWaitsForThePlayerToSeeTheFlag() {
        val play = TutorialPlay("walk")
        repeat(8) { assertNull(play.frame(BACKWARD)) }
        assertNull(play.frame(FORWARD))
        assertEquals(TutorialCue.FLAG, play.frame(FORWARD))
        repeat(8) { assertNull(play.frame(FORWARD)) }
    }

    @Test fun lookingAroundForAHiddenFlagTriggersTheRotationInstruction() {
        val play = TutorialPlay("turn")
        repeat(64) { assertNull(play.frame(FORWARD)) }
        repeat(5) { frame -> assertNull(play.frame(scanHeading(frame))) }
        assertEquals(TutorialCue.SEARCH, play.frame(scanHeading(5)))
        repeat(8) { frame -> assertNull(play.frame(scanHeading(frame))) }
    }

    @Test fun palmDirectionCorrectionRequiresAnExtendedHandMovingSideways() {
        val play = TutorialPlay("turn")
        val cues = (0..10).map { play.frame(scanHeading(it)) }
        assertEquals(listOf(TutorialCue.SEARCH), cues.filterNotNull())

        repeat(8) { assertNull(play.frame(FORWARD, right = play.openRightHand(.1, palmForward = false))) }
        repeat(4) { index ->
            assertNull(play.frame(FORWARD, right = play.openRightHand(.1 + index * .04, palmForward = true)))
        }
        repeat(3) { index ->
            assertNull(play.frame(FORWARD, right = play.openRightHand(.1 + index * .04, palmForward = false)))
        }
        assertEquals(TutorialCue.PALM, play.frame(FORWARD, right = play.openRightHand(.22, palmForward = false)))
        assertNull(play.frame(FORWARD, right = play.openRightHand(.26, palmForward = false)))
    }

    @Test fun rotatingPastABrieflyVisibleFlagTriggersTheOvershootCue() {
        val play = TutorialPlay("turn")
        assertTrue(play.game.rotate(PI / 2))
        val towardFlag = play.flagHeading()
        assertNull(play.frame(towardFlag, rotated = PI / 2))
        assertNull(play.frame(towardFlag))
        assertTrue(play.game.rotate(.44))
        assertEquals(TutorialCue.OVERSHOT, play.frame(towardFlag, rotated = .44))
        assertNull(play.frame(towardFlag))
    }

    @Test fun lookingAwayDoesNotCountAsOvershootingAndApproachingPromptsThePlayerToWalk() {
        val play = TutorialPlay("turn")
        assertTrue(play.game.rotate(PI / 2))
        val towardFlag = play.flagHeading()
        assertNull(play.frame(towardFlag, rotated = PI / 2))
        assertNull(play.frame(towardFlag * -1.0))
        assertNull(play.frame(towardFlag))
        assertFalse(play.game.movePlanar(Vec3(.07, 0.0, -.05)).blocked)
        assertEquals(TutorialCue.APPROACH, play.frame(play.flagHeading()))
        assertNull(play.frame(play.flagHeading()))
    }

    @Test fun solidWallsHideTheFlagAndSeeingAnotherSideRecognizesTheBox() {
        val play = TutorialPlay("around")
        val inSlice = checkNotNull(SliceGeometry.sliceSphere(play.game.level.goal, play.game.frame))
        assertFalse(TutorialVisibility.flagInView(play.game, play.flagHeading(), inSlice))
        assertEquals("tutorial-wall", TutorialVisibility.wallInView(play.game, FORWARD))
        repeat(2) { assertNull(play.frame(FORWARD)) }
        assertEquals(TutorialCue.WALL, play.frame(FORWARD))
        assertFalse(play.game.movePlanar(Vec3(4.0, 0.0, 0.0)).blocked)
        assertFalse(play.game.movePlanar(Vec3(0.0, 0.0, -4.2)).blocked)
        val left = Vec3(-1.0, 0.0, 0.0)
        assertEquals("tutorial-wall-right", TutorialVisibility.wallInView(play.game, left))
        repeat(2) { assertNull(play.frame(left)) }
        assertEquals(TutorialCue.BOX, play.frame(left))
    }

    @Test fun rotationAcknowledgmentAndSeeingTheFlagInsideTheWallsAreSeparateCues() {
        val play = TutorialPlay("around")
        assertTrue(play.game.rotate(PI / 2))
        assertEquals(TutorialCue.ROTATION, play.frame(FORWARD, rotated = PI / 2))
        repeat(8) { assertNull(play.frame(FORWARD)) }

        assertFalse(play.game.movePlanar(Vec3(1.2, 0.0, 0.0)).blocked)
        play.game.resetAngle()
        assertFalse(play.game.movePlanar(Vec3(0.0, 0.0, -3.0)).blocked)
        assertTrue(play.game.rotate(PI / 2))
        assertFalse(play.game.movePlanar(Vec3(-1.2, 0.0, 0.0)).blocked)
        val towardFlag = play.flagHeading()
        repeat(2) { assertNull(play.frame(towardFlag)) }
        assertEquals(TutorialCue.THROUGH, play.frame(towardFlag))
        assertFalse(play.guide.finish())
    }

    @Test fun tutorialButtonCallsForAttentionOnlyAfterSixtySecondsWithoutProgress() {
        val play = TutorialPlay("walk")
        play.frame(BACKWARD)
        repeat(320) { play.frame(BACKWARD) }
        assertFalse(play.guide.needsAttention)
        assertFalse(play.game.movePlanar(Vec3(0.0, 0.0, -.4)).blocked)
        play.frame(BACKWARD)
        repeat(479) { play.frame(BACKWARD) }
        assertFalse(play.guide.needsAttention)
        play.guide.interruptTracking()
        assertFalse(play.guide.needsAttention)
        play.frame(BACKWARD)
        assertTrue(play.guide.needsAttention)
        play.guide.viewedSandbox()
        assertFalse(play.guide.needsAttention)
    }

    @Test fun twentySecondsAfterSeeingTheWallTheGuideOffersTheSandboxOnce() {
        val play = TutorialPlay("around")
        repeat(2) { assertNull(play.frame(FORWARD)) }
        assertEquals(TutorialCue.WALL, play.frame(FORWARD))
        repeat(159) { assertNull(play.frame(BACKWARD)) }
        play.guide.interruptTracking()
        assertEquals(TutorialCue.SHOW, play.frame(BACKWARD))
        repeat(8) { assertNull(play.frame(BACKWARD)) }
    }

    private class TutorialPlay(level: String) {
        val game = FourthwardGame(listOf(TutorialLevels.all().single { it.id == level }))
        val guide = InLevelTutorial(game)

        fun frame(forward: Vec3, rotated: Double = 0.0, right: HandLandmarks? = null): TutorialCue? =
            guide.update(.125, forward,
                VrTrackingMath.Pose(game.trackedHead, Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), forward * -1.0),
                right = right, rotatedRadians = rotated, canSpeak = true)

        fun openRightHand(x: Double, palmForward: Boolean): HandLandmarks {
            val palm = game.trackedHead + Vec3(x, -.15, -.52)
            val side = if (palmForward) -1.0 else 1.0
            fun point(across: Double, height: Double) = palm + Vec3(across * side, height - .035, 0.0)
            fun finger(baseX: Double, baseY: Double, tipX: Double, tipY: Double): FingerLandmarks {
                val base = point(baseX, baseY)
                val tip = point(tipX, tipY)
                return FingerLandmarks(base, base + (tip - base) * .45, tip, base + (tip - base) * .75)
            }
            return HandLandmarks(point(0.0, 0.0), palm,
                finger(.025, .014, .078, .057), finger(.026, .065, .026, .130),
                finger(.006, .070, .006, .145), finger(-.014, .065, -.019, .132),
                finger(-.032, .052, -.044, .106), Vec3(0.0, 0.0, side))
        }

        fun flagHeading(): Vec3 {
            val target = game.frame.local(game.level.goal.center) + Vec3(0.0, 1.0, 0.0)
            val toward = target - game.trackedHead
            return toward * (1.0 / toward.length())
        }
    }

    private fun scanHeading(sample: Int) = Vec3(sin(sample * .1), 0.0, -cos(sample * .1))

    private companion object {
        val FORWARD = Vec3(0.0, 0.0, -1.0)
        val BACKWARD = Vec3(0.0, 0.0, 1.0)
    }
}
