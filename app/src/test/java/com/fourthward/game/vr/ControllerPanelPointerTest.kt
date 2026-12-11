package com.fourthward.game.vr

import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPanelLayout
import com.fourthward.game.core.Vec3
import org.junit.Assert.*
import org.junit.Test

class ControllerPanelPointerTest {
    private val layout = PalmPanelLayout.boundarySetup
    private val panel = VrHandControls.Panel(VrTrackingMath.Pose(Vec3(1.0, 1.4, 2.0),
        Vec3(0.0, 0.0, -1.0), Vec3(0.0, 1.0, 0.0), Vec3(1.0, 0.0, 0.0)), 1.4)
    private val ray = ControllerPanelPointer()

    private fun packet(action: PalmAction?, side: Int, held: Boolean, nativeButtons: Boolean = true): FloatArray {
        val button = layout.buttons.firstOrNull { it.action == action }
        val u = button?.let { (it.left + it.right) * .5 } ?: 1.2
        val v = button?.let { (it.top + it.bottom) * .5 } ?: .5
        val target = panel.pose.position + panel.pose.right * ((u - .5) * layout.widthMeters * panel.scale) +
            panel.pose.up * ((.5 - v) * layout.heightMeters * panel.scale)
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
            // A click that changed the page cannot select its keyboard default while still held.
            assertTrue(ray.update(press, null, layout, emptySet(), true).consumesTrigger)
            ray.update(aim, panel, layout, emptySet(), true)
            assertEquals(target, ray.update(press, panel, layout, emptySet(), true).click)
        }
    }

    @Test fun offPanelTriggerStillUsesControllerNavigation() {
        ray.update(packet(null, 0, false), panel, layout, emptySet(), true)
        val off = ray.update(packet(null, 0, true), panel, layout, emptySet(), true)
        assertNull(off.cursor)
        assertNull(off.click)
        assertFalse(off.consumesTrigger)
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
