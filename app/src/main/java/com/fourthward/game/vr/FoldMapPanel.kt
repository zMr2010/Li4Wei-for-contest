package com.fourthward.game.vr

import com.fourthward.game.core.PalmPanelSpec
import kotlin.math.cos
import kotlin.math.sin

/** Non-interactive stereo overlay. Only the separate action row participates in hit testing. */
internal object FoldMapPanel {
    val layout = PalmPanelSpec(FoldMap.WIDTH_DP, FoldMap.HEIGHT_DP, .49, emptyList())
    private val start = sin(Math.toRadians(9.0))
    private val end = sin(Math.toRadians(18.0))

    data class Placement(val pose: VrPose, val width: Double, val focus: Double) {
        val height get() = width * FoldMap.HEIGHT_DP / FoldMap.WIDTH_DP
        val opacity get() = .70 + .30 * focus
        val softness get() = .32 * (1.0 - focus)
    }

    fun placement(head: VrPose, exhibit: Boolean = false): Placement {
        // A float OpenXR quaternion can put exactly 18 degrees a few ulps below the stop.
        // Snap to zero softness here so focused reading never enters the blur shader.
        val focus = when {
            head.normal.y <= start + 1e-7 -> 0.0
            head.normal.y >= end - 1e-7 -> 1.0
            else -> UiMotionTokens.smooth((head.normal.y - start) / (end - start))
        }
        val side = 1.0 - focus
        // Reduce the *whole* off-axis displacement, not just the yaw. The reading
        // position lies exactly one metre down the cyclopean forward ray, even on roll.
        // Leave the centre of an observation lesson clear for the actual object.
        val left = Math.toRadians((if (exhibit) 26.0 else 8.5) * side)
        val basis = LookDownHud.readingFrame(head)
        val right = basis.right * cos(left) - basis.normal * sin(left)
        val normal = basis.normal * cos(left) + basis.right * sin(left)
        val center = head.position - normal + basis.up * (.025 * side)
        val width = layout.widthMeters + .20 * focus - if (exhibit) .13 * side else .0
        return Placement(VrPose(center, right, basis.up, normal), width, focus)
    }

    /** Same transform for the rendered buttons, bare fingertip contacts and controller rays. */
    fun readingHud(head: VrPose, original: VrLowerHud): VrLowerHud {
        val basis = LookDownHud.readingFrame(head)
        val card = basis.copy(position = head.position - head.normal * 1.40 + basis.up * .497)
        val tilt = Math.toRadians(19.7)
        val normal = head.normal * cos(tilt) + basis.up * sin(tilt)
        val button = VrPose(head.position - normal * .52, basis.right, normal.cross(basis.right), normal)
        return original.copy(card = card, button = button)
    }

    fun dial(head: VrPose): VrPose {
        val basis = LookDownHud.readingFrame(head)
        // Leave the top strip to the task and the central strip to both projections.
        return basis.copy(position = head.position - head.normal + basis.right * .463 + basis.up * .145)
    }

    fun caption(head: VrPose, hasCard: Boolean): VrPose {
        val basis = LookDownHud.readingFrame(head)
        val y = if (hasCard) .54 else -.405
        return basis.copy(position = head.position - head.normal * 1.35 + basis.up * (1.35 * y))
    }
}

/**
 * Reading follows the eyes. A key already being pointed at must survive the small head
 * motions between contact and withdrawal. Release on a deliberate turn or hidden HUD.
 */
internal class FoldButtonHold {
    private var locked: VrPose? = null
    private var remaining = 0.0

    fun update(target: VrLowerHud?, dt: Double): VrLowerHud? {
        val previous = locked
        if (target == null || target.opacity < .8 || previous == null ||
            (previous.position - target.button.position).lengthSquared() > .022 * .022 ||
            previous.right.dot(target.button.right) < .998) {
            locked = null
            remaining = 0.0
            return target
        }
        remaining -= dt
        if (remaining <= 0.0) {
            locked = null
            return target
        }
        return target.copy(button = previous)
    }

    fun aim(dock: VrLowerHud?, overKey: Boolean) {
        if (overKey && dock != null && dock.opacity >= .8) {
            locked = dock.button
            remaining = .17
        }
    }
}
