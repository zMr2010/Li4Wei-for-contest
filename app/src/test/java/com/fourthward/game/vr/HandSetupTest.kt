package com.fourthward.game.vr

import com.fourthward.game.core.HandSwipeRotationState
import com.fourthward.game.core.InputControllerState
import com.fourthward.game.core.InputFrame
import com.fourthward.game.core.LessonGesture
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPoke
import com.fourthward.game.core.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HandSetupTest {
    private val exercises = listOf(
        HandSetup.Step.SUMMON to VrHandControls.Frame(opened = true),
        HandSetup.Step.POKE to VrHandControls.Frame(action = PalmAction.CONTEXT),
        HandSetup.Step.CLOSE to VrHandControls.Frame(closed = true),
        HandSetup.Step.PULL to VrHandControls.Frame(pullMovement = Vec3(.08, 0.0, 0.0)),
        HandSetup.Step.ROTATE to VrHandControls.Frame(rotation = HandSwipeRotationState(true, .25)),
    )

    @Test fun idleSensorsDoNotStealPromptsAndEachInputCanRetakeThem() {
        val hints = InputHints()
        assertTrue(hints.panelHint().contains("戳按"))
        assertTrue(hints.lessonHint(LessonGesture.WALK).contains("先张开手"))
        hints.controller(InputControllerState(leftConnected = true, leftX = .05), clicked = false)
        hints.controller(InputControllerState(rightConnected = false, rightX = .8), clicked = false)
        assertFalse(hints.controllerMode)
        hints.controller(InputControllerState(rightConnected = true, activate = true), clicked = false)
        assertTrue(hints.panelHint().contains("扳机"))
        assertTrue(hints.lessonHint(LessonGesture.ROTATE_THEN_WALK).contains("左摇杆"))
        hints.hand()
        assertFalse(hints.controllerMode)
        assertTrue(hints.panelHint().contains("戳按"))
        hints.controller(InputControllerState(leftConnected = true, leftY = .8), clicked = false)
        assertTrue(hints.controllerMode)
        hints.hand()
        hints.controller(null, clicked = true)
        assertTrue(hints.controllerMode)
        assertTrue(InputHints(true).controllerMode)
    }

    @Test fun visibleInstructionsOnlyTeachDirectPokeAndControllerButtons() {
        val prompts = HandSetup.Step.entries.flatMap { listOf(it.title, it.instructions) } +
            listOf(false, true).flatMap { controller ->
                val hints = InputHints(controller)
                listOf(hints.panelHint()) + LessonGesture.entries.map(hints::lessonHint)
            }
        for (prompt in prompts) {
            assertFalse(prompt, listOf("捏合", "悬停", "停留", "键盘", "Tab", "WASD").any { it in prompt })
        }
        assertTrue(InputHints.AREA_HINT.contains("朝着地面捏合手指"))
        assertTrue(InputHints.AREA_HINT.contains("手柄扳机"))
    }

    @Test fun practiceHasNoHomeTargetAndControllerFocusCyclesOnlyVisibleActions() {
        for (canSkip in listOf(false, true)) {
            val guide = HandSetup(canSkip)
            fun checkPage(frame: VrHandControls.Frame) {
                val step = guide.step
                val page = guide.layout()
                assertEquals(canSkip, page.buttons.any { it.action == PalmAction.BACK })
                assertNull(page.hitTest(.83, .14)) // Former header button.
                assertTrue(page.buttons.isNotEmpty())
                var focus = 0
                val visited = mutableSetOf<PalmAction>()
                repeat(page.buttons.size) {
                    assertTrue(visited.add(page.buttons[focus].action))
                    focus = page.nextFocus(focus, emptySet())
                }
                assertEquals(0, focus)
                assertFalse(PalmAction.HOME in visited)
                assertFalse(guide.apply(frame.copy(action = PalmAction.HOME)))
                assertEquals(step, guide.step)
                assertFalse(guide.complete)
            }
            for ((_, frame) in exercises) {
                checkPage(frame)
                assertTrue(guide.apply(frame))
            }
            assertTrue(guide.complete)
            guide.begin(controller = true)
            checkPage(VrHandControls.Frame())
            assertTrue(guide.apply(InputFrame(moveForwardMeters = .06)))
            checkPage(VrHandControls.Frame())
            assertTrue(guide.apply(InputFrame(thetaRadians = .14)))
            assertTrue(guide.complete)
        }
    }

    @Test fun practiceButtonAdvancesOnlyAfterWithdrawingTheIndexFinger() {
        val guide = HandSetup()
        assertTrue(guide.apply(VrHandControls.Frame(opened = true)))
        assertTrue(guide.step.instructions.contains("收回"))
        assertTrue(InputHints().panelHint().contains("收回"))
        val page = guide.layout()
        val button = page.buttons.single { it.action == PalmAction.CONTEXT }
        val poke = PalmPoke()
        fun sample(depth: Double): Boolean {
            val event = poke.update((button.left + button.right) / 2, (button.top + button.bottom) / 2,
                depth, true, .016, page)
            return guide.apply(VrHandControls.Frame(pressed = event.pressedAction, action = event.action))
        }
        assertFalse(sample(.05))
        assertFalse(sample(.004))
        assertFalse(sample(.004))
        assertEquals(HandSetup.Step.POKE, guide.step)
        assertTrue(sample(.05))
        assertEquals(HandSetup.Step.CLOSE, guide.step)
    }

    @Test fun controllerAlternativeIsReachableOnEveryHandExerciseAndDoesNotSkipPractice() {
        for (canSkip in listOf(false, true)) for (step in exercises.indices) {
            val guide = HandSetup(canSkip)
            exercises.take(step).forEach { assertTrue(guide.apply(it.second)) }
            assertEquals(!canSkip && step == 0, guide.showReminder)
            val layout = guide.layout()
            val alt = layout.buttons.single { it.action == PalmAction.SELECT_CONTROLLER }
            assertEquals(PalmAction.SELECT_CONTROLLER, layout.hitTest((alt.left + alt.right) / 2, (alt.top + alt.bottom) / 2))
            assertEquals(canSkip, layout.buttons.any { it.action == PalmAction.BACK })
            guide.begin(controller = true)
            assertFalse(guide.showReminder)
            assertFalse(guide.complete)
            assertTrue(guide.layout().buttons.none { it.action == PalmAction.SELECT_CONTROLLER })
            assertTrue(guide.apply(InputFrame(moveForwardMeters = .07)))
            assertEquals(HandSetup.Step.CONTROLLER_ROTATE, guide.step)
            assertFalse(guide.complete)
            assertTrue(guide.apply(InputFrame(thetaRadians = .14)))
            assertTrue(guide.complete)
        }
    }

    @Test fun returningPlayersKeepSkipAccessEvenIfTheySavedARetiredMode() {
        assertFalse(HandSetup.maySkip(previousLaunch = false, returning = false, storedMode = null))
        assertFalse(HandSetup.maySkip(previousLaunch = false, returning = false, storedMode = "invalid"))
        assertTrue(HandSetup.maySkip(previousLaunch = true, returning = false, storedMode = null))
        assertTrue(HandSetup.maySkip(previousLaunch = false, returning = true, storedMode = null))
        for (stored in listOf(HandSetup.POKE_MODE, HandSetup.CONTROLLER_MODE, "PINCH", "DWELL")) {
            assertTrue(HandSetup.maySkip(previousLaunch = false, returning = false, storedMode = stored))
        }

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
        exercises.forEachIndexed { index, (step, frame) ->
            checkSkipTarget()
            assertEquals(step, newPlayer.step)
            assertTrue(newPlayer.title.startsWith("${index + 1} / 5"))
            assertFalse(newPlayer.complete)
            assertTrue(newPlayer.apply(frame))
            assertTrue(returningPlayer.apply(frame))
        }
        assertTrue(newPlayer.complete)
        assertTrue(returningPlayer.complete)
        assertFalse(newPlayer.apply(exercises.last().second))
        newPlayer.begin(controller = true)
        returningPlayer.begin(controller = true)
        checkSkipTarget()
        assertTrue(newPlayer.apply(InputFrame(moveForwardMeters = .06)))
        assertTrue(returningPlayer.apply(InputFrame(moveForwardMeters = .06)))
        checkSkipTarget()
    }

    @Test fun controllerPracticeUsesOnlyTheTwoStickExercisesAndResetsOnRestart() {
        val setup = HandSetup()
        setup.begin(controller = true)
        assertEquals(HandSetup.Step.CONTROLLER_WALK, setup.step)
        assertFalse(setup.apply(InputFrame(thetaRadians = 1.0)))
        assertFalse(setup.apply(VrHandControls.Frame(pullMovement = Vec3(1.0, 0.0, 0.0))))
        assertFalse(setup.apply(InputFrame(moveForwardMeters = .02)))
        assertTrue(setup.apply(InputFrame(moveRightMeters = .04)))
        assertEquals(HandSetup.Step.CONTROLLER_ROTATE, setup.step)
        assertFalse(setup.apply(InputFrame(moveForwardMeters = 1.0)))
        assertTrue(setup.apply(InputFrame(thetaRadians = -.11)))
        assertTrue(setup.complete)
        assertFalse(setup.apply(InputFrame(thetaRadians = -.11)))
        setup.begin(controller = false)
        assertFalse(setup.complete)
        assertEquals(HandSetup.Step.SUMMON, setup.step)
    }

    @Test fun handPracticeRequiresEachRecognizedGestureAndFinishesAfterRotation() {
        val setup = HandSetup()
        val button = VrHandControls.Frame(action = PalmAction.CONTEXT)
        assertFalse(setup.apply(button))
        assertTrue(setup.apply(VrHandControls.Frame(opened = true)))
        assertEquals(HandSetup.Step.POKE, setup.step)
        assertFalse(setup.apply(VrHandControls.Frame(hovered = PalmAction.CONTEXT)))
        assertFalse(setup.apply(VrHandControls.Frame(action = PalmAction.BACK)))
        assertTrue(setup.apply(button))
        assertEquals(HandSetup.Step.CLOSE, setup.step)
        assertFalse(setup.apply(button))
        assertTrue(setup.apply(VrHandControls.Frame(closed = true)))
        assertFalse(setup.apply(VrHandControls.Frame(pullMovement = Vec3(0.0, 0.0, .02))))
        assertTrue(setup.apply(VrHandControls.Frame(pullMovement = Vec3(-.03, 0.0, .02))))
        assertFalse(setup.apply(VrHandControls.Frame(rotation = HandSwipeRotationState(active = true))))
        assertTrue(setup.apply(VrHandControls.Frame(rotation = HandSwipeRotationState(true, Math.toRadians(-13.0)))))
        assertTrue(setup.complete)
        assertEquals(HandSetup.Step.ROTATE, setup.step)
    }
}
