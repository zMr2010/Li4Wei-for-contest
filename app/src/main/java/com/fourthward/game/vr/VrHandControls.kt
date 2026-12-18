package com.fourthward.game.vr

import com.fourthward.game.core.HandContact
import com.fourthward.game.core.HandContactGesture
import com.fourthward.game.core.HandLandmarks
import com.fourthward.game.core.LevelMapWindow
import com.fourthward.game.core.HandPanelGesture
import com.fourthward.game.core.HandPanelGestureConfig
import com.fourthward.game.core.HandSurface
import com.fourthward.game.core.HandSwipeRotation
import com.fourthward.game.core.HandSwipeRotationState
import com.fourthward.game.core.PalmAction
import com.fourthward.game.core.PalmPanelLayout
import com.fourthward.game.core.PalmPanelSpec
import com.fourthward.game.core.PalmPointerPosition
import com.fourthward.game.core.PalmPoke
import com.fourthward.game.core.Vec3
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign

data class VrPanelHold(val pose: VrPose, val progress: Double)

internal const val PANEL_SUMMON_SECONDS = 1.5

/** Arbitrates tracked hands in stage space. The game applies the returned motion and UI actions. */
internal class VrHandControls {
    data class Panel(val pose: VrTrackingMath.Pose, val scale: Double = 1.0)

    enum class PullPhase { IDLE, READY, PULLING }

    data class Frame(
        val panel: Panel? = null,
        val opened: Boolean = false,
        val closed: Boolean = false,
        val pointer: PalmPointerPosition? = null,
        val hovered: PalmAction? = null,
        val pressed: PalmAction? = null,
        val action: PalmAction? = null,
        /** The first pull or swipe closed the menu. The entire stroke belongs to that dismissal. */
        val motionDismissed: Boolean = false,
        val mapDragRows: Int = 0,
        val rotation: HandSwipeRotationState = HandSwipeRotationState(),
        /** Ground-plane player displacement in OpenXR tracking space, opposite the fist. */
        val pullMovement: Vec3 = Vec3.ZERO,
        val pullPhase: PullPhase = PullPhase.IDLE,
        val leftPanelHold: VrPanelHold? = null,
        val rightPanelHold: VrPanelHold? = null,
    ) {
        val pulling get() = pullPhase == PullPhase.PULLING
        val clickedByPoke get() = action != null
    }

    private enum class Side { LEFT, RIGHT }

    private val leftGesture = HandContactGesture()
    private val rightGesture = HandContactGesture()
    private val leftOpener = PanelOpener()
    private val rightOpener = PanelOpener()
    private val leftPointer = PanelPointer()
    private val rightPointer = PanelPointer()
    private val swipe = HandSwipeRotation()
    private val pull = GrabPull()
    private var lastPlacement: Panel? = null
    private var handPanelVisible = false
    private val pinnedPanel get() = lastPlacement.takeIf { handPanelVisible }
    private var pointerOwner: Side? = null
    // A navigation reset clears motion deltas, but cannot turn a held swipe into a new stroke.
    private val swipeHold = HandPanelGesture(HandPanelGestureConfig(
        facingSurface = HandSurface.BACK, facingEnterDot = .50, hideSeconds = 0.0,
    ))
    private var swipeSuppressed = false
    private var swiping = false
    private var pullingHand: Side? = null
    private class PushStart(val side: Side, val palm: Vec3, val head: Vec3, val forward: Vec3) {
        var seconds = 0.0
        var previous = palm
    }
    private var nearPush: PushStart? = null

    fun lessonPanel(defaultDock: Panel): Panel = lastPlacement ?: defaultDock

    fun resetPanelInput() {
        leftPointer.reset()
        rightPointer.reset()
        pointerOwner = null
    }

    fun resetMotion() {
        swipe.reset()
        swiping = false
        pull.reset()
        pullingHand = null
        nearPush = null
    }

    fun resetInput() {
        leftGesture.reset()
        rightGesture.reset()
        leftOpener.reset()
        rightOpener.reset()
        swipeHold.reset()
        swipeSuppressed = false
        resetPanelInput()
        resetMotion()
    }

    fun resetForPage() {
        leftOpener.cancelPendingHold()
        rightOpener.cancelPendingHold()
        resetPanelInput()
    }

    fun resetForScene(forgetPlacement: Boolean = false) {
        resetForPage()
        leftGesture.reset()
        rightGesture.reset()
        resetMotion()
        handPanelVisible = false
        if (forgetPlacement) lastPlacement = null
    }

    fun update(
        dt: Double,
        head: VrTrackingMath.Pose,
        left: HandLandmarks?,
        right: HandLandmarks?,
        lessonPanel: Panel?,
        layout: PalmPanelSpec,
        disabled: Set<PalmAction>,
        interactionReady: Boolean,
        allowMotion: Boolean,
        panelHoldDeltaSeconds: Double,
        allowMapDrag: Boolean = false,
        allowPanelDismiss: Boolean = true,
        allowPull: Boolean = true,
        fixedDock: Boolean = false,
        allowPanelRecall: Boolean = true,
        detectMenuMotion: Boolean = false,
    ): Frame {
        val leftContact = leftGesture.update(left, dt, allowPartial = true)
        val rightContact = rightGesture.update(right, dt, allowPartial = true)
        if (swipeSuppressed && rightContact != null) {
            val pose = swipeHold.update(rightContact.hand, head.position, dt)
            val retracted = VrTrackingMath.horizontalRight(head)?.let {
                (rightContact.hand.palm - head.position).dot(Vec3(it.z, 0.0, -it.x)) < FORWARD_REACH_METERS
            } == true
            if (pose.validTracking && (!pose.isPanelPose || retracted)) swipeSuppressed = false
        }
        fun dismiss(byMotion: Boolean): Frame {
            handPanelVisible = false
            leftOpener.suppressHeldPose(leftContact?.hand, head)
            rightOpener.suppressHeldPose(rightContact?.hand, head)
            if (swiping) swipeSuppressed = true
            resetMotion()
            resetPanelInput()
            return Frame(closed = true, motionDismissed = byMotion)
        }
        val existingPanel = if (fixedDock) lessonPanel else pinnedPanel ?: lessonPanel
        val touchingPanel = leftPointer.captured || rightPointer.captured
        if (allowPanelDismiss && existingPanel != null && !touchingPanel &&
            (gripsPanel(leftContact, existingPanel, layout) || gripsPanel(rightContact, existingPanel, layout))) {
            return dismiss(byMotion = false)
        }

        // A touching hand cannot move its own target. The other hand can still recall the panel.
        val recallEnabled = allowPanelRecall && !fixedDock
        fun recall(opener: PanelOpener, pointer: PanelPointer, contact: HandContact?): Panel? {
            if (recallEnabled && !pointer.captured) return opener.update(contact?.hand, head, panelHoldDeltaSeconds)
            opener.cancelPendingHold()
            return null
        }
        val leftPlacement = recall(leftOpener, leftPointer, leftContact)
        val rightPlacement = recall(rightOpener, rightPointer, rightContact)
        val leftHold = leftOpener.panelHold
        val rightHold = rightOpener.panelHold
        val placement = rightPlacement ?: leftPlacement
        if (placement != null) {
            lastPlacement = placement
            handPanelVisible = true
        }
        val panel = if (fixedDock) lessonPanel else pinnedPanel ?: lessonPanel
        if (panel != null) {
            // Newly revealed cards may still be animating. Gate new touches, never interrupt a drag.
            val continuingDrag = allowMapDrag && (leftPointer.dragging || rightPointer.dragging)
            if (placement != null || (!interactionReady && !continuingDrag)) {
                resetPanelInput()
                resetMotion()
                return Frame(panel = panel, opened = placement != null,
                    leftPanelHold = leftHold, rightPanelHold = rightHold)
            }
            // The first finger owns its entire contact, including the lift and any tracking loss.
            val wasLeft = leftPointer.captured
            val wasRight = rightPointer.captured
            val leftInput = if (wasRight) Frame(panel = panel)
                else leftPointer.update(left, leftContact, panel, layout, disabled, dt, allowMapDrag)
            val rightInput = if (wasLeft) Frame(panel = panel)
                else rightPointer.update(right, rightContact, panel, layout, disabled, dt, allowMapDrag)
            val useRight = when {
                wasLeft || wasRight -> wasRight
                leftPointer.captured != rightPointer.captured -> rightPointer.captured
                rightInput.priority() != leftInput.priority() -> rightInput.priority() > leftInput.priority()
                else -> pointerOwner == Side.RIGHT
            }
            val owner = if (useRight) rightPointer else leftPointer
            val other = if (useRight) leftPointer else rightPointer
            pointerOwner = if (useRight) Side.RIGHT else Side.LEFT
            val input = if (useRight) rightInput else leftInput
            if (owner.captured || input.action != null) other.reset()
            if (detectMenuMotion && allowPanelDismiss && !touchingPanel && !owner.captured &&
                input.action == null && input.pressed == null) {
                val motion = motionFrame(dt, head, leftContact, rightContact, allowPull)
                if (motion.pulling || motion.rotation.active) return dismiss(byMotion = true)
            } else resetMotion()
            return if (leftHold == null && rightHold == null) input
                else input.copy(leftPanelHold = leftHold, rightPanelHold = rightHold)
        }

        resetPanelInput()
        val motion = if (allowMotion) motionFrame(dt, head, leftContact, rightContact, allowPull)
            else Frame().also { resetMotion() }
        return if (leftHold == null && rightHold == null) motion
            else motion.copy(leftPanelHold = leftHold, rightPanelHold = rightHold)
    }

    private fun motionFrame(
        dt: Double, head: VrTrackingMath.Pose, leftContact: HandContact?, rightContact: HandContact?, allowPull: Boolean,
    ): Frame {
        val rightward = VrTrackingMath.horizontalRight(head) ?: run {
            resetMotion()
            return Frame()
        }
        val forward = Vec3(rightward.z, 0.0, -rightward.x)
        fun reached(contact: HandContact) = (contact.hand.palm - head.position).dot(forward) >= FORWARD_REACH_METERS
        fun selectedHand() = when (pullingHand) {
            Side.LEFT -> leftContact
            Side.RIGHT -> rightContact
            null -> null
        }
        var push: PushStart? = null
        if (!allowPull || selectedHand()?.gripping != true) {
            pull.reset()
            pullingHand = when {
                !allowPull || swiping -> null
                rightContact?.gripStarted == true && reached(rightContact) -> Side.RIGHT
                leftContact?.gripStarted == true && reached(leftContact) -> Side.LEFT
                else -> null
            }
            if (!allowPull || swiping || pullingHand != null) nearPush = null
            else {
                push = updateNearPush(leftContact, rightContact, head.position, forward, dt)
                pullingHand = push?.side
            }
        }
        val movement = selectedHand()?.let {
            pull.update(it.hand.palm, head.position, push?.forward ?: forward, dt, pushOnly = push != null)
        } ?: Vec3.ZERO
        // A completed stroke needs a new grip before it can move the player again.
        if (pull.phase == PullPhase.IDLE) pullingHand = null

        val hand = rightContact?.takeIf { !swipeSuppressed && pullingHand == null && (swiping || reached(it)) }?.hand
        val rotation = swipe.update(hand, head.position, rightward, dt)
        swiping = rotation.active
        return Frame(rotation = rotation, pullPhase = pull.phase, pullMovement = movement)
    }

    /** A fresh fist near the chest arms only a forward push. Confirm travel in both
     * tracking space and head-relative space, so carrying a fist or leaning cannot start it. */
    private fun updateNearPush(
        left: HandContact?, right: HandContact?, head: Vec3, forward: Vec3, dt: Double,
    ): PushStart? {
        fun start(c: HandContact?, side: Side): PushStart? {
            if (c?.gripStarted != true) return null
            val relative = c.hand.palm - head
            if (relative.dot(forward) < .055 || relative.y !in -.60.. .15) return null
            return PushStart(side, c.hand.palm, head, forward)
        }
        val origin = start(right, Side.RIGHT) ?: start(left, Side.LEFT) ?: nearPush ?: return null
        nearPush = null
        val contact = if (origin.side == Side.RIGHT) right else left
        origin.seconds += dt
        if (contact?.gripping != true || origin.seconds > 1.5 || dt !in .0.. .12) return null
        val palm = contact.hand.palm
        val step = palm - origin.previous
        if (step.length() > .15) return null
        val room = palm - origin.palm
        val relative = room - (head - origin.head)
        val progress = min(room.dot(origin.forward), relative.dot(origin.forward))
        val lateral = abs(relative.dot(Vec3(-origin.forward.z, .0, origin.forward.x)))
        if (progress < -.045 || lateral > .06 + progress || abs(relative.y) > .08 + progress) return null
        // Count only travel after crossing the threshold, with no teleport on that frame.
        if ((palm - head).dot(forward) >= FORWARD_REACH_METERS && progress >= .08 &&
            progress > lateral && step.dot(origin.forward) > .0) return origin
        origin.previous = palm
        nearPush = origin
        return null
    }

    private fun gripsPanel(contact: HandContact?, panel: Panel, layout: PalmPanelSpec): Boolean {
        if (contact?.gripStarted != true) return false
        val hand = contact.hand
        val center = (hand.palm + hand.middle.tip) * .5
        val width = layout.widthMeters * panel.scale
        val height = layout.heightMeters * panel.scale
        val hit = VrTrackingMath.pointer(center, panel.pose, width, height)
        val edge = .02
        return hit.x in (-edge / width)..(1 + edge / width) && hit.y in (-edge / height)..(1 + edge / height) &&
            abs(hit.depthMeters) <= .10
    }

    private fun Frame.priority(): Int = when {
        action != null -> 4
        pressed != null -> 3
        hovered != null -> 2
        pointer != null -> 1
        else -> 0
    }

    private companion object {
        const val FORWARD_REACH_METERS = .24
    }
}

private class PanelOpener {
    private val gesture = HandPanelGesture(HandPanelGestureConfig(
        showSeconds = PANEL_SUMMON_SECONDS, facingSurface = HandSurface.PALM, allowFacingUp = true,
    ))
    private enum class Hold { IDLE, TIMING, PLACED }
    private var hold = Hold.IDLE
    private var palmAnchor = Vec3.ZERO
    private var relativeAnchor = Vec3.ZERO
    var panelHold: VrPanelHold? = null
        private set

    fun reset() {
        gesture.reset()
        hold = Hold.IDLE
        panelHold = null
    }

    fun cancelPendingHold() {
        if (hold == Hold.TIMING) reset()
    }

    fun suppressHeldPose(hand: HandLandmarks?, head: VrTrackingMath.Pose) {
        reset()
        // A second hand already open when the first closes the panel must release before recalling it.
        if (gesture.update(hand, head.position, 0.0).isPanelPose) hold = Hold.PLACED
    }

    fun update(hand: HandLandmarks?, head: VrTrackingMath.Pose, elapsedSeconds: Double): VrHandControls.Panel? {
        if (hand != null && hold == Hold.TIMING) {
            val shifted = (hand.palm - palmAnchor).length()
            val relative = (hand.palm - head.position - relativeAnchor).length()
            // A passing palm must settle before the timer can finish. Looking around or
            // a small common movement of the head and hand should not restart it.
            if (min(shifted, relative) > .08) reset()
        }
        val open = gesture.update(hand, head.position, if (hold == Hold.IDLE) 0.0 else elapsedSeconds)
        val normal = open.palmNormal
        if (!open.isPanelPose || hand == null || normal == null) {
            reset()
            return null
        }
        if (hold == Hold.PLACED) return null
        if (hold == Hold.IDLE) {
            palmAnchor = hand.palm
            relativeAnchor = hand.palm - head.position
        }
        hold = Hold.TIMING
        val pose = if (open.visible) VrTrackingMath.panelPose(hand.palm + normal * .04, head) else null
        if (pose == null) {
            panelHold = VrTrackingMath.palmProgressPose(hand, normal)?.let {
                VrPanelHold(it, gesture.showProgress)
            }
            return null
        }
        hold = Hold.PLACED
        panelHold = null
        return VrHandControls.Panel(pose)
    }
}

private class PanelPointer {
    private val poke = PalmPoke()
    private var mapTouch: MapTouch? = null
    val captured get() = poke.captured
    val dragging get() = mapTouch != null && poke.dragging

    fun reset() {
        poke.reset()
        mapTouch = null
    }

    fun update(
        sample: HandLandmarks?, hand: HandContact?, panel: VrHandControls.Panel, layout: PalmPanelSpec, disabled: Set<PalmAction>,
        dt: Double, allowMapDrag: Boolean,
    ): VrHandControls.Frame {
        val held = mapTouch
        // Only explicit competing gestures take precedence. No finger axis or palm pose is required.
        if (sample == null || sample.sampleAgeSeconds !in 0.0..PalmPoke.MAX_SAMPLE_GAP_SECONDS ||
            hand?.blocksPoke == true ||
            held != null && (!allowMapDrag || held.center != panel.pose.position)) {
            reset()
            return VrHandControls.Frame(panel = panel)
        }
        val point = VrTrackingMath.pointer(sample.index.tip, panel.pose,
            layout.widthMeters * panel.scale, layout.heightMeters * panel.scale)
        val tap = poke.update(point.x, point.y, point.depthMeters, true, dt, layout, disabled,
            scale = panel.scale, scrollable = held != null)
        if (!poke.captured) mapTouch = null
        val contactY = poke.contactPoint?.y ?: point.y
        if (tap.contactStarted && allowMapDrag && contactY in LevelMapWindow.CONTENT_TOP..LevelMapWindow.CONTENT_BOTTOM)
            mapTouch = MapTouch(panel.pose.position, point.y)
        val rows = mapTouch?.move(point.y, poke.dragging, disabled) ?: 0
        val pointer = poke.contactPoint ?: point.takeIf {
            PalmPanelLayout.inPanel(it.x, it.y) && it.depthMeters in PalmPoke.MIN_CONTACT_DEPTH_METERS.. .20
        }
        // Show contact immediately. A sliding finger no longer highlights other buttons.
        val hovered = if (poke.captured) tap.pressedAction else tap.hoveredAction
            ?: pointer?.let { layout.hitTest(it.x, it.y) }?.takeUnless { it in disabled }
        return VrHandControls.Frame(panel = panel, pointer = pointer, hovered = hovered,
            pressed = tap.pressedAction, action = tap.action, mapDragRows = rows)
    }
}

/** Convert the shared contact gesture to route rows, including drags begun in a gap. */
private class MapTouch(val center: Vec3, private var lastY: Double) {
    private var rowOffset = 0.0

    fun move(y: Double, dragging: Boolean, disabled: Set<PalmAction>): Int {
        // Window row numbers increase upwards, so dragging down reveals later levels.
        rowOffset += (y - lastY) / LevelMapWindow.ROW_SPACING
        lastY = y
        if ((rowOffset > 0 && PalmAction.NEXT_GROUP in disabled) ||
            (rowOffset < 0 && PalmAction.PREVIOUS_GROUP in disabled)) rowOffset = 0.0
        if (!dragging || abs(rowOffset) < .65) return 0
        val rows = rowOffset.roundToInt()
        rowOffset -= rows
        return rows
    }
}

/** A grab moves the room with the hand, on the floor plane only. */
private class GrabPull {
    private data class Sample(val palm: Vec3, val relative: Vec3)
    private var gripHeight = 0.0
    private var previous: Sample? = null
    private var forwardAxis = Vec3.ZERO
    private var rightAxis = Vec3.ZERO
    private var travel = Vec3.ZERO
    private var emitted = 0.0
    private var progressMark = 0.0
    private var pausedSeconds = 0.0
    var phase = VrHandControls.PullPhase.IDLE
        private set

    fun reset() {
        previous = null
        travel = Vec3.ZERO
        emitted = 0.0
        progressMark = 0.0
        pausedSeconds = 0.0
        phase = VrHandControls.PullPhase.IDLE
    }

    // Confirm the fore-aft and lateral components independently in both measurements.
    // A sideways lean cannot weaken a straight pull or turn it into a diagonal.
    private fun shared(a: Vec3, b: Vec3): Vec3 {
        fun along(axis: Vec3): Double {
            val x = a.dot(axis)
            val y = b.dot(axis)
            return if (x * y > 0.0) sign(x) * min(abs(x), abs(y)) else 0.0
        }
        return forwardAxis * along(forwardAxis) + rightAxis * along(rightAxis)
    }

    private var pushStart = false
    private var readySeconds = .0

    fun update(palm: Vec3, head: Vec3, forward: Vec3, dt: Double, pushOnly: Boolean = false): Vec3 {
        val current = Sample(palm, palm - head)
        val last = previous
        previous = current
        if (last == null) {
            readySeconds = .0
            pushStart = pushOnly
            gripHeight = current.relative.y
            forwardAxis = forward
            rightAxis = Vec3(-forward.z, 0.0, forward.x)
            phase = VrHandControls.PullPhase.READY
            return Vec3.ZERO
        }
        val relative = last.relative - current.relative
        if (relative.lengthSquared() > .15 * .15) {
            reset()
            return Vec3.ZERO
        }
        val room = last.palm - current.palm
        // Before starting, both measurements must support the accumulated distance.
        // This cancels alternating tracking noise without charging a physical step
        // against a later pull. Once started, count only agreed increments.
        val nextTravel = if (phase == VrHandControls.PullPhase.READY) {
            shared(travel + relative, travel + room)
        } else travel + shared(relative, room)
        val distance = nextTravel.length()
        if (phase == VrHandControls.PullPhase.READY) {
            if (abs(gripHeight - current.relative.y) > .020 + distance * .85) {
                reset()
                return Vec3.ZERO
            }
            // A grip held still for a while may drift when the fingers settle. Require an
            // extra centimetre of intent only then. Keep the gain of a continuous stroke.
            readySeconds += dt
            val start = if (readySeconds > .25) .024 else START_TRAVEL_METERS
            if (distance < start) {
                travel = nextTravel
                return Vec3.ZERO
            }
            if (pushStart && -nextTravel.dot(forwardAxis) < distance * .7) {
                reset()
                return Vec3.ZERO
            }
            phase = VrHandControls.PullPhase.PULLING
        } else if (travel.dot(nextTravel) <= 0.0) {
            // A quick reversal can cross the grip and increase the radius in one frame.
            reset()
            return Vec3.ZERO
        }
        travel = nextTravel

        // Measure radial progress against a high-water mark. Optical jitter at
        // the peak cannot keep a stroke alive, but slow consecutive samples accumulate.
        if (distance >= progressMark + PROGRESS_METERS) {
            progressMark = distance
            pausedSeconds = 0.0
        } else {
            pausedSeconds += dt
            if (pausedSeconds >= STOP_SECONDS || distance < progressMark - REVERSE_METERS) {
                reset()
                return Vec3.ZERO
            }
        }
        val step = distance - emitted - .005
        if (step <= 1e-9) return Vec3.ZERO
        // Apply the gain once to measured travel. Hand samples can span several render
        // frames, so clipping by the last frame's dt would silently lose distance.
        emitted += step
        return travel * (step * TRAVEL_GAIN / distance)
    }

    private companion object {
        const val START_TRAVEL_METERS = .014
        const val PROGRESS_METERS = .003
        const val REVERSE_METERS = .014
        const val STOP_SECONDS = .16
        const val TRAVEL_GAIN = 2.4
    }
}
