package com.fourthward.game.vr

import com.fourthward.game.core.FourthwardGame
import com.fourthward.game.core.NormalizedButtonRect
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPanelLayout
import com.fourthward.game.core.PalmPanelSpec
import com.fourthward.game.core.SliceGeometry
import com.fourthward.game.core.Vec3
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** The map never moves under a finger when entering or leaving a lamp's range. */
internal object FoldActions {
    private val map = NormalizedButtonRect(PalmAction.TOGGLE_REFERENCE, 0.0, 0.0, .47, 1.0)
    private val flip = NormalizedButtonRect(PalmAction.SHOW_TUTORIAL, .53, 0.0, 1.0, 1.0)
    private val mapOnly = PalmPanelSpec(360, 88, .30, listOf(map))
    private val both = mapOnly.copy(buttons = listOf(map, flip))

    fun layout(canFlip: Boolean) = if (canFlip) both else mapOnly
}

/** The controls and objective card share a horizontal heading and reveal. */
data class VrLowerHud(
    val button: VrPose,
    val card: VrPose,
    val opacity: Double,
    val compactTutorial: Boolean = false,
) {
    /** Fold levels show both surfaces. Apply before hit testing so the dock follows the button. */
    fun forFold(): VrLowerHud = copy(
        card = card.copy(position = card.position + card.up * .04),
        button = button.copy(position = button.position - button.up * .10),
    )

    // A faint or hidden button must not capture a trigger or fingertip.
    internal fun buttonDock(): VrHandControls.Panel? = if (opacity < .8) null else with(button) {
        VrHandControls.Panel(VrTrackingMath.Pose(position, right, up, normal))
    }
}

internal class LookDownHud {
    private var revealTime = 0.0
    private var heading: Vec3? = null
    private var tutorialId: String? = null
    private var glanceTime = 0.0
    private var side = 0
    private var holdTime = 0.0
    private var lastButton: VrPose? = null
    private var sideHeading: Vec3? = null

    fun reset() {
        revealTime = 0.0
        heading = null
        tutorialId = null
        glanceTime = 0.0
        side = 0
        holdTime = 0.0
        lastButton = null
        sideHeading = null
    }

    /** Keep the same target while aiming, including a brief tracking dropout. */
    fun holdButton(aimed: Boolean) {
        if (aimed && tutorialId != null) holdTime = .15
    }

    fun update(head: VrTrackingMath.Pose?, dt: Double, tutorial: FourthwardGame? = null,
               space: VrTrackingMath.LevelSpace? = null): VrLowerHud? {
        // OpenXR local +Z points back toward the eyes. Its Y component is positive when looking down.
        if (head == null || head.normal.y <= CLOSE) {
            reset()
            return null
        }
        if (tutorialId != tutorial?.level?.id) {
            reset()
            tutorialId = tutorial?.level?.id
        }
        if (heading == null && head.normal.y < OPEN) {
            glanceTime = 0.0
            return null
        }
        // A sweep over the floor must not open the tutorial. Fold and task cards stay immediate.
        var fadeStep = dt
        if (tutorial != null && glanceTime < GLANCE_SECONDS) {
            glanceTime += dt
            if (glanceTime < GLANCE_SECONDS) return null
            fadeStep = glanceTime - GLANCE_SECONDS
        }

        // Do not chase pitch or roll. Near vertical the projected forward vector has no stable yaw.
        if (heading == null || head.normal.y < .98) heading = VrTrackingMath.horizontalRight(head)
        val right = heading ?: return null
        val last = lastButton
        val held = holdTime > 0.0
        val flag = if (held || tutorial == null || tutorial.level.geometryTopic != null) null
            else SliceGeometry.sliceSphere(tutorial.level.goal, tutorial.frame)?.let { it.center - tutorial.trackedHead }
        val wanted = if (held) side else clearFlag(flag, space, right)
        // Keep the side label in place as the player turns to read it. Re-anchor only
        // if it leaves the usable view or a sidestep brings the flag under it.
        val offscreen = !held && side != 0 && last != null && last.right.dot(right) < MIN_FACING
        val anchor = sideHeading
        val crossed = !held && anchor != null && wanted == side && clearFlag(flag, space, anchor) != side
        val relocate = wanted != side || offscreen || crossed
        val fading = relocate && revealTime > 0.0
        holdTime = (holdTime - dt).coerceAtLeast(0.0)
        if (fading) {
            // Fade out at the old location before changing the hit box.
            revealTime = (revealTime - dt).coerceAtLeast(0.0)
        } else {
            side = wanted
            revealTime = (revealTime + fadeStep).coerceAtMost(FADE_SECONDS)
        }
        val opacity = UiMotionTokens.smooth(revealTime / FADE_SECONDS) *
            UiMotionTokens.smooth((head.normal.y - CLOSE) / (OPEN - CLOSE))
        val back = Vec3(-right.z, 0.0, right.x)
        val normal = back * cos(PANEL) + Vec3(0.0, sin(PANEL), 0.0)
        val up = normal.cross(right)
        val card = VrPose(head.position - normal * 1.40, right, up, normal)
        // Swing the shorter label to the free side without changing its height or reaching distance.
        val button = when {
            last != null && (held || fading) -> last
            last != null && side != 0 && !relocate -> last.copy(position = head.position - last.normal * .55)
            else -> {
                sideHeading = right.takeIf { side != 0 }
                val yaw = side * SIDE_ANGLE
                val axis = right * cos(yaw) + back * sin(yaw)
                val facing = (back * cos(yaw) - right * sin(yaw)) * cos(PANEL) + Vec3(0.0, sin(PANEL), 0.0)
                VrPose(head.position - facing * .55, axis, facing.cross(axis), facing)
            }
        }
        lastButton = button
        return VrLowerHud(button, card, opacity, compactTutorial = side != 0)
    }

    /** Only the walking lessons have a flag. Its banner extends 32 cm to the right of the pole.
     * Work in the same local slice as the rendered flag, even after turning or re-anchoring. */
    private fun clearFlag(delta: Vec3?, space: VrTrackingMath.LevelSpace?, right: Vec3): Int {
        if (delta == null) return 0
        val range = if (side == 0) 1.95 else 2.15
        if (delta.x * delta.x + delta.z * delta.z > range * range) return 0
        val local = space?.localVector(right) ?: right
        val ahead = (delta.x + .178) * local.z - delta.z * local.x
        val lateral = (delta.x + .178) * local.x + delta.z * local.z
        if (ahead <= 0.0 || abs(lateral) > .20 + ahead * (if (side == 0) .42 else .58)) return 0
        // Avoid jumping across the flag when the player looks directly at its centre.
        if (side != 0 && abs(lateral) < .08) return side
        return if (lateral >= 0.0) -1 else 1
    }

    companion object {
        private val OPEN = sin(Math.toRadians(18.0)) - 1e-7 // Native poses are float quaternions.
        private val CLOSE = sin(Math.toRadians(12.0))
        private val PANEL = Math.toRadians(33.0)
        private val CAPTION_LIMIT = Math.toRadians(22.0)
        private val SIDE_ANGLE = Math.toRadians(27.0)
        private val MIN_FACING = cos(Math.toRadians(39.0))
        private val MAX_ROLL = Math.toRadians(27.0)
        private const val GLANCE_SECONDS = .28
        private const val FADE_SECONDS = .12
        private val compact = PalmPanelLayout.tutorialButton.copy(widthDp = 180, widthMeters = .11)

        fun buttonLayout(short: Boolean) = if (short) compact else PalmPanelLayout.tutorialButton

        /** Level the two reading surfaces with the task card during a downward glance.
         * Limit compensation at large tilts and fade it out before vertical yaw becomes unstable. */
        fun readingFrame(head: VrPose): VrPose {
            val weight = UiMotionTokens.smooth((head.normal.y - CLOSE) / (OPEN - CLOSE)) *
                UiMotionTokens.smooth((.995 - head.normal.y) / .055)
            if (weight == 0.0 || abs(head.right.y) < 1e-8) return head
            val roll = atan2(head.right.y, head.up.y.coerceAtLeast(0.0))
                .coerceIn(-MAX_ROLL, MAX_ROLL) * weight
            return head.copy(right = head.right * cos(roll) - head.up * sin(roll),
                up = head.up * cos(roll) + head.right * sin(roll))
        }

        /** Unboxed speech stays visible. Stop it just above the card before their paths intersect. */
        fun captionPose(head: VrPose): VrPose {
            val down = asin(head.normal.y.coerceIn(0.0, 1.0))
            val y = maxOf(-.275, 1.35 * tan(down - CAPTION_LIMIT))
            return head.copy(position = head.position + head.up * y - head.normal * 1.35)
        }
    }
}
