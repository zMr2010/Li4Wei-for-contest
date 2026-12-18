package com.fourthward.game.vr

import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPanelLayout
import com.fourthward.game.core.PalmPanelSpec
import com.fourthward.game.core.NormalizedButtonRect
import com.fourthward.game.core.LevelDependencyGraph
import com.fourthward.game.core.TutorialLevels
import com.fourthward.game.core.Vec3
import org.junit.Assert.*
import org.junit.Test

class ControllerPanelPointerTest {
    private val layout = PalmPanelLayout.boundarySetup
    private val panel = VrHandControls.Panel(VrTrackingMath.Pose(Vec3(1.0, 1.4, 2.0),
        Vec3(0.0, 0.0, -1.0), Vec3(0.0, 1.0, 0.0), Vec3(1.0, 0.0, 0.0)), 1.4)
    private val ray = ControllerPanelPointer()

    private fun packet(action: PalmAction?, side: Int, held: Boolean, nativeButtons: Boolean = true,
                       surface: PalmPanelSpec = layout): FloatArray {
        val button = surface.buttons.firstOrNull { it.action == action }
        val u = button?.let { (it.left + it.right) * .5 } ?: 1.2
        val v = button?.let { (it.top + it.bottom) * .5 } ?: .5
        val target = panel.pose.position + panel.pose.right * ((u - .5) * surface.widthMeters * panel.scale) +
            panel.pose.up * ((.5 - v) * surface.heightMeters * panel.scale)
        val origin = panel.pose.position + panel.pose.normal * .55 + panel.pose.right * .12
        val direction = (target - origin) * (1.0 / (target - origin).length())
        return FloatArray(24).also { data ->
            val offset = 8 + side * 8
            data[side] = 1f
            data[5] = if (held && nativeButtons) (if (side == 1) 2f else 64f) else 0f
            data[offset] = 1f
            listOf(origin.x, origin.y, origin.z, direction.x, direction.y, direction.z).forEachIndexed { i, value ->
                data[offset + i + 1] = value.toFloat()
            }
            data[offset + 7] = if (held) 1f else 0f
        }
    }

    @Test fun aConflictingHoverCannotConfirmAHiddenClearDataFocus() {
        val erase = PalmAction.CONFIRM_CLEAR_USER_DATA
        for (other in listOf(PalmAction.HOME, PalmAction.BACK)) {
            assertFalse(canActivateFocus(erase, other, null))
            assertFalse(canActivateFocus(erase, null, other))
            assertFalse(canActivateFocus(erase, other, other))
            assertTrue(canActivateFocus(other, erase, erase))
        }
        assertTrue(canActivateFocus(erase, null, null))
        assertTrue(canActivateFocus(erase, erase, erase))
    }

    @Test fun homeWorksWithEitherTriggerAndNeverConfirmsOnTheNextPage() {
        val graph = LevelDependencyGraph(TutorialLevels.all())
        val welcome = graph.window(0, PalmAction.CONTEXT).layout
        val pages = listOf(PalmPanelLayout.game, PalmPanelLayout.lessonMenu, PalmPanelLayout.settings,
            PalmPanelLayout.confirmClearUserData,
            graph.window(0).layout, graph.window(graph.maxFirstRow).layout)
        for (page in pages) for (side in 0..1) {
            ray.reset()
            val aim = packet(PalmAction.HOME, side, false, surface = page)
            val press = packet(PalmAction.HOME, side, true, surface = page)
            assertEquals(PalmAction.HOME, ray.update(aim, panel, page, emptySet(), true).hover)
            assertEquals(PalmAction.HOME, ray.update(press, panel, page, emptySet(), true).click)
            val held = ray.update(packet(PalmAction.CONTEXT, side, true, surface = welcome),
                panel, welcome, emptySet(), true)
            assertNull(held.click)
            assertTrue(held.consumesTrigger)
        }
    }

    @Test fun eitherTriggerOverFormerSetupHomeTargetsHasNoActionAndCannotStartAStroke() {
        val targets = listOf(
            HandSetup().layout() to NormalizedButtonRect(PalmAction.HOME, .70, .035, .96, .245),
            PalmPanelLayout.boundarySetup to NormalizedButtonRect(PalmAction.HOME, .52, .57, .96, .93),
            PalmPanelLayout.drawBoundary to NormalizedButtonRect(PalmAction.HOME, .52, .72, .96, .95),
            PalmPanelLayout.reviewBoundary to NormalizedButtonRect(PalmAction.HOME, .36, .72, .64, .95),
        )
        for ((page, oldTarget) in targets) for (side in 0..1) {
            ray.reset()
            val former = page.copy(buttons = listOf(oldTarget))
            fun aim(held: Boolean) = ray.update(packet(PalmAction.HOME, side, held, surface = former),
                panel, page, emptySet(), ready = true, reserveActivation = false)
            assertNull(aim(false).hover)
            val hit = aim(true)
            assertNotNull(hit.cursor)
            assertNull(hit.click)
            assertTrue(hit.consumesTrigger)
        }
    }

    @Test fun drawingControlsConsumeEitherTriggerWithoutTurningItIntoAFloorStroke() {
        for (page in listOf(PalmPanelLayout.drawBoundary, PalmPanelLayout.reviewBoundary)) {
            for (button in page.buttons) for (side in 0..1) {
                ray.reset()
                fun aim(pressed: Boolean) = ray.update(packet(button.action, side, pressed, surface = page),
                    panel, page, emptySet(), ready = true, reserveActivation = false)
                assertEquals(button.action, aim(false).hover)
                val hit = aim(true)
                assertTrue(hit.consumesTrigger)
                assertEquals(button.action, hit.click)
                assertNull(aim(true).click)
            }
        }
    }

    @Test fun eitherTriggerPointsAtADrawingButtonOnARotatedScaledPanel() {
        val target = PalmAction.DRAW_AREA
        for (side in 0..1) {
            ray.reset()
            val aim = packet(target, side, false)
            assertEquals(target, ray.update(aim, panel, layout, emptySet(), true).hover)
            val press = packet(target, side, true)
            val hit = ray.update(press, panel, layout, emptySet(), true)
            assertEquals(target, hit.click)
            assertTrue(hit.consumesTrigger)
            repeat(4) { assertNull(ray.update(press, panel, layout, emptySet(), true).click) }
            // A held trigger cannot activate the next page's default action.
            assertTrue(ray.update(press, null, layout, emptySet(), true).consumesTrigger)
            ray.update(aim, panel, layout, emptySet(), true)
            assertEquals(target, ray.update(press, panel, layout, emptySet(), true).click)
        }
    }

    @Test fun offPanelLeftTriggerStillCyclesFocusAndOnlyAConfirmsIt() {
        ray.update(packet(null, 0, false), panel, layout, emptySet(), true)
        val left = packet(null, 0, true)
        val off = ray.update(left, panel, layout, emptySet(), true)
        assertNull(off.cursor)
        assertNull(off.click)
        assertFalse(off.consumesTrigger)
        assertTrue(controllerState(left)!!.selectNext)
        val focus = packet(null, 1, false).also { it[5] = 128f }
        val a = ray.update(focus, panel, layout, emptySet(), true)
        assertFalse(a.consumesTrigger)
        assertNull(a.click)
        assertTrue(controllerState(focus)!!.activate)
    }

    @Test fun rightTriggerMissAndTrackingLossStayConsumedThroughHudDismissal() {
        for (surface in listOf(layout, PalmPanelLayout.game, PalmPanelLayout.confirmClearUserData, FoldActions.layout(true))) {
            for (lostPose in listOf(false, true)) {
                ray.reset()
                val miss = packet(null, 1, true).also { if (lostPose) it[16] = 0f }
                ray.update(packet(null, 1, false), panel, surface, emptySet(), true)
                val result = ray.update(miss, panel, surface, emptySet(), true)
                assertNull(result.cursor)
                assertNull(result.click)
                assertTrue(result.consumesTrigger)
                assertTrue(ray.update(miss, null, surface, emptySet(), true).consumesTrigger)
                ray.update(packet(null, 1, false), null, surface, emptySet(), true)
                val free = packet(null, 1, true)
                assertFalse(ray.update(free, null, surface, emptySet(), true).consumesTrigger)
                assertTrue(controllerState(free)!!.activate)
            }
        }
    }

    @Test fun fadingHudProtectsAgainstAccidentalFlipsButDrawingStillReceivesFloorPresses() {
        val held = packet(null, 1, true)
        val fade = ray.update(held, null, FoldActions.layout(true), emptySet(), false, reserveActivation = true)
        assertTrue(fade.consumesTrigger)
        assertNull(fade.click)
        ray.reset()
        val floor = ray.update(held, panel, PalmPanelLayout.drawBoundary, emptySet(), true, reserveActivation = false)
        assertFalse(floor.consumesTrigger)
        assertNull(floor.click)
    }

    @Test fun disabledOrStillAnimatingButtonsConsumeTriggerWithoutFallingThrough() {
        val target = PalmAction.DRAW_AREA
        ray.update(packet(target, 1, false), panel, layout, emptySet(), true)
        val disabled = ray.update(packet(target, 1, true), panel, layout, setOf(target), true)
        assertNotNull(disabled.cursor)
        assertNull(disabled.click)
        assertTrue(disabled.consumesTrigger)
        ray.update(packet(target, 1, false), panel, layout, emptySet(), false)
        assertNull(ray.update(packet(target, 1, true), panel, layout, emptySet(), false).click)
        assertNull(ray.update(packet(target, 1, true), panel, layout, emptySet(), true).click)
    }

    @Test fun anOpticalPinchSuppressedByNativeInputStaysOwnedByHandControls() {
        val target = PalmAction.DRAW_AREA
        ray.update(packet(target, 1, false), panel, layout, emptySet(), true)
        val pinch = ray.update(packet(target, 1, true, nativeButtons = false), panel, layout, emptySet(), true)
        assertFalse(pinch.consumesTrigger)
        assertNull(pinch.click)
    }

    @Test fun firstHeldSampleOrAnInvalidRayCannotConfirmAnOption() {
        val target = PalmAction.DRAW_AREA
        assertNull(ray.update(packet(target, 1, true), panel, layout, emptySet(), true).click)
        val invalid = packet(target, 1, false).also { it[20] = Float.NaN }
        assertNull(ray.update(invalid, panel, layout, emptySet(), true).cursor)
        assertNull(ray.update(packet(target, 1, true), panel, layout, emptySet(), true).click)
    }
}
