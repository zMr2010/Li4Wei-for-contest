package com.fourthward.game.vr

import com.fourthward.game.core.FoldExploration
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/** θ is a slice angle, independent of the player's heading. Zero is at twelve o'clock. */
internal object SliceDial {
    const val DIAMETER = .16

    fun normalize(degrees: Double): Double =
        if (degrees.isFinite()) ((degrees % 360.0) + 360.0) % 360.0 else 0.0

    fun reading(angle: Double): String = String.format(Locale.ROOT, "%.1f°", if (angle >= 359.95) 0.0 else angle)

    /** Clockwise from twelve. A common contact stays connected over a full turn. */
    data class Arc(val start: Float, val sweep: Float, val connected: Boolean)

    fun arcs(contact: FoldHud.Contact): List<Arc> {
        if (contact.x == contact.y) return listOf(Arc(0f, 360f, true))
        val tolerance = FoldExploration.CONTACT_TOLERANCE_DEGREES.toFloat()
        return buildList {
            for (axis in 0..3) {
                val circuit = if (axis % 2 == 0) contact.x else contact.y
                if (circuit.isNotEmpty()) add(Arc(axis * 90f - tolerance, tolerance * 2, circuit == contact.active))
            }
        }
    }

    fun face(head: VrPose, lowerHudVisible: Boolean, fold: Boolean = lowerHudVisible): VrPose {
        // At a deep glance the fixed 33° task card rises into the dial. Ease just clear of
        // its right edge, leaving the central view unchanged when that card is absent.
        val clearance = if (lowerHudVisible) .105 * UiMotionTokens.smooth((head.normal.y - .48) / .09) else 0.0
        val basis = if (fold) LookDownHud.readingFrame(head) else head
        return basis.copy(position = head.position + basis.right * (.33 + clearance) + basis.up * .21 - head.normal)
    }

    fun needle(face: VrPose, angle: Double): VrPose {
        val radians = Math.toRadians(angle)
        val c = cos(radians)
        val s = sin(radians)
        return face.copy(right = face.right * c - face.up * s, up = face.right * s + face.up * c)
    }
}
