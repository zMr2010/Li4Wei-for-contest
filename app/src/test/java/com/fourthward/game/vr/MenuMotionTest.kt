package com.fourthward.game.vr

import com.fourthward.game.core.*
import org.junit.Assert.*
import org.junit.Test

class MenuMotionTest {
    private val rest = InputControllerState(leftConnected = true, rightConnected = true)
    private val pushes = listOf(rest.copy(leftX = 1.0), rest.copy(leftY = -1.0),
        rest.copy(leftX = .15, leftY = .15), rest.copy(rightX = -.8), rest.copy(rightX = 1.0))

    @Test fun intentionalPushClosesOnceAndCannotMoveThroughTheMenu() {
        for (push in pushes) {
            val motion = MenuMotion()
            assertFalse(motion.update(rest.copy(rightX = .18), true, true))
            assertTrue(motion.update(push, true, true))
            repeat(30) {
                assertFalse(motion.update(push, false, true))
                assertTrue(motion.waitingForRelease)
            }
            assertFalse(motion.update(null, false, true))
            assertTrue(motion.waitingForRelease)
            assertFalse(motion.update(rest, false, true))
            assertFalse(motion.waitingForRelease)
            assertFalse(motion.update(push, false, true))
            assertFalse(motion.waitingForRelease)
        }
    }

    @Test fun heldStickOrMandatoryScreenNeverDismisses() {
        for (push in pushes) {
            val motion = MenuMotion()
            assertFalse(motion.update(push, false, true))
            assertFalse(motion.update(push, true, true))
            assertTrue(motion.waitingForRelease)
            motion.update(rest, true, true)
            assertFalse(motion.update(push, true, false))
            assertFalse(motion.update(push, true, true))
            motion.update(rest, true, true)
            assertTrue(motion.update(push, true, true))
        }
    }

    @Test fun turningTheHeadOrApproachingToPokeDoesNotDismissButWalkingAwayDoes() {
        val gate = MenuMotion()
        val head = VrTrackingMath.Pose(Vec3(0.0, 1.65, 0.0), Vec3(1.0, 0.0, 0.0),
            Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0))
        val panel = head.position - head.normal * .65
        assertFalse(gate.walkedAway(head, panel))
        assertFalse(gate.walkedAway(head.copy(normal = head.normal * -1.0), panel))
        assertFalse(gate.walkedAway(head.copy(position = head.position + head.up * -.55), panel))
        assertFalse(gate.walkedAway(head.copy(position = head.position - head.normal * .42), panel))
        val leaving = head.copy(position = head.position + head.right * .50, normal = head.right * -1.0)
        assertTrue(gate.walkedAway(leaving, panel))
        val recalled = panel + head.right * .50
        assertFalse(gate.walkedAway(leaving, recalled))
        assertFalse(gate.walkedAway(leaving, recalled))
        assertFalse(gate.walkedAway(leaving, null))
        assertFalse(gate.walkedAway(leaving, panel))
    }

    @Test fun bothEndsOfEveryRouteWindowKeepAnEnabledControllerTarget() {
        val graph = LevelDependencyGraph(TutorialLevels.all())
        for (primary in listOf(PalmAction.BACK, PalmAction.CONTEXT))
            for (row in 0..graph.maxFirstRow) for (direction in listOf(-1, 1)) {
                val view = graph.window(row, primary)
                val action = view.layout.buttons[view.focusAfterScroll(direction, graph.maxFirstRow)].action
                assertTrue(action == PalmAction.NEXT_GROUP || action == PalmAction.PREVIOUS_GROUP)
                if (row == 0) assertEquals(PalmAction.NEXT_GROUP, action)
                if (row == graph.maxFirstRow) assertEquals(PalmAction.PREVIOUS_GROUP, action)
            }
    }
}
