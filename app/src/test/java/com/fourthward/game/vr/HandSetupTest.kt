package com.fourthward.game.vr

import com.fourthward.game.core.HandSwipeRotationState
import com.fourthward.game.core.InputFrame
import com.fourthward.game.core.PalmAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandSetupTest {
    @Test fun freshOrUnknownPreferenceStartsWithRemotePinchAndSavedModesArePreserved() {
        assertEquals(HandInteractionMode.PINCH, HandSetup.startingMode(null))
        assertEquals(HandInteractionMode.PINCH, HandSetup.startingMode("unknown"))
        for (mode in HandInteractionMode.entries) {
            assertEquals(mode, HandSetup.startingMode(mode.name))
            assertEquals(HandSetup.Step.SUMMON, HandSetup().step)
        }
        assertNull(HandSetup.startingMode("CONTROLLER"))
    }

    @Test fun onlyReturningPlayersMaySkipAndEveryReturningPracticeStepHasASeparateSkipTarget() {
        assertFalse(HandSetup.maySkip(previousLaunch = false, returning = false, storedMode = null))
        assertFalse(HandSetup.maySkip(previousLaunch = false, returning = false, storedMode = "invalid"))
        assertTrue(HandSetup.maySkip(previousLaunch = true, returning = false, storedMode = null))
        assertTrue(HandSetup.maySkip(previousLaunch = false, returning = true, storedMode = null))
        assertTrue(HandSetup.maySkip(previousLaunch = false, returning = false, storedMode = "PINCH"))

        val exerciseFrames = listOf(
            VrHandControls.Frame(opened = true),
            VrHandControls.Frame(action = PalmAction.CONTEXT, clickedByPinch = true),
            VrHandControls.Frame(action = PalmAction.CONTEXT),
            VrHandControls.Frame(action = PalmAction.CONTEXT, clickedByDwell = true),
            VrHandControls.Frame(closed = true),
            VrHandControls.Frame(forwardMeters = .06),
            VrHandControls.Frame(rotation = HandSwipeRotationState(true, Math.toRadians(13.0))),
        )
        val newPlayer = HandSetup()
        val returningPlayer = HandSetup(canSkip = true)
        fun checkSkipTarget() {
            val layout = returningPlayer.layout()
            val skip = layout.buttons.single { it.action == PalmAction.BACK }
            val x = (skip.left + skip.right) / 2
            val y = (skip.top + skip.bottom) / 2
            assertEquals(returningPlayer.step.name, PalmAction.BACK, layout.hitTest(x, y))
            assertNull(newPlayer.layout().hitTest(x, y))
        }
        exerciseFrames.forEach { frame ->
            checkSkipTarget()
            assertTrue(newPlayer.apply(frame))
            assertTrue(returningPlayer.apply(frame))
        }
        checkSkipTarget()
        newPlayer.begin(controller = true)
        returningPlayer.begin(controller = true)
        checkSkipTarget()
        assertTrue(newPlayer.apply(InputFrame(moveForwardMeters = .06)))
        assertTrue(returningPlayer.apply(InputFrame(moveForwardMeters = .06)))
        checkSkipTarget()

        assertTrue(HandSetup.start.buttons.any { it.action == PalmAction.SELECT_CONTROLLER })
        assertEquals(HandSetup.practice.buttons.filter { it.action == PalmAction.BACK },
            HandSetup.skipFromPractice.buttons)
    }

    @Test fun controllerOrKeyboardPlayersCanCompleteStartupPracticeWithTheirOwnControls() {
        val setup = HandSetup()
        setup.begin(controller = true)
        assertEquals(HandSetup.Step.CONTROLLER_WALK, setup.step)
        assertFalse(setup.apply(InputFrame(thetaRadians = 1.0)))
        assertFalse(setup.apply(VrHandControls.Frame(forwardMeters = 1.0)))
        assertFalse(setup.apply(InputFrame(moveForwardMeters = .02)))
        assertTrue(setup.apply(InputFrame(moveRightMeters = .04)))
        assertEquals(HandSetup.Step.CONTROLLER_ROTATE, setup.step)
        assertFalse(setup.apply(InputFrame(moveForwardMeters = 1.0)))
        assertTrue(setup.apply(InputFrame(thetaRadians = -.11)))
        setup.begin(controller = false)
        assertEquals(HandSetup.Step.SUMMON, setup.step)
    }

    @Test fun practiceRequiresEachRecognizedGestureBeforeChoosingThePreference() {
        val setup = HandSetup()
        val button = VrHandControls.Frame(action = PalmAction.CONTEXT)
        assertFalse(setup.apply(button))
        assertTrue(setup.apply(VrHandControls.Frame(opened = true)))
        assertEquals(HandInteractionMode.PINCH, setup.step.mode)

        assertFalse(setup.apply(button))
        assertTrue(setup.apply(button.copy(clickedByPinch = true)))
        assertEquals(HandInteractionMode.POKE, setup.step.mode)
        assertFalse(setup.apply(button.copy(clickedByDwell = true)))
        assertTrue(setup.apply(button))
        assertEquals(HandInteractionMode.DWELL, setup.step.mode)
        assertFalse(setup.apply(button.copy(clickedByPinch = true)))
        assertTrue(setup.apply(button.copy(clickedByDwell = true)))

        assertTrue(setup.apply(VrHandControls.Frame(closed = true)))
        assertFalse(setup.apply(VrHandControls.Frame(forwardMeters = .02)))
        assertTrue(setup.apply(VrHandControls.Frame(forwardMeters = .04)))
        assertFalse(setup.apply(VrHandControls.Frame(rotation = HandSwipeRotationState(active = true))))
        assertTrue(setup.apply(VrHandControls.Frame(rotation = HandSwipeRotationState(true, Math.toRadians(-13.0)))))
        assertEquals(HandSetup.Step.CHOICE, setup.step)
        assertEquals(setOf(HandInteractionMode.PINCH, HandInteractionMode.POKE, HandInteractionMode.DWELL),
            HandSetup.choices.buttons.mapNotNull { HandSetup.selection(it.action) }.toSet())
    }
}
