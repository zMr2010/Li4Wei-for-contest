package com.fourthward.game.core

internal data class HandContact(
    val hand: HandLandmarks,
    val gripping: Boolean,
    val gripStarted: Boolean,
    val pinching: Boolean,
    val pinchStarted: Boolean,
    val indexExtended: Boolean,
) {
    val blocksPoke get() = pinching || gripping
}

/** Recognizes a closed hand and a thumb-index pinch from the same OpenXR joints. */
internal class HandContactGesture {
    private var previous: HandLandmarks? = null
    private var gripping = false
    private var pinching = false
    private var separatingSeconds = 0.0

    fun reset() {
        previous = null
        gripping = false
        pinching = false
        separatingSeconds = 0.0
    }

    fun update(hand: HandLandmarks?, dt: Double, allowPartial: Boolean = false): HandContact? {
        if (hand == null || !dt.isFinite() || dt <= 0.0 || dt > PalmPoke.MAX_SAMPLE_GAP_SECONDS ||
            hand.sampleAgeSeconds !in 0.0..PalmPoke.MAX_SAMPLE_GAP_SECONDS) return invalidSample()
        val fingers = listOf(hand.index, hand.middle, hand.ring, hand.little)
        val along = hand.middle.base - hand.wrist
        val length = along.length()
        val width = (hand.index.base - hand.little.base).length()
        val last = previous
        val palmWidth = width.takeIf { it.isFinite() && it > 1e-6 }
        val fullPalm = length.isFinite() && length > 1e-6 && palmWidth != null
        val indexChord = hand.index.tip - hand.index.base
        val indexLength = indexChord.length()
        val anchor = if (allowPartial) hand.index.base else hand.palm
        val lastAnchor = last?.let { if (allowPartial) it.index.base else it.palm }
        if ((!fullPalm && !allowPartial) || !anchor.lengthSquared().isFinite() || !indexLength.isFinite() ||
            !hand.thumb.tip.lengthSquared().isFinite() ||
            (lastAnchor != null && (anchor - lastAnchor).lengthSquared() > .15 * .15)) return invalidSample()
        val scale = if (fullPalm) (length + width) * .5 else .07
        val longitudinal = if (fullPalm) along * (1.0 / length) else Vec3.ZERO
        val straightness = fingers.map(::straightness)
        val indexStraightness = straightness.first() ?: if (allowPartial && indexLength > .02 &&
            !hand.index.knuckle.lengthSquared().isFinite()) 1.0 else return invalidSample()
        val curls = fingers.mapIndexed { index, finger ->
            val measured = straightness[index] ?: return@mapIndexed false
            val chord = finger.tip - finger.base
            chord.dot(longitudinal) <= scale * (if (gripping) .30 else .15) &&
                (finger.tip - hand.palm).length() <= scale * (if (gripping) 1.20 else 1.04) &&
                measured <= (if (gripping) .86 else .76)
        }
        val pinchDistance = (hand.thumb.tip - hand.index.tip).length()
        val releaseDistance = ((palmWidth ?: .06) * .76).coerceIn(.039, .051)
        // Pads can meet before the tracked tips coincide. A small separation spike during a drag
        // must persist across samples, while opening the fingers clearly releases immediately.
        val enterDistance = ((palmWidth ?: .06) * .52).coerceIn(.026, .036)
        separatingSeconds = if (pinching && pinchDistance > releaseDistance) separatingSeconds + dt else 0.0
        val withinPinch = if (pinching) pinchDistance <= releaseDistance ||
            (pinchDistance <= releaseDistance + .009 && separatingSeconds < .055) else pinchDistance <= enterDistance
        // While the thumb approaches the index, relaxed resting fingers must not start a grip.
        val nextGrip = fullPalm && straightness.all { it != null } && (if (pinchDistance <= releaseDistance) curls.all { it }
            else curls.first() && curls.count { it } >= 3)
        val nextPinch = !nextGrip && withinPinch
        // A straight index can point perpendicular to the palm's long axis at the base joint.
        // Reject folded fingers by their actual reach and bend, independent of wrist orientation.
        val indexExtended = indexLength >= (scale * .40).coerceIn(.025, .040) && indexStraightness >= .74
        val gripStarted = last != null && !gripping && nextGrip
        val pinchStarted = last != null && !gripping && !pinching && nextPinch
        val contact = HandContact(hand, nextGrip, gripStarted, nextPinch, pinchStarted, indexExtended)
        previous = hand
        gripping = nextGrip
        pinching = nextPinch
        return contact
    }

    private fun straightness(finger: FingerLandmarks): Double? {
        val distal = finger.distal
        val tail = if (distal == null) (finger.tip - finger.knuckle).length()
            else (distal - finger.knuckle).length() + (finger.tip - distal).length()
        val chain = (finger.knuckle - finger.base).length() + tail
        return if (chain.isFinite() && chain > 1e-6) (finger.tip - finger.base).length() / chain else null
    }

    private fun invalidSample(): HandContact? {
        reset()
        return null
    }
}
