package com.fourthward.game.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sign

data class HandSwipeRotationConfig(
    val activationSeconds: Double = 0.15,
    val radiansPerMeter: Double = PI / 0.4,
    val deadzoneMeters: Double = 0.003,
    val maxPoseStepMeters: Double = 0.12,
    val staleAfterSeconds: Double = 0.12,
    val facingEnterDot: Double = 0.65,
    val facingHoldDot: Double = 0.50,
    val facingSurface: HandSurface = HandSurface.BACK,
) {
    init {
        require(activationSeconds.isFinite() && activationSeconds >= 0.0)
        require(radiansPerMeter.isFinite() && radiansPerMeter > 0.0)
        require(deadzoneMeters.isFinite() && deadzoneMeters >= 0.0)
        require(maxPoseStepMeters.isFinite() && maxPoseStepMeters > deadzoneMeters)
        require(staleAfterSeconds.isFinite() && staleAfterSeconds > 0.0)
        require(facingEnterDot in 0.0..1.0 && facingHoldDot in 0.0..facingEnterDot)
    }
}

/** A line through the hand in tracking space, fixed until the swipe ends. */
data class SwipeGuide(val origin: Vec3, val direction: Vec3)

data class HandSwipeRotationState(
    val active: Boolean = false, val deltaRadians: Double = 0.0, val guide: SwipeGuide? = null,
)

/** Horizontal motion of an open hand with the configured surface facing the camera changes the slice angle.
 * All positions share stage space. Supply the hand's outward anatomical palm normal:
 * [HandLandmarks.palmNormalFromJoints] computes it for either hand.
 * Omitting palmNormal retains the classifier's right-hand convention.
 * Camera yaw/right is locked at activation, so turning the head cannot rotate the input axis. */
class HandSwipeRotation(private val config: HandSwipeRotationConfig = HandSwipeRotationConfig()) {
    private val pose = HandPanelGesture(HandPanelGestureConfig(
        showSeconds = config.activationSeconds,
        hideSeconds = 0.0,
        staleAfterSeconds = config.staleAfterSeconds,
        facingEnterDot = config.facingEnterDot,
        facingExitDot = config.facingHoldDot,
        facingSurface = config.facingSurface,
    ))
    private var candidate: SwipeGuide? = null
    private var guide: SwipeGuide? = null
    private var resumeHeight: Double? = null
    private var previousPalm: Vec3? = null
    private var previousRelativePalm: Vec3? = null
    private var pendingMeters = 0.0

    fun reset() {
        pose.reset()
        resumeHeight = null
        clearAnchor()
    }

    fun update(hand: HandLandmarks?, cameraPosition: Vec3, cameraRight: Vec3, deltaSeconds: Double): HandSwipeRotationState {
        if (hand == null || !cameraPosition.finite() || !cameraRight.finite()) return stop()
        val gesture = pose.update(hand, cameraPosition, deltaSeconds)
        if (!gesture.validTracking || !gesture.isOpen || !gesture.isFacingHead || deltaSeconds > config.staleAfterSeconds) {
            resumeHeight = null
            clearAnchor()
            return HandSwipeRotationState()
        }
        // A still-open hand often swings sideways on its way down. Once it left a
        // guide below, wait for a lift or a fresh hand pose before considering another swipe.
        if (resumeHeight?.let { hand.palm.y < it } == true) return HandSwipeRotationState()
        resumeHeight = null

        val relativePalm = hand.palm - cameraPosition
        val path = guide ?: candidate
        val previous = previousPalm
        val previousRelative = previousRelativePalm
        val horizontalRight = Vec3(cameraRight.x, 0.0, cameraRight.z)
        val candidateTurned = guide == null && path != null &&
            path.direction.dot(horizontalRight) < .98 * horizontalRight.length()
        if (path == null || previous == null || previousRelative == null || candidateTurned) {
            val length = horizontalRight.length()
            if (!length.isFinite() || length <= 1e-9) return stop()
            candidate = SwipeGuide(hand.palm, horizontalRight * (1.0 / length))
            previousPalm = hand.palm
            previousRelativePalm = relativePalm
            pendingMeters = 0.0
            return HandSwipeRotationState()
        }

        val palmStep = hand.palm - previous
        val relativeStep = relativePalm - previousRelative
        if (palmStep.length() > config.maxPoseStepMeters || relativeStep.length() > config.maxPoseStepMeters) return stop()
        previousPalm = hand.palm
        previousRelativePalm = relativePalm

        val right = path.direction
        val fromLine = hand.palm - path.origin
        val offAxis = (fromLine - right * fromLine.dot(right)).length()
        if (guide != null && offAxis > GUIDE_RADIUS_METERS) {
            val stopped = stop()
            if (fromLine.y < -.05) resumeHeight = path.origin.y - .04
            return stopped
        }

        val worldHorizontal = palmStep.dot(right)
        val relativeHorizontal = relativeStep.dot(right)
        // Relative coordinates remove common hand+head translation, but by themselves invent a
        // swipe when ONLY the head moves. Require agreeing world-hand motion and cap its amount:
        // camera-only => zero; common translation => zero; hand-only => exact metric displacement.
        val displacement = if (worldHorizontal * relativeHorizontal <= 0.0) 0.0
            else sign(relativeHorizontal) * min(abs(worldHorizontal), abs(relativeHorizontal))
        if (abs(displacement) > 1e-9) pendingMeters += displacement

        if (guide == null) {
            // A reaching or lowering hand often drifts sideways. Establish a new baseline
            // until it moves primarily along the candidate line.
            if (offAxis > .012 + abs(pendingMeters) * .60) {
                // Start the dwell on the horizontal line, not during the reach towards it.
                // A diagonal reach followed by a fist should not rotate the world first.
                pose.reset()
                clearAnchor()
            } else if (gesture.visible && abs(pendingMeters) >= ACTIVATION_TRAVEL_METERS) {
                guide = SwipeGuide(hand.palm, right)
                pendingMeters = 0.0
                return HandSwipeRotationState(active = true, guide = guide)
            }
            return HandSwipeRotationState()
        }

        // Retain sub-deadzone displacement across frames; slow movement is not discarded.
        // Once the 3 mm slack is taken up, continued motion is smooth rather than quantized.
        val emittedMeters = if (abs(pendingMeters) > config.deadzoneMeters)
            pendingMeters - sign(pendingMeters) * config.deadzoneMeters else 0.0
        pendingMeters -= emittedMeters
        return HandSwipeRotationState(active = true, deltaRadians = emittedMeters * config.radiansPerMeter, guide = path)
    }

    private fun stop(): HandSwipeRotationState {
        reset()
        return HandSwipeRotationState()
    }

    private fun clearAnchor() {
        candidate = null
        guide = null
        previousPalm = null
        previousRelativePalm = null
        pendingMeters = 0.0
    }

    private companion object {
        const val ACTIVATION_TRAVEL_METERS = .025
        const val GUIDE_RADIUS_METERS = .075
    }

    private fun Vec3.finite() = x.isFinite() && y.isFinite() && z.isFinite()
}
