package com.fourthward.game.vr

import com.fourthward.game.core.HandSwipeRotationState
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

    @Test fun everyPracticeStepHasASeparateSkipTarget() {
        for (step in HandSetup.Step.entries) {
            val layout = HandSetup.layout(step)
            val skip = layout.buttons.single { it.action == PalmAction.BACK }
            val x = (skip.left + skip.right) / 2
            val y = (skip.top + skip.bottom) / 2
            assertEquals(step.name, PalmAction.BACK, layout.hitTest(x, y))
        }
        assertTrue(HandSetup.start.buttons.any { it.action == PalmAction.SELECT_CONTROLLER })
        assertEquals(HandSetup.practice.buttons.filter { it.action == PalmAction.BACK },
            HandSetup.skipFromPractice.buttons)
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
