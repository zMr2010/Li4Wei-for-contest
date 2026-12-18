package com.fourthward.game.core

import kotlin.math.hypot
import org.junit.Assert.*
import org.junit.Test

class InputStateTest {
    private fun input() = InputState().apply { setEnabled(true) }
    private val now = 1_000_000_000L

    @Test fun bothSticksAreContinuousUntilReleaseAndNeverAddElevation() {
        val state = input()
        val neutral = InputControllerState(leftConnected = true, rightConnected = true)
        state.controller(neutral.copy(leftX = 1.0, leftY = -1.0, rightX = -1.0), now)
        repeat(3) {
            val moving = state.frame(.05, now + it * 50_000_000L)
            assertEquals(.075, hypot(moving.moveRightMeters, moving.moveForwardMeters), 1e-10)
            assertTrue(moving.moveRightMeters > 0.0 && moving.moveForwardMeters < 0.0)
            assertEquals(-.05, moving.thetaRadians, 1e-10)
            assertEquals(0.0, moving.moveUpMeters, 0.0)
        }
        state.controller(neutral, now + 150_000_000L)
        assertEquals(InputFrame(), state.frame(.05, now + 150_000_000L))
    }

    @Test fun eachControllerButtonHasExactlyOneCommandPerPress() {
        val neutral = InputControllerState(leftConnected = true, rightConnected = true)
        val controls = listOf(
            neutral.copy(menu = true) to InputCommand.TOGGLE_DEBUG_PANEL,
            neutral.copy(activate = true) to InputCommand.ACTIVATE_CONTROL,
            neutral.copy(reset = true) to InputCommand.RESET_ANGLE,
            neutral.copy(reference = true) to InputCommand.TOGGLE_REFERENCE,
            neutral.copy(restart = true) to InputCommand.RESTART_LEVEL,
            neutral.copy(nextLevel = true) to InputCommand.NEXT_LEVEL,
            neutral.copy(selectNext = true) to InputCommand.SELECT_NEXT_CONTROL,
        )
        assertEquals(InputCommand.entries.toSet(), controls.map { it.second }.toSet())
        for ((sample, command) in controls) {
            val state = input()
            state.controller(sample, now)
            assertEquals(listOf(command), state.frame(.02, now).commands)
            state.controller(sample, now + 1)
            assertEquals(InputFrame(), state.frame(.02, now + 1))
            state.controller(neutral, now + 2)
            state.controller(sample, now + 3)
            assertEquals(listOf(command), state.frame(.02, now + 3).commands)
        }
    }

    @Test fun oppositeHandsCanActIndependentlyBetweenFrames() {
        val state = input()
        val both = InputControllerState(leftConnected = true, rightConnected = true)
        state.controller(both.copy(menu = true), now)
        state.controller(both.copy(menu = true, activate = true), now + 1)
        assertEquals(listOf(InputCommand.TOGGLE_DEBUG_PANEL, InputCommand.ACTIVATE_CONTROL),
            state.frame(.02, now + 1).commands)
        state.controller(both.copy(leftConnected = false, menu = true, activate = true), now + 2)
        assertEquals(InputFrame(), state.frame(.02, now + 2))
    }

    @Test fun losingFocusDropsHeldSticksAndQueuedActions() {
        val state = input()
        val moving = InputControllerState(leftConnected = true, leftY = 1.0, menu = true,
            rightConnected = true, rightX = 1.0, reset = true)
        state.controller(moving, now)
        state.setEnabled(false)
        state.controller(moving, now + 1)
        state.setEnabled(true)
        assertEquals(InputFrame(), state.frame(.05, now + 2))
    }

    @Test fun deltaTimeIsFiniteNonnegativeAndBounded() {
        val state = input()
        state.controller(InputControllerState(rightConnected = true, rightX = 1.0), now)
        assertEquals(0.0, state.frame(Double.NaN, now).thetaRadians, 0.0)
        assertEquals(0.0, state.frame(-0.1, now).thetaRadians, 0.0)
        assertEquals(0.05, state.frame(10.0, now).thetaRadians, 1e-10)
    }

    @Test fun radialDeadzoneRejectsDriftAndPreservesDirection() {
        val state = input()
        state.controller(InputControllerState(leftConnected = true, leftX = 0.1, leftY = 0.1), now)
        assertEquals(InputFrame(), state.frame(0.05, now))
        state.controller(InputControllerState(leftConnected = true, leftX = 1.0, leftY = 1.0), now)
        val moving = state.frame(0.05, now)
        assertEquals(0.075, hypot(moving.moveRightMeters, moving.moveForwardMeters), 1e-10)
        assertEquals(moving.moveForwardMeters, moving.moveRightMeters, 1e-10)
    }

    @Test fun missingOrStaleControllersCannotKeepMoving() {
        val state = input()
        state.controller(InputControllerState(leftConnected = true, leftY = 1.0, rightConnected = true, rightX = 1.0), now)
        assertTrue(state.frame(0.05, now).thetaRadians > 0.0)
        assertEquals(InputFrame(), state.frame(0.05, now + 350_000_001L))
        state.controller(InputControllerState(leftConnected = true, leftY = 1.0), now)
        state.controller(null, now)
        assertEquals(InputFrame(), state.frame(0.05, now))
    }

    @Test fun absentSideIgnoresItsAxisAndButtons() {
        val state = input()
        state.controller(InputControllerState(leftX = 1.0, leftY = 1.0, rightX = 1.0, menu = true, activate = true), now)
        assertEquals(InputFrame(), state.frame(0.05, now))
    }

    @Test fun controllerButtonEdgesSurviveTwoCallbacksBetweenFrames() {
        val state = input()
        val neutral = InputControllerState(rightConnected = true)
        state.controller(neutral.copy(activate = true), now)
        state.controller(neutral.copy(activate = true), now + 1)
        state.controller(neutral, now + 2)
        assertEquals(listOf(InputCommand.ACTIVATE_CONTROL), state.frame(0.02, now + 3).commands)
        assertTrue(state.frame(0.02, now + 4).commands.isEmpty())
    }

    @Test fun outOfRangeSticksCannotDoubleMovementOrRotationSpeed() {
        val state = input()
        state.controller(InputControllerState(leftConnected = true, leftY = 2.0, rightConnected = true, rightX = 2.0), now)
        val frame = state.frame(.05, now)
        assertEquals(.075, frame.moveForwardMeters, 1e-10)
        assertEquals(.05, frame.thetaRadians, 1e-10)
    }

    @Test fun corruptStickSampleCannotPropagateNan() {
        val state = input()
        state.controller(InputControllerState(leftConnected = true, leftX = Double.NaN, rightConnected = true, rightX = Double.POSITIVE_INFINITY), now)
        assertEquals(InputFrame(), state.frame(0.05, now))
    }

    @Test fun changingPagesDoesNotTurnAHeldControllerTriggerIntoANewClick() {
        val state = input()
        val pressed = InputControllerState(rightConnected = true, activate = true)
        state.controller(pressed, now)
        assertEquals(listOf(InputCommand.ACTIVATE_CONTROL), state.frame(0.02, now).commands)
        state.clearForPageChange()
        state.controller(pressed, now + 20_000_000)
        assertEquals(InputFrame(), state.frame(0.02, now + 20_000_000))
        state.controller(pressed.copy(activate = false), now + 40_000_000)
        state.controller(pressed, now + 60_000_000)
        assertEquals(listOf(InputCommand.ACTIVATE_CONTROL), state.frame(0.02, now + 60_000_000).commands)
    }

    @Test fun changingPagesDropsQueuedActionsBeforeTheyCanReachTheNewPage() {
        val state = input()
        val pressed = InputControllerState(leftConnected = true, selectNext = true, rightConnected = true, activate = true)
        state.controller(pressed, now)
        state.clearForPageChange()
        assertEquals(InputFrame(), state.frame(.02, now))
        state.controller(pressed, now + 1)
        assertEquals(InputFrame(), state.frame(.02, now + 1))
    }
}
