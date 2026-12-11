package com.fourthward.game.vr

import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPanelLayout
import com.fourthward.game.core.PalmPanelSpec
import com.fourthward.game.core.PalmPointerPosition
import com.fourthward.game.core.Vec3

/** Packed fields 8..15 and 16..23 contain OpenXR aim poses and held trigger/select state. */
internal data class ControllerAim(val origin: Vec3, val direction: Vec3, val held: Boolean) {
    companion object {
        fun read(data: FloatArray, hand: Int): ControllerAim? {
            val i = 8 + hand * 8
            if (data.size <= i + 7 || data[i] != 1f || (i + 1..i + 7).any { !data[it].isFinite() }) return null
            fun vector(j: Int) = Vec3(data[j].toDouble(), data[j + 1].toDouble(), data[j + 2].toDouble())
            return ControllerAim(vector(i + 1), vector(i + 4), data[i + 7] > .5f)
        }
    }
}

internal class ControllerPanelPointer {
    data class Sample(
        val cursor: PalmPointerPosition? = null,
        val hover: PalmAction? = null,
        val click: PalmAction? = null,
        val consumesTrigger: Boolean = false,
    )

    private val released = BooleanArray(2)
    private val consumed = BooleanArray(2)

    fun reset() { released.fill(false); consumed.fill(false) }

    fun update(data: FloatArray, panel: VrHandControls.Panel?, layout: PalmPanelSpec,
               disabled: Set<PalmAction>, ready: Boolean): Sample {
        var hover: Sample? = null
        var pressed: Sample? = null
        var suppress = false
        val buttons = data.getOrNull(5)?.toInt() ?: 0
        for (hand in 1 downTo 0) {
            val aim = ControllerAim.read(data, hand)
            val wasReleased = released[hand]
            released[hand] = aim != null && !aim.held
            // Keep suppressing any physical press we consumed, including its release frame
            // and across page changes. A new auto-focused button cannot inherit that press.
            // If the aim is briefly lost, native connected/button state tells us it is still held.
            val nativeHeld = buttons and (if (hand == 0) 66 else 2) != 0
            if (consumed[hand]) {
                suppress = true
                if (aim?.held == false || (aim == null && !nativeHeld)) consumed[hand] = false
            }
            if (aim == null || panel == null) continue
            val pose = panel.pose
            val dot = aim.direction.dot(pose.normal)
            if (dot >= -1e-6) continue
            val distance = (pose.position - aim.origin).dot(pose.normal) / dot
            if (distance <= 0.0) continue
            val hit = VrTrackingMath.pointer(aim.origin + aim.direction * distance, pose,
                layout.widthMeters * panel.scale, layout.heightMeters * panel.scale)
            if (!PalmPanelLayout.inPanel(hit.x, hit.y)) continue
            val action = layout.hitTest(hit.x, hit.y)?.takeUnless { it in disabled }
            val sample = Sample(hit, action)
            if (hover == null) hover = sample
            if (aim.held && nativeHeld && !consumed[hand]) {
                // A controller can first appear held; consume it over UI without firing.
                consumed[hand] = true
                suppress = true
                if (pressed == null && wasReleased && ready) pressed = sample.copy(click = action)
            }
        }
        return (pressed ?: hover ?: Sample()).copy(consumesTrigger = suppress)
    }
}
